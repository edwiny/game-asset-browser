package io.github.edwiny.assetbrowser.scan

import io.github.edwiny.assetbrowser.config.Layout
import java.text.Normalizer

/** A file found by the walker. [relPath] is relative to the root, '/'-separated. */
data class WalkedFile(val relPath: String, val size: Long, val mtime: Long)

data class GroupedSource(val key: String, val relFolder: String)

data class GroupedCollection(val sourceKey: String, val relPath: String, val name: String, val category: String?) {
    val key: String get() = "$sourceKey/$relPath"
}

enum class FileRole(val id: String) { VARIANT("variant"), FRAME("frame"), COMPANION("companion") }

data class GroupedFile(
    /** Path relative to the source folder. */
    val sourceRelPath: String,
    val ext: String,
    val role: FileRole,
    val variant: String,
    val frameIndex: Int?,
    val size: Long,
    val mtime: Long,
)

data class GroupedAsset(
    val key: String,
    val sourceKey: String,
    val collectionRelPath: String,
    val kind: Kind,
    val name: String,
    val context: String,
    val files: List<GroupedFile>,
    /** Index into [files] of the preferred variant (first frame for animations). */
    val preferred: Int,
    val frameCount: Int,
    val variantCount: Int,
)

data class GroupResult(
    val sources: List<GroupedSource>,
    val collections: List<GroupedCollection>,
    val assets: List<GroupedAsset>,
)

/**
 * Turns a flat list of files into sources, collections and logical assets:
 *  - layout pattern → source / category / collection; the source's `docs/` folder is skipped ([DOCS_DIR]);
 *  - format/size/tone folders (wav/, ogg/, pictures640x/, icon (80 x 80)/, Greyscale/) → variants of one asset;
 *  - numbered frame runs in animation folders (Idle/Idle_000.png …) → one animation asset;
 *  - sidecar files sharing a stem with a media file (Character_01.atlas.txt) → companions.
 */
class Grouper(private val layout: Layout, private val rootName: String) {

    private class Placed(
        val file: WalkedFile,
        val sourceKey: String,
        val sourceFolder: String,
        val collectionRel: String,
        val collectionIsLoose: Boolean,
        val category: String?,
        /** Directories between the collection folder and the file (original spelling). */
        val innerDirs: List<String>,
        val name: String,
        val ext: String,
        val kind: Kind,
    ) {
        val sourceRelPath: String
            get() = if (sourceFolder.isEmpty()) file.relPath else file.relPath.removePrefix("$sourceFolder/")
        val baseName: String get() = if (ext.isEmpty()) name else name.dropLast(ext.length + 1)
        val dirPath: String get() = innerDirs.joinToString("/")
    }

    fun group(files: List<WalkedFile>): GroupResult {
        val placed = files.mapNotNull(::place)

        val sources = placed.map { GroupedSource(it.sourceKey, it.sourceFolder) }.distinctBy { it.key }
        val collections = placed.groupBy { it.sourceKey to it.collectionRel }.map { (k, members) ->
            val first = members.first()
            GroupedCollection(k.first, k.second, collectionName(first, members), first.category)
        }

        val assets = ArrayList<GroupedAsset>()
        for ((_, members) in placed.groupBy { it.sourceKey to it.collectionRel }) {
            assets += groupCollection(members)
        }
        return GroupResult(sources, collections, assets)
    }

    // ---- layout placement -------------------------------------------------------------------

    private fun place(f: WalkedFile): Placed? {
        val segments = f.relPath.split('/')
        val name = segments.last()
        val dirs = segments.dropLast(1)
        val depth = layout.collectionDepth
        val srcIdx = layout.sourceIndex

        val sourceKey: String
        val sourceFolder: String
        if (srcIdx >= 0) {
            if (dirs.size <= srcIdx) return null // file directly in the root: no source to put it in
            sourceKey = dirs[srcIdx]
            sourceFolder = dirs.take(srcIdx + 1).joinToString("/")
        } else {
            sourceKey = rootName
            sourceFolder = ""
        }
        val afterSource = if (srcIdx >= 0) srcIdx + 1 else 0
        // <source>/docs/ holds pack documentation: read for licenses, never turned into assets or collections.
        if (dirs.size > afterSource && dirs[afterSource].equals(DOCS_DIR, ignoreCase = true)) return null
        val loose = dirs.size < depth
        val collectionDirs = dirs.subList(afterSource.coerceAtMost(dirs.size), depth.coerceAtMost(dirs.size))
        val catIdx = layout.categoryIndex
        val category = if (catIdx >= 0 && dirs.size > catIdx) dirs[catIdx] else null
        val ext = Kinds.extOf(name)
        return Placed(
            file = f,
            sourceKey = sourceKey,
            sourceFolder = sourceFolder,
            collectionRel = collectionDirs.joinToString("/"),
            collectionIsLoose = loose,
            category = category,
            innerDirs = if (loose) emptyList() else dirs.drop(depth),
            name = name,
            ext = ext,
            kind = Kinds.kindOf(ext),
        )
    }

