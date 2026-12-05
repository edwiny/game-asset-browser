package io.github.edwiny.assetbrowser.search

import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.db.query
import io.github.edwiny.assetbrowser.db.update
import io.github.edwiny.assetbrowser.service.AssetService
import io.github.edwiny.assetbrowser.service.TagService
import java.nio.file.Files
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SearchServiceTest {
    private val dir = Files.createTempDirectory("gab-search-test")
    private val db = Database(dir.resolve("t.db"), readers = 1)
    private val search = SearchService(db)
    private val assets = AssetService(db)
    private val collectionId: Long

    init {
        collectionId = db.write { conn ->
            conn.update("INSERT INTO source (key, name, root_path) VALUES ('s', 'Khron Sounds', 'C:/lib/s')")
            conn.update("INSERT INTO collection (source_id, rel_path, name) VALUES (1, 'khron', 'Khron Sounds')")
            val rows = listOf(
                Triple("Punch Hit 01", "audio", "Versatile Punch Hit"),
                Triple("Hurt 01", "audio", "Zombie / Hurt"),
                Triple("Axe", "image", ""),
                Triple("Ui Click", "audio", "UI"),
            )
            for ((name, kind, context) in rows) {
                conn.update(
                    "INSERT INTO asset (asset_key, collection_id, kind, name, context) VALUES (?, 1, ?, ?, ?)",
                    "s/khron::$name", kind, name, context,
                )
            }
            TagService.refreshRuleTags(conn)
            TagService.materialize(conn)
            FtsIndexer.rebuild(conn)
            1L
        }
    }

    @AfterTest
    fun cleanup() {
        db.close()
        dir.deleteRecursively()
    }

    private fun names(q: String) = search.search(SearchRequest(q = q)).items.map { it.name }

    @Test
    fun `sound synonyms find files named with another word`() {
        assertEquals(listOf("Punch Hit 01"), names("punch impact"))
        assertEquals(listOf("Hurt 01"), names("grunt"))
    }

    @Test
    fun `words fall back to any one of them when no asset has all of them`() {
        val res = search.search(SearchRequest(q = "axe click"))
        assertEquals(2, res.total)
        assertTrue(res.warnings.any { it.startsWith("no asset has all of the words") }, res.warnings.toString())
    }

    @Test
    fun `an empty result explains which exclusion removed the matches`() {
        val res = search.search(SearchRequest(q = "hurt -zombie"))
        assertEquals(0, res.total)
        assertTrue(res.warnings.contains("without the exclusions there are 1 matches"), res.warnings.toString())
        assertTrue(res.warnings.contains("-\"zombie\" removes 1 of them"), res.warnings.toString())
    }

    @Test
    fun `negated filters and unknown filters are reported and not silently dropped`() {
        val res = search.search(SearchRequest(q = "punch -collection:\"Khron Sounds\""))
        assertEquals(listOf("Punch Hit 01"), res.items.map { it.name })
        assertTrue(res.warnings.any { it.startsWith("-collection: can't be negated") }, res.warnings.toString())
        val unknown = search.search(SearchRequest(q = "foo:bar"))
        assertTrue(unknown.warnings.any { it.startsWith("foo: is not a filter") }, unknown.warnings.toString())
    }

    @Test
    fun `filter values that match no data are named when the search comes back empty`() {
        val res = search.search(SearchRequest(q = "punch collection:nowhere"))
        assertEquals(0, res.total)
        assertTrue(res.warnings.contains("no collection name or folder contains \"nowhere\" (list_collections lists them)"), res.warnings.toString())
        val tag = search.search(SearchRequest(q = "tag:ghost"))
        assertTrue(tag.warnings.any { it.contains("\"ghost\"") }, tag.warnings.toString())
    }

    @Test
    fun `audio rules give category and tags that filters can find`() {
        assertEquals(listOf("Punch Hit 01"), search.search(SearchRequest(q = "category:sfx")).items.map { it.name })
        assertEquals(listOf("Hurt 01"), search.search(SearchRequest(q = "category:voice")).items.map { it.name })
        assertEquals(listOf("Ui Click"), search.search(SearchRequest(q = "category:ui-sfx")).items.map { it.name })
        assertEquals(listOf("Punch Hit 01"), search.search(SearchRequest(q = "tag:impact")).items.map { it.name })
        assertEquals(listOf("Axe", "Hurt 01", "Punch Hit 01", "Ui Click"), names("").sorted())
    }

    @Test
    fun `folder summary rolls folders up to the chosen depth`() {
        val top = assets.folderSummary(collectionId, depth = 1).associateBy { it.folder }
        assertEquals(1, top.getValue("Versatile Punch Hit").assets)
        assertEquals(1, top.getValue("Zombie").assets)
        assertEquals(1, top.getValue("(collection root)").assets)
        assertEquals(mapOf("image" to 1), top.getValue("(collection root)").kinds)
        val deep = assets.folderSummary(collectionId, depth = 2).map { it.folder }
        assertTrue("Zombie / Hurt" in deep, deep.toString())
    }
}
