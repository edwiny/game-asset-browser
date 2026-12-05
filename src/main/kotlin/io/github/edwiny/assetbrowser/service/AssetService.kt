package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.intOrNull
import io.github.edwiny.assetbrowser.db.longOrNull
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import io.github.edwiny.assetbrowser.license.LicenseRecord
import io.github.edwiny.assetbrowser.license.LicenseService
import io.github.edwiny.assetbrowser.search.FtsIndexer
import io.github.edwiny.assetbrowser.search.SearchService
import kotlinx.serialization.Serializable
import java.nio.file.Path

@Serializable
data class FileInfo(
    val id: Long,
    val relPath: String,
    val absPath: String,
    val ext: String,
    val role: String,
    val variant: String,
    val frameIndex: Int? = null,
    val size: Long,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
    val missing: Boolean = false,
)

@Serializable
data class AssetDetail(
    val id: Long,
    val key: String,
    val name: String,
    val kind: String,
    val context: String,
    val category: String? = null,
    val description: String? = null,
    val collectionId: Long,
    val collection: String,
    val collectionPath: String,
    val source: String,
    val sourceName: String,
    val license: LicenseRecord? = null,
    val licenseStatus: String = "unknown",
    val categoryOrigin: String? = null,
    val descriptionOrigin: String? = null,
    val tags: List<AssetTag> = emptyList(),
    val rejectedTags: List<String> = emptyList(),
    val aiPending: Boolean = false,
    val classifiedAt: Long? = null,
    val hidden: Boolean = false,
    val likes: Int,
    val timesVendored: Int,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val frameCount: Int,
    val preferredFileId: Long? = null,
    val files: List<FileInfo>,
)

@Serializable
data class CollectionInfo(
    val id: Long,
    val name: String,
    val relPath: String,
    val category: String? = null,
    val assetCount: Int,
    val likes: Int,
    /** The name detected from the folder, present only when a human override is in effect. */
    val detectedName: String? = null,
    val license: String? = null,
    val licenseStatus: String = "unknown",
    val licenseLevel: String = "red",
)

@Serializable
data class SourceInfo(val id: Long, val key: String, val name: String, val rootPath: String, val license: String? = null, val collections: List<CollectionInfo>)

@Serializable
data class LikeResult(val id: Long, val likes: Int)

/** Visible assets in one folder of a collection (and below it, at the requested depth), by kind. */
data class FolderSummary(val folder: String, val assets: Int, val kinds: Map<String, Int>)

class AssetService(private val db: Database) {
    companion object {
        private const val COLLECTION_COLS = """c.id, c.source_id, COALESCE(c.name_override, c.name) AS cname, c.name AS detected, c.name_override,
            c.rel_path, c.category, c.asset_count, c.likes, lr.spdx, c.license_status, ${SearchService.LICENSE_LEVEL} AS level"""

        private fun collectionInfo(rs: java.sql.ResultSet) = CollectionInfo(
            id = rs.getLong("id"), name = rs.getString("cname"), relPath = rs.getString("rel_path"), category = rs.getString("category"),
            assetCount = rs.getInt("asset_count"), likes = rs.getInt("likes"),
            detectedName = rs.getString("name_override")?.let { rs.getString("detected") },
            license = rs.getString("spdx"), licenseStatus = rs.getString("license_status"), licenseLevel = rs.getString("level"),
        )
    }

    fun collection(id: Long): CollectionInfo? = db.read { conn ->
        conn.query(
            "SELECT $COLLECTION_COLS FROM collection c LEFT JOIN license_record lr ON lr.id = c.license_record_id WHERE c.id = ?", id,
        ) { collectionInfo(it) }.firstOrNull()
    }

    /**
     * The folders of a collection rolled up to [depth] levels (`A / B / C` at depth 1 counts under `A`), largest first.
     * Assets sitting directly in the collection folder are listed as "(collection root)". Hidden and missing assets are
     * left out, as in search.
     */
    fun folderSummary(collectionId: Long, depth: Int): List<FolderSummary> = db.read { conn ->
        val rows = conn.query(
            "SELECT a.context, a.kind, COUNT(*) FROM asset a WHERE a.collection_id = ? AND a.missing = 0 AND a.hidden = 0 GROUP BY a.context, a.kind",
            collectionId,
        ) { Triple(it.getString(1), it.getString(2), it.getInt(3)) }
        rows.groupBy { (context, _, _) ->
            val segments = context.split(" / ").filter { it.isNotEmpty() }
            if (segments.isEmpty()) "(collection root)" else segments.take(depth.coerceAtLeast(1)).joinToString(" / ")
        }.map { (folder, parts) ->
            val kinds = parts.groupBy { it.second }.mapValues { (_, same) -> same.sumOf { it.third } }
            FolderSummary(folder, kinds.values.sum(), kinds)
        }.sortedWith(compareByDescending<FolderSummary> { it.assets }.thenBy { it.folder })
    }

