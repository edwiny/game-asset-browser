package io.github.edwiny.assetbrowser.web

import io.github.edwiny.assetbrowser.license.LicenseCatalog
import io.github.edwiny.assetbrowser.license.LicenseInput
import io.github.edwiny.assetbrowser.license.LicenseService
import io.github.edwiny.assetbrowser.mcp.AssetMcp
import io.github.edwiny.assetbrowser.media.Thumbnailer
import io.github.edwiny.assetbrowser.scan.Kinds
import io.github.edwiny.assetbrowser.scan.ScanStatus
import io.github.edwiny.assetbrowser.scan.Scanner
import io.github.edwiny.assetbrowser.search.SearchRequest
import io.github.edwiny.assetbrowser.search.SearchService
import io.github.edwiny.assetbrowser.service.AssetService
import io.github.edwiny.assetbrowser.service.BoardService
import io.github.edwiny.assetbrowser.service.Categories
import io.github.edwiny.assetbrowser.service.TagService
import io.github.edwiny.assetbrowser.service.VendorRequest
import io.github.edwiny.assetbrowser.service.VendorService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receive
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import kotlin.io.path.exists

@Serializable
data class LikeRequest(val delta: Int = 1, val query: String? = null)

@Serializable
data class ReviewCounts(val aiPending: Int, val unclassified: Int, val licenses: Int)

@Serializable
data class StatusResponse(val scan: ScanStatus, val counts: Map<String, Int>, val roots: List<String>, val review: ReviewCounts)

@Serializable
data class ErrorResponse(val error: String)

@Serializable
data class TagEdit(val add: List<String> = emptyList(), val remove: List<String> = emptyList())

@Serializable
data class BulkTagEdit(val ids: List<Long>, val add: List<String> = emptyList(), val remove: List<String> = emptyList())

@Serializable
data class ReviewRequest(val accept: Boolean, val ids: List<Long> = emptyList())

@Serializable
data class RenameRequest(val name: String? = null)

@Serializable
data class CountResponse(val count: Int)

@Serializable
data class BoardCreate(val name: String, val description: String? = null, val ids: List<Long> = emptyList())

@Serializable
data class BoardUpdate(val name: String? = null, val description: String? = null)

@Serializable
data class BoardItems(val ids: List<Long>, val note: String? = null)

class Services(
    val assets: AssetService,
    val search: SearchService,
    val vendor: VendorService,
    val thumbs: Thumbnailer,
    val scanner: Scanner?,
    val tags: TagService,
    val licenses: LicenseService,
    val boards: BoardService,
    val roots: List<String>,
)

/**
 * Rejects requests whose Host isn't this machine (DNS-rebinding protection) and cross-origin
 * state-changing requests. Only the UI (same origin) and the Vite dev server may call the API.
 */
fun localOnlyGuard(port: Int) = createApplicationPlugin("LocalOnlyGuard") {
    val hosts = setOf("127.0.0.1:$port", "localhost:$port", "[::1]:$port", "127.0.0.1", "localhost")
    val origins = setOf("http://127.0.0.1:$port", "http://localhost:$port", "http://localhost:5173", "http://127.0.0.1:5173")
    onCall { call ->
        val host = call.request.headers[HttpHeaders.Host]
        val origin = call.request.headers[HttpHeaders.Origin]
        val forbidden = (host != null && host !in hosts) ||
            (call.request.httpMethod != HttpMethod.Get && call.request.httpMethod != HttpMethod.Head && origin != null && origin !in origins)
        if (forbidden) call.respond(HttpStatusCode.Forbidden, ErrorResponse("forbidden"))
    }
}

/** Distinguishes an absent field from an explicit null in a PATCH body. */
private fun JsonObject.optionalString(key: String): TagService.Optional<String?>? =
    if (!containsKey(key)) null else TagService.Optional(get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull)

