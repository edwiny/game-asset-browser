package io.github.edwiny.assetbrowser.service

import kotlinx.serialization.Serializable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

@Serializable
data class VendorRequest(
    val assetIds: List<Long>,
    /** Optional chosen variant per asset (asset id → file id). Defaults to the preferred variant. */
    val variants: Map<Long, Long> = emptyMap(),
    /** Destination folder; relative paths resolve against the directory the snippet runs in. */
    val dest: String = "",
    /** Put files under `<dest>/<collection-slug>/` instead of directly in `<dest>`. */
    val keepStructure: Boolean = false,
    /** Append a credits line per asset to `<dest>/ASSETS.md`. */
    val manifest: Boolean = true,
    /** Count this as a vendor action (ranking signal). The UI sets it when the snippet is copied. */
    val record: Boolean = false,
    /** Convert audio assets while copying (copyInto only; needs ffmpeg). Other assets are copied as they are. */
    val convert: AudioConvert? = null,
    /** copyInto only: where the credits file goes, relative to project_dir (default `ASSETS.md` at the project root). */
    val manifestPath: String? = null,
)

/**
 * Converts audio on copy so an engine can load it, e.g. 24-bit WAV → 16-bit PCM WAV at 44.1 kHz, or OGG.
 * ffmpeg does the work: it must be on PATH, or its path given in the GAB_FFMPEG environment variable.
 */
@Serializable
data class AudioConvert(
    /** wav, ogg, mp3 or flac. */
    val format: String = "wav",
    val sampleRate: Int? = null,
    val channels: Int? = null,
    /** wav and flac: 16 (default), 24 or 32. */
    val bitDepth: Int? = null,
    /** ogg: Vorbis quality -1..10 (default 5). mp3: LAME VBR quality 0 (best) to 9 (default 2). */
    val quality: Double? = null,
) {
    fun validate() {
        require(format in FORMATS) { "convert.format must be one of ${FORMATS.joinToString()}" }
        sampleRate?.let { require(it in 8000..192000) { "convert.sample_rate must be between 8000 and 192000" } }
        channels?.let { require(it == 1 || it == 2) { "convert.channels must be 1 or 2" } }
        bitDepth?.let { require(it == 16 || it == 24 || it == 32) { "convert.bit_depth must be 16, 24 or 32" } }
        quality?.let {
            when (format) {
                "ogg" -> require(it in -1.0..10.0) { "convert.quality for ogg must be between -1 and 10" }
                "mp3" -> require(it in 0.0..9.0) { "convert.quality for mp3 must be between 0 and 9" }
            }
        }
    }

    internal fun codecArgs(): List<String> = when (format) {
        "wav" -> listOf("-c:a", when (bitDepth ?: 16) { 24 -> "pcm_s24le"; 32 -> "pcm_s32le"; else -> "pcm_s16le" })
        "flac" -> listOf("-c:a", "flac", "-sample_fmt", if ((bitDepth ?: 16) >= 24) "s32" else "s16")
        "ogg" -> listOf("-c:a", "libvorbis", "-q:a", (quality ?: 5.0).toString())
        else -> listOf("-c:a", "libmp3lame", "-q:a", (quality ?: 2.0).toInt().toString())
    }

    companion object {
        val FORMATS = setOf("wav", "ogg", "mp3", "flac")
    }
}

@Serializable
data class VendorSnippet(val script: String, val fileCount: Int, val assetCount: Int, val warnings: List<String> = emptyList())

@Serializable
data class VendorCopyResult(val dest: String, val files: List<String>, val assetCount: Int, val manifest: String? = null, val warnings: List<String>)

/**
 * Generates a PowerShell snippet that copies assets into the current directory (or a chosen folder),
 * or (for MCP clients) copies them directly into a project folder.
 * Snippets are ASCII-only and work in Windows PowerShell 5.1 and PowerShell 7.
 */
class VendorService(private val assets: AssetService, private val libraryRoots: List<Path> = emptyList()) {

    private data class Copy(val src: String, val subdir: String, val convert: AudioConvert? = null)

    /**
     * One credits line: [target] is the copied file's path relative to the vendoring destination, [rest] the
     * remainder of the line (name, collection, licence, marker), which doesn't depend on where the file lands.
     */
    private data class ManifestEntry(val marker: String, val target: String, val rest: String) {
        fun line(prefix: String) = "- " + join(prefix, target) + rest
    }

    /** [warnings] are licence warnings; [notes] are about the files themselves (engine loading, conversion). */
    private data class Plan(
        val details: List<AssetDetail>,
        val copies: List<Copy>,
        val manifest: List<ManifestEntry>,
        val warnings: List<String>,
        val notes: List<String>,
    )

