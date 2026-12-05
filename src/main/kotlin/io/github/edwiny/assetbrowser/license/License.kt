package io.github.edwiny.assetbrowser.license

import kotlinx.serialization.Serializable

/** Permission flags; null means "not stated / unknown". */
@Serializable
data class LicenseFlags(
    val commercialOk: Boolean? = null,
    val modificationOk: Boolean? = null,
    val attributionRequired: Boolean? = null,
    val noRedistribution: Boolean? = null,
    val noExtraction: Boolean? = null,
    val noLogoUse: Boolean? = null,
    val noNft: Boolean? = null,
)

@Serializable
data class LicenseInfo(
    val spdx: String,
    val name: String,
    val url: String? = null,
    val flags: LicenseFlags = LicenseFlags(),
    val attributionText: String? = null,
)

/**
 * Display level used for badges: green (usable in a commercial game), blue (credit needed), amber (custom
 * terms, read them), red (unknown / non-commercial). No-redistribution clauses are standard for paid store
 * licenses and don't affect shipping a game, so they only show up as warnings.
 */
fun LicenseFlags.level(spdx: String?): String = when {
    spdx == null || spdx == "unknown" -> "red"
    commercialOk == false -> "red"
    spdx == LicenseCatalog.CUSTOM -> "amber"
    attributionRequired == true -> "blue"
    else -> "green"
}

/** Human-readable restriction warnings, used in vendor snippets and MCP results. */
fun LicenseFlags.warnings(): List<String> = buildList {
    if (commercialOk == false) add("non-commercial use only")
    if (attributionRequired == true) add("attribution required")
    if (noRedistribution == true) add("no redistribution of the asset files outside your product")
    if (noExtraction == true) add("players must not be able to extract the asset (pack it, don't ship it loose)")
    if (noLogoUse == true) add("not for logos or trademarks")
    if (noNft == true) add("no NFTs")
}

object LicenseCatalog {
    const val CUSTOM = "LicenseRef-custom"

    private val free = LicenseFlags(commercialOk = true, modificationOk = true, attributionRequired = false)
    private val by = LicenseFlags(commercialOk = true, modificationOk = true, attributionRequired = true)
    private val nc = LicenseFlags(commercialOk = false, modificationOk = true, attributionRequired = true)

    val known: List<LicenseInfo> = listOf(
        LicenseInfo("CC0-1.0", "Creative Commons Zero (public domain)", "https://creativecommons.org/publicdomain/zero/1.0/", free),
        LicenseInfo("CC-BY-3.0", "Creative Commons Attribution 3.0", "https://creativecommons.org/licenses/by/3.0/", by),
        LicenseInfo("CC-BY-4.0", "Creative Commons Attribution 4.0", "https://creativecommons.org/licenses/by/4.0/", by),
        LicenseInfo("CC-BY-SA-3.0", "Creative Commons Attribution-ShareAlike 3.0", "https://creativecommons.org/licenses/by-sa/3.0/", by),
        LicenseInfo("CC-BY-SA-4.0", "Creative Commons Attribution-ShareAlike 4.0", "https://creativecommons.org/licenses/by-sa/4.0/", by),
        LicenseInfo("CC-BY-NC-3.0", "Creative Commons Attribution-NonCommercial 3.0", "https://creativecommons.org/licenses/by-nc/3.0/", nc),
        LicenseInfo("CC-BY-NC-4.0", "Creative Commons Attribution-NonCommercial 4.0", "https://creativecommons.org/licenses/by-nc/4.0/", nc),
        LicenseInfo("OFL-1.1", "SIL Open Font License 1.1", "https://openfontlicense.org", LicenseFlags(commercialOk = true, modificationOk = true, attributionRequired = false)),
        LicenseInfo("MIT", "MIT License", "https://opensource.org/license/mit", by),
        LicenseInfo("Apache-2.0", "Apache License 2.0", "https://www.apache.org/licenses/LICENSE-2.0", by),
        LicenseInfo(
            "LicenseRef-GameDevMarket-Pro", "GameDev Market Pro Licence", "https://www.gamedevmarket.net/terms-conditions/#pro-licence",
            LicenseFlags(
                commercialOk = true, modificationOk = true, attributionRequired = false,
                noRedistribution = true, noExtraction = true, noLogoUse = true, noNft = true,
            ),
        ),
        LicenseInfo(CUSTOM, "Custom license (see license file)"),
    )

    private val byId = known.associateBy { it.spdx.lowercase() }

    fun get(spdx: String?): LicenseInfo? = spdx?.let { byId[it.lowercase()] }

    /** Info for an id, falling back to a custom entry with unknown flags for ids we don't know. */
    fun resolve(spdx: String): LicenseInfo = get(spdx) ?: LicenseInfo(spdx, spdx)
}
