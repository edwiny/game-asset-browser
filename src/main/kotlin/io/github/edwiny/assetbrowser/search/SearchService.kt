package io.github.edwiny.assetbrowser.search

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.intOrNull
import io.github.edwiny.assetbrowser.db.longOrNull
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.service.Categories
import io.github.edwiny.assetbrowser.service.TagService
import kotlinx.serialization.Serializable

@Serializable
data class AssetSummary(
    val id: Long,
    val name: String,
    val kind: String,
    val context: String,
    val collectionId: Long,
    val collection: String,
    val source: String,
    val likes: Int,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val frameCount: Int,
    val variantCount: Int,
    val fileId: Long? = null,
    val ext: String? = null,
    val score: Double? = null,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    val license: String? = null,
    val licenseStatus: String? = null,
    val licenseLevel: String? = null,
    val aiPending: Boolean = false,
)

@Serializable
data class FacetValue(val value: String, val count: Int, val label: String? = null)

@Serializable
data class Facets(
    val kind: List<FacetValue> = emptyList(),
    val category: List<FacetValue> = emptyList(),
    val license: List<FacetValue> = emptyList(),
    val tag: List<FacetValue> = emptyList(),
    val collection: List<FacetValue> = emptyList(),
)

/** [warnings] explain anything in the query that was skipped, relaxed, or matched nothing; empty when all was clear. */
@Serializable
data class SearchResult(
    val total: Int,
    val offset: Int,
    val items: List<AssetSummary>,
    val fts: String? = null,
    val facets: Facets? = null,
    val warnings: List<String> = emptyList(),
)

data class SearchRequest(
    val q: String = "",
    /** Kind ids from the UI toggles; ignored when the query itself has `kind:` filters. Empty = all media. */
    val kinds: List<String> = emptyList(),
    val collectionId: Long? = null,
    /** Restrict to one board. Hidden and non-media assets on it are included, and with no free text it keeps board order. */
    val boardId: Long? = null,
    val sort: String = "relevance",
    val limit: Int = 100,
    val offset: Int = 0,
    val facets: Boolean = false,
)

class SearchService(private val db: Database) {
    companion object {
        /** Kinds hidden unless asked for explicitly (kind:doc, kind:all, or the "Other" toggle). */
        val NON_MEDIA = listOf("doc", "archive", "other", "model")

        /** bm25 column weights: name, tags, description, collection, path_tokens. */
        const val BM25 = "bm25(asset_fts, 10.0, 6.0, 4.0, 2.0, 1.5)"

        const val COLLECTION_NAME = "COALESCE(c.name_override, c.name)"

        /** Badge colour; mirrors [io.github.edwiny.assetbrowser.license.level] plus the review status. */
        const val LICENSE_LEVEL = """CASE WHEN lr.id IS NULL THEN 'red' WHEN lr.commercial_ok = 0 THEN 'red'
            WHEN c.license_status = 'review' OR lr.spdx = 'LicenseRef-custom' THEN 'amber'
            WHEN lr.attribution_required = 1 THEN 'blue' ELSE 'green' END"""

        /** `license:` filter keywords and their conditions; any other value matches the SPDX id. */
        val LICENSE_KEYWORDS: Map<String, String> = buildMap {
            fun alias(sql: String, vararg keys: String) = keys.forEach { put(it, sql) }
            alias("c.license_status = 'unknown'", "unknown", "none")
            alias("c.license_status IN ('review', 'suggested')", "review")
            for (s in listOf("confirmed", "detected", "default", "suggested")) alias("c.license_status = '$s'", s)
            alias("lr.commercial_ok = 1", "commercial")
            alias("lr.commercial_ok = 0", "noncommercial", "non-commercial", "nc")
            alias("lr.attribution_required = 1", "attribution", "credit", "by")
            alias("(lr.commercial_ok = 1 AND COALESCE(lr.attribution_required, 0) = 0)", "free", "no-attribution")
            alias("lr.spdx = 'LicenseRef-custom'", "custom")
        }

        /** `is:` flags and their conditions. `hidden` is handled separately: it flips the default `hidden = 0`. */
        val FLAG_CLAUSES: Map<String, String> = linkedMapOf(
            "liked" to "a.likes > 0",
            "vendored" to "a.times_vendored > 0",
            "unclassified" to "(a.classified_at IS NULL AND a.category IS NULL)",
            "classified" to "(a.classified_at IS NOT NULL OR a.category IS NOT NULL)",
            "pending" to "a.ai_pending = 1",
            "ai-pending" to "a.ai_pending = 1",
            "untagged" to "NOT EXISTS (SELECT 1 FROM tag_assignment ta WHERE ta.asset_key = a.asset_key AND ta.origin NOT IN ('path', 'rule') AND ta.rejected = 0)",
        )

        private fun licenseClause(v: String, args: MutableList<Any?>): String =
            LICENSE_KEYWORDS[v] ?: run { args += "%$v%"; "lr.spdx LIKE ?" }
    }