    private fun collectionName(first: Placed, members: List<Placed>): String {
        val folder = first.collectionRel.substringAfterLast('/').ifEmpty { first.sourceKey }
        if (first.collectionIsLoose) return "${prettify(folder)} (loose files)"
        val topDirs = members.filter { it.innerDirs.isNotEmpty() }.map { it.innerDirs.first() }.toSet()
        val directMedia = members.count { it.innerDirs.isEmpty() && Kinds.classOf(it.kind) != MediaClass.NONE }
        if (topDirs.size == 1 && directMedia == 0) {
            // A single wrapper folder often carries the product's real name:
            // advisualinventorypapervol3/AD Visual Inventory Paper Vol 3/...
            val inner = topDirs.first()
            val innerWords = wordCount(inner)
            if (innerWords >= 2 && innerWords >= wordCount(folder) && normKey(inner) !in GENERIC_FOLDERS) return prettify(inner)
        }
        return prettify(folder)
    }

    // ---- grouping within a collection ---------------------------------------------------------

    private class Draft(val key: String, val isSequence: Boolean) {
        val files = ArrayList<Pair<Placed, GroupedFile>>()
        var name = ""
        var context = ""
    }

    private fun groupCollection(members: List<Placed>): List<GroupedAsset> {
        val drafts = LinkedHashMap<String, Draft>()
        val companions = ArrayList<Placed>()

        // 1. Animation frame runs, detected per real directory.
        val sequenceFiles = HashSet<Placed>()
        val numbered = members.filter { Kinds.classOf(it.kind) == MediaClass.VISUAL }
            .mapNotNull { p -> FRAME_RE.matchEntire(p.baseName)?.let { m -> p to m } }
        for ((_, run) in numbered.groupBy { (p, m) -> Triple(p.dirPath, m.groupValues[1].trimEnd(' ', '_', '-', '.'), p.ext) }) {
            if (run.size < 3) continue
            val (p0, m0) = run.first()
            val stem = m0.groupValues[1].trimEnd(' ', '_', '-', '.')
            if (!isAnimation(stem, p0.innerDirs)) continue
            for ((p, m) in run) {
                val (kept, variant) = splitVariantDirs(p.innerDirs)
                val key = "anim:" + (kept.map(::normKey) + normKey(stem.ifEmpty { "frames" })).joinToString("/")
                val draft = drafts.getOrPut(key) { Draft(key, isSequence = true) }
                if (draft.name.isEmpty()) {
                    val (name, context) = sequenceNaming(stem, kept)
                    draft.name = name
                    draft.context = context
                }
                val frameVariant = "$variant ${p.ext}".trim()
                draft.files += p to GroupedFile(p.sourceRelPath, p.ext, FileRole.FRAME, frameVariant, m.groupValues[2].toInt(), p.file.size, p.file.mtime)
                sequenceFiles += p
            }
        }

        // 2. Variants of single files.
        for (p in members) {
            if (p in sequenceFiles) continue
            val cls = Kinds.classOf(p.kind)
            if (cls == MediaClass.NONE) {
                companions += p
                continue
            }
            val (kept, variant) = splitVariantDirs(p.innerDirs)
            val key = cls.name.lowercase() + ":" + (kept.map(::normKey) + normKey(p.baseName)).joinToString("/")
            val draft = drafts.getOrPut(key) { Draft(key, isSequence = false) }
            if (draft.name.isEmpty()) {
                draft.name = prettify(p.baseName)
                draft.context = kept.joinToString(" / ") { prettify(it) }
            }
            draft.files += p to GroupedFile(p.sourceRelPath, p.ext, FileRole.VARIANT, variant, null, p.file.size, p.file.mtime)
        }

        // 3. Companions attach to a media asset in the same directory with the same stem;
        //    anything else becomes its own (doc/other/archive) asset.
        val byDirStem = HashMap<Pair<String, String>, Draft>()
        for (d in drafts.values) for ((p, _) in d.files) byDirStem.putIfAbsent(p.dirPath to stemOf(p.name), d)
        for (p in companions) {
            val owner = byDirStem[p.dirPath to stemOf(p.name)]
            val gf = GroupedFile(p.sourceRelPath, p.ext, FileRole.COMPANION, "", null, p.file.size, p.file.mtime)
            if (owner != null) {
                owner.files += p to gf
            } else {
                val key = "file:" + (p.innerDirs + p.name).joinToString("/") { normKey(it) }
                val d = drafts.getOrPut(key) { Draft(key, isSequence = false) }
                d.name = prettify(p.baseName)
                d.context = p.innerDirs.joinToString(" / ") { prettify(it) }
                d.files += p to gf.copy(role = FileRole.VARIANT)
            }
        }

        // A wrapper folder that every file sits in adds nothing to the context ("Viking_MP / OGG").
        val wrapper = members.map { it.innerDirs.firstOrNull() }.distinct().singleOrNull()?.let(::prettify)
        if (wrapper != null) {
            for (d in drafts.values) {
                d.context = when {
                    d.context == wrapper -> ""
                    d.context.startsWith("$wrapper / ") -> d.context.removePrefix("$wrapper / ")
                    else -> d.context
                }
            }
        }

        val first = members.first()
        return drafts.values.map { d -> finish(d, first.sourceKey, first.collectionRel) }
    }

