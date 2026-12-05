package io.github.edwiny.assetbrowser.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VendorServiceTest {
    @Test
    fun `ascii paths use single quotes with doubled apostrophes`() {
        assertEquals("'D:\\Assets\\it''s [1].png'", VendorService.ps("D:\\Assets\\it's [1].png"))
    }

    @Test
    fun `non-ascii paths are escaped to stay ascii-only`() {
        val s = VendorService.ps("D:\\icon (80 Х 80)\\\$cost`.png")
        assertEquals("\"D:\\icon (80 \$([char]0x0425) 80)\\`\$cost``.png\"", s)
        assertTrue(s.all { it.code < 128 })
    }

    @Test
    fun `slugs`() {
        assertEquals("viking-mp", VendorService.slug("Viking MP"))
        assertEquals("sc-crystal-portraiture", VendorService.slug("SC Crystal Portraiture!"))
    }
}
