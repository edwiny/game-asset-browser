package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import io.github.edwiny.assetbrowser.search.FtsIndexer
import kotlinx.serialization.Serializable
import java.sql.Connection

/** Controlled vocabulary for `asset.category` (free-form tags are separate). */
object Categories {
    val all: List<String> = listOf(
        "character", "enemy", "npc", "portrait", "prop", "item", "weapon", "vehicle", "tile", "tileset", "background",
        "environment", "icon", "ui-panel", "ui-button", "ui-bar", "ui-frame", "ui-element", "cursor", "fx", "particle",
        "sfx", "ui-sfx", "music", "ambience", "voice", "font", "other",
    )
    private val set = all.toSet()
    fun isValid(c: String) = c in set
}

@Serializable
data class AssetTag(val name: String, val origin: String, val confidence: Double? = null)

@Serializable
data class TagCount(val name: String, val count: Int)

/** One asset's classification, as sent by the MCP `classify_assets` tool. */
@Serializable
data class ClassifyItem(
    val assetId: Long,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    val description: String? = null,
    val confidence: Double? = null,
)

@Serializable
data class ClassifyOutcome(val assetId: Long, val ok: Boolean, val note: String? = null)

/**
 * Tags and classification. Each assignment has an origin (`path` from the folder layout, `ai`, `human`).
 * Human decisions always win: a human removal of an `ai`/`path` tag is stored as a rejection so it stays
 * removed across rescans and re-classification. Human-set category/description are never overwritten by AI.
 */
class TagService(private val db: Database) {

    companion object {
        private val NON_TAG = Regex("""[^\p{L}\p{N}\-]+""")

        /** `"Sci Fi"` → `sci-fi`; returns null for blank input. */
        fun normalize(tag: String): String? =
            tag.trim().lowercase().replace(NON_TAG, "-").trim('-').take(40).ifEmpty { null }

        private fun tagId(conn: Connection, name: String): Long {
            conn.update("INSERT OR IGNORE INTO tag (name) VALUES (?)", name)
            return conn.query("SELECT id FROM tag WHERE name = ?", name) { it.getLong(1) }.single()
        }

        /** Regenerates `path` tags from the layout's `{category}` folder. */
        fun refreshPathTags(conn: Connection) {
            val now = System.currentTimeMillis()
            conn.update("DELETE FROM tag_assignment WHERE origin = 'path'")
            val cats = conn.query("SELECT DISTINCT category FROM collection WHERE category IS NOT NULL AND category <> ''") { it.getString(1) }
            for (raw in cats) {
                val name = normalize(raw) ?: continue
                val id = tagId(conn, name)
                conn.update(
                    """INSERT OR IGNORE INTO tag_assignment (asset_key, tag_id, origin, rejected, confidence, actor, created_at)
                       SELECT a.asset_key, ?, 'path', 0, NULL, 'scan', ? FROM asset a JOIN collection c ON c.id = a.collection_id
                       WHERE c.category = ?""",
                    id, now, raw,
                )
            }
        }

        /**
         * Derives a category and tags for audio from their names (see [AudioRules]), origin `rule`. A category is only
         * set where none is, or where the rule set the last one, so human and AI categories are never overwritten.
         */
        fun refreshRuleTags(conn: Connection) {
            val now = System.currentTimeMillis()
            conn.update("DELETE FROM tag_assignment WHERE origin = 'rule'")
            data class Audio(val id: Long, val key: String, val category: String?, val categoryOrigin: String?, val names: List<String>, val pack: String)
            val audio = conn.query(
                """SELECT a.id, a.asset_key, a.category, a.category_origin, a.name, a.context, COALESCE(c.name_override, c.name)
                   FROM asset a JOIN collection c ON c.id = a.collection_id WHERE a.kind = 'audio' AND a.missing = 0""",
            ) { rs -> Audio(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), listOf(rs.getString(5), rs.getString(6)), rs.getString(7)) }
            val tagIds = HashMap<String, Long>()
            for (a in audio) {
                val derived = AudioRules.derive(a.names, a.pack)
                if (a.category == null || a.categoryOrigin == "rule") {
                    if (derived.category != a.category) {
                        conn.update(
                            "UPDATE asset SET category = ?, category_origin = ? WHERE id = ?",
                            derived.category, derived.category?.let { "rule" }, a.id,
                        )
                    }
                }
                for (t in derived.tags) {
                    val id = tagIds.getOrPut(t) { tagId(conn, t) }
                    conn.update(
                        """INSERT OR IGNORE INTO tag_assignment (asset_key, tag_id, origin, rejected, confidence, actor, created_at)
                           VALUES (?, ?, 'rule', 0, NULL, 'scan', ?)""",
                        a.key, id, now,
                    )
                }
            }
        }

