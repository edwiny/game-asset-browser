package io.github.edwiny.assetbrowser.mcp

import io.github.edwiny.assetbrowser.license.CollectionLicense
import io.github.edwiny.assetbrowser.license.LicenseRecord
import io.github.edwiny.assetbrowser.search.AssetSummary
import io.github.edwiny.assetbrowser.service.AssetDetail
import io.github.edwiny.assetbrowser.service.BoardInfo
import io.github.edwiny.assetbrowser.service.CollectionInfo
import io.github.edwiny.assetbrowser.service.FileInfo
import io.github.edwiny.assetbrowser.service.FolderSummary
import java.util.Locale

/**
 * Compact plain-text renderings of MCP results. JSON repeats every key on every row and the collection/license
 * on every asset, which made listings cost several times more context than the preview images. These formats
 * list each collection once (as `c<id>`), put one asset per line and leave out defaults.
 */
internal object McpFormat {
    data class Row(
        val id: Long, val name: String, val kind: String, val ext: String?, val collectionId: Long, val collection: String,
        val source: String, val license: String?, val licenseStatus: String?, val context: String = "",
        val category: String? = null, val tags: List<String> = emptyList(), val likes: Int = 0,
        val width: Int? = null, val height: Int? = null, val durationMs: Long? = null, val frames: Int = 1,
        val variants: Int = 1, val aiPending: Boolean = false,
    )

    fun row(s: AssetSummary) = Row(
        s.id, s.name, s.kind, s.ext, s.collectionId, s.collection, s.source, s.license, s.licenseStatus, s.context,
        s.category, s.tags, s.likes, s.width, s.height, s.durationMs, s.frameCount, s.variantCount, s.aiPending,
    )

    fun row(a: AssetDetail) = Row(
        a.id, a.name, a.kind, preferred(a)?.ext, a.collectionId, a.collection, a.source, a.license?.spdx, a.licenseStatus,
        a.context, a.category, a.tags.map { it.name }, a.likes, a.width, a.height, a.durationMs, a.frameCount,
        a.files.count { it.role == "variant" }, a.aiPending,
    )

    /** Ranked results: collections (with license) once, then one line per asset in the given order. */
    fun list(header: String, rows: List<Row>, notes: List<String> = emptyList()): String = buildString {
        appendLine(header)
        notes.forEach { appendLine("Note: $it") }
        if (rows.isEmpty()) return@buildString
        appendLine("Collections:")
        rows.distinctBy { it.collectionId }.forEach { appendLine("  " + collectionLine(it)) }
        appendLine("Assets (id | name | kind format size/length extras | collection | tags):")
        rows.forEach { appendLine("  " + line(it, withCollection = true)) }
    }.trimEnd()

    /** Grouped by collection, then folder, keeping the given order (classification batches are sorted that way). */
    fun grouped(header: String, rows: List<Row>): String = buildString {
        appendLine(header)
        if (rows.isEmpty()) return@buildString
        appendLine("Assets (id | name | kind format size/length extras | tags), by collection and folder:")
        var collection: Long? = null
        var folder: String? = null
        for (r in rows) {
            if (r.collectionId != collection) { appendLine(collectionLine(r)); collection = r.collectionId; folder = null }
            if (r.context != folder) { appendLine("  folder: " + r.context.ifEmpty { "(top level)" }); folder = r.context }
            appendLine("    " + line(r, withCollection = false))
        }
    }.trimEnd()

    /** A collection's folders with asset counts and kinds, so a large pack can be surveyed in one call. */
    fun folders(rows: List<FolderSummary>, depth: Int, limit: Int = 80): String = buildString {
        val total = rows.sumOf { it.assets }
        appendLine("folders (depth $depth, $total assets; folder (count; kinds), largest first):")
        if (rows.isEmpty()) { appendLine("  none: no visible assets in this collection"); return@buildString }
        rows.take(limit).forEach { f ->
            val kinds = f.kinds.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" }
            appendLine("  ${f.folder} (${f.assets}; $kinds)")
        }
        if (rows.size > limit) appendLine("  … ${rows.size - limit} more folders (use folder_depth 2 to see inside them)")
    }.trimEnd()

