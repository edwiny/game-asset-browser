package io.github.edwiny.assetbrowser.scan

/** Asset kinds; the string value is what's stored in the DB and used in queries (`kind:audio`). */
enum class Kind(val id: String) {
    IMAGE("image"), ANIMATION("animation"), AUDIO("audio"), FONT("font"), VECTOR("vector"),
    SOURCE("source"), MODEL("model"), DOC("doc"), ARCHIVE("archive"), OTHER("other");

    companion object {
        fun of(id: String): Kind? = entries.firstOrNull { it.id == id }
    }
}

/** Grouping class: files only merge into one asset when they share a class. */
enum class MediaClass { VISUAL, AUDIO, FONT, MODEL, NONE }

object Kinds {
    private val byExt: Map<String, Kind> = buildMap {
        listOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "tga", "tif", "tiff", "ico", "avif", "dds", "pcx", "icns")
            .forEach { put(it, Kind.IMAGE) }
        listOf("svg", "ai", "eps", "cdr").forEach { put(it, Kind.VECTOR) }
        listOf("psd", "aseprite", "ase", "kra", "xcf", "clip").forEach { put(it, Kind.SOURCE) }
        listOf("wav", "ogg", "mp3", "m4a", "flac", "opus", "aiff", "aif", "wma", "mid", "midi", "xm", "mod", "it", "s3m")
            .forEach { put(it, Kind.AUDIO) }
        listOf("ttf", "otf", "woff", "woff2", "fnt").forEach { put(it, Kind.FONT) }
        listOf("glb", "gltf", "fbx", "obj", "blend", "dae", "3ds").forEach { put(it, Kind.MODEL) }
        listOf("txt", "md", "pdf", "rtf", "html", "htm", "docx", "xlsx", "url").forEach { put(it, Kind.DOC) }
        listOf("zip", "rar", "7z", "unitypackage").forEach { put(it, Kind.ARCHIVE) }
    }

    /** Formats every modern browser can display or play directly. */
    val browserImage = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "avif", "svg")
    val browserAudio = setOf("wav", "ogg", "mp3", "m4a", "flac", "opus")

    /** Formats the server can convert to PNG for previews and thumbnails (via ImageIO/TwelveMonkeys). */
    val convertibleImage = setOf("tga", "tif", "tiff", "psd", "pcx", "icns", "bmp")

    fun kindOf(ext: String): Kind = byExt[ext] ?: Kind.OTHER

    fun classOf(kind: Kind): MediaClass = when (kind) {
        Kind.IMAGE, Kind.VECTOR, Kind.SOURCE, Kind.ANIMATION -> MediaClass.VISUAL
        Kind.AUDIO -> MediaClass.AUDIO
        Kind.FONT -> MediaClass.FONT
        Kind.MODEL -> MediaClass.MODEL
        else -> MediaClass.NONE
    }

    /** Extension of a file name, lower-cased, without the dot ("" when none). */
    fun extOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot <= 0 || dot == fileName.length - 1) "" else fileName.substring(dot + 1).lowercase()
    }

    fun mimeType(ext: String): String = when (ext) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "ico" -> "image/x-icon"
        "avif" -> "image/avif"
        "svg" -> "image/svg+xml"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/ogg"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "txt", "md", "fnt", "url" -> "text/plain; charset=utf-8"
        "json" -> "application/json"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}

/** Built-in ignore rules plus per-root extras (simple globs matched against single path segments). */
class IgnoreRules(extra: List<String> = emptyList()) {
    private val dirNames = setOf("__macosx", ".git", ".svn", ".idea", "node_modules")
    private val fileNames = setOf(".ds_store", "thumbs.db", "desktop.ini")
    private val globs: List<Regex> = (listOf("*.meta", "*.import", "~$*", "._*") + extra).map(::globToRegex)

    fun ignoreDir(name: String): Boolean = name.lowercase() in dirNames || globs.any { it.matches(name) }
    fun ignoreFile(name: String): Boolean = name.lowercase() in fileNames || globs.any { it.matches(name) }

    companion object {
        fun globToRegex(glob: String): Regex {
            val sb = StringBuilder()
            for (c in glob.trimEnd('/')) {
                when (c) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append('.')
                    else -> sb.append(Regex.escape(c.toString()))
                }
            }
            return Regex(sb.toString(), RegexOption.IGNORE_CASE)
        }
    }
}
