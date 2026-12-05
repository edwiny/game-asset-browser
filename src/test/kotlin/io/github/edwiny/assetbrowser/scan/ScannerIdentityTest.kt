package io.github.edwiny.assetbrowser.scan

import io.github.edwiny.assetbrowser.config.AppConfig
import io.github.edwiny.assetbrowser.config.Layout
import io.github.edwiny.assetbrowser.config.RootConfig
import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Scans a real temp library: content keys, human data across moves and legacy keys, and the docs/ folder. */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class ScannerIdentityTest {
    private val home = Files.createTempDirectory("gab-scan")
    private val lib = home.resolve("lib").createDirectories()
    private val db = Database(home.resolve("t.db"), readers = 1)
    private val scanner = Scanner(
        AppConfig(0, listOf(RootConfig(lib, Layout.parse("{source}/{category}/{collection}/**"))), emptyMap(), home, home.resolve("config.toml")),
        db,
    )

    @AfterTest
    fun cleanup() {
        db.close()
        home.deleteRecursively()
    }

    private fun file(rel: String, text: String): Path = lib.resolve(rel).also { it.parent.createDirectories(); it.writeText(text) }

    private fun move(from: String, to: String) {
        lib.resolve(to).parent.createDirectories()
        Files.move(lib.resolve(from), lib.resolve(to))
    }

    private fun liveKey(name: String): String =
        db.read { c -> c.query("SELECT asset_key FROM asset WHERE name = ? AND missing = 0", name) { it.getString(1) }.single() }

    private fun count(sql: String, vararg args: Any?): Int = db.read { c -> c.query(sql, *args) { it.getInt(1) }.single() }

    @Test
    fun `tags, likes and board entries follow an asset when its files move`() {
        file("sfx/fight/Khron Pack/punch_01.wav", "punch")
        scanner.scanNow()
        val key = liveKey("punch 01")
        assertTrue(key.startsWith(AssetIdentity.PREFIX), key)
        db.write { c ->
            c.update("INSERT INTO tag (name) VALUES ('gritty')")
            c.update("INSERT INTO tag_assignment (asset_key, tag_id, origin, created_at) VALUES (?, 1, 'human', 0)", key)
            c.update("INSERT INTO like_event (asset_key, delta, actor, created_at) VALUES (?, 1, 'human', 0)", key)
            c.update("INSERT INTO board (name, created_at, updated_at) VALUES ('raid', 0, 0)")
            c.update("INSERT INTO board_item (board_id, asset_key, position, added_at) VALUES (1, ?, 0, 0)", key)
        }

        move("sfx/fight/Khron Pack/punch_01.wav", "sfx/FGHT/Khron Pack/punch_01.wav")
        scanner.scanNow()

        assertEquals(key, liveKey("punch 01"))
        assertEquals("FGHT/Khron Pack", db.read { c ->
            c.query("SELECT c.rel_path FROM asset a JOIN collection c ON c.id = a.collection_id WHERE a.asset_key = ?", key) { it.getString(1) }.single()
        })
        assertEquals(1, count("SELECT likes FROM asset WHERE asset_key = ?", key))
        assertEquals(1, count("SELECT COUNT(*) FROM tag_assignment WHERE asset_key = ? AND origin = 'human'", key))
        assertEquals(1, count("SELECT COUNT(*) FROM board_item WHERE asset_key = ?", key))
    }

    @Test
    fun `path-based keys from before hashing are renamed and keep their human data`() {
        file("sfx/fight/Khron Pack/punch_01.wav", "punch")
        scanner.scanNow()
        val key = liveKey("punch 01")
        val legacy = "sfx/fight/Khron Pack::audio:punch_01"
        db.write { c ->
            // What a database from before content hashing looks like: path keys, no hashes.
            c.update("UPDATE asset SET asset_key = ? WHERE asset_key = ?", legacy, key)
            c.update("UPDATE file SET sha256 = NULL")
            c.update("INSERT INTO tag (name) VALUES ('gritty')")
            c.update("INSERT INTO tag_assignment (asset_key, tag_id, origin, created_at) VALUES (?, 1, 'human', 0)", legacy)
            c.update("INSERT INTO vendor_event (asset_key, created_at) VALUES (?, 0)", legacy)
        }

        scanner.scanNow()

        assertEquals(key, liveKey("punch 01"))
        assertEquals(1, count("SELECT COUNT(*) FROM asset"))
        assertEquals(1, count("SELECT COUNT(*) FROM tag_assignment WHERE asset_key = ? AND origin = 'human'", key))
        assertEquals(1, count("SELECT times_vendored FROM asset WHERE asset_key = ?", key))
        assertEquals(0, count("SELECT COUNT(*) FROM tag_assignment WHERE asset_key = ?", legacy))
    }

    @Test
    fun `the docs folder is not indexed but licenses every collection it names`() {
        file("sfx/FGHT/Khron Pack/punch_01.wav", "punch")
        file("sfx/GORE/Khron Pack/bone_01.wav", "bone")
        file("sfx/docs/Khron Pack/LICENSE.txt", "Licensed under Creative Commons Attribution 4.0 International.")
        file("sfx/docs/Khron Pack/UCS list.md", "| ID | Filename |")
        scanner.scanNow()

        assertEquals(
            listOf("FGHT/Khron Pack" to "detected", "GORE/Khron Pack" to "detected"),
            db.read { c -> c.query("SELECT rel_path, license_status FROM collection ORDER BY rel_path") { it.getString(1) to it.getString(2) } },
        )
        assertEquals(2, count("SELECT COUNT(*) FROM asset"))
        assertEquals(0, count("SELECT COUNT(*) FROM file WHERE rel_path LIKE 'docs/%'"))
        assertEquals(2, count("SELECT COUNT(*) FROM license_record WHERE origin = 'detected' AND spdx = 'CC-BY-4.0'"))
    }
}