fun Application.module(services: Services, port: Int) {
    val log = LoggerFactory.getLogger("web")
    install(localOnlyGuard(port))
    // Installs ContentNegotiation with McpJson (explicitNulls=false, encodeDefaults=true), used for the REST API too.
    mcpStreamableHttp("/mcp") { AssetMcp(services).create() }
    install(PartialContent)
    install(AutoHeadResponse)
    install(StatusPages) {
        exception<IllegalArgumentException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.message ?: "bad request")) }
        exception<Throwable> { call, e ->
            log.error("Unhandled error for {}", call.request.uri, e)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse(e.message ?: e.toString()))
        }
    }

    routing {
        route("/api") {
            get("/status") {
                val review = ReviewCounts(services.tags.pendingCount(), services.tags.unclassifiedCount(), services.licenses.reviewCount())
                call.respond(StatusResponse(services.scanner?.status ?: ScanStatus(), services.assets.counts(), services.roots, review))
            }
            post("/scan") {
                val scanner = services.scanner ?: return@post call.respond(HttpStatusCode.Conflict, ErrorResponse("scanning disabled"))
                val started = scanner.scanAsync()
                call.respond(if (started) HttpStatusCode.Accepted else HttpStatusCode.Conflict, scanner.status)
            }
            get("/sources") { call.respond(services.assets.sources()) }
            get("/search") {
                val p = call.request.queryParameters
                val req = SearchRequest(
                    q = p["q"] ?: "",
                    kinds = p["kinds"]?.split(',')?.filter { it.isNotBlank() } ?: emptyList(),
                    collectionId = p["collection"]?.toLongOrNull(),
                    boardId = p["board"]?.toLongOrNull(),
                    sort = p["sort"] ?: "relevance",
                    limit = p["limit"]?.toIntOrNull() ?: 100,
                    offset = p["offset"]?.toIntOrNull() ?: 0,
                    facets = p["facets"] == "1" || p["facets"] == "true",
                )
                call.respond(services.search.search(req))
            }

            // ---- assets ----
            get("/assets/{id}") {
                val detail = call.idParam()?.let(services.assets::detail)
                if (detail == null) call.respond(HttpStatusCode.NotFound, ErrorResponse("asset not found")) else call.respond(detail)
            }
            patch("/assets/{id}") {
                val id = call.idParam() ?: return@patch call.badId()
                val body = call.receive<JsonObject>()
                services.tags.updateFields(
                    listOf(id), body.optionalString("category"), body.optionalString("description"),
                    body["hidden"]?.jsonPrimitive?.booleanOrNull,
                )
                call.respondDetail(services, id)
            }
            post("/assets/{id}/tags") {
                val id = call.idParam() ?: return@post call.badId()
                val body = call.receive<TagEdit>()
                services.tags.editTags(listOf(id), body.add, body.remove)
                call.respondDetail(services, id)
            }
            post("/assets/{id}/review") {
                val id = call.idParam() ?: return@post call.badId()
                services.tags.review(listOf(id), call.receive<ReviewRequest>().accept)
                call.respondDetail(services, id)
            }
            get("/assets/{id}/thumb") {
                val fileId = call.idParam()?.let(services.assets::preferredFileId)
                call.respondThumb(services, fileId, call.request.queryParameters["size"]?.toIntOrNull() ?: 256)
            }
            post("/assets/{id}/likes") {
                val id = call.idParam() ?: return@post call.badId()
                val body = call.receive<LikeRequest>()
                val result = services.assets.like(id, body.delta, body.query)
                if (result == null) call.respond(HttpStatusCode.NotFound, ErrorResponse("asset not found")) else call.respond(result)
            }

            // ---- bulk edits (basket) ----
            post("/bulk/tags") {
                val body = call.receive<BulkTagEdit>()
                call.respond(CountResponse(services.tags.editTags(body.ids.take(5000), body.add, body.remove)))
            }
            post("/bulk/update") {
                val body = call.receive<JsonObject>()
                val ids = body["ids"]?.let { e -> (e as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content.toLong() } }.orEmpty()
                val n = services.tags.updateFields(ids.take(5000), body.optionalString("category"), null, body["hidden"]?.jsonPrimitive?.booleanOrNull)
                call.respond(CountResponse(n))
            }
            post("/bulk/review") {
                val body = call.receive<ReviewRequest>()
                call.respond(CountResponse(services.tags.review(body.ids.take(5000), body.accept)))
            }
            get("/tags") {
                val p = call.request.queryParameters
                call.respond(services.tags.list(p["prefix"], p["limit"]?.toIntOrNull() ?: 50))
            }
            get("/categories") { call.respond(Categories.all) }

            // ---- boards ----
            get("/boards") { call.respond(services.boards.list()) }
            post("/boards") {
                val body = call.receive<BoardCreate>()
                val board = services.boards.create(body.name, body.description)
                if (body.ids.isNotEmpty()) services.boards.add(board.id, body.ids.take(5000))
                call.respond(HttpStatusCode.Created, services.boards.get(board.id)!!)
            }
            get("/boards/{id}") {
                val d = call.idParam()?.let(services.boards::detail)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("board not found"))
                call.respond(d)
            }
            patch("/boards/{id}") {
                val id = call.idParam() ?: return@patch call.badId()
                val body = call.receive<BoardUpdate>()
                val b = services.boards.update(id, body.name, body.description)
                    ?: return@patch call.respond(HttpStatusCode.NotFound, ErrorResponse("board not found"))
                call.respond(b)
            }
            delete("/boards/{id}") {
                val id = call.idParam() ?: return@delete call.badId()
                if (services.boards.delete(id)) call.respond(HttpStatusCode.NoContent)
                else call.respond(HttpStatusCode.NotFound, ErrorResponse("board not found"))
            }
            post("/boards/{id}/items") {
                val id = call.idParam() ?: return@post call.badId()
                val body = call.receive<BoardItems>()
                val r = services.boards.add(id, body.ids.take(5000), body.note)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorResponse("board not found"))
                call.respond(r)
            }
            post("/boards/{id}/items/remove") {
                val id = call.idParam() ?: return@post call.badId()
                val n = services.boards.remove(id, call.receive<BoardItems>().ids.take(5000))
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorResponse("board not found"))
                call.respond(CountResponse(n))
            }
            get("/assets/{id}/boards") {
                val id = call.idParam() ?: return@get call.badId()
                call.respond(services.boards.boardsFor(id))
            }

            // ---- collections & licenses ----
            get("/collections/{id}") {
                val c = call.idParam()?.let(services.assets::collection)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("collection not found"))
                call.respond(c)
            }
            patch("/collections/{id}") {
                val id = call.idParam() ?: return@patch call.badId()
                val c = services.assets.renameCollection(id, call.receive<RenameRequest>().name)
                    ?: return@patch call.respond(HttpStatusCode.NotFound, ErrorResponse("collection not found"))
                call.respond(c)
            }
            route("/collections/{id}/license") {
                get { call.respondLicense(services.licenses.forCollection(call.idParam() ?: -1)) }
                put {
                    val id = call.idParam() ?: return@put call.badId()
                    val input = call.receive<LicenseInput>()
                    require(input.spdx.isNotBlank()) { "spdx is required" }
                    call.respondLicense(services.licenses.setHuman(id, input))
                }
                delete { call.respondLicense(services.licenses.clearHuman(call.idParam() ?: -1)) }
                post("/confirm") { call.respondLicense(services.licenses.confirm(call.idParam() ?: -1)) }
                get("/text") {
                    val (file, text) = services.licenses.licenseText(call.idParam() ?: -1)
                        ?: return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("no license file"))
                    call.response.header("X-License-File", file.replace(Regex("[^\\x20-\\x7e]"), "?"))
                    call.respondText(text, ContentType.Text.Plain.withParameter("charset", "utf-8"))
                }
            }
            get("/licenses/catalog") { call.respond(LicenseCatalog.known) }
            get("/review/licenses") { call.respond(services.licenses.reviewQueue()) }

            // ---- files ----
            get("/files/{id}/raw") {
                val f = call.idParam()?.let(services.assets::resolveFile)
                if (f == null || !f.path.exists()) return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("file not found"))
                call.response.header(HttpHeaders.CacheControl, "private, max-age=3600")
                if (f.ext == "svg") call.response.header("Content-Security-Policy", "script-src 'none'")
                call.respond(LocalPathContent(f.path, ContentType.parse(Kinds.mimeType(f.ext))))
            }
            get("/files/{id}/thumb") {
                call.respondThumb(services, call.idParam(), call.request.queryParameters["size"]?.toIntOrNull() ?: 256)
            }
            get("/files/{id}/preview") {
                val f = call.idParam()?.let(services.assets::resolveFile)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("file not found"))
                call.respondMedia(services.thumbs.preview(f))
            }
            post("/files/{id}/reveal") {
                val f = call.idParam()?.let(services.assets::resolveFile)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorResponse("file not found"))
                ProcessBuilder("explorer.exe", "/select,${f.path}").start()
                call.respond(HttpStatusCode.NoContent)
            }
            post("/vendor/snippet") {
                call.respond(services.vendor.snippet(call.receive<VendorRequest>()))
            }
        }
        staticResources("/", "static") {
            default("index.html")
        }
    }
}