    fun collectionLine(r: Row) =
        "c${r.collectionId} ${r.collection} (source ${r.source}) | license ${r.license ?: "unknown"} [${r.licenseStatus ?: "unknown"}]"

    fun line(r: Row, withCollection: Boolean): String {
        val info = listOfNotNull(
            r.kind, r.ext, dims(r.width, r.height), r.durationMs?.let(::duration),
            r.frames.takeIf { it > 1 }?.let { "$it frames" },
            r.variants.takeIf { it > 1 }?.let { "$it variants" },
            r.category?.let { "category $it" },
            r.likes.takeIf { it > 0 }?.let { if (it == 1) "1 like" else "$it likes" },
            "AI-pending".takeIf { r.aiPending },
        ).joinToString(" ")
        return listOfNotNull(
            r.id.toString(), r.name, info, "c${r.collectionId}".takeIf { withCollection },
            r.tags.takeIf { it.isNotEmpty() }?.joinToString(","),
        ).joinToString(" | ")
    }

    /** One asset in full: classification, license terms and files (animation frames collapsed to one line per variant). */
    fun detail(a: AssetDetail, maxFileLines: Int = 40): String = buildString {
        appendLine("#${a.id} ${a.name}")
        val pref = preferred(a)
        appendLine(listOfNotNull(
            a.kind, pref?.ext, dims(a.width, a.height), a.durationMs?.let(::duration),
            a.frameCount.takeIf { it > 1 }?.let { "$it frames" }, a.context.takeIf { it.isNotEmpty() }?.let { "folder $it" },
        ).joinToString(" | "))
        appendLine("collection c${a.collectionId} ${a.collection} (source ${a.source}: ${a.sourceName})")
        appendLicense(a.license, a.licenseStatus)
        appendLine("category " + (a.category?.let { "$it (${a.categoryOrigin ?: "?"})" } ?: "none"))
        appendLine("tags " + a.tags.joinToString(", ") { "${it.name} (${it.origin})" }.ifEmpty { "none" })
        if (a.rejectedTags.isNotEmpty()) appendLine("rejected tags (don't suggest again): " + a.rejectedTags.joinToString(", "))
        a.description?.let { appendLine("description (${a.descriptionOrigin ?: "?"}): $it") }
        appendLine(listOfNotNull(
            "likes ${a.likes}", "vendored ${a.timesVendored}", "AI suggestion pending review".takeIf { a.aiPending }, "hidden".takeIf { a.hidden },
        ).joinToString(" | "))

        val lines = fileLines(a, pref)
        appendLine("files (${a.files.size}; [file id], first is preferred):")
        lines.take(maxFileLines).forEach { appendLine("  $it") }
        if (lines.size > maxFileLines) appendLine("  … ${lines.size - maxFileLines} more")
    }.trimEnd()

    fun boards(rows: List<BoardInfo>): String = buildString {
        if (rows.isEmpty()) { append("No boards yet. create_board makes one."); return@buildString }
        appendLine("${rows.size} boards (b<id> name | assets | created by | description):")
        rows.forEach { b ->
            appendLine(listOfNotNull("b${b.id} ${b.name}", "${b.itemCount}", b.createdBy, b.description).joinToString(" | "))
        }
    }.trimEnd()

    fun boardHeader(b: BoardInfo) =
        "Board b${b.id} \"${b.name}\" (${b.itemCount} assets, created by ${b.createdBy})" + (b.description?.let { ": $it" } ?: "")

    fun collections(rows: List<Pair<String, CollectionInfo>>): String = buildString {
        appendLine("${rows.size} collections (c<id> name | source | assets | license [status] | folder):")
        rows.forEach { (src, c) ->
            appendLine("c${c.id} ${c.name} | $src | ${c.assetCount} | ${c.license ?: "unknown"} [${c.licenseStatus}] | ${c.relPath}")
        }
    }.trimEnd()

