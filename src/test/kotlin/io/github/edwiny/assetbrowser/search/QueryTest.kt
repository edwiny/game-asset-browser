package io.github.edwiny.assetbrowser.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QueryTest {
    @Test
    fun `free text with prefix on last term`() {
        val q = ParsedQuery.parse("laser shot")
        assertEquals(listOf("laser", "shot"), q.terms)
        assertEquals("\"laser\" AND \"shot\"*", q.ftsExpression())
    }

    @Test
    fun `trailing space disables prefix matching`() {
        assertEquals("\"laser\"", ParsedQuery.parse("laser ").ftsExpression())
    }

    @Test
    fun `filters, phrases, exclusions and numeric comparisons`() {
        val q = ParsedQuery.parse("""kind:audio ext:ogg,wav "fearless raiders" -drums dur<2s w>=64 is:liked collection:"Viking""")
        assertEquals(listOf("audio"), q.kinds)
        assertEquals(listOf("ogg", "wav"), q.exts)
        assertEquals(listOf("fearless raiders"), q.phrases)
        assertEquals(listOf("drums"), q.excluded)
        assertEquals(setOf("liked"), q.flags)
        assertEquals(listOf("Viking"), q.collections)
        assertEquals(listOf(NumericFilter("duration_ms", "<", 2000), NumericFilter("width", ">=", 64)), q.numeric)
        assertEquals("\"fearless raiders\" NOT \"drums\"", q.ftsExpression())
    }

    @Test
    fun `synonyms expand and underscores split`() {
        val q = ParsedQuery.parse("btn_blue ")
        assertEquals(listOf("btn", "blue"), q.terms)
        val fts = q.ftsExpression()!!
        assertTrue(fts.startsWith("(\"btn\" OR \"button\" OR \"buttons\")"), fts)
    }

    @Test
    fun `filter-only queries have no fts expression`() {
        assertNull(ParsedQuery.parse("kind:image").ftsExpression())
    }

    @Test
    fun `tag, category and license filters`() {
        val q = ParsedQuery.parse("""tag:UI,pixel -tag:"sci fi" category:sfx cat:music license:commercial lic:review explosion""")
        assertEquals(listOf("ui", "pixel"), q.tags)
        assertEquals(listOf("sci fi"), q.excludedTags)
        assertEquals(listOf("sfx", "music"), q.categories)
        assertEquals(listOf("commercial", "review"), q.licenses)
        assertEquals(listOf("explosion"), q.terms)
        assertTrue(q.excluded.isEmpty())
    }

    @Test
    fun `negation only applies to tag filters`() {
        val q = ParsedQuery.parse("-kind:audio boom")
        assertTrue(q.kinds.isEmpty())
        assertEquals(listOf("kind:audio"), q.excluded)
    }
}
