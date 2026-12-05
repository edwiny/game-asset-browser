package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import java.sql.Connection
import kotlin.math.ln

/**
 * Like-based ranking boosts (see docs/DESIGN.md §8). Boosts multiply text relevance, so liked assets
 * still have to match the query; ln() gives diminishing returns.
 */
object Ranking {
    fun assetBoost(likes: Int, timesVendored: Int): Double =
        1.0 + 0.5 * ln(1.0 + likes.coerceAtLeast(0)) + 0.25 * ln(1.0 + timesVendored.coerceAtLeast(0))

    fun collectionBoost(likes: Int): Double = 1.0 + 0.1 * ln(1.0 + likes.coerceAtLeast(0))

    /** Re-derives likes/vendor counts from the event tables (keyed by asset_key) and recomputes boosts. */
    fun recomputeAll(conn: Connection) {
        conn.update(
            """UPDATE asset SET
                 likes = COALESCE((SELECT MAX(SUM(delta), 0) FROM like_event e WHERE e.asset_key = asset.asset_key), 0),
                 last_liked_at = (SELECT MAX(created_at) FROM like_event e WHERE e.asset_key = asset.asset_key AND e.delta > 0),
                 times_vendored = (SELECT COUNT(*) FROM vendor_event v WHERE v.asset_key = asset.asset_key)""",
        )
        conn.update("UPDATE asset SET boost = 1 WHERE likes = 0 AND times_vendored = 0")
        val boosted = conn.query("SELECT id, likes, times_vendored FROM asset WHERE likes > 0 OR times_vendored > 0") {
            Triple(it.getLong(1), it.getInt(2), it.getInt(3))
        }
        conn.prepareStatement("UPDATE asset SET boost=? WHERE id=?").use { ps ->
            for ((id, likes, vendored) in boosted) {
                ps.setDouble(1, assetBoost(likes, vendored)); ps.setLong(2, id); ps.addBatch()
            }
            ps.executeBatch()
        }
        conn.update("UPDATE collection SET likes = COALESCE((SELECT SUM(likes) FROM asset a WHERE a.collection_id = collection.id), 0)")
        val collections = conn.query("SELECT id, likes FROM collection") { it.getLong(1) to it.getInt(2) }
        conn.prepareStatement("UPDATE collection SET boost=? WHERE id=?").use { ps ->
            for ((id, likes) in collections) {
                ps.setDouble(1, collectionBoost(likes)); ps.setLong(2, id); ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    /** Updates one asset (and its collection) after a like or vendor event. */
    fun recomputeAsset(conn: Connection, assetId: Long) {
        val (likes, vendored, collectionId) = conn.query("SELECT likes, times_vendored, collection_id FROM asset WHERE id=?", assetId) {
            Triple(it.getInt(1), it.getInt(2), it.getLong(3))
        }.single()
        conn.update("UPDATE asset SET boost=? WHERE id=?", assetBoost(likes, vendored), assetId)
        val cLikes = conn.query("SELECT COALESCE(SUM(likes), 0) FROM asset WHERE collection_id=?", collectionId) { it.getInt(1) }.single()
        conn.update("UPDATE collection SET likes=?, boost=? WHERE id=?", cLikes, collectionBoost(cLikes), collectionId)
    }
}
