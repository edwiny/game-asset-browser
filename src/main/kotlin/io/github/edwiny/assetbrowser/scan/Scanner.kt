package io.github.edwiny.assetbrowser.scan

import io.github.edwiny.assetbrowser.config.AppConfig
import io.github.edwiny.assetbrowser.config.RootConfig
import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import io.github.edwiny.assetbrowser.license.LicenseService
import io.github.edwiny.assetbrowser.search.FtsIndexer
import io.github.edwiny.assetbrowser.service.Ranking
import io.github.edwiny.assetbrowser.service.TagService
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.absolutePathString
import kotlin.io.path.name

@Serializable
data class ScanStatus(
    val running: Boolean = false,
    val phase: String = "idle",
    val filesSeen: Int = 0,
    val hashDone: Int = 0,
    val hashTotal: Int = 0,
    val metaDone: Int = 0,
    val metaTotal: Int = 0,
    val lastScanAt: Long? = null,
    val lastSummary: String? = null,
    val errors: List<String> = emptyList(),
)

/**
 * Orchestrates a scan: walk → group → hash → persist → FTS rebuild (search usable) → metadata extraction.
 * Only one scan runs at a time.
 */
class Scanner(private val config: AppConfig, private val db: Database) {
    private val log = LoggerFactory.getLogger(Scanner::class.java)
    private val running = AtomicBoolean(false)
    private val licenses = LicenseService(db)
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "scanner").apply { isDaemon = true } }

    @Volatile
    var status = ScanStatus()
        private set

    /** Starts a scan in the background; returns false if one is already running. */
    fun scanAsync(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        executor.submit {
            try {
                scanBlocking()
            } catch (e: Throwable) {
                log.error("Scan failed", e)
                status = status.copy(running = false, phase = "failed", errors = status.errors + (e.message ?: e.toString()))
            } finally {
                running.set(false)
            }
        }
        return true
    }

    fun scanNow() {
        check(running.compareAndSet(false, true)) { "a scan is already running" }
        try {
            scanBlocking()
        } finally {
            running.set(false)
        }
    }

    private fun scanBlocking() {
        val started = System.currentTimeMillis()
        val errors = ArrayList<String>()
        status = ScanStatus(running = true, phase = "walking", lastScanAt = status.lastScanAt)
        val scanId = db.write { it.update("INSERT INTO scan_run (started_at) VALUES (?)", started); it.lastId() }

        var totals = PersistCounts()
        for (root in config.roots) {
            if (!Files.isDirectory(root.path)) {
                errors += "Root not found (skipped, nothing marked missing): ${root.path}"
                continue
            }
            val walk = Walker(IgnoreRules(root.ignore)).walk(root.path) { n -> status = status.copy(filesSeen = totals.files + n) }
            errors += walk.errors.take(50)
            status = status.copy(phase = "grouping")
            val grouped = Grouper(root.layout, root.path.name.ifEmpty { "library" }).group(walk.files)
            status = status.copy(phase = "hashing")
            val hashes = hashFiles(root, grouped, errors)
            status = status.copy(phase = "indexing")
            totals += persist(root, grouped, scanId, hashes)
        }

        db.write { conn ->
            markMissing(conn, scanId)
            Ranking.recomputeAll(conn)
            TagService.refreshPathTags(conn)
            TagService.refreshRuleTags(conn)
            TagService.materialize(conn)
            FtsIndexer.rebuild(conn)
        }
        val summary = "${totals.files} files, ${totals.assets} assets, ${totals.added} new, ${totals.changed} changed"
        log.info("Scan indexed: {}", summary)

        status = status.copy(phase = "licenses")
        try {
            licenses.refreshAll(config.sources.mapValues { it.value.defaultLicense })
        } catch (e: Exception) {
            log.error("License detection failed", e)
            errors += "License detection failed: ${e.message}"
        }

        status = status.copy(phase = "metadata")
        extractMetadata()

        val finished = System.currentTimeMillis()
        db.write {
            it.update(
                "UPDATE scan_run SET finished_at=?, files_seen=?, assets=?, added=?, changed=?, errors=? WHERE id=?",
                finished, totals.files, totals.assets, totals.added, totals.changed, errors.joinToString("\n"), scanId,
            )
        }
        status = status.copy(running = false, phase = "idle", lastScanAt = finished, lastSummary = summary, errors = errors.take(20))
        log.info("Scan finished in {} ms", finished - started)
    }

    private data class PersistCounts(val files: Int = 0, val assets: Int = 0, val added: Int = 0, val changed: Int = 0) {
        operator fun plus(o: PersistCounts) = PersistCounts(files + o.files, assets + o.assets, added + o.added, changed + o.changed)
    }

    /**
     * SHA-256 of every grouped file, keyed by (source key, path in source). A stored hash is reused while the
     * file's size and mtime are unchanged; null when a file cannot be read.
     */
    private fun hashFiles(root: RootConfig, g: GroupResult, errors: MutableList<String>): Map<Pair<String, String>, String?> {
        data class Cached(val size: Long, val mtime: Long, val sha256: String)
        val cache = HashMap<Pair<String, String>, Cached>()
        db.read { conn ->
            conn.query(
                "SELECT s.key, f.rel_path, f.size, f.mtime, f.sha256 FROM file f JOIN source s ON s.id = f.source_id WHERE f.sha256 IS NOT NULL",
            ) { cache[it.getString(1) to it.getString(2)] = Cached(it.getLong(3), it.getLong(4), it.getString(5)) }
        }
        val folders = g.sources.associate { it.key to if (it.relFolder.isEmpty()) root.path else root.path.resolve(it.relFolder) }
        val result = HashMap<Pair<String, String>, String?>()
        val todo = ArrayList<Pair<Pair<String, String>, Path>>()
        for (a in g.assets) for (f in a.files) {
            val key = a.sourceKey to f.sourceRelPath
            val c = cache[key]
            if (c != null && c.size == f.size && c.mtime == f.mtime) result[key] = c.sha256
            else todo += key to folders.getValue(a.sourceKey).resolve(f.sourceRelPath)
        }
        status = status.copy(hashDone = 0, hashTotal = todo.size)
        if (todo.isEmpty()) return result
        log.info("Hashing {} new or changed files", todo.size)

        var failed = 0
        val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        try {
            val futures = todo.map { (key, path) ->
                pool.submit<Pair<Pair<String, String>, String?>> {
                    key to try { AssetIdentity.sha256(path) } catch (e: Exception) {
                        log.debug("Cannot hash {}: {}", path, e.message); null
                    }
                }
            }
            for ((i, fut) in futures.withIndex()) {
                val (key, hash) = fut.get()
                result[key] = hash
                if (hash == null) failed++
                if (i % 200 == 199) status = status.copy(hashDone = i + 1)
            }
        } finally {
            pool.shutdown()
        }
        status = status.copy(hashDone = todo.size)
        if (failed > 0) errors += "$failed file(s) could not be read for hashing; their assets keep path-based identity"
        return result
    }

    private fun persist(root: RootConfig, g: GroupResult, scanId: Long, hashes: Map<Pair<String, String>, String?>): PersistCounts = db.write { conn ->
        // Sources
        val sourceIds = HashMap<String, Long>()
        for (s in g.sources) {
            val cfg = config.sources[s.key]
            val folder = if (s.relFolder.isEmpty()) root.path else root.path.resolve(s.relFolder)
            conn.update(
                """INSERT INTO source (key, name, root_path, default_license, missing) VALUES (?, ?, ?, ?, 0)
                   ON CONFLICT(key) DO UPDATE SET name=excluded.name, root_path=excluded.root_path,
                     default_license=excluded.default_license, missing=0""",
                s.key, cfg?.name ?: Grouper.prettify(s.key), folder.absolutePathString(), cfg?.defaultLicense,
            )
            sourceIds[s.key] = conn.query("SELECT id FROM source WHERE key=?", s.key) { it.getLong(1) }.single()
        }

        // Collections
        conn.prepareStatement(
            """INSERT INTO collection (source_id, rel_path, name, category, missing, last_seen_scan) VALUES (?, ?, ?, ?, 0, ?)
               ON CONFLICT(source_id, rel_path) DO UPDATE SET name=excluded.name, category=excluded.category,
                 missing=0, last_seen_scan=excluded.last_seen_scan""",
        ).use { ps ->
            for (c in g.collections) {
                ps.setLong(1, sourceIds.getValue(c.sourceKey)); ps.setString(2, c.relPath); ps.setString(3, c.name)
                ps.setString(4, c.category); ps.setLong(5, scanId); ps.addBatch()
            }
            ps.executeBatch()
        }
        val collectionIds = HashMap<Pair<Long, String>, Long>()
        conn.query("SELECT id, source_id, rel_path FROM collection") { collectionIds[it.getLong(2) to it.getString(3)] = it.getLong(1) }

        // Asset identity: reuse the key of the known asset sharing the most files (by path or content), rename
        // path-based keys to content keys, and move human data along with every renamed or merged key.
        val known = conn.query(
            """SELECT s.key, f.rel_path, f.sha256, a.asset_key FROM file f
               JOIN source s ON s.id = f.source_id JOIN asset a ON a.id = f.asset_id""",
        ) { AssetIdentity.Known(it.getString(1), it.getString(2), it.getString(3), it.getString(4)) }
        val existingKeys = HashSet<String>()
        val claimed = HashSet<String>() // given to an asset of an earlier root in this scan
        conn.query("SELECT asset_key, last_seen_scan FROM asset") {
            existingKeys += it.getString(1)
            if (it.getLong(2) == scanId) claimed += it.getString(1)
        }
        val candidates = g.assets.map { a ->
            AssetIdentity.Candidate(
                groupKey = a.key,
                members = a.files.map { AssetIdentity.Member(a.sourceKey, it.sourceRelPath, hashes[a.sourceKey to it.sourceRelPath]) },
                anchorSha256 = hashes[a.sourceKey to a.files[a.preferred].sourceRelPath],
            )
        }
        val identity = AssetIdentity.resolve(candidates, known, existingKeys, claimed)
        KeyMoves.apply(conn, identity.moves)
        if (identity.moves.isNotEmpty()) {
            log.info("Asset keys: {} renamed, {} merged", identity.moves.count { !it.merge }, identity.moves.count { it.merge })
        }
        val keyOf = identity.keys

        // Assets
        conn.prepareStatement(
            """INSERT INTO asset (asset_key, collection_id, kind, name, context, frame_count, variant_count, missing, first_seen_scan, last_seen_scan)
               VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
               ON CONFLICT(asset_key) DO UPDATE SET collection_id=excluded.collection_id, kind=excluded.kind, name=excluded.name,
                 context=excluded.context, frame_count=excluded.frame_count, variant_count=excluded.variant_count,
                 missing=0, last_seen_scan=excluded.last_seen_scan""",
        ).use { ps ->
            for (a in g.assets) {
                val sid = sourceIds.getValue(a.sourceKey)
                ps.setString(1, keyOf.getValue(a.key)); ps.setLong(2, collectionIds.getValue(sid to a.collectionRelPath)); ps.setString(3, a.kind.id)
                ps.setString(4, a.name); ps.setString(5, a.context); ps.setInt(6, a.frameCount); ps.setInt(7, a.variantCount)
                ps.setLong(8, scanId); ps.setLong(9, scanId); ps.addBatch()
            }
            ps.executeBatch()
        }
        val assetIds = HashMap<String, Long>(g.assets.size * 2)
        conn.query("SELECT id, asset_key FROM asset") { assetIds[it.getString(2)] = it.getLong(1) }

        // Files
        data class Existing(val size: Long, val mtime: Long)
        val existing = HashMap<Pair<Long, String>, Existing>()
        conn.query("SELECT source_id, rel_path, size, mtime FROM file") {
            existing[it.getLong(1) to it.getString(2)] = Existing(it.getLong(3), it.getLong(4))
        }
        var added = 0
        var changed = 0
        var fileCount = 0
        conn.prepareStatement(
            """INSERT INTO file (source_id, asset_id, rel_path, ext, role, variant, frame_index, size, mtime, sha256, missing, last_seen_scan)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
               ON CONFLICT(source_id, rel_path) DO UPDATE SET asset_id=excluded.asset_id, ext=excluded.ext, role=excluded.role,
                 variant=excluded.variant, frame_index=excluded.frame_index, size=excluded.size, mtime=excluded.mtime, sha256=excluded.sha256,
                 meta_mtime = CASE WHEN size = excluded.size AND mtime = excluded.mtime THEN meta_mtime ELSE NULL END,
                 missing=0, last_seen_scan=excluded.last_seen_scan""",
        ).use { ps ->
            for (a in g.assets) {
                val sid = sourceIds.getValue(a.sourceKey)
                val aid = assetIds.getValue(keyOf.getValue(a.key))
                for (f in a.files) {
                    when (val e = existing[sid to f.sourceRelPath]) {
                        null -> added++
                        else -> if (e.size != f.size || e.mtime != f.mtime) changed++
                    }
                    ps.setLong(1, sid); ps.setLong(2, aid); ps.setString(3, f.sourceRelPath); ps.setString(4, f.ext)
                    ps.setString(5, f.role.id); ps.setString(6, f.variant)
                    if (f.frameIndex != null) ps.setInt(7, f.frameIndex) else ps.setNull(7, java.sql.Types.INTEGER)
                    ps.setLong(8, f.size); ps.setLong(9, f.mtime); ps.setString(10, hashes[a.sourceKey to f.sourceRelPath])
                    ps.setLong(11, scanId); ps.addBatch()
                    if (++fileCount % 5000 == 0) ps.executeBatch()
                }
            }
            ps.executeBatch()
        }

        // Preferred files
        val fileIds = HashMap<Pair<Long, String>, Long>()
        conn.query("SELECT id, source_id, rel_path FROM file") { fileIds[it.getLong(2) to it.getString(3)] = it.getLong(1) }
        conn.prepareStatement("UPDATE asset SET preferred_file_id=? WHERE id=?").use { ps ->
            for (a in g.assets) {
                val sid = sourceIds.getValue(a.sourceKey)
                ps.setLong(1, fileIds.getValue(sid to a.files[a.preferred].sourceRelPath)); ps.setLong(2, assetIds.getValue(keyOf.getValue(a.key)))
                ps.addBatch()
            }
            ps.executeBatch()
        }
        PersistCounts(fileCount, g.assets.size, added, changed)
    }

    /** Anything under a scanned root that wasn't seen this scan is marked missing (never deleted). */
    private fun markMissing(conn: Connection, scanId: Long) {
        val scannedRoots = config.roots.filter { Files.isDirectory(it.path) }.map { it.path.toAbsolutePath().normalize() }
        val sourceIds = conn.query("SELECT id, root_path FROM source") { it.getLong(1) to Path.of(it.getString(2)) }
            .filter { (_, p) -> scannedRoots.any { r -> p.toAbsolutePath().normalize().startsWith(r) } }
            .map { it.first }
        if (sourceIds.isEmpty()) return
        val inList = sourceIds.joinToString(",")
        conn.update("UPDATE file SET missing=1 WHERE source_id IN ($inList) AND (last_seen_scan IS NULL OR last_seen_scan <> ?)", scanId)
        conn.update("UPDATE collection SET missing=1 WHERE source_id IN ($inList) AND (last_seen_scan IS NULL OR last_seen_scan <> ?)", scanId)
        conn.update(
            """UPDATE asset SET missing=1 WHERE collection_id IN (SELECT id FROM collection WHERE source_id IN ($inList))
               AND (last_seen_scan IS NULL OR last_seen_scan <> ?)""",
            scanId,
        )
        conn.update(
            """UPDATE collection SET asset_count = (SELECT COUNT(*) FROM asset a WHERE a.collection_id = collection.id AND a.missing = 0)""",
        )
        conn.update("UPDATE source SET missing = NOT EXISTS (SELECT 1 FROM collection c WHERE c.source_id = source.id AND c.missing = 0)")
    }

    /** Extracts dimensions/durations for new or changed files (preferred files and single-file variants). */
    private fun extractMetadata() {
        data class Job(val id: Long, val path: Path, val ext: String, val mtime: Long)
        val exts = (Metadata.imageExts + Metadata.audioExts).joinToString(",") { "'$it'" }
        val jobs = db.read { conn ->
            conn.query(
                """SELECT f.id, s.root_path, f.rel_path, f.ext, f.mtime FROM file f JOIN source s ON s.id = f.source_id
                   WHERE f.missing = 0 AND (f.meta_mtime IS NULL OR f.meta_mtime <> f.mtime) AND f.ext IN ($exts)
                     AND (f.role = 'variant' OR f.id IN (SELECT preferred_file_id FROM asset))""",
            ) { Job(it.getLong(1), Path.of(it.getString(2)).resolve(it.getString(3)), it.getString(4), it.getLong(5)) }
        }
        status = status.copy(metaDone = 0, metaTotal = jobs.size)
        if (jobs.isNotEmpty()) log.info("Extracting metadata for {} files", jobs.size)

        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(2, 8))
        try {
            for (chunk in jobs.chunked(500)) {
                val results = chunk.map { job ->
                    pool.submit<Pair<Job, FileMeta?>> {
                        val meta = try { Metadata.extract(job.path, job.ext) } catch (_: Throwable) { null }
                        job to meta
                    }
                }.map { it.get() }
                db.write { conn ->
                    conn.prepareStatement(
                        "UPDATE file SET width=?, height=?, duration_ms=?, sample_rate=?, channels=?, meta_mtime=? WHERE id=?",
                    ).use { ps ->
                        for ((job, m) in results) {
                            ps.setObject(1, m?.width); ps.setObject(2, m?.height); ps.setObject(3, m?.durationMs)
                            ps.setObject(4, m?.sampleRate); ps.setObject(5, m?.channels); ps.setLong(6, job.mtime); ps.setLong(7, job.id)
                            ps.addBatch()
                        }
                        ps.executeBatch()
                    }
                }
                status = status.copy(metaDone = done.addAndGet(chunk.size))
            }
        } finally {
            pool.shutdown()
        }
        db.write { conn ->
            conn.update(
                """UPDATE asset SET
                     width = (SELECT width FROM file WHERE file.id = asset.preferred_file_id),
                     height = (SELECT height FROM file WHERE file.id = asset.preferred_file_id),
                     duration_ms = (SELECT duration_ms FROM file WHERE file.id = asset.preferred_file_id)""",
            )
        }
    }
}

fun Connection.lastId(): Long = createStatement().use { st -> st.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
