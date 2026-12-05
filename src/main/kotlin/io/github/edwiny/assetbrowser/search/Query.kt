package io.github.edwiny.assetbrowser.search

import io.github.edwiny.assetbrowser.scan.Kind
import io.github.edwiny.assetbrowser.service.Categories

/** A numeric comparison such as `w>=64` or `dur<2s` (durations normalised to milliseconds). */
data class NumericFilter(val field: String, val op: String, val value: Long)

data class ParsedQuery(
    val terms: List<String> = emptyList(),
    val phrases: List<String> = emptyList(),
    val excluded: List<String> = emptyList(),
    val kinds: List<String> = emptyList(),
    val exts: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
    val collections: List<String> = emptyList(),
    val flags: Set<String> = emptySet(),
    val numeric: List<NumericFilter> = emptyList(),
    val tags: List<String> = emptyList(),
    val excludedTags: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val licenses: List<String> = emptyList(),
    val boards: List<String> = emptyList(),
    /** True when the raw query ends mid-word, so the last term gets prefix matching. */
    val prefixLast: Boolean = false,
    /** Things in the query text that were skipped or searched as plain words, reported back to the caller. */
    val warnings: List<String> = emptyList(),
) {
    val hasText: Boolean get() = terms.isNotEmpty() || phrases.isNotEmpty()

    /**
     * FTS5 MATCH expression, or null when there is no free text. With [anyTerm] the free-text words are alternatives
     * (OR) rather than all required. Phrases and exclusions apply either way.
     */
    fun ftsExpression(anyTerm: Boolean = false): String? {
        if (!hasText) return null
        val termParts = ArrayList<String>()
        terms.forEachIndexed { i, t ->
            val prefix = prefixLast && i == terms.lastIndex && phrases.isEmpty()
            val alts = (listOf(t) + Synonyms.of(t)).distinct()
            val q = alts.joinToString(" OR ") { a -> quote(a) + if (prefix && a == t) "*" else "" }
            termParts += if (alts.size > 1) "($q)" else q
        }
        val parts = ArrayList<String>()
        if (termParts.isNotEmpty()) {
            parts += if (anyTerm && termParts.size > 1) "(" + termParts.joinToString(" OR ") + ")" else termParts.joinToString(" AND ")
        }
        phrases.forEach { parts += quote(it) }
        var expr = parts.joinToString(" AND ")
        excluded.forEach { expr += " NOT " + quote(it) }
        return expr
    }

    companion object {
        private fun quote(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

        private val NUMERIC_RE = Regex("""^(w|h|width|height|dur|duration|frames)(<=|>=|<|>|=)(\d+(?:\.\d+)?)(ms|s)?$""", RegexOption.IGNORE_CASE)
        internal val FILTER_KEYS = setOf("kind", "ext", "source", "collection", "is", "tag", "category", "cat", "license", "lic", "board")
        private val NUMERIC_KEYS = setOf("w", "width", "h", "height", "dur", "duration", "frames")
        private val KEY_RE = Regex("""[a-z]+""")
        private val KIND_IDS: Set<String> by lazy { Kind.entries.map { it.id }.toSet() + "all" }
        private val FLAG_NAMES: Set<String> by lazy { SearchService.FLAG_CLAUSES.keys + "hidden" }

        fun parse(raw: String): ParsedQuery {
            val terms = ArrayList<String>()
            val phrases = ArrayList<String>()
            val excluded = ArrayList<String>()
            val kinds = ArrayList<String>()
            val exts = ArrayList<String>()
            val sources = ArrayList<String>()
            val collections = ArrayList<String>()
            val flags = HashSet<String>()
            val numeric = ArrayList<NumericFilter>()
            val tags = ArrayList<String>()
            val excludedTags = ArrayList<String>()
            val categories = ArrayList<String>()
            val licenses = ArrayList<String>()
            val boards = ArrayList<String>()
            val warnings = ArrayList<String>()
            var lastWasPlainTerm = false

            fun addWords(text: String) {
                // Split on characters FTS treats as separators so `ui_button` → `ui`, `button`.
                val words = text.split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }
                terms += words
                lastWasPlainTerm = words.isNotEmpty()
            }

            for (tok in tokenize(raw)) {
                lastWasPlainTerm = false
                val (text, quoted) = tok
                if (quoted) {
                    if (text.isNotBlank()) phrases += text
                    continue
                }
                val numericMatch = NUMERIC_RE.matchEntire(text)
                if (numericMatch != null) {
                    val field = when (numericMatch.groupValues[1].lowercase()) {
                        "w", "width" -> "width"
                        "h", "height" -> "height"
                        "dur", "duration" -> "duration_ms"
                        else -> "frame_count"
                    }
                    val n = numericMatch.groupValues[3].toDouble()
                    val value = if (field == "duration_ms") (if (numericMatch.groupValues[4].lowercase() == "ms") n else n * 1000).toLong() else n.toLong()
                    numeric += NumericFilter(field, numericMatch.groupValues[2], value)
                    continue
                }

                val negated = text.startsWith("-") && text.length > 1
                val body = if (negated) text.substring(1) else text
                val colon = body.indexOf(':')
                // The key of a `key:value` token, or "" when the token isn't shaped like one.
                val keyName = if (colon > 0 && KEY_RE.matches(body.substring(0, colon).lowercase())) body.substring(0, colon).lowercase() else ""
                when {
                    keyName in FILTER_KEYS && (!negated || keyName == "tag") -> {
                        val values = body.substring(colon + 1).split(',').map { it.trim().trim('"') }.filter { it.isNotEmpty() }
                        if (values.isEmpty()) warnings += "$keyName: has no value, so it was ignored"
                        val lower = values.map { it.lowercase() }
                        when (keyName) {
                            "tag" -> (if (negated) excludedTags else tags) += lower
                            "category", "cat" -> {
                                categories += lower
                                lower.filter { it != "none" && !Categories.isValid(it) }.forEach {
                                    warnings += "category:$it is not a category, so it matches nothing (list_tags lists them)"
                                }
                            }
                            "license", "lic" -> licenses += lower
                            "kind" -> {
                                kinds += lower
                                lower.filter { it !in KIND_IDS }.forEach {
                                    warnings += "kind:$it is not an asset kind, so it matches nothing (kinds: ${KIND_IDS.joinToString(", ")})"
                                }
                            }
                            "ext" -> exts += lower.map { it.removePrefix(".") }
                            "source" -> sources += values
                            "collection" -> collections += values
                            "board" -> boards += values
                            "is" -> {
                                flags += lower
                                lower.filter { it !in FLAG_NAMES }.forEach { warnings += "is:$it is not a flag, so it was ignored (query_help lists them)" }
                            }
                        }
                    }
                    keyName.isNotEmpty() && keyName in FILTER_KEYS -> {
                        // Only tag: can be negated, so -collection:x and friends are searched as an excluded phrase.
                        warnings += "-$keyName: can't be negated (only -tag: can), so \"$body\" was excluded as text"
                        excluded += body
                    }
                    keyName in NUMERIC_KEYS -> {
                        warnings += "$keyName: needs a comparison such as $keyName<2 or $keyName>=64, so it was searched as plain words"
                        if (negated) excluded += body else addWords(text)
                    }
                    keyName.isNotEmpty() -> {
                        warnings += "$keyName: is not a filter, so \"$body\" was searched as plain words (query_help lists the filters)"
                        if (negated) excluded += body else addWords(text)
                    }
                    negated -> excluded += body
                    else -> addWords(text)
                }
            }
            val prefixLast = lastWasPlainTerm && raw.isNotEmpty() && !raw.last().isWhitespace()
            return ParsedQuery(
                terms, phrases, excluded, kinds, exts, sources, collections, flags, numeric, tags, excludedTags, categories,
                licenses, boards, prefixLast, warnings.distinct(),
            )
        }

        /** Splits on whitespace, keeping "quoted phrases" (and key:"quoted values") together. */
        internal fun tokenize(raw: String): List<Pair<String, Boolean>> {
            val out = ArrayList<Pair<String, Boolean>>()
            val sb = StringBuilder()
            var inQuote = false
            var quotedWhole = false
            fun flush() {
                if (sb.isNotEmpty()) out += sb.toString() to quotedWhole
                sb.clear(); quotedWhole = false
            }
            for (c in raw) {
                when {
                    c == '"' -> {
                        if (!inQuote && sb.isEmpty()) quotedWhole = true
                        inQuote = !inQuote
                        if (!inQuote && quotedWhole) flush()
                    }
                    c.isWhitespace() && !inQuote -> flush()
                    else -> sb.append(c)
                }
            }
            flush()
            return out
        }
    }
}