        private const val EFFECTIVE_TAGS ="""SELECT group_concat(name) FROM (SELECT DISTINCT t.name FROM tag_assignment ta JOIN tag t ON t.id = ta.tag_id
              WHERE ta.asset_key = asset.asset_key AND ta.rejected = 0
                AND NOT EXISTS (SELECT 1 FROM tag_assignment r WHERE r.asset_key = ta.asset_key AND r.tag_id = ta.tag_id
                                AND r.origin = 'human' AND r.rejected = 1)
              ORDER BY t.name)"""

        /** Materialises `asset.tags_text` ("a,b,c") from the effective tags; all assets when [ids] is null. */
        fun materialize(conn: Connection, ids: Collection<Long>? = null) {
            val where = ids?.let { if (it.isEmpty()) return else "WHERE id IN (${it.joinToString(",")})" } ?: ""
            conn.update("UPDATE asset SET tags_text = COALESCE(($EFFECTIVE_TAGS), '') $where")
        }

        fun tagsOf(conn: Connection, assetKey: String): Pair<List<AssetTag>, List<String>> {
            data class Row(val name: String, val origin: String, val rejected: Boolean, val confidence: Double?)
            val rows = conn.query(
                """SELECT t.name, ta.origin, ta.rejected, ta.confidence FROM tag_assignment ta JOIN tag t ON t.id = ta.tag_id
                   WHERE ta.asset_key = ?""",
                assetKey,
            ) { Row(it.getString(1), it.getString(2), it.getInt(3) != 0, it.getDouble(4).let { d -> if (it.wasNull()) null else d }) }
            val rejected = rows.filter { it.origin == "human" && it.rejected }.map { it.name }.toSet()
            val rank = mapOf("human" to 0, "ai" to 1, "path" to 2, "rule" to 2)
            val tags = rows.filter { !it.rejected && it.name !in rejected }
                .groupBy { it.name }
                .map { (name, rs) ->
                    val best = rs.minBy { rank[it.origin] ?: 3 }
                    AssetTag(name, best.origin, rs.mapNotNull { it.confidence }.maxOrNull())
                }
                .sortedWith(compareBy({ rank[it.origin] }, { it.name }))
            return tags to rejected.sorted()
        }
    }

    private fun keysFor(conn: Connection, ids: Collection<Long>): Map<Long, String> =
        if (ids.isEmpty()) emptyMap()
        else conn.query("SELECT id, asset_key FROM asset WHERE id IN (${ids.joinToString(",")})") { it.getLong(1) to it.getString(2) }.toMap()

    private fun afterEdit(conn: Connection, ids: Collection<Long>) {
        materialize(conn, ids)
        FtsIndexer.reindex(conn, ids)
    }

    /** Human add/remove of tags on one or many assets. Returns the number of assets touched. */
    fun editTags(ids: Collection<Long>, add: List<String>, remove: List<String>, actor: String = "human"): Int = db.write { conn ->
        val keys = keysFor(conn, ids)
        val now = System.currentTimeMillis()
        val addIds = add.mapNotNull(::normalize).distinct().map { tagId(conn, it) }
        val removeIds = remove.mapNotNull(::normalize).distinct().mapNotNull { n ->
            conn.query("SELECT id FROM tag WHERE name = ?", n) { it.getLong(1) }.firstOrNull()
        }
        for (key in keys.values) {
            for (t in addIds) {
                conn.update(
                    """INSERT INTO tag_assignment (asset_key, tag_id, origin, rejected, confidence, actor, created_at) VALUES (?, ?, 'human', 0, NULL, ?, ?)
                       ON CONFLICT(asset_key, tag_id, origin) DO UPDATE SET rejected = 0, actor = excluded.actor, created_at = excluded.created_at""",
                    key, t, actor, now,
                )
            }
            for (t in removeIds) {
                conn.update("DELETE FROM tag_assignment WHERE asset_key = ? AND tag_id = ? AND origin = 'human'", key, t)
                val others = conn.query("SELECT COUNT(*) FROM tag_assignment WHERE asset_key = ? AND tag_id = ? AND origin <> 'human'", key, t) {
                    it.getInt(1)
                }.single()
                if (others > 0) {
                    conn.update(
                        "INSERT INTO tag_assignment (asset_key, tag_id, origin, rejected, confidence, actor, created_at) VALUES (?, ?, 'human', 1, NULL, ?, ?)",
                        key, t, actor, now,
                    )
                }
            }
        }
        afterEdit(conn, keys.keys)
        keys.size
    }

    /**
     * Human edit of category / description / hidden. Only fields present in the map are changed;
     * a null value clears the field.
     */
    fun updateFields(ids: Collection<Long>, category: Optional<String?>?, description: Optional<String?>?, hidden: Boolean?): Int = db.write { conn ->
        val keys = keysFor(conn, ids)
        for (id in keys.keys) {
            category?.let { c ->
                val v = c.value?.trim()?.lowercase()?.ifEmpty { null }
                require(v == null || Categories.isValid(v)) { "unknown category '$v'" }
                conn.update("UPDATE asset SET category = ?, category_origin = ? WHERE id = ?", v, v?.let { "human" }, id)
            }
            description?.let { d ->
                val v = d.value?.trim()?.ifEmpty { null }
                conn.update("UPDATE asset SET description = ?, description_origin = ? WHERE id = ?", v, v?.let { "human" }, id)
            }
            hidden?.let { conn.update("UPDATE asset SET hidden = ? WHERE id = ?", it, id) }
        }
        afterEdit(conn, keys.keys)
        keys.size
    }

    /** Wrapper so "field absent" and "field set to null" can be told apart. */
    data class Optional<T>(val value: T)

    /** AI classification. Replaces the asset's earlier AI tags; never overrides human-set fields. */
    fun classify(items: List<ClassifyItem>, actor: String = "ai"): List<ClassifyOutcome> = db.write { conn ->
        val now = System.currentTimeMillis()
        val keys = keysFor(conn, items.map { it.assetId })
        val out = ArrayList<ClassifyOutcome>()
        for (item in items) {
            val key = keys[item.assetId]
            if (key == null) { out += ClassifyOutcome(item.assetId, false, "no such asset"); continue }
            val category = item.category?.trim()?.lowercase()?.ifEmpty { null }
            if (category != null && !Categories.isValid(category)) {
                out += ClassifyOutcome(item.assetId, false, "unknown category '$category' (see list_tags for the vocabulary)"); continue
            }
            val notes = ArrayList<String>()
            // New tags replace the previous AI tags; a classification without tags leaves them alone.
            val tags = item.tags.mapNotNull(::normalize).distinct().take(20)
            if (tags.isNotEmpty()) conn.update("DELETE FROM tag_assignment WHERE asset_key = ? AND origin = 'ai'", key)
            for (name in tags) {
                conn.update(
                    "INSERT OR IGNORE INTO tag_assignment (asset_key, tag_id, origin, rejected, confidence, actor, created_at) VALUES (?, ?, 'ai', 0, ?, ?, ?)",
                    key, tagId(conn, name), item.confidence, actor, now,
                )
            }
            val (catOrigin, descOrigin) = conn.query("SELECT category_origin, description_origin FROM asset WHERE id = ?", item.assetId) {
                it.getString(1) to it.getString(2)
            }.single()
            if (category != null) {
                if (catOrigin == "human") notes += "category kept (set by a human)"
                else conn.update("UPDATE asset SET category = ?, category_origin = 'ai' WHERE id = ?", category, item.assetId)
            }
            val desc = item.description?.trim()?.take(500)?.ifEmpty { null }
            if (desc != null) {
                if (descOrigin == "human") notes += "description kept (set by a human)"
                else conn.update("UPDATE asset SET description = ?, description_origin = 'ai' WHERE id = ?", desc, item.assetId)
            }
            conn.update("UPDATE asset SET ai_pending = 1, classified_at = ? WHERE id = ?", now, item.assetId)
            out += ClassifyOutcome(item.assetId, true, notes.joinToString("; ").ifEmpty { null })
        }
        afterEdit(conn, keys.keys)
        out
    }

    /** Human review of pending AI suggestions: accept promotes them to human, reject removes them for good. */
    fun review(ids: Collection<Long>, accept: Boolean, actor: String = "human"): Int = db.write { conn ->
        val keys = keysFor(conn, ids)
        val now = System.currentTimeMillis()
        for ((id, key) in keys) {
            val aiTags = conn.query("SELECT tag_id FROM tag_assignment WHERE asset_key = ? AND origin = 'ai'", key) { it.getLong(1) }
            for (t in aiTags) {
                val hasHuman = conn.query("SELECT COUNT(*) FROM tag_assignment WHERE asset_key = ? AND tag_id = ? AND origin = 'human'", key, t) {
                    it.getInt(1)
                }.single() > 0
                if (!hasHuman) {
                    conn.update(
                        "INSERT INTO tag_assignment (asset_key, tag_id, origin, rejected, confidence, actor, created_at) VALUES (?, ?, 'human', ?, NULL, ?, ?)",
                        key, t, !accept, actor, now,
                    )
                }
            }
            conn.update("DELETE FROM tag_assignment WHERE asset_key = ? AND origin = 'ai'", key)
            if (accept) {
                conn.update(
                    """UPDATE asset SET category_origin = CASE WHEN category_origin = 'ai' THEN 'human' ELSE category_origin END,
                         description_origin = CASE WHEN description_origin = 'ai' THEN 'human' ELSE description_origin END,
                         ai_pending = 0 WHERE id = ?""",
                    id,
                )
            } else {
                conn.update(
                    """UPDATE asset SET category = CASE WHEN category_origin = 'ai' THEN NULL ELSE category END,
                         category_origin = CASE WHEN category_origin = 'ai' THEN NULL ELSE category_origin END,
                         description = CASE WHEN description_origin = 'ai' THEN NULL ELSE description END,
                         description_origin = CASE WHEN description_origin = 'ai' THEN NULL ELSE description_origin END,
                         ai_pending = 0 WHERE id = ?""",
                    id,
                )
            }
        }
        afterEdit(conn, keys.keys)
        keys.size
    }

    /** Tag names with usage counts (effective tags), optionally filtered by prefix. */
    fun list(prefix: String?, limit: Int = 50): List<TagCount> = db.read { conn ->
        val p = prefix?.let(::normalize)
        conn.query(
            """SELECT t.name, COUNT(DISTINCT ta.asset_key) AS n FROM tag t JOIN tag_assignment ta ON ta.tag_id = t.id
               WHERE ta.rejected = 0 ${if (p != null) "AND t.name LIKE ?" else ""}
               GROUP BY t.id ORDER BY n DESC, t.name LIMIT ${limit.coerceIn(1, 500)}""",
            *listOfNotNull(p?.let { "$it%" }).toTypedArray(),
        ) { TagCount(it.getString(1), it.getInt(2)) }
    }

    fun pendingCount(): Int = db.read { conn ->
        conn.query("SELECT COUNT(*) FROM asset WHERE ai_pending = 1 AND missing = 0") { it.getInt(1) }.single()
    }

    fun unclassifiedCount(): Int = db.read { conn ->
        conn.query(
            "SELECT COUNT(*) FROM asset WHERE classified_at IS NULL AND category IS NULL AND missing = 0 AND hidden = 0 AND kind NOT IN ('doc','archive','other','model')",
        ) { it.getInt(1) }.single()
    }
}
