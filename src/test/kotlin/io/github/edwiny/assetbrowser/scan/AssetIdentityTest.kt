package io.github.edwiny.assetbrowser.scan

import io.github.edwiny.assetbrowser.scan.AssetIdentity.Candidate
import io.github.edwiny.assetbrowser.scan.AssetIdentity.Known
import io.github.edwiny.assetbrowser.scan.AssetIdentity.Member
import io.github.edwiny.assetbrowser.scan.AssetIdentity.Move
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class AssetIdentityTest {
    private fun candidate(group: String, vararg files: Pair<String, String?>) =
        Candidate(group, files.map { (path, sha) -> Member("s", path, sha) }, files.first().second)

    private fun resolve(candidates: List<Candidate>, known: List<Known> = emptyList(), claimed: Set<String> = emptySet()) =
        AssetIdentity.resolve(candidates, known, known.map { it.assetKey }.toSet() + claimed, claimed)

    @Test
    fun `new assets get a key from their preferred file's content`() {
        val r = resolve(listOf(candidate("g1", "pack/boom.ogg" to "aaa", "pack/boom.wav" to "bbb")))
        assertEquals("sha256:aaa", r.keys["g1"])
        assertEquals(emptyList(), r.moves)
    }

    @Test
    fun `path-based keys are renamed to content keys and their human data follows`() {
        val r = resolve(listOf(candidate("g1", "pack/boom.wav" to "aaa")), listOf(Known("s", "pack/boom.wav", null, "s/pack::audio:boom")))
        assertEquals("sha256:aaa", r.keys["g1"])
        assertEquals(listOf(Move("s/pack::audio:boom", "sha256:aaa", merge = false)), r.moves)
    }

    @Test
    fun `a moved file keeps its asset key`() {
        val r = resolve(listOf(candidate("g1", "FGHT/pack/boom.wav" to "aaa")), listOf(Known("s", "pack/boom.wav", "aaa", "sha256:aaa")))
        assertEquals("sha256:aaa", r.keys["g1"])
        assertEquals(emptyList(), r.moves)
    }

    @Test
    fun `the key survives a change of preferred file`() {
        // An ogg copy appears and becomes the preferred file; the asset still owns the wav it was keyed on.
        val r = resolve(listOf(candidate("g1", "pack/boom.ogg" to "bbb", "pack/boom.wav" to "aaa")), listOf(Known("s", "pack/boom.wav", "aaa", "sha256:aaa")))
        assertEquals("sha256:aaa", r.keys["g1"])
    }

    @Test
    fun `identical files in two places get distinct, stable keys`() {
        val first = resolve(listOf(candidate("b", "two/boom.wav" to "aaa"), candidate("a", "one/boom.wav" to "aaa")))
        assertEquals(mapOf("a" to "sha256:aaa", "b" to "sha256:aaa~2"), first.keys.toSortedMap())

        val known = listOf(Known("s", "one/boom.wav", "aaa", "sha256:aaa"), Known("s", "two/boom.wav", "aaa", "sha256:aaa~2"))
        val again = resolve(listOf(candidate("b", "two/boom.wav" to "aaa"), candidate("a", "one/boom.wav" to "aaa")), known)
        assertEquals(first.keys.toSortedMap(), again.keys.toSortedMap())
        assertEquals(emptyList(), again.moves)
    }

    @Test
    fun `assets merged by regrouping hand their human data to the survivor`() {
        val known = listOf(Known("s", "pack/wav/boom.wav", "aaa", "sha256:aaa"), Known("s", "pack/ogg/boom.ogg", "bbb", "sha256:bbb"))
        val r = resolve(listOf(candidate("g1", "pack/ogg/boom.ogg" to "bbb", "pack/wav/boom.wav" to "aaa")), known)
        assertEquals("sha256:aaa", r.keys["g1"])
        assertEquals(listOf(Move("sha256:bbb", "sha256:aaa", merge = true)), r.moves)
    }

    @Test
    fun `an unreadable file keeps its existing key`() {
        val r = resolve(listOf(candidate("g1", "pack/boom.wav" to null)), listOf(Known("s", "pack/boom.wav", null, "s/pack::audio:boom")))
        assertEquals("s/pack::audio:boom", r.keys["g1"])
        assertEquals(emptyList(), r.moves)
    }

    @Test
    fun `keys claimed by an earlier root are not taken again`() {
        val r = resolve(listOf(candidate("g1", "copy/boom.wav" to "aaa")), listOf(Known("s", "orig/boom.wav", "aaa", "sha256:aaa")), claimed = setOf("sha256:aaa"))
        assertEquals("sha256:aaa~2", r.keys["g1"])
        assertEquals(emptyList(), r.moves)
    }

    @Test
    fun `sha256 of a file`() {
        val f = Files.createTempFile("gab", ".txt")
        try {
            f.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AssetIdentity.sha256(f))
        } finally {
            f.deleteIfExists()
        }
    }
}