/** Small bidirectional synonym table for common game-asset vocabulary (sound words included). */
object Synonyms {
    val groups: List<Set<String>> = listOf(
        setOf("sfx", "sound", "sounds"),
        setOf("bg", "background", "backgrounds"),
        setOf("btn", "button", "buttons"),
        setOf("ui", "gui", "hud", "interface"),
        setOf("explosion", "blast", "explode"),
        setOf("char", "character", "characters"),
        setOf("anim", "animation", "animated"),
        setOf("music", "song", "track", "bgm"),
        setOf("icon", "icons"),
        setOf("gun", "weapon", "weapons"),
        setOf("enemy", "monster", "monsters", "enemies"),
        setOf("hit", "impact", "punch"),
        setOf("hurt", "pain", "grunt", "groan", "ouch"),
        setOf("die", "death", "dying", "dead"),
        setOf("scream", "yell", "shout"),
        setOf("whoosh", "swoosh", "swish", "whsh"),
        setOf("vox", "voice", "voices", "vo", "dialogue", "dialog", "speech"),
        setOf("footstep", "footsteps", "step", "steps"),
    )
    private val index: Map<String, Set<String>> = buildMap {
        for (g in groups) for (w in g) put(w, g - w)
    }

    fun of(term: String): Set<String> = index[term.lowercase()] ?: emptySet()
}
