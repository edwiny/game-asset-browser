package io.github.edwiny.assetbrowser.license

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.longOrNull
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet

/** One stored license claim about a collection (or a whole source, for store defaults). */
@Serializable
data class LicenseRecord(
    val id: Long,
    val origin: String,
    val spdx: String,
    val name: String,
    val url: String? = null,
    val flags: LicenseFlags = LicenseFlags(),
    val attributionText: String? = null,
    val sourceFile: String? = null,
    val excerpt: String? = null,
    val confidence: Double? = null,
    val rationale: String? = null,
    val actor: String? = null,
    val createdAt: Long,
    /** green / blue / amber / red, see [level]. */
    val level: String,
    val warnings: List<String>,
)

/** The effective license of a collection, plus every claim that was considered. */
@Serializable
data class CollectionLicense(
    val collectionId: Long,
    val status: String,
    val effective: LicenseRecord? = null,
    val records: List<LicenseRecord> = emptyList(),
)

/** What a human (or AI suggestion) says the license is. */
@Serializable
data class LicenseInput(
    val spdx: String,
    val name: String? = null,
    val url: String? = null,
    val flags: LicenseFlags? = null,
    val attributionText: String? = null,
    val rationale: String? = null,
    val confidence: Double? = null,
)

@Serializable
data class LicenseReviewItem(
    val collectionId: Long,
    val collection: String,
    val source: String,
    val assetCount: Int,
    val status: String,
    val effective: LicenseRecord? = null,
)

/**
 * Collection licenses. Precedence (most to least trusted):
 *  human → `confirmed`; detected from a license file → `detected` (standard license) or `review`
 *  (custom terms / low confidence); AI suggestion → `suggested`; source default from config → `default`;
 *  nothing → `unknown`.
 */
class LicenseService(private val db: Database) {
    private val log = LoggerFactory.getLogger(LicenseService::class.java)

