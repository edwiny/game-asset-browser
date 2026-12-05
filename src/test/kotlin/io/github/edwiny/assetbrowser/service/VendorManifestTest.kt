package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.update
import java.nio.file.Files
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class VendorManifestTest {
    private val dir = Files.createTempDirectory("gab-manifest-test")
    private val lib = dir.resolve("lib").also { Files.createDirectories(it) }
    private val project = dir.resolve("project").also { Files.createDirectories(it) }
    private val db = Database(dir.resolve("t.db"), readers = 1)
    private val assets = AssetService(db)
    private val vendor = VendorService(assets, listOf(lib))
    private val assetId: Long

    init {
        Files.writeString(lib.resolve("hit.ogg"), "fake audio")
        assetId = db.write { conn ->
            conn.update("INSERT INTO source (key, name, root_path) VALUES ('s', 'Khron', ?)", lib.toString())
            conn.update("INSERT INTO collection (source_id, rel_path, name) VALUES (1, 'khron', 'Khron Sounds')")
            conn.update("INSERT INTO asset (asset_key, collection_id, kind, name, context) VALUES ('k1', 1, 'audio', 'Punch Hit 13', 'Versatile Punch Hit')")
            conn.update(
                "INSERT INTO file (source_id, asset_id, rel_path, ext, role, size, mtime) VALUES (1, 1, 'hit.ogg', 'ogg', 'variant', 10, 0)",
            )
            conn.update("UPDATE asset SET preferred_file_id = 1 WHERE id = 1")
            1L
        }
    }

    @AfterTest
    fun cleanup() {
        db.close()
        dir.deleteRecursively()
    }

    private fun copy(dest: String, manifestPath: String? = null) = vendor.copyInto(
        project.toString(),
        VendorRequest(assetIds = listOf(assetId), dest = dest, manifestPath = manifestPath),
    )

    @Test
    fun `credits go to the project root, not the destination folder`() {
        val res = copy("art/audio/sfx")
        assertEquals("ASSETS.md", res.manifest)
        assertTrue(project.resolve("ASSETS.md").exists())
        assertFalse(project.resolve("art/audio/sfx/ASSETS.md").exists())
        val text = project.resolve("ASSETS.md").readText()
        assertTrue(text.contains("- art/audio/sfx/hit.ogg | Punch Hit 13 | Khron Sounds"), text)
    }

    @Test
    fun `a second vendoring of the same asset adds no duplicate line`() {
        copy("art/audio/sfx")
        copy("art/audio/sfx")
        val lines = project.resolve("ASSETS.md").readText().lines().filter { it.startsWith("- ") }
        assertEquals(1, lines.size, lines.toString())
    }

    @Test
    fun `manifest_path picks another file inside the project and must stay inside it`() {
        val res = copy("", manifestPath = "docs/CREDITS.md")
        assertEquals("docs/CREDITS.md", res.manifest)
        assertTrue(project.resolve("docs/CREDITS.md").exists())
        assertFalse(project.resolve("ASSETS.md").exists())
        assertFailsWith<IllegalArgumentException> { copy("", manifestPath = "../outside.md") }
        assertFailsWith<IllegalArgumentException> { copy("", manifestPath = project.resolve("abs.md").toString()) }
    }
}
