package io.github.edwiny.assetbrowser.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioRulesTest {
    @Test
    fun `impact sound from its name and folder`() {
        val r = AudioRules.derive(listOf("Punch Hit 01", "Versatile Punch Hit"), "Retro Pack")
        assertEquals("sfx", r.category)
        assertTrue("impact" in r.tags, r.tags.toString())
    }

    @Test
    fun `voice and vox folders are voice`() {
        val r = AudioRules.derive(listOf("Male Hurt 03", "Zombie / Hurt"))
        assertEquals("voice", r.category)
        assertTrue(r.tags.containsAll(listOf("hurt", "male")), r.tags.toString())
        assertEquals("voice", AudioRules.derive(listOf("VOXMisc 12")).category)
    }

    @Test
    fun `music and ambience`() {
        assertEquals("music", AudioRules.derive(listOf("Background Music Loop")).category)
        assertEquals("ambience", AudioRules.derive(listOf("Forest Ambience")).category)
    }

    @Test
    fun `a UCS CatID decides the category when no keyword does`() {
        assertEquals("sfx", AudioRules.derive(listOf("GOREBone Break Bone 01 KRST", "GORE / Break Bone"), "Khron Studio - Fight Fury Vol 2").category)
        assertEquals("sfx", AudioRules.derive(listOf("FGHTGrab 4 x Grab, Cloth 01 344 Audio Cinematic Fight Vol 1", "FIGHT"), "344 Audio").category)
        assertEquals("sfx", AudioRules.derive(listOf("SCIWeap Robot energy beam fire 2 GFXS RA")).category)
        assertEquals("voice", AudioRules.derive(listOf("VOXEfrt Taking Damage 01")).category)
        assertEquals("ui-sfx", AudioRules.derive(listOf("UIMisc Soft 01")).category)
        assertEquals("ambience", AudioRules.derive(listOf("AMBMisc Morning 01")).category)
    }

    @Test
    fun `keywords outrank the UCS CatID`() {
        assertEquals("voice", AudioRules.derive(listOf("ROBTVox Robot voice access allowed GFXS RA", "ROBOTS / Robotic Voice")).category)
    }

    @Test
    fun `ordinary all-caps words are not UCS CatIDs`() {
        listOf("WHSH Punch Whooosh 01", "SFX 01", "BGM", "Demo Track", "MP Loop").forEach { assertNull(AudioRules.ucsCategory(it), it) }
        assertEquals("sfx", AudioRules.ucsCategory("FGHTBf Body Hitting The Ground 01"))
    }

    @Test
    fun `names with no sound words get no category`() {
        assertNull(AudioRules.derive(listOf("Sample 01"), "Pack").category)
        assertEquals(emptyList(), AudioRules.derive(listOf("Sample 01"), "Pack").tags)
    }

    @Test
    fun `a pack name does not tag the individual sounds in it`() {
        val pack = "Gamemaster Audio - Gun Sound Pack - 24bit 96Khz"
        assertEquals(listOf("door"), AudioRules.derive(listOf("door creak short 01", "ProSoundCollection BonusSounds"), pack).tags)
        assertEquals(listOf("gun"), AudioRules.derive(listOf("gun pistol shot 01", "Guns"), pack).tags)
        assertEquals(listOf("gun"), AudioRules.derive(listOf("Reload 01", "Guns"), pack).tags, "folder names still count")
    }

    @Test
    fun `a pack name still says what a whole pack is`() {
        val music = AudioRules.derive(listOf("Neon Nights", ""), "Time Machine Digital Dreams Music Pack")
        assertEquals("music", music.category)
        assertEquals(listOf("music"), music.tags)
        assertEquals("sfx", AudioRules.derive(listOf("Growl 01", ""), "Monster Sound Fx Pack 1").category)
    }
}