    /** Sets (or with a blank name, clears) the display-name override; the detected name is kept. */
    fun renameCollection(id: Long, name: String?): CollectionInfo? {
        db.write { conn ->
            conn.update("UPDATE collection SET name_override = ? WHERE id = ?", name?.trim()?.ifEmpty { null }, id)
            FtsIndexer.reindexCollection(conn, id)
        }
        return collection(id)
    }

    /** Collections for MCP and pickers, largest first, optionally filtered by name or source key. */
    fun collections(filter: String?, source: String?, limit: Int = 100): List<Pair<String, CollectionInfo>> = db.read { conn ->
        val where = arrayListOf("c.missing = 0", "c.asset_count > 0")
        val args = ArrayList<Any?>()
        filter?.takeIf { it.isNotBlank() }?.let {
            where += "(COALESCE(c.name_override, c.name) LIKE ? OR c.rel_path LIKE ?)"; args += "%$it%"; args += "%$it%"
        }
        source?.takeIf { it.isNotBlank() }?.let { where += "s.key = ? COLLATE NOCASE"; args += it }
        conn.query(
            """SELECT $COLLECTION_COLS, s.key AS skey FROM collection c JOIN source s ON s.id = c.source_id
               LEFT JOIN license_record lr ON lr.id = c.license_record_id
               WHERE ${where.joinToString(" AND ")} ORDER BY c.asset_count DESC LIMIT ${limit.coerceIn(1, 1000)}""",
            *args.toTypedArray(),
        ) { rs -> rs.getString("skey") to collectionInfo(rs) }
    }

    fun detail(id: Long): AssetDetail? = db.read { conn ->
        val files = conn.query(
            """SELECT f.id, f.rel_path, s.root_path, f.ext, f.role, f.variant, f.frame_index, f.size, f.width, f.height,
                      f.duration_ms, f.sample_rate, f.channels, f.missing
               FROM file f JOIN source s ON s.id = f.source_id WHERE f.asset_id = ?
               ORDER BY CASE f.role WHEN 'companion' THEN 1 ELSE 0 END, f.variant, f.frame_index, f.rel_path""",
            id,
        ) { rs ->
            FileInfo(
                id = rs.getLong(1), relPath = rs.getString(2),
                absPath = Path.of(rs.getString(3)).resolve(rs.getString(2)).toString(),
                ext = rs.getString(4), role = rs.getString(5), variant = rs.getString(6), frameIndex = rs.intOrNull("frame_index"),
                size = rs.getLong(8), width = rs.intOrNull("width"), height = rs.intOrNull("height"),
                durationMs = rs.longOrNull("duration_ms"), sampleRate = rs.intOrNull("sample_rate"), channels = rs.intOrNull("channels"),
                missing = rs.getInt(14) != 0,
            )
        }
        conn.query(
            """SELECT a.id, a.asset_key, a.name, a.kind, a.context, a.category, a.description, c.id, COALESCE(c.name_override, c.name), c.rel_path,
                      s.key, s.name, c.license_record_id, a.likes, a.times_vendored, a.width, a.height, a.duration_ms,
                      a.frame_count, a.preferred_file_id, c.license_status, a.category_origin, a.description_origin,
                      a.ai_pending, a.classified_at, a.hidden
               FROM asset a JOIN collection c ON c.id = a.collection_id JOIN source s ON s.id = c.source_id WHERE a.id = ?""",
            id,
        ) { rs ->
            val (tags, rejected) = TagService.tagsOf(conn, rs.getString(2))
            AssetDetail(
                id = rs.getLong(1), key = rs.getString(2), name = rs.getString(3), kind = rs.getString(4), context = rs.getString(5),
                category = rs.getString(6), description = rs.getString(7), collectionId = rs.getLong(8), collection = rs.getString(9),
                collectionPath = rs.getString(10), source = rs.getString(11), sourceName = rs.getString(12),
                license = rs.longOrNull("license_record_id")?.let { LicenseService.recordById(conn, it) },
                licenseStatus = rs.getString(21), categoryOrigin = rs.getString(22), descriptionOrigin = rs.getString(23),
                tags = tags, rejectedTags = rejected, aiPending = rs.getInt(24) != 0, classifiedAt = rs.longOrNull("classified_at"),
                hidden = rs.getInt(26) != 0,
                likes = rs.getInt(14), timesVendored = rs.getInt(15), width = rs.intOrNull("width"), height = rs.intOrNull("height"),
                durationMs = rs.longOrNull("duration_ms"), frameCount = rs.getInt(19), preferredFileId = rs.longOrNull("preferred_file_id"),
                files = files,
            )
        }.firstOrNull()
    }