    private fun plan(req: VendorRequest): Plan {
        req.convert?.validate()
        val details = req.assetIds.distinct().mapNotNull { assets.detail(it) }
        require(details.isNotEmpty()) { "no assets found" }

        val copies = ArrayList<Copy>()
        val manifestLines = ArrayList<ManifestEntry>()
        val notes = ArrayList<String>()
        for (a in details) {
            val chosen = a.files.firstOrNull { it.id == req.variants[a.id] && it.role != "companion" }
                ?: a.files.firstOrNull { it.id == a.preferredFileId }
                ?: a.files.first()
            val base = if (req.keepStructure) slug(a.collection) else ""
            val convert = req.convert?.takeIf { a.kind == "audio" }
            val picked = ArrayList<FileInfo>()
            if (a.kind == "animation") {
                // All frames of the chosen variant go into a folder named after the asset ("giant-goblin-female-idle"),
                // so two characters' "Idle" animations never overwrite each other.
                val frames = a.files.filter { it.role == "frame" && it.variant == chosen.variant }.sortedBy { it.frameIndex ?: 0 }
                val folder = slug(a.name)
                frames.forEach { copies += Copy(it.absPath, join(base, folder)) }
                picked += frames
            } else {
                copies += Copy(chosen.absPath, base, convert)
                picked += chosen
                if (convert == null && a.kind == "audio" && chosen.ext == "wav") loadWarning(chosen.absPath)?.let { notes += "${a.name}: $it" }
            }
            a.files.filter { it.role == "companion" }.forEach { copies += Copy(it.absPath, base); picked += it }

            val marker = "gab:" + sha1(a.key).take(8)
            val target = when {
                a.kind == "animation" -> join(base, slug(a.name)) + "/ (${picked.count { it.role == "frame" }} frames)"
                else -> join(base, outputName(chosen.relPath.substringAfterLast('/'), convert))
            }
            val lic = a.license
            val license = when {
                lic == null -> "license unknown"
                lic.flags.attributionRequired == true && lic.attributionText != null -> "${lic.spdx} (credit: ${lic.attributionText})"
                else -> lic.spdx
            }
            manifestLines += ManifestEntry(marker, target, " | ${a.name} | ${a.collection} (${a.sourceName}) | $license | $marker")
        }
        if (req.convert != null) {
            val others = details.count { it.kind != "audio" }
            if (others > 0) notes += "$others non-audio asset(s) copied as they are: convert applies to audio only"
        }

        val warnings = details.groupBy { it.collectionId }.values.flatMap { group ->
            val a = group.first()
            val lic = a.license
            when {
                lic == null -> listOf("${a.collection}: license unknown - check before shipping")
                else -> {
                    val w = lic.warnings.toMutableList()
                    if (a.licenseStatus == "review") w.add(0, "custom license terms, not yet reviewed")
                    w.map { "${a.collection} (${lic.spdx}): $it" }
                }
            }
        }.distinct()
        return Plan(details, copies, manifestLines, warnings, notes.distinct())
    }

    fun snippet(req: VendorRequest): VendorSnippet {
        val (details, copies, manifestLines, warnings, notes) = plan(req)
        if (req.record) assets.recordVendored(details.map { it.id })

        val dest = req.dest.trim().replace('/', '\\').ifEmpty { "." }
        val absolute = Regex("""^([A-Za-z]:\\|\\\\)""").containsMatchIn(dest)
        val sb = StringBuilder()
        val title = if (details.size == 1) {
            val a = details.single(); "${a.name} | ${a.collection} | ${a.sourceName}"
        } else "${details.size} assets"
        sb.appendLine("# Game Asset Browser: ${asciiComment(title)}")
        for (w in warnings) sb.appendLine("# License note: ${asciiComment(w)}")
        for (n in notes) sb.appendLine("# Note: ${asciiComment(n)}")
        sb.appendLine("\$ErrorActionPreference = 'Stop'")
        sb.appendLine(if (absolute) "\$dest = ${ps(dest)}" else "\$dest = Join-Path (Get-Location) ${ps(dest)}")

        val single = copies.size == 1 && copies[0].subdir.isEmpty()
        if (single) {
            sb.appendLine("New-Item -ItemType Directory -Force -Path \$dest | Out-Null")
            sb.appendLine("Copy-Item -LiteralPath ${ps(copies[0].src)} -Destination \$dest -Force")
        } else {
            sb.appendLine("\$files = @(")
            copies.forEachIndexed { i, c ->
                sb.append("  @(${ps(c.src)}, ${ps(c.subdir.replace('/', '\\'))})")
                sb.appendLine(if (i < copies.lastIndex) "," else "")
            }
            sb.appendLine(")")
            sb.appendLine("foreach (\$f in \$files) {")
            sb.appendLine("  \$d = if (\$f[1]) { Join-Path \$dest \$f[1] } else { \$dest }")
            sb.appendLine("  New-Item -ItemType Directory -Force -Path \$d | Out-Null")
            sb.appendLine("  Copy-Item -LiteralPath \$f[0] -Destination \$d -Force")
            sb.appendLine("}")
        }
        if (req.manifest) {
            sb.appendLine("\$m = Join-Path \$dest 'ASSETS.md'")
            for (e in manifestLines) {
                sb.appendLine(
                    "if (-not ((Test-Path -LiteralPath \$m) -and (Select-String -LiteralPath \$m -SimpleMatch '${e.marker}' -Quiet))) " +
                        "{ Add-Content -LiteralPath \$m -Encoding UTF8 -Value ${ps(e.line(""))} }",
                )
            }
        }
        sb.appendLine("Write-Host 'Vendored ${copies.size} file(s) ->' \$dest")
        return VendorSnippet(sb.toString(), copies.size, details.size, (warnings + notes).distinct())
    }

