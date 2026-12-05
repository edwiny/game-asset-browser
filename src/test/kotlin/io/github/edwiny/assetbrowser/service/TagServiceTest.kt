package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import java.nio.file.Files
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class TagServiceTest {
    private val dir = Files.createTempDirectory("gab-test")
    private val db = Database(dir.resolve("t.db"), readers = 1)
    private val tags = TagService(db)
    private val assets = AssetService(db)
    private val id: Long

    init {
        id = db.write { conn ->
            conn.update("INSERT INTO source (key, name, root_path) VALUES ('s', 'S', 'C:/lib/s')")
            conn.update("INSERT INTO collection (source_id, rel_path, name, category) VALUES (1, 'sprites/pack', 'Pack', 'sprites')")
            conn.update("INSERT INTO asset (asset_key, collection_id, kind, name, context) VALUES ('s/pack::zombie', 1, 'image', 'Zombie', '')")
            TagService.refreshPathTags(conn)
            TagService.materialize(conn)
            conn.query("SELECT id FROM asset") { it.getLong(1) }.single()
        }
    }

    @AfterTest
    fun cleanup() {
        db.close()
        dir.deleteRecursively()
    }

    private fun detail() = assets.detail(id)!!
    private fun tagNames() = detail().tags.map { it.name }.toSet()

    @Test
    fun `path tag comes from the layout category`() {
        assertEquals(listOf(AssetTag("sprites", "path")), detail().tags)
        assertEquals("sprites", db.read { c -> c.query("SELECT tags_text FROM asset") { it.getString(1) }.single() })
    }

    @Test
    fun `human removal survives AI re-classification`() {
        tags.classify(listOf(ClassifyItem(id, "enemy", listOf("Zombie", "cartoon style"), "A zombie", 0.8)))
        assertEquals(setOf("sprites", "zombie", "cartoon-style"), tagNames())
        assertTrue(detail().aiPending)

        tags.editTags(listOf(id), add = emptyList(), remove = listOf("cartoon-style", "sprites"))
        assertEquals(setOf("zombie"), tagNames())
        assertEquals(listOf("cartoon-style", "sprites"), detail().rejectedTags)

        tags.classify(listOf(ClassifyItem(id, "enemy", listOf("cartoon-style", "green"))))
        assertEquals(setOf("green"), tagNames())
        db.write { TagService.refreshPathTags(it); TagService.materialize(it) } // a rescan
        assertFalse("sprites" in tagNames())
    }

    @Test
    fun `AI never overwrites human category or description`() {
        tags.updateFields(listOf(id), TagService.Optional("prop"), TagService.Optional("Mine"), null)
        val out = tags.classify(listOf(ClassifyItem(id, "enemy", emptyList(), "AI text")))
        assertTrue(out.single().ok)
        assertEquals("prop", detail().category)
        assertEquals("Mine", detail().description)
        assertEquals("human", detail().categoryOrigin)
    }

    @Test
    fun `accept promotes and reject removes AI suggestions`() {
        tags.classify(listOf(ClassifyItem(id, "enemy", listOf("zombie"), "A zombie")))
        tags.review(listOf(id), accept = true)
        detail().let {
            assertFalse(it.aiPending)
            assertEquals("human", it.categoryOrigin)
            assertEquals("human", it.tags.first { t -> t.name == "zombie" }.origin)
        }

        tags.classify(listOf(ClassifyItem(id, "npc", listOf("villager"), "x")))
        tags.review(listOf(id), accept = false)
        detail().let {
            assertEquals("enemy", it.category) // human value kept
            assertFalse("villager" in it.tags.map { t -> t.name })
            assertTrue("villager" in it.rejectedTags)
        }
    }

    @Test
    fun `unknown categories are rejected`() {
        val out = tags.classify(listOf(ClassifyItem(id, "dragon-thing")))
        assertFalse(out.single().ok)
    }

    @Test
    fun `tag names are normalised`() {
        assertEquals("sci-fi", TagService.normalize("  Sci Fi! "))
        assertEquals(null, TagService.normalize(" -- "))
    }
}