    fun search(req: SearchRequest): SearchResult {
        val pq = ParsedQuery.parse(req.q)
        val notes = ArrayList(pq.warnings)
        var result = execute(req, pq, anyTerm = false)
        // No asset has every word: fall back to any one of them, and say so.
        if (result.total == 0 && pq.terms.size > 1) {
            val anyWord = execute(req, pq, anyTerm = true)
            if (anyWord.total > 0) {
                result = anyWord
                notes += "no asset has all of the words (${pq.terms.joinToString(" ")}), so this shows assets that match any of them"
            }
        }
        if (result.total == 0) notes += explainEmpty(req, pq)
        return result.copy(warnings = notes)
    }

    private fun execute(req: SearchRequest, pq: ParsedQuery, anyTerm: Boolean): SearchResult {
        val fts = pq.ftsExpression(anyTerm)
        val where = ArrayList<String>()
        val args = ArrayList<Any?>()

        // On a board, everything the user put there shows: hidden assets and docs/archives too.
        val onBoard = req.boardId != null || pq.boards.isNotEmpty()

        where += "a.missing = 0"
        if ("hidden" in pq.flags) where += "a.hidden = 1" else if (!onBoard) where += "a.hidden = 0"
        where += FLAG_CLAUSES.filterKeys { it in pq.flags }.values.distinct()

        val kinds = pq.kinds.ifEmpty { req.kinds }
        when {
            "all" in kinds -> {}
            kinds.isEmpty() -> if (!onBoard) where += "a.kind NOT IN (${NON_MEDIA.joinToString { "'$it'" }})"
            else -> { where += "a.kind IN (${kinds.joinToString { "?" }})"; args.addAll(kinds) }
        }
        if (pq.exts.isNotEmpty()) {
            where += "EXISTS (SELECT 1 FROM file f2 WHERE f2.asset_id = a.id AND f2.missing = 0 AND f2.ext IN (${pq.exts.joinToString { "?" }}))"
            args.addAll(pq.exts)
        }
        if (pq.sources.isNotEmpty()) {
            where += "(" + pq.sources.joinToString(" OR ") { "s.key = ? COLLATE NOCASE OR s.name LIKE ?" } + ")"
            pq.sources.forEach { args += it; args += "%$it%" }
        }
        if (pq.collections.isNotEmpty()) {
            where += "(" + pq.collections.joinToString(" OR ") { "$COLLECTION_NAME LIKE ? OR c.rel_path LIKE ?" } + ")"
            pq.collections.forEach { args += "%$it%"; args += "%$it%" }
        }
        for (t in pq.tags.mapNotNull(TagService::normalize)) {
            where += "(',' || a.tags_text || ',') LIKE ?"
            args += "%,$t,%"
        }
        for (t in pq.excludedTags.mapNotNull(TagService::normalize)) {
            where += "(',' || a.tags_text || ',') NOT LIKE ?"
            args += "%,$t,%"
        }
        if (pq.categories.isNotEmpty()) {
            val (none, named) = pq.categories.partition { it == "none" }
            val parts = ArrayList<String>()
            if (named.isNotEmpty()) { parts += "a.category IN (${named.joinToString { "?" }})"; args.addAll(named) }
            if (none.isNotEmpty()) parts += "a.category IS NULL"
            where += "(" + parts.joinToString(" OR ") + ")"
        }
        if (pq.licenses.isNotEmpty()) {
            where += "(" + pq.licenses.joinToString(" OR ") { licenseClause(it, args) } + ")"
        }
        if (pq.boards.isNotEmpty()) {
            where += "EXISTS (SELECT 1 FROM board_item bi2 JOIN board b2 ON b2.id = bi2.board_id WHERE bi2.asset_key = a.asset_key AND (" +
                pq.boards.joinToString(" OR ") { "b2.name LIKE ?" } + "))"
            pq.boards.forEach { args += "%$it%" }
        }
        req.collectionId?.let { where += "c.id = ?"; args += it }
        for (n in pq.numeric) {
            where += "a.${n.field} ${n.op} ?"
            args += n.value
        }
        if (fts == null && pq.excluded.isNotEmpty()) {
            where += "a.id NOT IN (SELECT rowid FROM asset_fts WHERE asset_fts MATCH ?)"
            args += pq.excluded.joinToString(" OR ") { "\"" + it.replace("\"", "\"\"") + "\"" }
        }

        val from = if (fts != null) {
            "FROM asset_fts JOIN asset a ON a.id = asset_fts.rowid"
        } else {
            "FROM asset a"
        } + " JOIN collection c ON c.id = a.collection_id JOIN source s ON s.id = c.source_id" +
            " LEFT JOIN license_record lr ON lr.id = c.license_record_id" +
            // boardId is a Long, so inlining it is safe and keeps the argument order the same for every query below.
            (req.boardId?.let { " JOIN board_item bi ON bi.asset_key = a.asset_key AND bi.board_id = $it" } ?: "")
        val whereSql = (if (fts != null) listOf("asset_fts MATCH ?") + where else where).joinToString(" AND ")
        val allArgs = ((if (fts != null) listOf<Any?>(fts) else emptyList()) + args).toTypedArray()

        // Assets we can't preview (EPS/AI/CDR-only vectors, most authoring files) rank below everything else.
        val previewable = "CASE WHEN a.kind IN ('vector', 'source') AND (SELECT ext FROM file WHERE file.id = a.preferred_file_id) " +
            "NOT IN ('svg', 'psd') THEN 0.5 ELSE 1.0 END"
        val score = if (fts != null) "(-$BM25) * a.boost * c.boost * $previewable" else "a.boost * c.boost * $previewable"
        // In a board with no free text, "relevance" means the order the assets were added.
        val boardOrder = req.boardId != null && (req.sort == "board" || (req.sort == "relevance" && fts == null))
        val order = when {
            boardOrder -> "bi.position, a.id"
            req.sort == "name" -> "a.name COLLATE NOCASE, a.id"
            req.sort == "likes" -> "a.likes DESC, a.last_liked_at DESC, a.name COLLATE NOCASE"
            req.sort == "newest" -> "a.first_seen_scan DESC, a.id DESC"
            req.sort == "duration" -> "a.duration_ms IS NULL, a.duration_ms, a.name COLLATE NOCASE"
            req.sort == "collection" -> "c.id, a.context COLLATE NOCASE, a.name COLLATE NOCASE, a.id"
            fts != null -> "score DESC, a.id"
            else -> "score DESC, a.last_liked_at DESC NULLS LAST, $COLLECTION_NAME, a.context, a.name COLLATE NOCASE, a.id"
        }
        val limit = req.limit.coerceIn(1, 500)
        val offset = req.offset.coerceAtLeast(0)

        return db.read { conn ->
            val total = conn.query("SELECT COUNT(*) $from WHERE $whereSql", *allArgs) { it.getInt(1) }.single()
            val items = conn.query(
                """SELECT a.id, a.name, a.kind, a.context, c.id, $COLLECTION_NAME, s.key, a.likes, a.width, a.height, a.duration_ms,
                          a.frame_count, a.variant_count, a.preferred_file_id,
                          (SELECT ext FROM file WHERE file.id = a.preferred_file_id) AS ext, $score AS score,
                          a.category, a.tags_text, lr.spdx, c.license_status, $LICENSE_LEVEL AS level, a.ai_pending
                   $from WHERE $whereSql ORDER BY $order LIMIT $limit OFFSET $offset""",
                *allArgs,
            ) { rs ->
                AssetSummary(
                    id = rs.getLong(1), name = rs.getString(2), kind = rs.getString(3), context = rs.getString(4),
                    collectionId = rs.getLong(5), collection = rs.getString(6), source = rs.getString(7), likes = rs.getInt(8),
                    width = rs.intOrNull("width"), height = rs.intOrNull("height"), durationMs = rs.longOrNull("duration_ms"),
                    frameCount = rs.getInt(12), variantCount = rs.getInt(13), fileId = rs.longOrNull("preferred_file_id"),
                    ext = rs.getString("ext"), score = rs.getDouble("score"),
                    category = rs.getString(17), tags = rs.getString(18).orEmpty().split(',').filter { it.isNotEmpty() },
                    license = rs.getString(19), licenseStatus = rs.getString(20), licenseLevel = rs.getString(21),
                    aiPending = rs.getInt(22) != 0,
                )
            }
            val facets = if (req.facets && offset == 0 && total > 0) {
                fun facet(select: String, group: String, order: String = "n DESC", lim: Int = 30) =
                    conn.query("SELECT $select AS v, COUNT(*) AS n $from WHERE $whereSql GROUP BY $group ORDER BY $order LIMIT $lim", *allArgs) {
                        FacetValue(it.getString(1) ?: "none", it.getInt(2))
                    }
                Facets(
                    kind = facet("a.kind", "a.kind"),
                    category = facet("a.category", "a.category"),
                    license = facet("COALESCE(lr.spdx, 'unknown')", "1"),
                    collection = conn.query(
                        "SELECT c.id, $COLLECTION_NAME, COUNT(*) AS n $from WHERE $whereSql GROUP BY c.id ORDER BY n DESC LIMIT 12", *allArgs,
                    ) { FacetValue(it.getLong(1).toString(), it.getInt(3), it.getString(2)) },
                    tag = conn.query(
                        """SELECT j.value, COUNT(*) AS n $from, json_each('["' || replace(a.tags_text, ',', '","') || '"]') j
                           WHERE $whereSql AND a.tags_text <> '' GROUP BY j.value ORDER BY n DESC LIMIT 20""",
                        *allArgs,
                    ) { FacetValue(it.getString(1), it.getInt(2)) },
                )
            } else null
            SearchResult(total, offset, items, fts, facets)
        }
    }