    /**
     * Copies assets straight into [projectDir] (an existing absolute folder); `req.dest` must stay inside it.
     * Refuses to write into the asset library itself. Audio is converted when `req.convert` is set.
     */
    fun copyInto(projectDir: String, req: VendorRequest): VendorCopyResult {
        val project = Path.of(projectDir.trim())
        require(project.isAbsolute) { "project_dir must be an absolute path" }
        require(project.isDirectory()) { "project_dir does not exist or is not a folder: $project" }
        val root = project.toRealPath()
        require(libraryRoots.none { lib -> lib.exists() && root.startsWith(lib.toRealPath()) }) { "refusing to write into the asset library" }
        val dest = root.resolve(req.dest.trim().ifEmpty { "." }).normalize()
        require(dest.startsWith(root)) { "dest must be inside project_dir" }

        val (details, copies, manifestLines, warnings, notes) = plan(req)
        val written = ArrayList<String>()
        for (c in copies) {
            val dir = if (c.subdir.isEmpty()) dest else dest.resolve(c.subdir).normalize()
            require(dir.startsWith(root)) { "dest must be inside project_dir" }
            Files.createDirectories(dir)
            val src = Path.of(c.src)
            val target = dir.resolve(outputName(src.fileName.toString(), c.convert))
            val convert = c.convert
            if (convert != null) transcode(src, target, convert) else Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING)
            written += root.relativize(target).toString().replace('\\', '/')
        }
        var manifestPath: String? = null
        if (req.manifest) {
            // Credits go to one file at the project root (or manifest_path), with paths relative to that root.
            val rel = req.manifestPath?.trim()?.replace('\\', '/')?.ifEmpty { null } ?: "ASSETS.md"
            require(!Path.of(rel).isAbsolute) { "manifest_path must be relative to project_dir" }
            val m = root.resolve(rel).normalize()
            require(m.startsWith(root) && m != root) { "manifest_path must name a file inside project_dir" }
            m.parent?.let { Files.createDirectories(it) }
            val destRel = root.relativize(dest).toString().replace('\\', '/')
            val lines = manifestLines.map { it.marker to it.line(destRel) }
            val existing = if (m.exists()) m.readText() else ""
            val add = lines.filter { (marker, _) -> marker !in existing }.joinToString("") { it.second + System.lineSeparator() }
            if (add.isNotEmpty()) {
                val prefix = if (existing.isNotEmpty() && !existing.endsWith("\n")) System.lineSeparator() else ""
                Files.writeString(m, prefix + add, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            }
            manifestPath = root.relativize(m).toString().replace('\\', '/')
        }
        if (req.record) assets.recordVendored(details.map { it.id })
        return VendorCopyResult(dest.toString(), written, details.size, manifestPath, (warnings + notes).distinct())
    }