    fun sources(): List<SourceInfo> = db.read { conn ->
        val collections = conn.query(
            """SELECT $COLLECTION_COLS FROM collection c LEFT JOIN license_record lr ON lr.id = c.license_record_id
               WHERE c.missing = 0 AND c.asset_count > 0 ORDER BY c.rel_path COLLATE NOCASE""",
        ) { rs -> rs.getLong("source_id") to collectionInfo(rs) }
            .groupBy({ it.first }, { it.second })
        conn.query("SELECT id, key, name, root_path, default_license FROM source WHERE missing = 0 ORDER BY key COLLATE NOCASE") { rs ->
            SourceInfo(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), collections[rs.getLong(1)] ?: emptyList())
        }
    }

    /** Adds (delta=+1) or removes (delta=-1) a human like. The total never goes below zero. */
    fun like(id: Long, delta: Int, query: String?, actor: String = "human"): LikeResult? = db.write { conn ->
        val (key, likes) = conn.query("SELECT asset_key, likes FROM asset WHERE id = ?", id) { it.getString(1) to it.getInt(2) }
            .firstOrNull() ?: return@write null
        val d = delta.coerceIn(-1, 1)
        if (d == 0 || (d < 0 && likes <= 0)) return@write LikeResult(id, likes)
        val now = System.currentTimeMillis()
        conn.update("INSERT INTO like_event (asset_key, delta, actor, query, created_at) VALUES (?, ?, ?, ?, ?)", key, d, actor, query, now)
        conn.update(
            "UPDATE asset SET likes = likes + ?, last_liked_at = CASE WHEN ? > 0 THEN ? ELSE last_liked_at END WHERE id = ?",
            d, d, now, id,
        )
        Ranking.recomputeAsset(conn, id)
        LikeResult(id, likes + d)
    }

    fun recordVendored(ids: Collection<Long>) = db.write { conn ->
        val now = System.currentTimeMillis()
        for (id in ids) {
            val key = conn.query("SELECT asset_key FROM asset WHERE id = ?", id) { it.getString(1) }.firstOrNull() ?: continue
            conn.update("INSERT INTO vendor_event (asset_key, created_at) VALUES (?, ?)", key, now)
            conn.update("UPDATE asset SET times_vendored = times_vendored + 1 WHERE id = ?", id)
            Ranking.recomputeAsset(conn, id)
        }
    }

    data class ResolvedFile(val id: Long, val path: Path, val ext: String, val size: Long, val mtime: Long, val width: Int?, val height: Int?)

    /** Resolves a file id to its absolute path. Files are only ever served by id, never by client-supplied path. */
    fun resolveFile(fileId: Long): ResolvedFile? = db.read { conn ->
        conn.query(
            "SELECT f.id, s.root_path, f.rel_path, f.ext, f.size, f.mtime, f.width, f.height FROM file f JOIN source s ON s.id = f.source_id WHERE f.id = ?",
            fileId,
        ) { rs ->
            ResolvedFile(rs.getLong(1), Path.of(rs.getString(2)).resolve(rs.getString(3)), rs.getString(4), rs.getLong(5), rs.getLong(6),
                rs.intOrNull("width"), rs.intOrNull("height"))
        }.firstOrNull()
    }

    fun preferredFileId(assetId: Long): Long? = db.read { conn ->
        conn.query("SELECT preferred_file_id FROM asset WHERE id = ?", assetId) { it.longOrNull("preferred_file_id") }.firstOrNull()
    }

    fun counts(): Map<String, Int> = db.read { conn ->
        conn.query("SELECT kind, COUNT(*) FROM asset WHERE missing = 0 AND hidden = 0 GROUP BY kind") { it.getString(1) to it.getInt(2) }.toMap()
    }
}