    /** Why a search matched nothing: which exclusions removed the matches, and which filter values match no data at all. */
    private fun explainEmpty(req: SearchRequest, pq: ParsedQuery): List<String> {
        val out = ArrayList<String>()
        val probe = req.copy(limit = 1, offset = 0, facets = false)
        if (pq.excluded.isNotEmpty()) {
            val base = pq.copy(excluded = emptyList())
            val without = execute(probe, base, anyTerm = false).total
            if (without > 0) {
                out += "without the exclusions there are $without matches"
                for (e in pq.excluded) {
                    val removed = without - execute(probe, base.copy(excluded = listOf(e)), anyTerm = false).total
                    out += "-\"$e\" removes $removed of them"
                }
            }
        }
        db.read { conn ->
            fun count(sql: String, vararg args: Any?): Int = conn.query(sql, *args) { it.getInt(1) }.single()
            for (c in pq.collections) {
                if (count("SELECT COUNT(*) FROM collection c WHERE $COLLECTION_NAME LIKE ? OR c.rel_path LIKE ?", "%$c%", "%$c%") == 0) {
                    out += "no collection name or folder contains \"$c\" (list_collections lists them)"
                }
            }
            for (s in pq.sources) {
                if (count("SELECT COUNT(*) FROM source s WHERE s.key = ? COLLATE NOCASE OR s.name LIKE ?", s, "%$s%") == 0) {
                    out += "no source matches \"$s\""
                }
            }
            for (b in pq.boards) {
                if (count("SELECT COUNT(*) FROM board b WHERE b.name LIKE ?", "%$b%") == 0) {
                    out += "no board name contains \"$b\" (list_boards lists them)"
                }
            }
            for (t in pq.tags.mapNotNull(TagService::normalize)) {
                if (count("SELECT COUNT(*) FROM tag WHERE name = ?", t) == 0) {
                    out += "no asset has the tag \"$t\" (list_tags lists the tags in use)"
                }
            }
            for (e in pq.exts) {
                if (count("SELECT COUNT(*) FROM file WHERE ext = ?", e) == 0) out += "no file has the extension .$e"
            }
            for (c in pq.categories.filter { it != "none" && Categories.isValid(it) }) {
                if (count("SELECT COUNT(*) FROM asset WHERE category = ?", c) == 0) out += "no asset is in category \"$c\" yet"
            }
        }
        return out
    }
}
