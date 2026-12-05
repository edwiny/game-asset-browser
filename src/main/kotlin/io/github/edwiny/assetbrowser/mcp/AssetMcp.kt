package io.github.edwiny.assetbrowser.mcp

import io.github.edwiny.assetbrowser.license.LicenseCatalog
import io.github.edwiny.assetbrowser.license.LicenseFlags
import io.github.edwiny.assetbrowser.license.LicenseInput
import io.github.edwiny.assetbrowser.media.PreviewRenderer
import io.github.edwiny.assetbrowser.search.QueryLanguage
import io.github.edwiny.assetbrowser.search.SearchRequest
import io.github.edwiny.assetbrowser.service.BoardInfo
import io.github.edwiny.assetbrowser.service.BoardService
import io.github.edwiny.assetbrowser.service.Categories
import io.github.edwiny.assetbrowser.service.ClassifyItem
import io.github.edwiny.assetbrowser.service.AudioConvert
import io.github.edwiny.assetbrowser.service.VendorRequest
import io.github.edwiny.assetbrowser.web.Services
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ContentBlock
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptResult
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.PromptArgument
import io.modelcontextprotocol.kotlin.sdk.types.PromptMessage
import io.modelcontextprotocol.kotlin.sdk.types.Role
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory
import java.util.Base64

/**
 * MCP interface. Same services as the web UI, with a few deliberate limits:
 * AI clients can't like assets (likes are a human ranking signal), can't confirm licenses (only suggest),
 * and their classifications land as `ai` suggestions that never override human edits.
 */
class AssetMcp(private val services: Services, private val allowRescan: Boolean = true) {
    private val log = LoggerFactory.getLogger(AssetMcp::class.java)
    private val previews = PreviewRenderer(services.assets, services.thumbs)

    companion object {
        const val INSTRUCTIONS = """Local game asset library (images, sprite animations, sounds, music, fonts, UI kits).
Typical flows:
- Find assets: search_assets (query language: free text plus filters such as kind:audio, kind:image,animation, tag:ui,
  -tag:pixel, category:sfx, license:commercial, license:unknown, collection:"name", source:key, ext:png, w>=64, dur<2s,
  frames>4, is:unclassified, is:liked). Results are ranked by relevance and human likes. query_help returns the full
  query language (every filter, flag and license keyword, and how values combine); read it before writing anything
  beyond simple queries.
- Look before choosing: get_asset returns details plus a preview image (thumbnail, animation contact sheet, audio
  waveform or font specimen). preview_assets shows up to 24 assets in one labelled grid.
- Check the license before vendoring: every asset reports its collection license; read_license shows the full text.
- Put an asset in a game project: vendor_assets copies files into a project folder (absolute project_dir) and appends a
  credits line to ASSETS.md; get_vendor_snippet returns a PowerShell snippet instead. Surface any license warnings.
- Classify: next_unclassified (or the classify_collection prompt) → look at previews → classify_assets with a category
  from list_tags plus short lowercase tags. Your classifications are suggestions a human reviews; human edits always win.
- Licenses: if a collection's license is unknown or under review, read its license file and suggest_license.
- Boards are named asset lists the user curates (list_boards, get_board, create_board, add_to_board, ...). Shortlist
  candidates on one; vendor tools accept a board. Rename, delete or remove others' picks only when asked.
You cannot add likes or confirm licenses; those are human decisions."""

        private fun schema(required: List<String> = emptyList(), block: JsonObjectBuilder.() -> Unit) =
            ToolSchema(properties = buildJsonObject(block), required = required.ifEmpty { null })

        private fun JsonObjectBuilder.prop(name: String, type: String, description: String, extra: JsonObjectBuilder.() -> Unit = {}) =
            putJsonObject(name) { put("type", type); put("description", description); extra() }

        private fun JsonObjectBuilder.longArray(name: String, description: String) =
            prop(name, "array", description) { putJsonObject("items") { put("type", "integer") } }

        private fun JsonObjectBuilder.stringArray(name: String, description: String) =
            prop(name, "array", description) { putJsonObject("items") { put("type", "string") } }

        private fun JsonObject?.str(k: String) = this?.get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
        private fun JsonObject?.long(k: String) = this?.get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
        private fun JsonObject?.int(k: String) = long(k)?.toInt()
        private fun JsonObject?.bool(k: String) = this?.get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull
        private fun JsonObject?.double(k: String) = this?.get(k)?.takeIf { it !is JsonNull }?.jsonPrimitive?.doubleOrNull
        private fun JsonObject?.longs(k: String): List<Long> = (this?.get(k) as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toLongOrNull() }
        }
        private fun JsonObject?.strings(k: String): List<String> = when (val v = this?.get(k)) {
            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> v.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            else -> emptyList()
        }

