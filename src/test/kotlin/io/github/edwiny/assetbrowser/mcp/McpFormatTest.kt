package io.github.edwiny.assetbrowser.mcp

import io.github.edwiny.assetbrowser.service.AssetDetail
import io.github.edwiny.assetbrowser.service.AssetTag
import io.github.edwiny.assetbrowser.service.FileInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpFormatTest {
    private fun row(id: Long, collectionId: Long, context: String = "", tags: List<String> = emptyList()) = McpFormat.Row(
        id = id, name = "Asset $id", kind = "audio", ext = "wav", collectionId = collectionId, collection = "Pack $collectionId",
        source = "gmd", license = "LicenseRef-GameDevMarket-Pro", licenseStatus = "default", context = context, tags = tags, durationMs = 150,
    )

    @Test
    fun `durations are short`() {
        assertEquals("0.15s", McpFormat.duration(150))
        assertEquals("2s", McpFormat.duration(2000))
        assertEquals("12.5s", McpFormat.duration(12_500))
        assertEquals("1:05", McpFormat.duration(65_000))
    }

    @Test
    fun `ranked list names each collection once`() {
        val out = McpFormat.list("3 matches.", listOf(row(1, 13, tags = listOf("audio")), row(2, 13), row(3, 29)))
        assertEquals(1, Regex("c13 Pack 13").findAll(out).count())
        assertEquals(1, out.lines().count { "LicenseRef-GameDevMarket-Pro" in it && "c29" in it })
        assertTrue("  1 | Asset 1 | audio wav 0.15s | c13 | audio" in out.lines(), out)
        assertTrue("  2 | Asset 2 | audio wav 0.15s | c13" in out.lines(), out)
    }

    @Test
    fun `grouped list emits collection and folder headers once`() {
        val out = McpFormat.grouped("x", listOf(row(1, 13, "A"), row(2, 13, "A"), row(3, 13, "B")))
        assertEquals(1, out.lines().count { it.startsWith("c13 ") })
        assertEquals(listOf("  folder: A", "  folder: B"), out.lines().filter { it.startsWith("  folder:") })
        assertTrue("    3 | Asset 3 | audio wav 0.15s" in out.lines(), out)
    }

    @Test
    fun `animation frames collapse to one line per variant`() {
        val frames = (0 until 12).map {
            FileInfo(100L + it, "p/run_$it.png", "D:\\lib\\p\\run_$it.png", "png", "frame", "", it, 2048, 32, 32)
        }
        val a = AssetDetail(
            id = 5, key = "k", name = "Run", kind = "animation", context = "hero", collectionId = 1, collection = "Pack",
            collectionPath = "p", source = "s", sourceName = "S", tags = listOf(AssetTag("sprites", "path")), likes = 0,
            timesVendored = 0, frameCount = 12, preferredFileId = 100, files = frames,
        )
        val out = McpFormat.detail(a)
        val fileLines = out.lines().dropWhile { !it.startsWith("files") }.drop(1)
        assertEquals(1, fileLines.size, out)
        assertTrue(fileLines.single().contains("12 files, D:\\lib\\p\\run_0.png … run_11.png"), out)
        assertTrue("license unknown [unknown]" in out.lines(), out)
        assertFalse("rejected" in out)
    }
}