private fun ApplicationCall.idParam(): Long? = parameters["id"]?.toLongOrNull()

private suspend fun ApplicationCall.badId() = respond(HttpStatusCode.BadRequest, ErrorResponse("bad id"))

private suspend fun ApplicationCall.respondDetail(services: Services, id: Long) {
    val detail = services.assets.detail(id)
    if (detail == null) respond(HttpStatusCode.NotFound, ErrorResponse("asset not found")) else respond(detail)
}

private suspend fun ApplicationCall.respondLicense(license: io.github.edwiny.assetbrowser.license.CollectionLicense?) {
    if (license == null) respond(HttpStatusCode.NotFound, ErrorResponse("collection not found")) else respond(license)
}

private suspend fun ApplicationCall.respondThumb(services: Services, fileId: Long?, size: Int) {
    val f = fileId?.let(services.assets::resolveFile)
    if (f == null || !f.path.exists()) return respond(HttpStatusCode.NotFound, ErrorResponse("file not found"))
    respondMedia(services.thumbs.thumbnail(f, size.coerceIn(32, 1024)))
}

private suspend fun ApplicationCall.respondMedia(result: Thumbnailer.Result) {
    response.header(HttpHeaders.CacheControl, "private, max-age=86400")
    when (result) {
        is Thumbnailer.Result.Original -> {
            if (result.contentType.startsWith("image/svg")) response.header("Content-Security-Policy", "script-src 'none'")
            respond(LocalPathContent(result.path, ContentType.parse(result.contentType)))
        }
        is Thumbnailer.Result.Cached -> respond(LocalPathContent(result.path, ContentType.Image.PNG))
        Thumbnailer.Result.Unsupported -> respondText("no preview", status = HttpStatusCode.UnsupportedMediaType)
    }
}
