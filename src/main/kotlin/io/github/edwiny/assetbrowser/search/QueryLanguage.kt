package io.github.edwiny.assetbrowser.search

import io.github.edwiny.assetbrowser.scan.Kind

/**
 * Full reference for the search query language, served to MCP clients by the `query_help` tool.
 * Keep it in step with [ParsedQuery] and [SearchService]; `QueryLanguageTest` checks that every filter key, kind,
 * `is:` flag and `license:` keyword is mentioned.
 */
object QueryLanguage {
    val REFERENCE: String = """
        |SEARCH QUERY LANGUAGE (search_assets `query`; the web UI search box uses the same language)
        |Case-insensitive. Tokens are separated by spaces, and every token narrows the results unless noted.
        |An empty query lists everything.
        |
        |FREE TEXT
        |  word            Whole-word match on the asset name, tags, description, collection name and folder path
        |                  (weighted in that order). Every word must match, but if no asset has all of them, any one of them
        |                  is enough and the result says so. Punctuation splits words (ui_button = ui button).
        |                  The last word also matches as a prefix (expl -> explosion) unless the query ends with a space.
        |  "exact phrase"  The words next to each other, in this order.
        |  -word           Exclude assets containing the word; -"two words" excludes a phrase. Works on its own too.
        |  Synonyms are searched automatically: ${Synonyms.groups.joinToString("; ") { it.joinToString("/") }}.
        |  A key:value token with an unknown key (foo:bar) is searched as the plain words foo bar, and a note says so.
        |
        |FILTERS  key:value. Quote values containing spaces: collection:"Sci-Fi Pack"
        |  kind:K          Asset kind: ${Kind.entries.joinToString(", ") { it.id }}, all.
        |                  Without kind:, ${SearchService.NON_MEDIA.joinToString("/")} are left out; kind:all includes them.
        |                  Overrides the search_assets `kinds` argument.
        |  ext:E           Has a file with this extension (ext:ogg, ext:.png).
        |  category:C      Alias cat:. The asset's category (see list_tags). category:none = no category yet.
        |  tag:T           Has this tag. Tags are lowercase with '-' for spaces (tag:"pixel art" = tag:pixel-art).
        |  -tag:T          Does not have this tag.
        |  collection:N    Collection name or folder path contains N. For exactly one collection use `collection_id`.
        |  source:S        Library source whose key is S or whose name contains S.
        |  board:B         On a board whose name contains B (see list_boards). Includes hidden and non-media assets,
        |                  which are otherwise left out. To list one board in its own order use get_board.
        |  license:L       Alias lic:. The collection's license:
        |                    commercial                    commercial use allowed
        |                    noncommercial | non-commercial | nc   commercial use not allowed
        |                    attribution | credit | by     attribution required
        |                    free | no-attribution        commercial use allowed and no attribution required
        |                    custom                        a custom (non-SPDX) license
        |                    unknown | none               no license found
        |                    review                        needs human review (includes AI suggestions)
        |                    confirmed | detected | default | suggested   that license status exactly
        |                    anything else                 SPDX id contains it (license:cc0, license:cc-by-4.0, license:mit)
        |  is:F            Flags:
        |                    liked                         a human liked it
        |                    vendored                      copied into a project at least once
        |                    classified | unclassified     has / has not been given a category
        |                    untagged                      no tags apart from ones derived from folder names
        |                    pending | ai-pending          AI classification waiting for human review
        |                    hidden                        only hidden assets (hidden assets are otherwise never returned)
        |
        |  Commas give several values: kind:image,animation.
        |  - kind, ext, category, license, collection, source, board: the values are alternatives (OR), and repeating the
        |    key adds more alternatives (kind:audio kind:font = kind:audio,font).
        |  - tag, -tag, is: every value applies (tag:ui,button = tag:ui tag:button; -tag:a,b excludes both).
        |  Only tag: can be negated. -kind:audio (or any other -key:value) is treated as an excluded word, not a filter.
        |  Unknown kind values match nothing; unknown is: flags are ignored. Both are reported in a note.
        |
        |NOTES  Problems with the query come back as "Note:" lines above the results: unknown filters, values and flags,
        |  negated filters other than -tag:, and numeric filters without a comparison. A search that matches nothing
        |  says why when it can: an exclusion that removed every match (-"Sentence" removes 120 of them), or a
        |  collection, source, board, tag, extension or category that no asset has.
        |
        |NUMERIC  field op number, with op one of < <= > >= =
        |  w | width, h | height   Pixels: w>=64, h<=32.
        |  dur | duration          Seconds, or milliseconds with ms; decimals allowed: dur<2s, dur<=1.5, dur>500ms.
        |  frames                  Animation frame count: frames>4.
        |  Assets that lack the value (dur on an image, w on a sound) never match.
        |
        |SORT  (search_assets `sort`)
        |  relevance (default: text match, boosted by human likes and vendoring), likes, name, newest,
        |  duration (shortest first), collection (grouped by collection and folder).
        |  get_board lists a board in the order its assets were added, unless the query has free text.
        |
        |EXAMPLES
        |  explosion kind:audio dur<2s
        |  kind:image,animation tag:ui -tag:pixel license:free
        |  "health bar" collection:"fantasy ui" w>=64
        |  kind:all is:unclassified collection:viking
        |  board:"raiders" kind:audio
        |  license:unknown
        |  coin kind:animation frames>=6 ext:png
    """.trimMargin()
}