    companion object {
        const val STATUS_CONFIRMED = "confirmed"
        const val STATUS_DETECTED = "detected"
        const val STATUS_REVIEW = "review"
        const val STATUS_SUGGESTED = "suggested"
        const val STATUS_DEFAULT = "default"
        const val STATUS_UNKNOWN = "unknown"

        private const val COLS = """lr.id, lr.origin, lr.spdx, lr.name, lr.url, lr.commercial_ok, lr.modification_ok, lr.attribution_required,
            lr.no_redistribution, lr.no_extraction, lr.no_logo_use, lr.no_nft, lr.attribution_text, lr.source_file, lr.excerpt,
            lr.confidence, lr.rationale, lr.actor, lr.created_at"""

        private fun ResultSet.bool(col: String): Boolean? = getInt(col).let { if (wasNull()) null else it != 0 }

        internal fun record(rs: ResultSet): LicenseRecord {
            val flags = LicenseFlags(
                commercialOk = rs.bool("commercial_ok"), modificationOk = rs.bool("modification_ok"),
                attributionRequired = rs.bool("attribution_required"), noRedistribution = rs.bool("no_redistribution"),
                noExtraction = rs.bool("no_extraction"), noLogoUse = rs.bool("no_logo_use"), noNft = rs.bool("no_nft"),
            )
            val spdx = rs.getString("spdx")
            return LicenseRecord(
                id = rs.getLong("id"), origin = rs.getString("origin"), spdx = spdx, name = rs.getString("name") ?: spdx,
                url = rs.getString("url"), flags = flags, attributionText = rs.getString("attribution_text"),
                sourceFile = rs.getString("source_file"), excerpt = rs.getString("excerpt"),
                confidence = rs.getDouble("confidence").let { if (rs.wasNull()) null else it },
                rationale = rs.getString("rationale"), actor = rs.getString("actor"), createdAt = rs.getLong("created_at"),
                level = flags.level(spdx), warnings = flags.warnings(),
            )
        }

        fun recordById(conn: Connection, id: Long): LicenseRecord? =
            conn.query("SELECT $COLS FROM license_record lr WHERE lr.id = ?", id, map = ::record).firstOrNull()

        private fun insert(
            conn: Connection, sourceId: Long?, collectionId: Long?, origin: String, info: LicenseInfo,
            sourceFile: String? = null, excerpt: String? = null, confidence: Double? = null, rationale: String? = null, actor: String? = null,
        ) {
            val f = info.flags
            conn.update(
                """INSERT INTO license_record (source_id, collection_id, origin, spdx, name, url, commercial_ok, modification_ok,
                     attribution_required, no_redistribution, no_extraction, no_logo_use, no_nft, attribution_text, source_file,
                     excerpt, confidence, rationale, actor, created_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                sourceId, collectionId, origin, info.spdx, info.name, info.url, f.commercialOk, f.modificationOk,
                f.attributionRequired, f.noRedistribution, f.noExtraction, f.noLogoUse, f.noNft, info.attributionText,
                sourceFile, excerpt, confidence, rationale, actor, System.currentTimeMillis(),
            )
        }

        /** Catalog defaults filled in from the input; explicit input flags win. */
        private fun infoFrom(input: LicenseInput): LicenseInfo {
            val base = LicenseCatalog.resolve(input.spdx.trim())
            return base.copy(
                name = input.name?.takeIf { it.isNotBlank() } ?: base.name,
                url = input.url?.takeIf { it.isNotBlank() } ?: base.url,
                flags = input.flags ?: base.flags,
                attributionText = input.attributionText?.takeIf { it.isNotBlank() },
            )
        }

        /** Recomputes `collection.license_record_id` / `license_status` for the given collections (all when null). */
        fun recomputeEffective(conn: Connection, collectionIds: Collection<Long>? = null) {
            val filter = collectionIds?.let { if (it.isEmpty()) return else "WHERE c.id IN (${it.joinToString(",")})" } ?: ""
            data class Row(val id: Long, val sourceId: Long)
            val cols = conn.query("SELECT c.id, c.source_id FROM collection c $filter") { Row(it.getLong(1), it.getLong(2)) }
            val store = HashMap<Long, Long>()
            conn.query("SELECT id, source_id FROM license_record WHERE origin = 'store' AND collection_id IS NULL ORDER BY id") {
                store[it.getLong(2)] = it.getLong(1)
            }
            data class Rec(val id: Long, val origin: String, val spdx: String, val confidence: Double?)
            val byCollection = HashMap<Long, MutableList<Rec>>()
            conn.query(
                "SELECT id, collection_id, origin, spdx, confidence FROM license_record WHERE collection_id IS NOT NULL ORDER BY id",
            ) { rs ->
                byCollection.getOrPut(rs.getLong(2)) { ArrayList() } +=
                    Rec(rs.getLong(1), rs.getString(3), rs.getString(4), rs.getDouble(5).let { if (rs.wasNull()) null else it })
            }
            conn.prepareStatement("UPDATE collection SET license_record_id = ?, license_status = ? WHERE id = ?").use { ps ->
                for (c in cols) {
                    val recs = byCollection[c.id].orEmpty()
                    val human = recs.lastOrNull { it.origin == "human" }
                    val detected = recs.lastOrNull { it.origin == "detected" }
                    val ai = recs.lastOrNull { it.origin == "ai" }
                    val (id, status) = when {
                        human != null -> human.id to STATUS_CONFIRMED
                        detected != null -> detected.id to
                            if (detected.spdx != LicenseCatalog.CUSTOM && (detected.confidence ?: 0.0) >= 0.8) STATUS_DETECTED else STATUS_REVIEW
                        ai != null -> ai.id to STATUS_SUGGESTED
                        store[c.sourceId] != null -> store[c.sourceId] to STATUS_DEFAULT
                        else -> null to STATUS_UNKNOWN
                    }
                    if (id != null) ps.setLong(1, id) else ps.setNull(1, java.sql.Types.INTEGER)
                    ps.setString(2, status); ps.setLong(3, c.id); ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    // ---- scan-time refresh --------------------------------------------------------------------

    /**
     * Refreshes store defaults (from config) and license-file detections, then effective licenses.
     * File reading happens outside the write lock. Human and AI records are never touched.
     */
    fun refreshAll(sourceDefaults: Map<String, String?>) {
        db.write { conn ->
            val sources = conn.query("SELECT id, key FROM source") { it.getLong(1) to it.getString(2) }
            for ((id, key) in sources) {
                val spdx = sourceDefaults[key]?.takeIf { it.isNotBlank() }
                val current = conn.query("SELECT spdx FROM license_record WHERE origin = 'store' AND source_id = ? AND collection_id IS NULL", id) {
                    it.getString(1)
                }
                if (current == listOfNotNull(spdx)) continue
                conn.update("DELETE FROM license_record WHERE origin = 'store' AND source_id = ? AND collection_id IS NULL", id)
                if (spdx != null) insert(conn, id, null, "store", LicenseCatalog.resolve(spdx), rationale = "default_license for source '$key' in config")
            }
        }

        data class Col(val id: Long, val sourceId: Long, val dir: Path, val relPath: String)
        val textExts = listOf("txt", "md", "rtf", "pdf", "html", "htm").joinToString(",") { "'$it'" }
        val (cols, files) = db.read { conn ->
            val cols = conn.query(
                "SELECT c.id, c.source_id, s.root_path, c.rel_path FROM collection c JOIN source s ON s.id = c.source_id WHERE c.missing = 0",
            ) { Col(it.getLong(1), it.getLong(2), Path.of(it.getString(3)), it.getString(4)) }
            val files = HashMap<Long, MutableList<String>>()
            conn.query(
                """SELECT a.collection_id, f.rel_path FROM file f JOIN asset a ON a.id = f.asset_id
                   WHERE f.missing = 0 AND f.ext IN ($textExts)""",
            ) { files.getOrPut(it.getLong(1)) { ArrayList() } += it.getString(2) }
            cols to files
        }

        // License files inside the collection come first; the source's docs/<folder>/ is the fallback.
        val docsBySource = HashMap<Path, DocsFolder?>()
        val detections = HashMap<Long, Detection?>()
        for (c in cols) {
            val prefix = if (c.relPath.isEmpty()) "" else c.relPath.trimEnd('/') + "/"
            val inside = files[c.id].orEmpty().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            var found: Detection? = null
            if (inside.isNotEmpty() && LicenseDetector.candidates(inside).isNotEmpty()) {
                val dir = if (prefix.isEmpty()) c.dir else c.dir.resolve(c.relPath)
                found = try { LicenseDetector.detect(dir, inside) } catch (e: Exception) {
                    log.warn("License detection failed in {}: {}", dir, e.message); null
                }
            }
            if (found == null) {
                val docsDir = docsBySource.getOrPut(c.dir) { DocsFolder.of(c.dir) }?.forCollection(c.relPath)
                if (docsDir != null) {
                    found = try { LicenseDetector.detect(docsDir, DocsFolder.files(docsDir)) } catch (e: Exception) {
                        log.warn("License detection failed in {}: {}", docsDir, e.message); null
                    }
                }
            }
            detections[c.id] = found
        }

        db.write { conn ->
            // Unchanged detections keep their row (and id); anything different is replaced.
            val existing = HashMap<Long, LicenseRecord>()
            conn.query("SELECT $COLS, lr.collection_id AS cid FROM license_record lr WHERE lr.origin = 'detected'") {
                existing[it.getLong("cid")] = record(it)
            }
            for (c in cols) {
                val d = detections[c.id]
                val e = existing[c.id]
                if (d == null && e == null) continue
                val file = d?.sourceFile?.toString()
                if (d != null && e != null && e.spdx == d.info.spdx && e.sourceFile == file && e.excerpt == d.excerpt &&
                    e.flags == d.info.flags && e.attributionText == d.info.attributionText && e.confidence == d.confidence
                ) continue
                conn.update("DELETE FROM license_record WHERE origin = 'detected' AND collection_id = ?", c.id)
                if (d != null) {
                    insert(conn, c.sourceId, c.id, "detected", d.info, sourceFile = file, excerpt = d.excerpt, confidence = d.confidence,
                        rationale = "matched text in ${d.sourceFile.fileName}")
                }
            }
            recomputeEffective(conn)
        }
        log.info("License detection: {} collections with license files", detections.values.count { it != null })
    }

    // ---- queries -----------------------------------------------------------------------------

    fun forCollection(collectionId: Long): CollectionLicense? = db.read { conn ->
        val (sourceId, status, effectiveId) = conn.query(
            "SELECT source_id, license_status, license_record_id FROM collection WHERE id = ?", collectionId,
        ) { Triple(it.getLong(1), it.getString(2), it.longOrNull("license_record_id")) }.firstOrNull() ?: return@read null
        val records = conn.query(
            """SELECT $COLS FROM license_record lr
               WHERE lr.collection_id = ? OR (lr.origin = 'store' AND lr.source_id = ? AND lr.collection_id IS NULL)
               ORDER BY CASE lr.origin WHEN 'human' THEN 0 WHEN 'detected' THEN 1 WHEN 'ai' THEN 2 ELSE 3 END, lr.id DESC""",
            collectionId, sourceId, map = ::record,
        )
        CollectionLicense(collectionId, status, records.firstOrNull { it.id == effectiveId }, records)
    }

    /** Full text of the license file behind a detected record (for the UI and the `read_license` tool). */
    fun licenseText(collectionId: Long): Pair<String, String>? {
        val file = db.read { conn ->
            conn.query(
                "SELECT source_file FROM license_record WHERE collection_id = ? AND origin = 'detected' AND source_file IS NOT NULL ORDER BY id DESC",
                collectionId,
            ) { it.getString(1) }.firstOrNull()
        } ?: return null
        val text = LicenseDetector.readText(Path.of(file)) ?: return null
        return file to text
    }

    fun reviewQueue(limit: Int = 200): List<LicenseReviewItem> = db.read { conn ->
        data class Row(val id: Long, val name: String, val source: String, val count: Int, val status: String, val recordId: Long?)
        conn.query(
            """SELECT c.id, COALESCE(c.name_override, c.name), s.name, c.asset_count, c.license_status, c.license_record_id
               FROM collection c JOIN source s ON s.id = c.source_id
               WHERE c.missing = 0 AND c.asset_count > 0 AND c.license_status IN ('review', 'suggested', 'unknown')
               ORDER BY CASE c.license_status WHEN 'review' THEN 0 WHEN 'suggested' THEN 1 ELSE 2 END, c.asset_count DESC
               LIMIT $limit""",
        ) { rs -> Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.longOrNull("license_record_id")) }
            .map { r -> LicenseReviewItem(r.id, r.name, r.source, r.count, r.status, r.recordId?.let { recordById(conn, it) }) }
    }

    fun reviewCount(): Int = db.read { conn ->
        conn.query(
            "SELECT COUNT(*) FROM collection WHERE missing = 0 AND asset_count > 0 AND license_status IN ('review', 'suggested', 'unknown')",
        ) { it.getInt(1) }.single()
    }

    // ---- edits -------------------------------------------------------------------------------

    /** A human sets the license; replaces any earlier human record for the collection. */
    fun setHuman(collectionId: Long, input: LicenseInput, actor: String = "human"): CollectionLicense? {
        db.write { conn ->
            val sourceId = sourceOf(conn, collectionId) ?: return@write
            conn.update("DELETE FROM license_record WHERE origin = 'human' AND collection_id = ?", collectionId)
            insert(conn, sourceId, collectionId, "human", infoFrom(input), rationale = input.rationale, actor = actor)
            recomputeEffective(conn, listOf(collectionId))
        }
        return forCollection(collectionId)
    }

    /** A human accepts whatever is currently effective (detected, suggested or default) as confirmed. */
    fun confirm(collectionId: Long, actor: String = "human"): CollectionLicense? {
        db.write { conn ->
            val sourceId = sourceOf(conn, collectionId) ?: return@write
            val effectiveId = conn.query("SELECT license_record_id FROM collection WHERE id = ?", collectionId) {
                it.longOrNull("license_record_id")
            }.firstOrNull() ?: return@write
            val rec = recordById(conn, effectiveId) ?: return@write
            if (rec.origin == "human") return@write
            conn.update("DELETE FROM license_record WHERE origin = 'human' AND collection_id = ?", collectionId)
            insert(
                conn, sourceId, collectionId, "human",
                LicenseInfo(rec.spdx, rec.name, rec.url, rec.flags, rec.attributionText),
                sourceFile = rec.sourceFile, excerpt = rec.excerpt, rationale = "confirmed ${rec.origin} license", actor = actor,
            )
            recomputeEffective(conn, listOf(collectionId))
        }
        return forCollection(collectionId)
    }

    /** Removes the human decision so detection/defaults apply again. */
    fun clearHuman(collectionId: Long): CollectionLicense? {
        db.write { conn ->
            conn.update("DELETE FROM license_record WHERE origin = 'human' AND collection_id = ?", collectionId)
            recomputeEffective(conn, listOf(collectionId))
        }
        return forCollection(collectionId)
    }

    /** An AI suggestion. Never outranks a human decision or a detected license file. */
    fun suggest(collectionId: Long, input: LicenseInput, actor: String = "ai"): CollectionLicense? {
        db.write { conn ->
            val sourceId = sourceOf(conn, collectionId) ?: return@write
            conn.update("DELETE FROM license_record WHERE origin = 'ai' AND collection_id = ?", collectionId)
            insert(conn, sourceId, collectionId, "ai", infoFrom(input), confidence = input.confidence, rationale = input.rationale, actor = actor)
            recomputeEffective(conn, listOf(collectionId))
        }
        return forCollection(collectionId)
    }

    private fun sourceOf(conn: Connection, collectionId: Long): Long? =
        conn.query("SELECT source_id FROM collection WHERE id = ?", collectionId) { it.getLong(1) }.firstOrNull()
}