    companion object {
        /**
         * PowerShell string literal. ASCII strings use single quotes ('' escapes a quote). Anything with
         * non-ASCII characters becomes a double-quoted string with `$([char]0xNNNN)` escapes, so pasting
         * into a console with a non-UTF-8 code page can't corrupt the path.
         */
        fun ps(s: String): String {
            if (s.all { it.code in 0x20..0x7e }) return "'" + s.replace("'", "''") + "'"
            val sb = StringBuilder("\"")
            for (c in s) {
                when {
                    c == '`' || c == '$' || c == '"' -> sb.append('`').append(c)
                    c.code in 0x20..0x7e -> sb.append(c)
                    else -> sb.append("\$([char]0x").append("%04X".format(c.code)).append(')')
                }
            }
            return sb.append('"').toString()
        }

        fun slug(s: String): String =
            s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), "-").trim('-').ifEmpty { "assets" }

        private fun join(a: String, b: String) = listOf(a, b).filter { it.isNotEmpty() }.joinToString("/")

        private fun asciiComment(s: String) = s.map { if (it.code in 0x20..0x7e) it else '?' }.joinToString("")

        fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        /** The name a copy gets: the source name, or its stem with the converted format's extension. */
        internal fun outputName(fileName: String, convert: AudioConvert?): String =
            if (convert == null) fileName else fileName.substringBeforeLast('.') + "." + convert.format

        /** Sample format read from a WAV header. */
        internal data class WavFormat(val pcm: Boolean, val bitsPerSample: Int, val sampleRate: Int, val channels: Int)

        /** Reads the fmt chunk of a WAV file (within its first 4 KB, where it always is in practice); null if unreadable. */
        internal fun wavFormat(path: Path): WavFormat? {
            val head = ByteArray(4096)
            val n = Files.newInputStream(path).use { it.readNBytes(head, 0, head.size) }
            if (n < 12 || String(head, 0, 4, StandardCharsets.US_ASCII) != "RIFF" || String(head, 8, 4, StandardCharsets.US_ASCII) != "WAVE") return null
            val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            while (pos + 8 <= n) {
                val id = String(head, pos, 4, StandardCharsets.US_ASCII)
                val size = bb.getInt(pos + 4).toLong() and 0xffffffffL
                if (id == "fmt " && pos + 8 + 16 <= n) {
                    val fmt = pos + 8
                    var format = bb.getShort(fmt).toInt() and 0xffff
                    // WAVE_FORMAT_EXTENSIBLE keeps the real format in the first two bytes of the sub-format GUID (fmt offset 24).
                    if (format == 0xFFFE && size >= 26 && fmt + 26 <= n) format = bb.getShort(fmt + 24).toInt() and 0xffff
                    return WavFormat(
                        pcm = format == 1,
                        bitsPerSample = bb.getShort(fmt + 14).toInt() and 0xffff,
                        sampleRate = bb.getInt(fmt + 4),
                        channels = bb.getShort(fmt + 2).toInt() and 0xffff,
                    )
                }
                val next = pos + 8 + size + (size and 1)
                if (next > n) return null
                pos = next.toInt()
            }
            return null
        }

        /**
         * Why a WAV won't load in common engines (libGDX's desktop loader reads 16-bit PCM WAV only), or null when it
         * is fine or unreadable.
         */
        internal fun loadWarning(path: String): String? {
            val name = Path.of(path).fileName.toString()
            val f = runCatching { wavFormat(Path.of(path)) }.getOrNull() ?: return null
            if (f.pcm && f.bitsPerSample == 16) return null
            val kind = if (f.pcm) "${f.bitsPerSample}-bit PCM" else "non-PCM"
            val rate = "%.1f kHz".format(Locale.ROOT, f.sampleRate / 1000.0)
            return "$name is $kind WAV at $rate: libGDX's desktop loader reads 16-bit PCM WAV only, so it won't load there. " +
                "Vendor it with convert, e.g. {format: 'wav', bit_depth: 16, sample_rate: 44100}, or {format: 'ogg'}."
        }

        /** Converts one audio file with ffmpeg. Throws an IllegalArgumentException carrying ffmpeg's error if that fails. */
        internal fun transcode(src: Path, target: Path, convert: AudioConvert) {
            val exe = System.getenv("GAB_FFMPEG")?.takeIf { it.isNotBlank() } ?: "ffmpeg"
            val command = buildList {
                addAll(listOf(exe, "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-i", src.toString(), "-vn"))
                convert.sampleRate?.let { addAll(listOf("-ar", it.toString())) }
                convert.channels?.let { addAll(listOf("-ac", it.toString())) }
                addAll(convert.codecArgs())
                add(target.toString())
            }
            val process = try {
                ProcessBuilder(command).redirectErrorStream(true).start()
            } catch (e: IOException) {
                throw IllegalArgumentException("ffmpeg is needed to convert audio but wasn't found: install it, put it on PATH, or set GAB_FFMPEG to its path")
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(5, TimeUnit.MINUTES)) {
                process.destroyForcibly()
                throw IllegalArgumentException("ffmpeg timed out converting ${src.fileName}")
            }
            if (process.exitValue() != 0) {
                throw IllegalArgumentException("ffmpeg failed converting ${src.fileName}: ${output.trim().takeLast(400)}")
            }
        }
    }
}
