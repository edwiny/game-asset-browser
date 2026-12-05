package io.github.edwiny.assetbrowser.search

import io.github.edwiny.assetbrowser.scan.Grouper
import java.sql.Connection

/** Builds the FTS5 rows (one per asset). Column order must match the bm25 weights in [SearchService]. */
object FtsIndexer {
    /** Original words plus their split forms, so both `SCPPortrait1` and `portrait` match. */
    fun searchText(vararg parts: String?): String {
        val out = LinkedHashSet<String>()
        for (p in parts) {
            if (p.isNullOrBlank()) continue
            out += p
            val split = Grouper.splitWords(p).replace(Regex("""(?<=\p{L})(?=\d)|(?<=\d)(?=\p{L})"""), " ")
            if (split != p) out += split
        }
        return out.joinToString(" ")
    }

    private const val SELECT =
        """SELECT a.id, a.name, a.context, a.description, a.category, a.tags_text,
                  COALESCE(c.name_override, c.name), c.name, c.category, s.key, s.name,
                  (SELECT group_concat(DISTINCT f.variant) FROM file f WHERE f.asset_id = a.id AND f.variant <> '')
           FROM asset a JOIN collection c ON c.id = a.collection_id JOIN source s ON s.id = c.source_id
           WHERE a.missing = 0"""

    fun rebuild(conn: Connection) {
        conn.createStatement().use { it.execute("DELETE FROM asset_fts") }
        insert(conn, "")
    }

    /** Re-indexes just these assets (after tag edits, classification, renames). */
    fun reindex(conn: Connection, ids: Collection<Long>) {
        if (ids.isEmpty()) return
        for (chunk in ids.chunked(500)) {
            val list = chunk.joinToString(",")
            conn.createStatement().use { it.execute("DELETE FROM asset_fts WHERE rowid IN ($list)") }
            insert(conn, " AND a.id IN ($list)")
        }
    }

    fun reindexCollection(conn: Connection, collectionId: Long) {
        val ids = ArrayList<Long>()
        conn.prepareStatement("SELECT id FROM asset WHERE collection_id = ?").use { ps ->
            ps.setLong(1, collectionId)
            ps.executeQuery().use { rs -> while (rs.next()) ids += rs.getLong(1) }
        }
        reindex(conn, ids)
    }

    private fun insert(conn: Connection, extraWhere: String) {
        val rows = conn.prepareStatement(SELECT + extraWhere).use { ps ->
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        val tags = rs.getString(6).orEmpty().split(',').filter { it.isNotEmpty() }
                        add(
                            arrayOf<Any?>(
                                rs.getLong(1),
                                searchText(rs.getString(2)),
                                searchText(rs.getString(5), *tags.toTypedArray()),
                                rs.getString(4) ?: "",
                                searchText(rs.getString(7), rs.getString(8).takeIf { it != rs.getString(7) }, rs.getString(9), rs.getString(10), rs.getString(11)),
                                searchText(rs.getString(3), rs.getString(12)),
                            ),
                        )
                    }
                }
            }
        }
        conn.prepareStatement(
            "INSERT INTO asset_fts (rowid, name, tags, description, collection, path_tokens) VALUES (?, ?, ?, ?, ?, ?)",
        ).use { ps ->
            for (r in rows) {
                ps.setLong(1, r[0] as Long)
                for (i in 1..5) ps.setString(i + 1, r[i] as String)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }
}
