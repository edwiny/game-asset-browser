package io.github.edwiny.assetbrowser.service

import io.github.edwiny.assetbrowser.scan.Grouper

/**
 * Rule-based guesses for audio, made from the file, folder and pack names: a category and some tags. They are
 * recomputed on every scan (origin `rule`), used as the category only where no human or AI category is set, and
 * rank below human and AI tags. They make `category:sfx` and `tag:impact` useful before anyone classifies a pack.
 *
 * A keyword matches a whole word, or the start of one when it ends in `*` (`vox*` matches `VOXMisc`). Plural forms
 * (`hits`, `footsteps`) match their singular keyword.
 *
 * When no keyword decides the category, a UCS CatID at the start of the file name does ([ucsCategory]): sound
 * libraries name files like `GOREBone_Break Bone 01_KRST.wav`, which says "sound effect" even when no word does.
 * Keywords still come first, so `ROBTVox Robot voice access allowed` stays a voice line.
 *
 * The pack name counts towards the category, but only gives tags that describe a whole pack ([packTags]): every
 * track in a "Music Pack" is music, while a "Gun Sound Pack" can also hold doors and birds.
 */
object AudioRules {
    data class Result(val category: String?, val tags: List<String>)

    /**
     * Category → keywords. The category with the most keyword hits wins; ties go to the one listed first.
     * Only names in [Categories] are used.
     */
    private val categories: Map<String, Set<String>> = linkedMapOf(
        "voice" to setOf(
            "vox*", "voice", "vo", "dialogue", "dialog", "speech", "sentence", "phrase", "announcer",
            "grunt", "groan", "scream", "yell", "shout", "hurt", "pain", "male", "female", "npc",
        ),
        "music" to setOf("music", "bgm", "song", "theme", "track", "soundtrack"),
        "ambience" to setOf("ambience", "ambient", "ambiance", "atmos", "atmosphere", "wind", "rain", "storm", "crowd", "forest"),
        "ui-sfx" to setOf("ui", "menu", "click", "button", "hover", "select", "confirm", "cancel", "beep", "notify", "notification", "tap"),
        "sfx" to setOf(
            "sfx", "sound", "effect", "effects", "fx", "impact", "hit", "punch", "thump", "thud", "whoosh", "whsh", "whoo*",
            "swoosh", "swish", "explosion", "explode", "blast", "boom", "bang", "footstep", "step", "gun", "shot", "laser",
            "zap", "coin", "pickup", "jump", "land", "door", "water", "splash", "magic", "spell", "sword", "slash", "swing",
            "alarm", "crash",
        ),
    )

    /** Tag → keywords. Any keyword hit gives the tag. */
    private val tags: Map<String, Set<String>> = linkedMapOf(
        "impact" to setOf("impact", "hit", "punch", "thump", "thud", "smack"),
        "whoosh" to setOf("whoosh", "whsh", "whoo*", "swoosh", "swish"),
        "explosion" to setOf("explosion", "explode", "blast", "boom", "bang"),
        "footstep" to setOf("footstep", "step"),
        "hurt" to setOf("hurt", "pain", "ouch"),
        "grunt" to setOf("grunt", "groan"),
        "death" to setOf("death", "die", "dying", "dead"),
        "scream" to setOf("scream", "yell", "shout", "cry"),
        "vox" to setOf("vox*", "voice", "vo", "dialogue", "dialog", "speech", "sentence", "phrase"),
        "announcer" to setOf("announcer"),
        "male" to setOf("male"),
        "female" to setOf("female"),
        "click" to setOf("click", "tap", "hover", "select", "confirm", "cancel", "beep"),
        "coin" to setOf("coin", "pickup"),
        "jump" to setOf("jump", "land"),
        "gun" to setOf("gun", "shot", "gunshot", "rifle", "pistol"),
        "laser" to setOf("laser", "zap"),
        "magic" to setOf("magic", "spell"),
        "water" to setOf("water", "splash"),
        "door" to setOf("door"),
        "sword" to setOf("sword", "slash", "swing"),
        "music" to setOf("music", "bgm", "song", "theme", "track", "soundtrack"),
        "ambience" to setOf("ambience", "ambient", "ambiance", "atmos", "atmosphere"),
    )

    /** Tags a pack name may give to everything in the pack. The others must come from the file or folder name. */
    private val packTags = setOf("music", "ambience", "vox")

    private val SPLIT = Regex("""[^\p{L}\p{N}]+""")

    /**
     * A UCS CatID: category abbreviation plus SubCategory (`FGHTImpt`, `GOREBone`, `SCIWeap`, `VOXEfrt`).
     * A bare abbreviation (`WHSH`) is not matched; it is too easily an ordinary all-caps word.
     */
    private val UCS_CATID = Regex("""^([A-Z]{2,5})([A-Z][a-z]+)\b""")

    /** UCS category abbreviation → category. Every other UCS category is a sound effect. */
    private val UCS_CATEGORIES = mapOf("VOX" to "voice", "AMB" to "ambience", "UI" to "ui-sfx")

    /** The category implied by a UCS CatID at the start of [name], or null when there is none. */
    fun ucsCategory(name: String): String? {
        val m = UCS_CATID.find(name.trimStart()) ?: return null
        return UCS_CATEGORIES[m.groupValues[1]] ?: "sfx"
    }

    /** Derives the category and tags from an asset's own [names] (file name first, then folder path) and its [pack] name. */
    fun derive(names: List<String>, pack: String? = null): Result {
        val ownWords = wordsOf(names)
        val words = ownWords + wordsOf(listOfNotNull(pack))
        var best: String? = null
        var bestHits = 0
        for ((category, keywords) in categories) {
            val hits = keywords.count { matches(words, it) }
            if (hits > bestHits) { best = category; bestHits = hits }
        }
        val tagNames = tags.filter { (tag, keywords) ->
            val from = if (tag in packTags) words else ownWords
            keywords.any { matches(from, it) }
        }.keys.sorted()
        return Result(best ?: names.firstOrNull()?.let(::ucsCategory), tagNames)
    }

    private fun wordsOf(names: List<String>): Set<String> =
        names.flatMap { Grouper.splitWords(it).lowercase().split(SPLIT) }.filter { it.isNotEmpty() }.toSet()

    private fun matches(words: Set<String>, keyword: String): Boolean =
        if (keyword.endsWith("*")) {
            val prefix = keyword.dropLast(1)
            words.any { it.startsWith(prefix) }
        } else {
            words.any { it == keyword || it == keyword + "s" || it == keyword + "es" }
        }
}
