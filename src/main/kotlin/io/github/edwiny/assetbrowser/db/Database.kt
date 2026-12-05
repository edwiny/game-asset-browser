package io.github.edwiny.assetbrowser.db

import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.io.path.createDirectories

/**
 * SQLite access: one serialized writer connection plus a small pool of reader connections.
 * WAL mode lets readers proceed while a scan is writing.
 */
class Database(private val file: Path, readers: Int = 4) : AutoCloseable {
    private val log = LoggerFactory.getLogger(Database::class.java)
    private val writeLock = ReentrantLock()
    private val writer: Connection
    private val readPool = ArrayBlockingQueue<Connection>(readers)

    init {
        file.toAbsolutePath().parent?.createDirectories()
        writer = open()
        migrate()
        repeat(readers) { readPool.add(open(readOnly = true)) }
    }

    private fun open(readOnly: Boolean = false): Connection {
        val conn = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA synchronous=NORMAL")
            st.execute("PRAGMA busy_timeout=10000")
            st.execute("PRAGMA foreign_keys=ON")
            st.execute("PRAGMA cache_size=-32000")
            if (readOnly) st.execute("PRAGMA query_only=ON")
        }
        return conn
    }

    /** Runs [block] on the writer connection inside a transaction. */
    fun <T> write(block: (Connection) -> T): T = writeLock.withLock {
        writer.autoCommit = false
        try {
            val result = block(writer)
            writer.commit()
            result
        } catch (e: Throwable) {
            writer.rollback()
            throw e
        } finally {
            writer.autoCommit = true
        }
    }

    fun <T> read(block: (Connection) -> T): T {
        val conn = readPool.take()
        try {
            return block(conn)
        } finally {
            readPool.put(conn)
        }
    }

    private fun migrate() {
        writer.createStatement().use { it.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)") }
        val current = writer.query("SELECT COALESCE(MAX(version), 0) FROM schema_version") { it.getInt(1) }.first()
        for ((version, resource) in MIGRATIONS) {
            if (version <= current) continue
            log.info("Applying migration {}", resource)
            val sql = requireNotNull(javaClass.getResource("/db/$resource")) { "missing migration $resource" }.readText()
            write { conn ->
                conn.createStatement().use { st -> splitSql(sql).forEach(st::execute) }
                conn.update("INSERT INTO schema_version (version) VALUES (?)", version)
            }
        }
    }

    override fun close() {
        writeLock.withLock { writer.close() }
        readPool.forEach { it.close() }
    }

    companion object {
        private val MIGRATIONS = listOf(1 to "V001__init.sql", 2 to "V002__licenses_tags.sql", 3 to "V003__boards.sql", 4 to "V004__content_hash.sql")

        /** Splits a migration script into statements; strips `--` comments. */
        internal fun splitSql(sql: String): List<String> =
            sql.lines()
                .map { line -> line.substringBefore("--") }
                .joinToString("\n")
                .split(';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
    }
}

// ---- small JDBC helpers -----------------------------------------------------------------------

fun PreparedStatement.bind(vararg args: Any?): PreparedStatement {
    args.forEachIndexed { i, v ->
        when (v) {
            null -> setObject(i + 1, null)
            is Int -> setInt(i + 1, v)
            is Long -> setLong(i + 1, v)
            is Double -> setDouble(i + 1, v)
            is Boolean -> setInt(i + 1, if (v) 1 else 0)
            is String -> setString(i + 1, v)
            else -> setObject(i + 1, v)
        }
    }
    return this
}

fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { ps ->
        ps.bind(*args).executeQuery().use { rs ->
            buildList { while (rs.next()) add(map(rs)) }
        }
    }

fun Connection.update(sql: String, vararg args: Any?): Int =
    prepareStatement(sql).use { it.bind(*args).executeUpdate() }

fun ResultSet.intOrNull(col: String): Int? = getInt(col).let { if (wasNull()) null else it }
fun ResultSet.longOrNull(col: String): Long? = getLong(col).let { if (wasNull()) null else it }
