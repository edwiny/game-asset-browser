package io.github.edwiny.assetbrowser.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QueryWarningsTest {
    @Test
    fun `clean queries have no warnings`() {
        assertEquals(emptyList(), ParsedQuery.parse("explosion kind:audio dur<2s -tag:pixel is:liked category:sfx").warnings)
    }

    @Test
    fun `unknown filters, values and flags are reported`() {
        val w = ParsedQuery.parse("foo:bar kind:bogus is:nope category:sfxx dur:2 kind:").warnings
        assertTrue(w.contains("foo: is not a filter, so \"foo:bar\" was searched as plain words (query_help lists the filters)"), w.toString())
        assertTrue(w.any { it.startsWith("kind:bogus is not an asset kind") }, w.toString())
        assertTrue(w.any { it.startsWith("is:nope is not a flag") }, w.toString())
        assertTrue(w.any { it.startsWith("category:sfxx is not a category") }, w.toString())
        assertTrue(w.any { it.startsWith("dur: needs a comparison") }, w.toString())
        assertTrue(w.any { it.startsWith("kind: has no value") }, w.toString())
    }

    @Test
    fun `negated filters other than tag are reported and searched as excluded text`() {
        val q = ParsedQuery.parse("step kind:audio -collection:\"8bit Retro Game Sfx Pack\"")
        assertEquals(listOf("collection:8bit Retro Game Sfx Pack"), q.excluded)
        assertEquals(
            listOf("-collection: can't be negated (only -tag: can), so \"collection:8bit Retro Game Sfx Pack\" was excluded as text"),
            q.warnings,
        )
    }

    @Test
    fun `any-word expression joins the words with OR and keeps phrases required`() {
        val fts = ParsedQuery.parse("laser shot \"big boom\"").ftsExpression(anyTerm = true)!!
        assertTrue(fts.contains(" OR "), fts)
        assertTrue(fts.endsWith("AND \"big boom\""), fts)
        assertEquals("\"laser\" AND \"shot\"*", ParsedQuery.parse("laser shot").ftsExpression(anyTerm = false))
    }
}
