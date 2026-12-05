package io.github.edwiny.assetbrowser.license

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LicenseDetectorTest {
    private val file = Path.of("License.txt")

    @Test
    fun `kenney CC0 with optional credit`() {
        val d = assertNotNull(
            LicenseDetector.classify(
                """Pixel Platformer (1.2)
                Created/distributed by Kenney (www.kenney.nl)
                License: (Creative Commons Zero, CC0)
                http://creativecommons.org/publicdomain/zero/1.0/
                You can use this content for personal, educational, and commercial purposes.
                Support by crediting 'Kenney' or 'www.kenney.nl' (this is not a requirement)""",
                file,
            ),
        )
        assertEquals("CC0-1.0", d.info.spdx)
        assertEquals(true, d.info.flags.commercialOk)
        assertEquals(false, d.info.flags.attributionRequired)
    }

    @Test
    fun `custom license picks up flags and credit line`() {
        val d = assertNotNull(
            LicenseDetector.classify(
                """License Information
                - You cannot claim ownership of the assets (copyright/IP).
                - Assets can be used both in free and commercial games.
                - Assets can be modified freely to fit the needs of your game.
                - Redistribution and reselling of the asset files or derivatives as is without permission is strictly forbidden.
                Assets produced and published by Megatiles.
                Artist Credits: Rayane Félix""",
                file,
            ),
        )
        assertEquals(LicenseCatalog.CUSTOM, d.info.spdx)
        assertEquals(true, d.info.flags.commercialOk)
        assertEquals(true, d.info.flags.modificationOk)
        assertEquals(true, d.info.flags.noRedistribution)
        assertEquals("Rayane Félix", d.info.attributionText)
    }

    @Test
    fun `creative commons variants and versions`() {
        assertEquals("CC-BY-3.0", LicenseDetector.classify("Licensed under Creative Commons Attribution 3.0 Unported", file)?.info?.spdx)
        assertEquals("CC-BY-4.0", LicenseDetector.classify("see https://creativecommons.org/licenses/by/4.0/", file)?.info?.spdx)
        val nc = assertNotNull(LicenseDetector.classify("Creative Commons Attribution-NonCommercial 4.0 International", file))
        assertEquals("CC-BY-NC-4.0", nc.info.spdx)
        assertEquals(false, nc.info.flags.commercialOk)
        assertEquals("OFL-1.1", LicenseDetector.classify("This Font Software is licensed under the SIL Open Font License, Version 1.1.", file)?.info?.spdx)
    }

    @Test
    fun `readme without license terms is ignored`() {
        val text = """Hello! Thank you for purchasing! Please install this free font before first PSD opening.
            (These fonts are licensed under the Open Font License.) If Photoshop is not your best friend you can use some ideas."""
        assertNull(LicenseDetector.classify(text, Path.of("_read me.txt"), readme = true))
    }

    @Test
    fun `copyright boilerplate is not a credit line`() {
        assertNull(LicenseDetector.attributionText("Credits: [Copyright](C) 2020 VISUSTELLA; 2. The graphics"))
        assertEquals("Jane Doe", LicenseDetector.attributionText("Music made by: Jane Doe. Enjoy"))
    }

    @Test
    fun `license files rank above readmes and unrelated text files are skipped`() {
        val c = LicenseDetector.candidates(
            listOf("Readme.txt", "sub/License.txt", "Spine/Character.atlas.txt", "Tilesheet (Tiles).txt", "_END_USER_LICENSE_AGREEMENT.rtf", "a/b/c/d/LICENSE.txt"),
        )
        assertEquals(listOf("_END_USER_LICENSE_AGREEMENT.rtf", "sub/License.txt", "Readme.txt"), c)
    }

    @Test
    fun `badge levels`() {
        assertEquals("green", LicenseCatalog.get("LicenseRef-GameDevMarket-Pro")!!.flags.level("LicenseRef-GameDevMarket-Pro"))
        assertEquals("blue", LicenseCatalog.get("CC-BY-4.0")!!.flags.level("CC-BY-4.0"))
        assertEquals("red", LicenseCatalog.get("CC-BY-NC-4.0")!!.flags.level("CC-BY-NC-4.0"))
        assertEquals("amber", LicenseFlags(commercialOk = true).level(LicenseCatalog.CUSTOM))
        assertEquals("red", LicenseFlags().level(null))
    }
}
