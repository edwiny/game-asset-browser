package io.github.edwiny.assetbrowser.search

import io.github.edwiny.assetbrowser.scan.Kind
import kotlin.test.Test
import kotlin.test.assertTrue

/** Keeps the `query_help` reference in step with what the parser and search service actually accept. */
class QueryLanguageTest {
    private val ref = QueryLanguage.REFERENCE

    private fun assertMentions(what: String, values: Collection<String>) {
        // Whole-word match; a value ending in ':' (a filter key) is followed by its placeholder, so no end boundary.
        val missing = values.filterNot {
            val end = if (it.last().isLetterOrDigit()) """(?![\w-])""" else ""
            Regex("""(?<![\w-])${Regex.escape(it)}$end""").containsMatchIn(ref)
        }
        assertTrue(missing.isEmpty(), "query reference doesn't mention $what: $missing")
    }

    @Test
    fun `mentions every filter key`() = assertMentions("filter keys", ParsedQuery.FILTER_KEYS.map { "$it:" })

    @Test
    fun `mentions every kind`() = assertMentions("kinds", Kind.entries.map { it.id })

    @Test
    fun `mentions every is flag`() = assertMentions("is: flags", SearchService.FLAG_CLAUSES.keys + "hidden")

    @Test
    fun `mentions every license keyword`() = assertMentions("license keywords", SearchService.LICENSE_KEYWORDS.keys)

    @Test
    fun `examples use only real filters`() {
        val examples = ref.substringAfter("EXAMPLES").lines().map { it.trim() }.filter { it.isNotEmpty() }
        assertTrue(examples.isNotEmpty())
        for (ex in examples) {
            val q = ParsedQuery.parse(ex)
            val leaked = q.terms.filter { it.lowercase() in ParsedQuery.FILTER_KEYS }
            assertTrue(leaked.isEmpty(), "example '$ex' has a filter parsed as free text: $leaked")
            assertTrue(q.excluded.none { ':' in it }, "example '$ex' negates a filter other than tag:")
        }
    }
}
