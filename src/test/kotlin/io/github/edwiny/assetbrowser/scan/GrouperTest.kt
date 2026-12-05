package io.github.edwiny.assetbrowser.scan

import io.github.edwiny.assetbrowser.config.Layout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GrouperTest {
    private val layout = Layout.parse("{source}/{category}/{collection}/**")

    private fun group(vararg paths: String): GroupResult =
        Grouper(layout, "Assets").group(paths.map { WalkedFile(it, size = 1000L + it.length, mtime = 1L) })

    @Test
    fun `layout maps source, category and collection`() {
        val r = group("gmd/audio/zombie-sound-pack-pro-version/Zombie/growl_01.wav")
        assertEquals(listOf("gmd"), r.sources.map { it.key })
        val c = r.collections.single()
        assertEquals("audio/zombie-sound-pack-pro-version", c.relPath)
        assertEquals("audio", c.category)
        assertEquals("Zombie Sound Pack Pro Version", c.name)
    }

    @Test
    fun `wav and ogg copies become one asset preferring ogg`() {
        val base = "gmd/audio/sci-fi-game-sound-effects-bundle/Sci-Fi Game Sound Effects Bundle/SFXs/Energy Sound Effects/SFXs"
        val r = group("$base/wav/energy_sparks_deactivation_08.wav", "$base/ogg/energy_sparks_deactivation_08.ogg")
        val a = r.assets.single()
        assertEquals(Kind.AUDIO, a.kind)
        assertEquals(2, a.variantCount)
        assertEquals("ogg", a.files[a.preferred].ext)
        assertEquals("energy sparks deactivation 08", a.name)
    }

    @Test
    fun `portrait sizes and tones collapse, preferring the largest base tone`() {
        val base = "humblebundle/2d/seraphcirclecrystalportraiture/SC Crystal Portraiture/Pictures"
        val r = group(
            "$base/pictures640x/Normal/Base/SCG_People24_0000.png",
            "$base/pictures640x/Normal/Greyscale/SCG_People24_0000.png",
            "$base/pictures128x/SCG_People24_0000.png",
        )
        val a = r.assets.single()
        assertEquals(3, a.variantCount)
        assertTrue(a.files[a.preferred].sourceRelPath.contains("pictures640x/Normal/Base"))
        assertEquals("SC Crystal Portraiture", r.collections.single().name)
    }

    @Test
    fun `cyrillic size folders are treated as variants`() {
        val base = "gmd/gui/gui-icons-pack-1/icon set 700"
        val r = group("$base/icon (80 Х 80)/601-700/650.png", "$base/icon (260 Х 260)/601-700/650.png")
        assertEquals(1, r.assets.size)
        assertEquals(2, r.assets.single().variantCount)
    }

    @Test
    fun `animation frame runs collapse into one animation`() {
        val base = "gmd/2d/character-bundle-2023/Big Dark Skin Guy/PNG/PNG Sequences/Idle"
        val r = group(*(0..29).map { "$base/Idle_%03d.png".format(it) }.toTypedArray())
        val a = r.assets.single()
        assertEquals(Kind.ANIMATION, a.kind)
        assertEquals(30, a.frameCount)
        assertEquals(0, a.files[a.preferred].frameIndex)
        assertEquals("Big Dark Skin Guy – Idle", a.name)
    }

    @Test
    fun `numbered tiles and portraits are not animations`() {
        val tiles = (0..9).map { "2d/Tilesets/kenney_pixel-platformer/Tiles/tile_%04d.png".format(it) }
        val portraits = (0..5).map { "humblebundle/2d/seraphcircle_pixelportraits1/SC Pixel Portraits 1/Picture/Pixel Art/x1/SCPPortrait1_%03d.png".format(it) }
        val icons = (1..5).map { "gmd/gui/gui-icons-pack-1/icon set 700/icon (80 Х 80)/1-100/%03d.png".format(it) }
        val r = group(*(tiles + portraits + icons).toTypedArray())
        assertTrue(r.assets.none { it.kind == Kind.ANIMATION })
        assertEquals(21, r.assets.size)
    }

    @Test
    fun `sidecar files attach as companions, other docs stand alone`() {
        val base = "gmd/2d/2d-heroes-characters-bundle/01_Character_Ember/Spine2D_Exported_Files"
        val r = group("$base/Character_01.png", "$base/Character_01.atlas.txt", "$base/Character_01.json", "gmd/2d/2d-heroes-characters-bundle/Readme.txt")
        val png = r.assets.single { it.kind == Kind.IMAGE }
        assertEquals(setOf(FileRole.VARIANT, FileRole.COMPANION), png.files.map { it.role }.toSet())
        assertEquals(3, png.files.size)
        assertEquals(Kind.DOC, r.assets.single { it.kind != Kind.IMAGE }.kind)
    }

    @Test
    fun `files above collection depth go to a loose-files collection`() {
        val r = group("humblebundle/audio/timemachine_theanalogagemusicpack.zip")
        assertEquals("Audio (loose files)", r.collections.single().name)
        assertEquals(Kind.ARCHIVE, r.assets.single().kind)
    }

    @Test
    fun `the docs folder directly under a source is not indexed`() {
        val r = group(
            "asoundeffect/docs/Khron Studio - Fight Fury Vol 2/EULA.pdf",
            "asoundeffect/Docs/readme.txt",
            "asoundeffect/GORE/Khron Studio - Fight Fury Vol 2/GOREBone_Break Bone 01_KRST.wav",
            "gmd/kits/space/docs/manual.pdf", // a pack's own docs folder is ordinary content
        )
        assertEquals(listOf("asoundeffect", "gmd"), r.sources.map { it.key })
        assertEquals(setOf("GORE/Khron Studio - Fight Fury Vol 2", "kits/space"), r.collections.map { it.relPath }.toSet())
        assertEquals(2, r.assets.size)
    }

    @Test
    fun `same name in different kinds does not merge`() {
        val r = group("gmd/kits/space/explosion/boom.png", "gmd/kits/space/explosion/boom.wav")
        assertEquals(2, r.assets.size)
    }

    @Test
    fun `variant folder detection`() {
        listOf("PNG", "ogg", "x1", "@2x", "pictures640x", "faces144p", "icon (80 Х 80)", "Greyscale", "Default").forEach {
            assertTrue(Grouper.isVariantDir(it), it)
        }
        listOf("Zombies v1", "Level 10", "Tiles", "Idle", "1-100", "Small", "Vector Parts").forEach {
            assertFalse(Grouper.isVariantDir(it), it)
        }
    }

    @Test
    fun `asset keys are stable across scans`() {
        val p = "gmd/audio/8bit-retro-game-sfx-pack/Coins/coin_1.wav"
        assertEquals(group(p).assets.single().key, group(p, "gmd/audio/8bit-retro-game-sfx-pack/Coins/coin_2.wav").assets.first().key)
    }
}
