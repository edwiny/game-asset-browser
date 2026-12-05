package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import io.github.edwiny.assetbrowser.search.SearchRequest
import io.github.edwiny.assetbrowser.search.SearchService
import java.nio.file.Files
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class BoardServiceTest {
    private val dir = Files.createTempDirectory("gab-test")
    private val db = Database(dir.resolve("t.db"), readers = 1)
    private val boards = BoardService(db)
    private val search = SearchService(db)
    private val ids: Map<String, Long>

    init {
        ids = db.write { conn ->
            conn.update("INSERT INTO source (key, name, root_path) VALUES ('s', 'S', 'C:/lib/s')")
            conn.update("INSERT INTO collection (source_id, rel_path, name) VALUES (1, 'pack', 'Pack')")
            for ((name, kind) in listOf("Axe" to "image", "Boom" to "audio", "Coin" to "image", "Readme" to "doc")) {
                conn.update("INSERT INTO asset (asset_key, collection_id, kind, name) VALUES (?, 1, ?, ?)", "s/pack::$name", kind, name)
            }
            conn.query("SELECT name, id FROM asset") { it.getString(1) to it.getLong(2) }.toMap()
        }
    }

    @AfterTest
    fun cleanup() {
        db.close()
        dir.deleteRecursively()
    }

    private fun boardNames(boardId: Long, q: String = "", sort: String = "relevance") =
        search.search(SearchRequest(q = q, boardId = boardId, sort = sort)).items.map { it.name }

    @Test
    fun `names are unique ignoring case and trimmed`() {
        val b = boards.create("  Raiders   candidates ")
        assertEquals("Raiders candidates", b.name)
        assertFailsWith<IllegalArgumentException> { boards.create("raiders CANDIDATES") }
        assertFailsWith<IllegalArgumentException> { boards.create("   ") }
        assertEquals(b.id, boards.resolve("RAIDERS candidates")?.id)
        assertEquals(b.id, boards.resolve(b.id.toString())?.id)
    }

    @Test
    fun `items keep insertion order and duplicates are reported`() {
        val b = boards.create("Picks")
        val first = boards.add(b.id, listOf(ids.getValue("Coin"), ids.getValue("Axe")))!!
        assertEquals(2, first.added)
        val second = boards.add(b.id, listOf(ids.getValue("Axe"), ids.getValue("Boom"), 9999L), note = "loud")!!
        assertEquals(1, second.added)
        assertEquals(1, second.alreadyOnBoard)
        assertEquals(listOf(9999L), second.notFound)

        assertEquals(listOf("Coin", "Axe", "Boom"), boardNames(b.id))
        assertEquals(listOf(ids.getValue("Coin"), ids.getValue("Axe"), ids.getValue("Boom")), boards.detail(b.id)!!.assetIds)
        assertEquals(3, boards.get(b.id)!!.itemCount)
        assertEquals("loud", boards.notes(b.id)[ids.getValue("Axe")]) // a note on re-add replaces the old one
        assertEquals(listOf("Picks"), boards.boardsFor(ids.getValue("Boom")).map { it.name })
    }

    @Test
    fun `other sorts and free text still work inside a board`() {
        val b = boards.create("Picks")
        boards.add(b.id, listOf(ids.getValue("Coin"), ids.getValue("Axe"), ids.getValue("Boom")))
        assertEquals(listOf("Axe", "Boom", "Coin"), boardNames(b.id, sort = "name"))
        assertEquals(listOf("Boom"), boardNames(b.id, q = "kind:audio"))
    }

    @Test
    fun `a board shows hidden and non-media assets that search leaves out`() {
        val b = boards.create("Everything")
        boards.add(b.id, listOf(ids.getValue("Readme"), ids.getValue("Axe")))
        db.write { it.update("UPDATE asset SET hidden = 1 WHERE name = 'Axe'") }

        assertEquals(listOf("Readme", "Axe"), boardNames(b.id))
        assertEquals(setOf("Readme", "Axe"), search.search(SearchRequest(q = "board:every")).items.map { it.name }.toSet())
        assertTrue(search.search(SearchRequest(q = "")).items.none { it.name == "Axe" || it.name == "Readme" })
    }

    @Test
    fun `board filter matches by name substring`() {
        val a = boards.create("Raiders sfx")
        val b = boards.create("Menu art")
        boards.add(a.id, listOf(ids.getValue("Boom")))
        boards.add(b.id, listOf(ids.getValue("Coin")))
        assertEquals(listOf("Boom"), search.search(SearchRequest(q = "board:raiders")).items.map { it.name })
        assertEquals(setOf("Boom", "Coin"), search.search(SearchRequest(q = "board:raiders,menu")).items.map { it.name }.toSet())
    }

    @Test
    fun `items survive an asset being re-created by a rescan`() {
        val b = boards.create("Picks")
        boards.add(b.id, listOf(ids.getValue("Coin")))
        db.write { conn ->
            conn.update("DELETE FROM asset WHERE name = 'Coin'")
            conn.update("INSERT INTO asset (asset_key, collection_id, kind, name) VALUES ('s/pack::Coin', 1, 'image', 'Coin')")
        }
        assertEquals(listOf("Coin"), boardNames(b.id))
        assertEquals(1, boards.get(b.id)!!.itemCount)
    }

    @Test
    fun `remove, rename and delete`() {
        val b = boards.create("Picks", "first draft")
        boards.add(b.id, listOf(ids.getValue("Coin"), ids.getValue("Axe")))
        assertEquals(1, boards.remove(b.id, listOf(ids.getValue("Coin"), ids.getValue("Boom"))))
        assertEquals(listOf("Axe"), boardNames(b.id))

        val renamed = boards.update(b.id, name = "Final picks", description = "")!!
        assertEquals("Final picks", renamed.name)
        assertNull(renamed.description)
        boards.create("Other")
        assertFailsWith<IllegalArgumentException> { boards.update(b.id, name = "other") }

        assertTrue(boards.delete(b.id))
        assertNull(boards.get(b.id))
        assertEquals(0, db.read { c -> c.query("SELECT COUNT(*) FROM board_item") { it.getInt(1) }.single() })
        assertNull(boards.add(b.id, listOf(ids.getValue("Axe"))))
    }
}
