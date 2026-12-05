package io.github.edwiny.assetbrowser.scan

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Decides each grouped asset's key from file content, so an asset keeps its key (and with it the tags,
 * likes, vendor history and board entries stored against that key) when its files are moved, renamed
 * or regrouped.
 *
 * A new asset's key is `sha256:<hash of its preferred file>`. After that the key is opaque: a grouped
 * asset reuses the key of the known asset it shares the most files with (same path scores 2, same
 * content scores 1), even if the preferred file later changes. Path-based keys from before content
 * hashing are renamed to content keys when matched; [Resolution.moves] lists every key whose human
 * data has to follow.
 */
object AssetIdentity {
    const val PREFIX = "sha256:"

    data class Member(val sourceKey: String, val relPath: String, val sha256: String?)

    data class Candidate(
        /** The grouper's path-derived key: unique within one scan, and the fallback key when nothing can be hashed. */
        val groupKey: String,
        val members: List<Member>,
        /** Hash of the preferred file; null when it could not be read. */
        val anchorSha256: String?,
    )

    /** A file row already in the database, with the key of the asset it belongs to. */
    data class Known(val sourceKey: String, val relPath: String, val sha256: String?, val assetKey: String)

    /**
     * [from]'s human data moves to [to]. A rename ([merge] = false) also renames the asset row;
     * a merge leaves the old row behind (it is marked missing) because its files now belong to [to].
     */
    data class Move(val from: String, val to: String, val merge: Boolean)

    data class Resolution(
        /** groupKey → asset key. */
        val keys: Map<String, String>,
        val moves: List<Move>,
    )

    fun isContentKey(key: String): Boolean = key.startsWith(PREFIX)

    /**
     * @param existingKeys every asset key in the database (fresh keys never reuse one).
     * @param claimed keys already given to an asset earlier in this scan (another root): never matched again.
     */
    fun resolve(
        candidates: List<Candidate>,
        known: List<Known>,
        existingKeys: Set<String>,
        claimed: Set<String> = emptySet(),
    ): Resolution {
        val byPath = HashMap<Pair<String, String>, String>()
        val byHash = HashMap<String, MutableSet<String>>()
        val filesOfKey = HashMap<String, MutableList<Known>>()
        for (k in known) {
            byPath[k.sourceKey to k.relPath] = k.assetKey
            k.sha256?.let { byHash.getOrPut(it) { LinkedHashSet() } += k.assetKey }
            filesOfKey.getOrPut(k.assetKey) { ArrayList() } += k
        }

        // Score every (candidate, known key) pair that shares a path or content.
        data class Score(val candidate: Candidate, val key: String, val score: Int)
        val scores = ArrayList<Score>()
        for (c in candidates) {
            val s = HashMap<String, Int>()
            for (m in c.members) {
                byPath[m.sourceKey to m.relPath]?.let { s.merge(it, 2, Int::plus) }
                m.sha256?.let { h -> byHash[h]?.forEach { s.merge(it, 1, Int::plus) } }
            }
            for ((key, score) in s) if (key !in claimed) scores += Score(c, key, score)
        }
        scores.sortWith(compareByDescending<Score> { it.score }.thenBy { it.candidate.groupKey }.thenBy { it.key })

        // Strongest overlaps first; each known key goes to at most one candidate.
        val matched = HashMap<String, String>()
        val taken = HashSet<String>(claimed)
        for (s in scores) {
            if (s.candidate.groupKey in matched || s.key in taken) continue
            matched[s.candidate.groupKey] = s.key
            taken += s.key
        }

        val inUse = HashSet<String>(existingKeys).apply { addAll(claimed) }
        val keys = LinkedHashMap<String, String>()
        val moves = ArrayList<Move>()
        for (c in candidates.sortedBy { it.groupKey }) {
            val old = matched[c.groupKey]
            val key = when {
                old != null && (isContentKey(old) || c.anchorSha256 == null) -> old
                else -> fresh(c, inUse)
            }
            inUse += key
            keys[c.groupKey] = key
            if (old != null && old != key) moves += Move(old, key, merge = false)
        }

        // A known asset nobody matched whose files all live on in one candidate was merged into it
        // (e.g. a wav and an ogg that used to be separate assets): its human data follows.
        val merged = HashSet<String>()
        for (s in scores) {
            if (s.key in taken || s.key in merged) continue
            if (!absorbed(filesOfKey[s.key].orEmpty(), s.candidate)) continue
            merged += s.key
            moves += Move(s.key, keys.getValue(s.candidate.groupKey), merge = true)
        }
        return Resolution(keys, moves)
    }

    private fun fresh(c: Candidate, inUse: Set<String>): String {
        val base = c.anchorSha256?.let { PREFIX + it } ?: c.groupKey
        var key = base
        var n = 2
        while (key in inUse) key = "$base~${n++}"
        return key
    }

    private fun absorbed(files: List<Known>, c: Candidate): Boolean {
        if (files.isEmpty()) return false
        val paths = c.members.mapTo(HashSet()) { it.sourceKey to it.relPath }
        val hashes = c.members.mapNotNullTo(HashSet()) { it.sha256 }
        return files.all { (it.sourceKey to it.relPath) in paths || (it.sha256 != null && it.sha256 in hashes) }
    }

    /** Lowercase hex SHA-256 of a file's bytes. */
    fun sha256(path: Path): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        Files.newInputStream(path).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