    private fun finish(d: Draft, sourceKey: String, collectionRel: String): GroupedAsset {
        val files = d.files.map { it.second }.sortedWith(compareBy({ it.role.ordinal }, { it.variant }, { it.frameIndex ?: 0 }, { it.sourceRelPath }))
        val media = files.filter { it.role != FileRole.COMPANION }
        val preferred: GroupedFile
        val kind: Kind
        if (d.isSequence) {
            val bestVariant = media.groupBy { it.variant }.entries
                .maxWith(compareBy<Map.Entry<String, List<GroupedFile>>, GroupedFile>(VARIANT_ORDER) { it.value.first() }.thenBy { it.value.size })
                .key
            preferred = media.filter { it.variant == bestVariant }.minBy { it.frameIndex ?: 0 }
            kind = Kind.ANIMATION
        } else {
            preferred = media.maxWith(VARIANT_ORDER)
            kind = Kinds.kindOf(preferred.ext)
        }
        val frameCount = if (d.isSequence) media.count { it.variant == preferred.variant } else 1
        val variantCount = if (d.isSequence) media.map { it.variant }.distinct().size else media.size
        return GroupedAsset(
            key = "$sourceKey/$collectionRel::${d.key}",
            sourceKey = sourceKey,
            collectionRelPath = collectionRel,
            kind = kind,
            name = d.name,
            context = d.context,
            files = files,
            preferred = files.indexOf(preferred),
            frameCount = frameCount,
            variantCount = variantCount,
        )
    }

    private fun sequenceNaming(stem: String, keptDirs: List<String>): Pair<String, String> {
        val meaningful = keptDirs.filterNot { SEQUENCE_DIR_RE.containsMatchIn(it) }.toMutableList()
        val action = if (stem.isNotBlank()) stem else meaningful.lastOrNull() ?: "Frames"
        if (meaningful.isNotEmpty() && normKey(meaningful.last()) == normKey(action)) meaningful.removeAt(meaningful.size - 1)
        val owner = meaningful.lastOrNull()
        val name = if (owner != null) "${prettify(owner)} – ${prettify(action)}" else prettify(action)
        return name to meaningful.joinToString(" / ") { prettify(it) }
    }

