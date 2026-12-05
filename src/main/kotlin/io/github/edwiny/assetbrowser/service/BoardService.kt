package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.ResultSet

@Serializable
data class BoardInfo(
    val id: Long,
    val name: String,
    val description: String? = null,
    /** Items whose asset is still in the library. */
    val itemCount: Int,
    val createdBy: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A board, plus the ids of its assets in board order (for vendoring the whole board). */
@Serializable
data class BoardDetail(val board: BoardInfo, val assetIds: List<Long>)

/** One board an asset is on, for the detail panel. */
@Serializable
data class BoardMembership(val boardId: Long, val name: String, val note: String? = null)

@Serializable
data class BoardAddResult(val added: Int, val alreadyOnBoard: Int, val notFound: List<Long> = emptyList())

/**
 * Boards: named, hand-curated lists of assets. Items are keyed by `asset_key` (like likes and tags) so a rescan
 * never drops them; an item whose asset disappears from the library is kept and comes back if the asset does.
 * [actor] is `human` for the UI and `ai` for MCP clients.
 */
class BoardService(private val db: Database) {
    companion object {
        const val MAX_NAME = 100

        private const val SELECT = """SELECT b.id, b.name, b.description, b.created_by, b.created_at, b.updated_at,
            (SELECT COUNT(*) FROM board_item bi JOIN asset a ON a.asset_key = bi.asset_key
             WHERE bi.board_id = b.id AND a.missing = 0) AS n FROM board b"""

        private fun info(rs: ResultSet) = BoardInfo(
            id = rs.getLong(1), name = rs.getString(2), description = rs.getString(3), itemCount = rs.getInt(7),
            createdBy = rs.getString(4), createdAt = rs.getLong(5), updatedAt = rs.getLong(6),
        )

        private fun cleanName(name: String): String {
            val n = name.trim().replace(Regex("\\s+"), " ")
            require(n.isNotEmpty()) { "board name is required" }
            require(n.length <= MAX_NAME) { "board name is longer than $MAX_NAME characters" }
            return n
        }

        private fun touch(conn: Connection, id: Long) =
            conn.update("UPDATE board SET updated_at = ? WHERE id = ?", System.currentTimeMillis(), id)

        private fun keys(conn: Connection, assetIds: List<Long>): Map<Long, String> =
            if (assetIds.isEmpty()) emptyMap()
            else conn.query("SELECT id, asset_key FROM asset WHERE id IN (${assetIds.joinToString(",")})") { it.getLong(1) to it.getString(2) }.toMap()
    }

    fun list(): List<BoardInfo> = db.read { it.query("$SELECT ORDER BY b.name COLLATE NOCASE") { rs -> info(rs) } }

    fun get(id: Long): BoardInfo? = db.read { it.query("$SELECT WHERE b.id = ?", id) { rs -> info(rs) }.firstOrNull() }

    /** Finds a board by id (all digits) or by name (case-insensitive). */
    fun resolve(ref: String): BoardInfo? {
        val r = ref.trim()
        r.toLongOrNull()?.let { id -> get(id)?.let { return it } }
        return db.read { it.query("$SELECT WHERE b.name = ?", r) { rs -> info(rs) }.firstOrNull() }
    }

    fun detail(id: Long): BoardDetail? {
        val board = get(id) ?: return null
        val ids = db.read {
            it.query(
                """SELECT a.id FROM board_item bi JOIN asset a ON a.asset_key = bi.asset_key
                   WHERE bi.board_id = ? AND a.missing = 0 ORDER BY bi.position, a.id""",
                id,
            ) { rs -> rs.getLong(1) }
        }
        return BoardDetail(board, ids)
    }

    fun create(name: String, description: String? = null, actor: String = "human"): BoardInfo {
        val n = cleanName(name)
        val id = db.write { conn ->
            require(conn.query("SELECT 1 FROM board WHERE name = ?", n) { 1 }.isEmpty()) { "a board named \"$n\" already exists" }
            val now = System.currentTimeMillis()
            conn.update(
                "INSERT INTO board (name, description, created_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                n, description?.trim()?.ifEmpty { null }, actor, now, now,
            )
            conn.query("SELECT last_insert_rowid()") { it.getLong(1) }.single()
        }
        return get(id)!!
    }

    /** Renames and/or re-describes a board; a null field is left as it is (blank description clears it). */
    fun update(id: Long, name: String? = null, description: String? = null): BoardInfo? {
        val found = db.write { conn ->
            if (conn.query("SELECT 1 FROM board WHERE id = ?", id) { 1 }.isEmpty()) return@write false
            if (name != null) {
                val n = cleanName(name)
                require(conn.query("SELECT 1 FROM board WHERE name = ? AND id <> ?", n, id) { 1 }.isEmpty()) {
                    "a board named \"$n\" already exists"
                }
                conn.update("UPDATE board SET name = ? WHERE id = ?", n, id)
            }
            if (description != null) conn.update("UPDATE board SET description = ? WHERE id = ?", description.trim().ifEmpty { null }, id)
            touch(conn, id)
            true
        }
        return if (found) get(id) else null
    }

    fun delete(id: Long): Boolean = db.write { it.update("DELETE FROM board WHERE id = ?", id) > 0 }

    /** Appends assets to the end of a board. Assets already on it keep their place (a non-null [note] replaces theirs). */
    fun add(id: Long, assetIds: List<Long>, note: String? = null, actor: String = "human"): BoardAddResult? = db.write { conn ->
        if (conn.query("SELECT 1 FROM board WHERE id = ?", id) { 1 }.isEmpty()) return@write null
        val wanted = assetIds.distinct()
        val keys = keys(conn, wanted)
        val existing = conn.query("SELECT asset_key FROM board_item WHERE board_id = ?", id) { it.getString(1) }.toSet()
        var position = conn.query("SELECT COALESCE(MAX(position), 0) FROM board_item WHERE board_id = ?", id) { it.getInt(1) }.single()
        val now = System.currentTimeMillis()
        val cleanNote = note?.trim()?.ifEmpty { null }
        var added = 0
        var already = 0
        for (assetId in wanted) {
            val key = keys[assetId] ?: continue
            if (key in existing) {
                already++
                if (cleanNote != null) conn.update("UPDATE board_item SET note = ? WHERE board_id = ? AND asset_key = ?", cleanNote, id, key)
                continue
            }
            conn.update(
                "INSERT INTO board_item (board_id, asset_key, position, note, added_by, added_at) VALUES (?, ?, ?, ?, ?, ?)",
                id, key, ++position, cleanNote, actor, now,
            )
            added++
        }
        if (added > 0 || cleanNote != null) touch(conn, id)
        BoardAddResult(added, already, wanted.filter { it !in keys })
    }

    /** Removes assets from a board; returns how many were on it. */
    fun remove(id: Long, assetIds: List<Long>): Int? = db.write { conn ->
        if (conn.query("SELECT 1 FROM board WHERE id = ?", id) { 1 }.isEmpty()) return@write null
        val keys = keys(conn, assetIds.distinct()).values
        val n = keys.sumOf { conn.update("DELETE FROM board_item WHERE board_id = ? AND asset_key = ?", id, it) }
        if (n > 0) touch(conn, id)
        n
    }

    /** Boards the asset is on, by name. */
    fun boardsFor(assetId: Long): List<BoardMembership> = db.read {
        it.query(
            """SELECT b.id, b.name, bi.note FROM asset a JOIN board_item bi ON bi.asset_key = a.asset_key
               JOIN board b ON b.id = bi.board_id WHERE a.id = ? ORDER BY b.name COLLATE NOCASE""",
            assetId,
        ) { rs -> BoardMembership(rs.getLong(1), rs.getString(2), rs.getString(3)) }
    }

    /** Notes on a board's items, by asset id (only items that have one). */
    fun notes(id: Long): Map<Long, String> = db.read {
        it.query(
            "SELECT a.id, bi.note FROM board_item bi JOIN asset a ON a.asset_key = bi.asset_key WHERE bi.board_id = ? AND bi.note IS NOT NULL",
            id,
        ) { rs -> rs.getLong(1) to rs.getString(2) }.toMap()
    }
}