        private inline fun <reified T> json(value: T): String = McpJson.encodeToString(serializer<T>(), value)
        private fun text(s: String) = TextContent(text = s)
        private fun error(msg: String) = CallToolResult(content = listOf(text(msg)), isError = true)
        private fun ok(vararg content: ContentBlock) = CallToolResult(content = content.toList())
    }

    private fun image(p: io.github.edwiny.assetbrowser.media.PreviewImage) = ImageContent(data = Base64.getEncoder().encodeToString(p.bytes), mimeType = p.mimeType)

    /** Wraps a handler so exceptions become tool errors instead of protocol errors. */
    private fun guarded(name: String, block: (JsonObject?) -> CallToolResult): suspend io.modelcontextprotocol.kotlin.sdk.server.ClientConnection.(io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest) -> CallToolResult =
        { req ->
            try {
                block(req.arguments)
            } catch (e: IllegalArgumentException) {
                error(e.message ?: "invalid arguments")
            } catch (e: Exception) {
                log.warn("MCP tool {} failed", name, e)
                error("$name failed: ${e.message ?: e.toString()}")
            }
        }

    fun create(): Server {
        val server = Server(
            Implementation(name = "game-asset-browser", version = "0.2.0", title = "Game Asset Browser"),
            ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false), prompts = ServerCapabilities.Prompts(listChanged = false))),
            INSTRUCTIONS,
        )
        val readOnly = ToolAnnotations(readOnlyHint = true, openWorldHint = false)

        server.addTool(
            name = "search_assets",
            description = "Search the asset library. Returns ranked assets, one line each (id | name | kind, format, size/length | " +
                "collection | tags), with each collection and its license listed once. " +
                "Takes a query language of free text plus filters (e.g. 'explosion kind:audio dur<2s', 'tag:ui license:commercial'); " +
                "call query_help for the full syntax.",
            inputSchema = schema(listOf("query")) {
                prop("query", "string", "Free text and filters (see query_help); empty string lists everything")
                stringArray("kinds", "Optional kinds: image, animation, audio, font, vector, source, model, doc, archive, other, all. Ignored when the query has kind:")
                prop("collection_id", "integer", "Restrict to one collection")
                prop("sort", "string", "relevance (default), likes, name, newest, duration, collection")
                prop("limit", "integer", "Max results (default 20, max 50)")
                prop("offset", "integer", "Paging offset")
            },
            toolAnnotations = readOnly,
            handler = guarded("search_assets") { args ->
                val res = services.search.search(
                    SearchRequest(
                        q = args.str("query").orEmpty(), kinds = args.strings("kinds"), collectionId = args.long("collection_id"),
                        sort = args.str("sort") ?: "relevance", limit = (args.int("limit") ?: 20).coerceIn(1, 50), offset = args.int("offset") ?: 0,
                    ),
                )
                val shown = if (res.items.isEmpty()) "none shown" else "showing ${res.offset + 1}-${res.offset + res.items.size}"
                ok(text(McpFormat.list("${res.total} matches, $shown.", res.items.map(McpFormat::row), res.warnings)))
            },
        )

        server.addTool(
            name = "query_help",
            description = "Full reference for the search_assets query language: free text, phrases and exclusions, every filter " +
                "(kind, ext, category, tag, collection, source, license, is), numeric filters, how comma-separated values combine, " +
                "sort orders and examples.",
            inputSchema = schema {},
            toolAnnotations = readOnly,
            handler = guarded("query_help") { ok(text(QueryLanguage.REFERENCE)) },
        )

        server.addTool(
            name = "get_asset",
            description = "Full details for one asset (files, variants, tags, license with warnings) plus a preview image " +
                "(thumbnail, animation contact sheet, audio waveform, or font specimen).",
            inputSchema = schema(listOf("asset_id")) {
                prop("asset_id", "integer", "Asset id")
                prop("include_preview", "boolean", "Attach a preview image (default true)")
            },
            toolAnnotations = readOnly,
            handler = guarded("get_asset") { args ->
                val id = args.long("asset_id") ?: return@guarded error("asset_id is required")
                val a = services.assets.detail(id) ?: return@guarded error("asset $id not found")
                val content = mutableListOf<ContentBlock>(text(McpFormat.detail(a)))
                if (args.bool("include_preview") != false) {
                    previews.render(a)?.let { content += text(it.caption); content += image(it) }
                        ?: run { content += text("(no preview available for this asset type)") }
                }
                CallToolResult(content = content)
            },
        )

        server.addTool(
            name = "preview_assets",
            description = "Render up to 24 assets into one labelled grid image (#id name under each tile). Efficient for comparing " +
                "candidates or classifying a batch. Audio shows as waveforms.",
            inputSchema = schema(listOf("asset_ids")) { longArray("asset_ids", "Asset ids (max 24)") },
            toolAnnotations = readOnly,
            handler = guarded("preview_assets") { args ->
                val details = args.longs("asset_ids").take(24).mapNotNull(services.assets::detail)
                if (details.isEmpty()) return@guarded error("no assets found")
                val grid = previews.grid(details) ?: return@guarded error("none of these assets can be previewed")
                ok(text(McpFormat.list("${grid.caption}; names may be cut off in the image, full names below.", details.map(McpFormat::row))), image(grid))
            },
        )

        server.addTool(
            name = "list_collections",
            description = "List collections (asset packs), largest first, with their effective license and review status.",
            inputSchema = schema {
                prop("filter", "string", "Substring of the collection name or path")
                prop("source", "string", "Source key, e.g. gmd")
                prop("limit", "integer", "Max results (default 50)")
            },
            toolAnnotations = readOnly,
            handler = guarded("list_collections") { args ->
                val rows = services.assets.collections(args.str("filter"), args.str("source"), args.int("limit") ?: 50)
                ok(text(McpFormat.collections(rows)))
            },
        )

        server.addTool(
            name = "get_collection",
            description = "One collection with its effective license, every license claim considered (store default, detected file, " +
                "AI suggestion, human decision) and restriction warnings, plus its folders with asset counts and kinds, " +
                "so you can see what a large pack holds without paging through its assets.",
            inputSchema = schema(listOf("collection_id")) {
                prop("collection_id", "integer", "Collection id")
                prop("folder_depth", "integer", "Folder levels to group by: 1 (default) lists top-level folders, 2 lists the folders inside them, up to 6")
            },
            toolAnnotations = readOnly,
            handler = guarded("get_collection") { args ->
                val id = args.long("collection_id") ?: return@guarded error("collection_id is required")
                val c = services.assets.collection(id) ?: return@guarded error("collection $id not found")
                val lic = services.licenses.forCollection(id)
                val depth = (args.int("folder_depth") ?: 1).coerceIn(1, 6)
                val folders = services.assets.folderSummary(id, depth)
                ok(text(McpFormat.collection(c, lic) + "\n" + McpFormat.folders(folders, depth)))
            },
        )

        server.addTool(
            name = "read_license",
            description = "Full text of the license file detected in a collection (txt, rtf, pdf, html).",
            inputSchema = schema(listOf("collection_id")) { prop("collection_id", "integer", "Collection id") },
            toolAnnotations = readOnly,
            handler = guarded("read_license") { args ->
                val id = args.long("collection_id") ?: return@guarded error("collection_id is required")
                val (file, body) = services.licenses.licenseText(id)
                    ?: return@guarded ok(text("No license file was found in this collection. Check get_collection for the store default."))
                ok(text("File: $file\n\n" + body.take(20_000) + if (body.length > 20_000) "\n…(truncated)" else ""))
            },
        )

        server.addTool(
            name = "list_tags",
            description = "The category vocabulary for classify_assets, the most used tags, and the known license ids.",
            inputSchema = schema { prop("prefix", "string", "Only tags starting with this") },
            toolAnnotations = readOnly,
            handler = guarded("list_tags") { args ->
                val tags = services.tags.list(args.str("prefix"), 100)
                ok(text(
                    "categories: " + Categories.all.joinToString(", ") +
                        "\ntags in use (count): " + tags.joinToString(", ") { "${it.name} (${it.count})" }.ifEmpty { "none yet" } +
                        "\nlicense ids: " + LicenseCatalog.known.joinToString(", ") { it.spdx },
                ))
            },
        )

        server.addTool(
            name = "next_unclassified",
            description = "Assets that have not been classified yet (no category), grouped by collection. Use with preview_assets and classify_assets.",
            inputSchema = schema {
                prop("collection_id", "integer", "Restrict to one collection")
                prop("kind", "string", "Restrict to one kind, e.g. image or audio")
                prop("limit", "integer", "Max results (default 24, max 50)")
            },
            toolAnnotations = readOnly,
            handler = guarded("next_unclassified") { args ->
                val q = listOfNotNull("is:unclassified", args.str("kind")?.let { "kind:$it" }).joinToString(" ")
                val res = services.search.search(
                    SearchRequest(q = q, collectionId = args.long("collection_id"), sort = "collection", limit = (args.int("limit") ?: 24).coerceIn(1, 50)),
                )
                ok(text(McpFormat.grouped("${res.total} unclassified assets match; showing ${res.items.size}.", res.items.map(McpFormat::row))))
            },
        )

        server.addTool(
            name = "classify_assets",
            description = "Record your classification for one or more assets: a category from list_tags, up to 20 short lowercase tags " +
                "(e.g. 'pixel-art', 'sci-fi', 'button', 'explosion'), and an optional one-line description. Stored as AI suggestions for " +
                "human review; fields a human already set are kept.",
            inputSchema = schema(listOf("items")) {
                prop("items", "array", "Classifications") {
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            prop("asset_id", "integer", "Asset id")
                            prop("category", "string", "One of the categories from list_tags")
                            stringArray("tags", "Short lowercase tags")
                            prop("description", "string", "One short sentence describing the asset")
                            prop("confidence", "number", "0..1")
                        }
                        putJsonArray("required") { add(JsonPrimitive("asset_id")) }
                    }
                }
            },
            toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false),
            handler = guarded("classify_assets") { args ->
                val items = (args?.get("items") as? JsonArray).orEmpty().take(200).map { e ->
                    val o = e as JsonObject
                    ClassifyItem(
                        assetId = o.long("asset_id") ?: throw IllegalArgumentException("each item needs asset_id"),
                        category = o.str("category"), tags = o.strings("tags"), description = o.str("description"), confidence = o.double("confidence"),
                    )
                }
                require(items.isNotEmpty()) { "items is empty" }
                val out = services.tags.classify(items)
                val okCount = out.count { it.ok }
                ok(text("Recorded $okCount of ${items.size} classifications (pending human review).\n" + json(out.filter { !it.ok || it.note != null })))
            },
        )

        server.addTool(
            name = "suggest_license",
            description = "Suggest the license for a collection after reading its license text (read_license) or store page. " +
                "Stored as an AI suggestion; a human confirms it. Use an SPDX id (see list_tags) or LicenseRef-custom with explicit flags.",
            inputSchema = schema(listOf("collection_id", "spdx", "rationale")) {
                prop("collection_id", "integer", "Collection id")
                prop("spdx", "string", "e.g. CC0-1.0, CC-BY-4.0, LicenseRef-GameDevMarket-Pro, LicenseRef-custom")
                prop("name", "string", "Human-readable license name (for custom licenses)")
                prop("url", "string", "License URL if known")
                prop("attribution_text", "string", "Exact credit line required, if any")
                prop("rationale", "string", "Why you think so (quote the deciding sentence)")
                prop("confidence", "number", "0..1")
                prop("flags", "object", "Override flags: commercialOk, modificationOk, attributionRequired, noRedistribution, noExtraction, noLogoUse, noNft (booleans)")
            },
            toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false),
            handler = guarded("suggest_license") { args ->
                val id = args.long("collection_id") ?: return@guarded error("collection_id is required")
                val spdx = args.str("spdx")?.trim().orEmpty()
                require(spdx.isNotEmpty()) { "spdx is required" }
                val flags = (args?.get("flags") as? JsonObject)?.let { McpJson.decodeFromJsonElement<LicenseFlags>(it) }
                val res = services.licenses.suggest(
                    id,
                    LicenseInput(spdx, args.str("name"), args.str("url"), flags, args.str("attribution_text"), args.str("rationale"), args.double("confidence")),
                    actor = "ai",
                ) ?: return@guarded error("collection $id not found")
                val note = if (res.status == "suggested") "Suggestion is now the effective license until a human confirms it."
                else "Recorded, but a ${res.effective?.origin ?: "higher-priority"} record still takes precedence (status: ${res.status})."
                ok(text(note + "\n" + json(res.effective)))
            },
        )

        server.addTool(
            name = "vendor_assets",
            description = "Copy assets into a game project folder (absolute project_dir that already exists) and append credits to " +
                "ASSETS.md there. Animations copy every frame of the chosen variant into a folder named after the asset. " +
                "Returns the files written and any license warnings, which you should relay to the user.",
            inputSchema = schema(listOf("project_dir")) {
                longArray("asset_ids", "Assets to copy")
                prop("board", "string", "Instead of asset_ids: copy every asset on this board (id or exact name)")
                prop("project_dir", "string", "Absolute path of the game project")
                prop("dest", "string", "Folder inside project_dir, e.g. 'assets/sfx' (default: project root)")
                prop("keep_structure", "boolean", "Put files under <dest>/<collection-slug>/ (default false)")
                prop("manifest", "boolean", "Append credits to the manifest file (default true)")
                prop(
                    "manifest_path", "string",
                    "Credits file, relative to project_dir (default ASSETS.md at the project root, whatever dest is). " +
                        "Its entries give paths from the project root.",
                )
                prop("variants", "object", "Optional {asset_id: file_id} to pick a specific variant")
                prop(
                    "convert", "object",
                    "Convert audio while copying, for engines that can't load the originals: {format: wav|ogg|mp3|flac, " +
                        "sample_rate: e.g. 44100, channels: 1|2, bit_depth: 16|24|32 (wav, flac; default 16), quality: ogg -1..10 " +
                        "(default 5) or mp3 0..9 (default 2)}. Needs ffmpeg. Other assets are copied as they are.",
                )
            },
            toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false),
            handler = guarded("vendor_assets") { args ->
                val dir = args.str("project_dir") ?: return@guarded error("project_dir is required")
                val res = services.vendor.copyInto(
                    dir, vendorRequest(args, record = true).copy(convert = convertArg(args), manifestPath = args.str("manifest_path")),
                )
                ok(text(json(res)))
            },
        )

        server.addTool(
            name = "get_vendor_snippet",
            description = "A PowerShell snippet that copies the assets into the current directory when run from a project folder. " +
                "Use when the user wants to run the copy themselves.",
            inputSchema = schema {
                longArray("asset_ids", "Assets to copy")
                prop("board", "string", "Instead of asset_ids: every asset on this board (id or exact name)")
                prop("dest", "string", "Destination folder relative to where the snippet runs (default '.')")
                prop("keep_structure", "boolean", "Put files under <dest>/<collection-slug>/")
                prop("manifest", "boolean", "Append to ASSETS.md (default true)")
            },
            toolAnnotations = readOnly,
            handler = guarded("get_vendor_snippet") { args ->
                val s = services.vendor.snippet(vendorRequest(args, record = false))
                ok(text("```powershell\n${s.script}```" + if (s.warnings.isNotEmpty()) "\nLicense notes:\n" + s.warnings.joinToString("\n") { "- $it" } else ""))
            },
        )

        // ---- boards ----
        val boardWrite = ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false)

        server.addTool(
            name = "list_boards",
            description = "List the boards (named lists of assets the user curates), with asset counts and descriptions.",
            inputSchema = schema {},
            toolAnnotations = readOnly,
            handler = guarded("list_boards") { _ -> ok(text(McpFormat.boards(services.boards.list()))) },
        )

        server.addTool(
            name = "get_board",
            description = "The assets on a board, in the order they were added (one line each, like search_assets), plus any notes. " +
                "An optional query narrows or re-ranks them with the search query language.",
            inputSchema = schema(listOf("board")) {
                prop("board", "string", "Board id or exact name (see list_boards)")
                prop("query", "string", "Optional search query applied within the board, e.g. 'kind:audio'")
                prop("limit", "integer", "Max results (default 50, max 200)")
                prop("offset", "integer", "Paging offset")
            },
            toolAnnotations = readOnly,
            handler = guarded("get_board") { args ->
                val b = board(args)
                val res = services.search.search(
                    SearchRequest(
                        q = args.str("query").orEmpty(), boardId = b.id, sort = "relevance",
                        limit = (args.int("limit") ?: 50).coerceIn(1, 200), offset = args.int("offset") ?: 0,
                    ),
                )
                val shown = if (res.items.isEmpty()) "none shown" else "showing ${res.offset + 1}-${res.offset + res.items.size}"
                val notes = services.boards.notes(b.id).filterKeys { id -> res.items.any { it.id == id } }
                ok(text(
                    McpFormat.boardHeader(b) + "\n" + McpFormat.list("${res.total} matches, $shown.", res.items.map(McpFormat::row), res.warnings) +
                        if (notes.isEmpty()) "" else "\nNotes:\n" + notes.entries.joinToString("\n") { (id, n) -> "  $id: $n" },
                ))
            },
        )

        server.addTool(
            name = "create_board",
            description = "Create a board, optionally with assets on it. Use a name the user will recognise, e.g. 'Raiders - jump sfx candidates'.",
            inputSchema = schema(listOf("name")) {
                prop("name", "string", "Board name (unique, up to ${BoardService.MAX_NAME} characters)")
                prop("description", "string", "What the board is for")
                longArray("asset_ids", "Assets to put on it")
                prop("note", "string", "Optional note stored on each of those assets' board entries")
            },
            toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false),
            handler = guarded("create_board") { args ->
                val name = args.str("name") ?: return@guarded error("name is required")
                val b = services.boards.create(name, args.str("description"), actor = "ai")
                val ids = args.longs("asset_ids")
                val added = if (ids.isEmpty()) null else services.boards.add(b.id, ids.take(500), args.str("note"), actor = "ai")
                ok(text(
                    "Created " + McpFormat.boardHeader(services.boards.get(b.id)!!) +
                        (added?.notFound?.takeIf { it.isNotEmpty() }?.let { "\nNot found (skipped): ${it.joinToString(", ")}" } ?: ""),
                ))
            },
        )

        server.addTool(
            name = "add_to_board",
            description = "Add assets to the end of a board. Assets already on it keep their place; a note replaces theirs.",
            inputSchema = schema(listOf("board", "asset_ids")) {
                prop("board", "string", "Board id or exact name")
                longArray("asset_ids", "Assets to add")
                prop("note", "string", "Optional short note, e.g. why these were picked")
            },
            toolAnnotations = boardWrite,
            handler = guarded("add_to_board") { args ->
                val b = board(args)
                val ids = args.longs("asset_ids")
                require(ids.isNotEmpty()) { "asset_ids is required" }
                val r = services.boards.add(b.id, ids.take(500), args.str("note"), actor = "ai")!!
                ok(text(
                    "Added ${r.added} to \"${b.name}\"" + (if (r.alreadyOnBoard > 0) "; ${r.alreadyOnBoard} already on it" else "") +
                        (if (r.notFound.isNotEmpty()) "; not found: ${r.notFound.joinToString(", ")}" else "") +
                        ". The board now has ${services.boards.get(b.id)!!.itemCount} assets.",
                ))
            },
        )

        server.addTool(
            name = "remove_from_board",
            description = "Remove assets from a board (the assets stay in the library). Only remove assets the user didn't add when asked to.",
            inputSchema = schema(listOf("board", "asset_ids")) {
                prop("board", "string", "Board id or exact name")
                longArray("asset_ids", "Assets to remove")
            },
            toolAnnotations = boardWrite,
            handler = guarded("remove_from_board") { args ->
                val b = board(args)
                val n = services.boards.remove(b.id, args.longs("asset_ids"))!!
                ok(text("Removed $n from \"${b.name}\"; ${services.boards.get(b.id)!!.itemCount} assets left."))
            },
        )

        server.addTool(
            name = "update_board",
            description = "Rename a board or change its description. Only when the user asks.",
            inputSchema = schema(listOf("board")) {
                prop("board", "string", "Board id or exact name")
                prop("name", "string", "New name")
                prop("description", "string", "New description (empty string clears it)")
            },
            toolAnnotations = boardWrite,
            handler = guarded("update_board") { args ->
                val b = board(args)
                val updated = services.boards.update(b.id, args.str("name"), args.str("description"))!!
                ok(text("Updated. " + McpFormat.boardHeader(updated)))
            },
        )

        server.addTool(
            name = "delete_board",
            description = "Delete a board. The assets stay in the library; only the list is lost, and it can't be undone. " +
                "Only when the user explicitly asks for this board to be deleted.",
            inputSchema = schema(listOf("board")) { prop("board", "string", "Board id or exact name") },
            toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = true, openWorldHint = false),
            handler = guarded("delete_board") { args ->
                val b = board(args)
                services.boards.delete(b.id)
                ok(text("Deleted board \"${b.name}\" (${b.itemCount} assets were on it)."))
            },
        )

        server.addTool(
            name = "scan_status",
            description = "Library scan status and asset counts by kind.",
            inputSchema = schema {},
            toolAnnotations = readOnly,
            handler = guarded("scan_status") { _ ->
                ok(text(json(buildJsonObject {
                    put("scan", McpJson.encodeToJsonElement(serializer(), services.scanner?.status ?: io.github.edwiny.assetbrowser.scan.ScanStatus()))
                    putJsonObject("counts") { services.assets.counts().forEach { (k, v) -> put(k, v) } }
                    putJsonArray("roots") { services.roots.forEach { add(JsonPrimitive(it)) } }
                })))
            },
        )

        if (allowRescan && services.scanner != null) {
            server.addTool(
                name = "rescan",
                description = "Start an incremental rescan of the library folders (use after the user adds new asset packs).",
                inputSchema = schema {},
                toolAnnotations = ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false),
                handler = guarded("rescan") { _ ->
                    val started = services.scanner.scanAsync()
                    ok(text(if (started) "Scan started; check scan_status." else "A scan is already running."))
                },
            )
        }

        server.addPrompt(
            name = "classify_collection",
            description = "Classify every unclassified asset in one collection, looking at previews in batches.",
            arguments = listOf(PromptArgument(name = "collection_id", description = "Collection id (see list_collections)", required = true)),
        ) { req ->
            val id = req.arguments?.get("collection_id")?.toLongOrNull()
            val c = id?.let(services.assets::collection)
            val subject = if (c != null) "the collection \"${c.name}\" (id ${c.id}, ${c.assetCount} assets)" else "collection ${req.arguments?.get("collection_id")}"
            GetPromptResult(
                description = "Classify $subject",
                messages = listOf(
                    PromptMessage(
                        role = Role.User,
                        content = text(
                            """Please classify the unclassified assets in $subject.
1. Call list_tags to get the category vocabulary and the tags already in use (reuse existing tags where they fit).
2. Call next_unclassified with collection_id=${c?.id ?: "<id>"} and limit 24.
3. Call preview_assets with those ids and look at the grid (audio shows as waveforms; use names and durations too).
4. Call classify_assets with, for each asset: a category, 2-6 short lowercase tags (style, subject, mood, e.g. pixel-art,
   sci-fi, fantasy, button, explosion, footstep, loop), and a one-line description. Use confidence < 0.6 when unsure.
5. Repeat from step 2 until nothing is left, then summarise what the collection contains.
Don't invent details you can't see; a human will review your suggestions.""",
                        ),
                    ),
                ),
            )
        }
        return server
    }

    /** The `convert` argument of vendor_assets, or null when absent. */
    private fun convertArg(args: JsonObject?): AudioConvert? {
        val o = args?.get("convert") as? JsonObject ?: return null
        return AudioConvert(
            format = o.str("format") ?: "wav", sampleRate = o.int("sample_rate"), channels = o.int("channels"),
            bitDepth = o.int("bit_depth"), quality = o.double("quality"),
        )
    }

    /** The board named by the `board` argument: an id or an exact (case-insensitive) name. */
    private fun board(args: JsonObject?): BoardInfo {
        val ref = args.str("board")?.trim()?.ifEmpty { null } ?: throw IllegalArgumentException("board is required (an id or exact name; see list_boards)")
        return services.boards.resolve(ref) ?: throw IllegalArgumentException("no board \"$ref\"; see list_boards")
    }

    private fun vendorRequest(args: JsonObject?, record: Boolean): VendorRequest {
        val ids = args.longs("asset_ids").ifEmpty {
            if (args.str("board") != null) services.boards.detail(board(args).id)!!.assetIds else emptyList()
        }
        require(ids.isNotEmpty()) { "asset_ids (or a non-empty board) is required" }
        val variants = (args?.get("variants") as? JsonObject)?.mapNotNull { (k, v) ->
            val a = k.toLongOrNull(); val f = (v as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
            if (a != null && f != null) a to f else null
        }?.toMap().orEmpty()
        return VendorRequest(
            assetIds = ids.take(200), variants = variants, dest = args.str("dest").orEmpty(),
            keepStructure = args.bool("keep_structure") ?: false, manifest = args.bool("manifest") ?: true, record = record,
        )
    }
}