    companion object {
        /**
         * Name of the documentation folder directly inside a source folder (the root when the layout has no
         * `{source}`). `docs/<folder>/` holds the docs of every collection whose path contains `<folder>`.
         */
        const val DOCS_DIR = "docs"

        /** `Idle_012`, `explosion-3`, `SCG_People11_0008`, `393` → (stem, number). */
        private val FRAME_RE = Regex("""^(.*?)(\d+)$""")

        private val SEQUENCE_DIR_RE = Regex("""(?i)sequence|frames|anim|sprite ?sheet""")
        private val ANIM_WORD_RE = Regex(
            """(?i)\b(idle|walk\w*|run\w*|attack\w*|jump\w*|die|dying|death|dead|hurt|hit|shoot\w*|fly\w*|fall\w*|""" +
                """slid\w*|throw\w*|cast\w*|kick\w*|taunt\w*|defend\w*|block\w*|blink\w*|explo\w*|blast|smoke|fire|spin\w*|loop|anim\w*)\b""",
        )

        private val GENERIC_FOLDERS = setOf("png", "assets", "asset", "files", "sprites", "sfx", "sfxs", "audio", "images", "art", "content", "data")

        private val FORMAT_DIR_RE = Regex(
            """^(png|pngs|jpe?g|jpgs|gif|webp|bmp|tga|tiff?|svg|svgs|eps|ai|psd|vector|vectors|raster|ogg|wav|wave|mp3|m4a|flac|aiff?|opus)$""",
        )
        private val SIZE_DIR_RE = Regex(
            """^(@?\d(\.\d)?x|x\d|hd|sd|uhd|retina|double|default|\d{2,4}\s*x\s*\d{2,4}|[a-z][a-z ]*?\s*\(?\s*\d{2,4}\s*(x\s*\d{2,4}|px|p|x)\s*\)?)$""",
        )
        private val TONE_DIR_RE = Regex("""^(base|normal|greyscale|grayscale|negative|monochrome|mono|stereo|shadow|no shadow|with shadow)$""")
        private val DEPRIORITISED_VARIANT_RE = Regex("""greyscale|grayscale|negative|monochrome|shadow""")

        private val IMAGE_EXT_RANK = listOf("png", "webp", "jpg", "jpeg", "gif", "svg", "bmp", "tga", "tif", "tiff", "psd", "aseprite", "ase")
        private val AUDIO_EXT_RANK = listOf("ogg", "wav", "mp3", "m4a", "flac", "opus")

        fun isVariantDir(dir: String): Boolean {
            val n = normKey(dir)
            return FORMAT_DIR_RE.matches(n) || SIZE_DIR_RE.matches(n) || TONE_DIR_RE.matches(n)
        }

        /** Splits inner directories into the ones that identify the asset and the variant descriptor. */
        fun splitVariantDirs(dirs: List<String>): Pair<List<String>, String> {
            val kept = ArrayList<String>()
            val variant = ArrayList<String>()
            for (d in dirs) if (isVariantDir(d)) variant += normKey(d) else kept += d
            return kept to variant.joinToString(" ")
        }

        fun isAnimation(stem: String, dirs: List<String>): Boolean {
            if (dirs.any { SEQUENCE_DIR_RE.containsMatchIn(it) }) return true
            if (stem.isBlank()) return false
            val last = dirs.lastOrNull()
            if (last != null && normAlnum(last) == normAlnum(stem)) return true
            return ANIM_WORD_RE.containsMatchIn(splitWords(stem))
        }

        private fun extRank(f: GroupedFile): Int {
            val rankList = if (f.ext in AUDIO_EXT_RANK) AUDIO_EXT_RANK else IMAGE_EXT_RANK
            return rankList.indexOf(f.ext).let { if (it < 0) 100 else it }
        }

        /**
         * Ascending order of preference (use with maxWith): browser-friendly format, primary tone, then
         * for images the biggest file (highest resolution), for audio the smallest file of the best format.
         */
        val VARIANT_ORDER: Comparator<GroupedFile> = compareBy<GroupedFile> { -extRank(it) }
            .thenBy { if (DEPRIORITISED_VARIANT_RE.containsMatchIn(it.variant)) 0 else 1 }
            .thenBy { if (it.ext in AUDIO_EXT_RANK) -it.size else it.size }
            .thenByDescending { it.sourceRelPath }

        private fun wordCount(s: String): Int = splitWords(s).split(' ').count { w -> w.any { it.isLetter() } }

        private fun stemOf(fileName: String): String = normKey(fileName.substringBefore('.'))

        /** Case-, width- and lookalike-insensitive key for one path segment. */
        fun normKey(s: String): String {
            val n = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
            val sb = StringBuilder(n.length)
            for (c in n) sb.append(LOOKALIKES[c] ?: c)
            return sb.toString().replace(WS_RE, " ").trim()
        }

        private fun normAlnum(s: String): String = normKey(s).filter { it.isLetterOrDigit() }

        private val LOOKALIKES = mapOf(
            'х' to 'x', '×' to 'x', 'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'і' to 'i',
        )

        /** `laser_shot_J_02` → `laser shot J 02`, `walkCycle` → `walk Cycle`. */
        fun splitWords(s: String): String =
            s.replace(SEPARATOR_RE, " ").replace(CAMEL_RE, " ").replace(WS_RE, " ").trim()

        private val WS_RE = Regex("""\s+""")
        private val SEPARATOR_RE = Regex("""[_\-.]+""")
        private val CAMEL_RE = Regex("""(?<=\p{Ll})(?=\p{Lu})""")

        /** Display form of a folder or file name. */
        fun prettify(s: String): String {
            var t = s.replace('_', ' ')
            if (!t.contains(' ') && t == t.lowercase() && t.any { it.isLetter() }) {
                t = t.split('-').filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            }
            return t.replace(WS_RE, " ").trim().ifEmpty { s }
        }
    }
}
