package io.github.edwiny.assetbrowser.scan

import io.github.edwiny.assetbrowser.db.update
import java.sql.Connection

/** Applies [AssetIdentity.Move]s: renames asset rows and moves human data (tags, likes, vendor history, boards) to the new keys. */
object KeyMoves {
    fun apply(conn: Connection, moves: List<AssetIdentity.Move>) {
        if (moves.isEmpty()) return
        conn.update("CREATE TEMP TABLE IF NOT EXISTS key_move (old TEXT PRIMARY KEY, new TEXT NOT NULL, merge INTEGER NOT NULL)")
        conn.update("DELETE FROM key_move")
        conn.prepareStatement("INSERT OR IGNORE INTO key_move (old, new, merge) VALUES (?, ?, ?)").use { ps ->
            for (m in moves) {
                ps.setString(1, m.from); ps.setString(2, m.to); ps.setInt(3, if (m.merge) 1 else 0); ps.addBatch()
            }
            ps.executeBatch()
        }

        conn.update(
            """UPDATE asset SET asset_key = (SELECT new FROM key_move WHERE old = asset.asset_key)
               WHERE asset_key IN (SELECT old FROM key_move WHERE merge = 0)""",
        )

        // Merged-away assets keep their row (it is marked missing); fields a human set on it fill gaps on the
        // target. Runs after the renames because the target may itself have just been renamed.
        for (m in moves.filter { it.merge }) {
            conn.update(
                """UPDATE asset SET
                     category_origin = CASE WHEN category IS NULL THEN (SELECT o.category_origin FROM asset o WHERE o.asset_key = ?1) ELSE category_origin END,
                     category = COALESCE(category, (SELECT o.category FROM asset o WHERE o.asset_key = ?1)),
                     description_origin = CASE WHEN description IS NULL THEN (SELECT o.description_origin FROM asset o WHERE o.asset_key = ?1) ELSE description_origin END,
                     description = COALESCE(description, (SELECT o.description FROM asset o WHERE o.asset_key = ?1)),
                     hidden = MAX(hidden, COALESCE((SELECT o.hidden FROM asset o WHERE o.asset_key = ?1), 0))
                   WHERE asset_key = ?2""",
                m.from, m.to,
            )
        }

        val moved = "(SELECT new FROM key_move WHERE old = %s.asset_key)"
        conn.update("UPDATE OR IGNORE tag_assignment SET asset_key = ${moved.format("tag_assignment")} WHERE asset_key IN (SELECT old FROM key_move)")
        conn.update("DELETE FROM tag_assignment WHERE asset_key IN (SELECT old FROM key_move)")
        conn.update("UPDATE like_event SET asset_key = ${moved.format("like_event")} WHERE asset_key IN (SELECT old FROM key_move)")
        conn.update("UPDATE vendor_event SET asset_key = ${moved.format("vendor_event")} WHERE asset_key IN (SELECT old FROM key_move)")
        conn.update("UPDATE OR IGNORE board_item SET asset_key = ${moved.format("board_item")} WHERE asset_key IN (SELECT old FROM key_move)")
        conn.update("DELETE FROM board_item WHERE asset_key IN (SELECT old FROM key_move)")
        conn.update("DELETE FROM key_move")
    }
}