    fun collection(c: CollectionInfo, license: CollectionLicense?): String = buildString {
        val lic = license ?: CollectionLicense(c.id, c.licenseStatus)
        appendLine("c${c.id} ${c.name}" + (c.detectedName?.let { " (renamed by a human; folder name: $it)" } ?: ""))
        appendLine(listOfNotNull(
            "folder ${c.relPath}", c.category?.let { "category $it" }, "${c.assetCount} assets", c.likes.takeIf { it > 0 }?.let { "$it likes" },
        ).joinToString(" | "))
        appendLicense(lic.effective, lic.status)
        val others = lic.records.filter { it.id != lic.effective?.id }
        if (others.isNotEmpty()) {
            appendLine("other claims considered (precedence: human > detected > ai > store default):")
            others.forEach { appendLine("  - " + claim(it)) }
        }
        lic.effective?.let { e -> appendLine("effective claim: " + claim(e)) }
    }.trimEnd()

    private fun StringBuilder.appendLicense(l: LicenseRecord?, status: String) {
        if (l == null) { appendLine("license unknown [$status]"); return }
        appendLine("license ${l.spdx} (${l.name}) [$status, ${l.level}]" + (l.url?.let { " $it" } ?: ""))
        val f = l.flags
        val terms = listOfNotNull(
            when (f.commercialOk) { true -> "commercial ok"; false -> null; null -> "commercial use not stated" },
            when (f.modificationOk) { true -> "modification ok"; false -> "no modification"; null -> null },
        ) + l.warnings
        if (terms.isNotEmpty()) appendLine("  terms: " + terms.joinToString("; "))
        l.attributionText?.let { appendLine("  credit line: $it") }
    }

    private fun claim(r: LicenseRecord) = listOfNotNull(
        "${r.origin}: ${r.spdx}",
        r.sourceFile?.let { "from $it" },
        r.confidence?.let { "confidence %.2f".format(Locale.ROOT, it) },
        r.rationale?.let { "why: ${it.take(200)}" },
        r.excerpt?.let { "excerpt: \"${it.replace(Regex("\\s+"), " ").take(160)}…\"" },
    ).joinToString(" | ")

    private fun fileLines(a: AssetDetail, pref: FileInfo?): List<String> {
        val ordered = listOfNotNull(pref) + a.files.filter { it.id != pref?.id }
        val frames = ordered.filter { it.role == "frame" }.groupBy { it.variant }
        val out = mutableListOf<String>()
        val done = mutableSetOf<String>()
        for (f in ordered) {
            if (f.role != "frame") { out += fileLine(f); continue }
            if (!done.add(f.variant)) continue
            val group = frames.getValue(f.variant).sortedBy { it.frameIndex ?: 0 }
            val first = group.first()
            val last = group.last().absPath.substringAfterLast('\\').substringAfterLast('/')
            val variant = f.variant.ifEmpty { "default" }
            out += "[${first.id}] frames of variant \"$variant\": ${group.size} files, ${first.absPath}" +
                (if (group.size > 1) " … $last" else "") + " | " + fileInfo(first)
        }
        return out
    }

    private fun fileLine(f: FileInfo): String {
        val role = when {
            f.role == "companion" -> "companion"
            f.variant.isNotEmpty() -> "variant \"${f.variant}\""
            else -> null
        }
        return "[${f.id}] ${f.absPath} | " + fileInfo(f) + (role?.let { " | $it" } ?: "") + if (f.missing) " | MISSING" else ""
    }

    private fun fileInfo(f: FileInfo) = listOfNotNull(
        f.ext, size(f.size), dims(f.width, f.height), f.durationMs?.let(::duration),
        f.sampleRate?.let { "${it / 1000} kHz" },
        f.channels?.let { when (it) { 1 -> "mono"; 2 -> "stereo"; else -> "$it ch" } },
    ).joinToString(" ")

    private fun preferred(a: AssetDetail) = a.files.firstOrNull { it.id == a.preferredFileId } ?: a.files.firstOrNull()

    private fun dims(w: Int?, h: Int?) = if (w != null && h != null) "${w}x$h" else null

    fun duration(ms: Long): String = when {
        ms < 10_000 -> "%.2f".format(Locale.ROOT, ms / 1000.0).trimEnd('0').trimEnd('.') + "s"
        ms < 60_000 -> "%.1f".format(Locale.ROOT, ms / 1000.0).removeSuffix(".0") + "s"
        else -> "%d:%02d".format(ms / 60_000, (ms / 1000) % 60)
    }

    private fun size(bytes: Long) = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
        else -> "%.1f MB".format(Locale.ROOT, bytes / 1048576.0)
    }
}
