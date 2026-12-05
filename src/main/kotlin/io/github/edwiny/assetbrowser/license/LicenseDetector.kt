package io.github.edwiny.assetbrowser.license

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.slf4j.LoggerFactory
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.text.rtf.RTFEditorKit
import kotlin.io.path.name

data class Detection(
    val info: LicenseInfo,
    val confidence: Double,
    val sourceFile: Path,
    val excerpt: String,
)

/**
 * Finds and classifies license files inside a collection. Text is matched against ordered rules for
 * well-known licenses; anything else that reads like license terms becomes `LicenseRef-custom` with
 * flags pulled from the wording.
 */
object LicenseDetector {
    private val log = LoggerFactory.getLogger(LicenseDetector::class.java)
    private const val MAX_TEXT = 256 * 1024

    private val NAMED = Regex("""(?i)^(_?end_user_license_agreement|licen[cs]e|eula|copying|copyright|terms|credits|attribution)\b|eula|licen[cs]e""")
    private val README = Regex("""(?i)^_?read ?me\b""")
    private val TEXT_EXTS = setOf("txt", "md", "rtf", "pdf", "html", "htm")

    /** Candidate license files, best first. [files] are paths relative to the collection folder. */
    fun candidates(files: List<String>): List<String> =
        files.filter { rel ->
            val name = rel.substringAfterLast('/')
            val ext = name.substringAfterLast('.', "").lowercase()
            ext in TEXT_EXTS && rel.count { it == '/' } <= 3 && (NAMED.containsMatchIn(name) || README.containsMatchIn(name))
        }.sortedWith(compareBy({ if (NAMED.containsMatchIn(it.substringAfterLast('/'))) 0 else 1 }, { it.count { c -> c == '/' } }, { it.length }))

    /** Detects a license from the first candidate whose text looks like license terms. */
    fun detect(collectionDir: Path, files: List<String>): Detection? {
        for (rel in candidates(files).take(6)) {
            val path = collectionDir.resolve(rel)
            val text = try { readText(path) } catch (e: Exception) {
                log.debug("Cannot read {}: {}", path, e.message); null
            } ?: continue
            val readme = !NAMED.containsMatchIn(rel.substringAfterLast('/'))
            classify(text, path, readme)?.let { return it }
        }
        return null
    }

    fun readText(path: Path): String? {
        val ext = path.name.substringAfterLast('.', "").lowercase()
        val text = when (ext) {
            "pdf" -> Loader.loadPDF(path.toFile()).use { doc ->
                PDFTextStripper().apply { endPage = 10 }.getText(doc)
            }
            "rtf" -> Files.newInputStream(path).use { input ->
                val kit = RTFEditorKit()
                val doc = kit.createDefaultDocument()
                kit.read(input, doc, 0)
                doc.getText(0, doc.length)
            }
            "html", "htm" -> decode(Files.readAllBytes(path)).replace(Regex("""(?s)<(script|style).*?</\1>"""), " ").replace(Regex("<[^>]+>"), " ")
            else -> decode(Files.readAllBytes(path))
        }
        return text.take(MAX_TEXT).takeIf { it.isNotBlank() }
    }

    /** UTF-8 when valid, otherwise Windows-1252 (common for older asset packs). */
    private fun decode(bytes: ByteArray): String {
        val body = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size) else bytes
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString()
        } catch (_: CharacterCodingException) {
            String(body, Charset.forName("windows-1252"))
        }
    }

    private data class Rule(val pattern: Regex, val spdx: (MatchResult) -> String, val confidence: Double)

    private val RULES = listOf(
        Rule(Regex("""(?i)\bCC0\b|creative commons zero|publicdomain/zero"""), { "CC0-1.0" }, 0.95),
        Rule(Regex("""(?i)gamedev ?market|gamedevmarket\.net"""), { "LicenseRef-GameDevMarket-Pro" }, 0.85),
        Rule(Regex("""(?i)(attribution[- ]non-?commercial|by-nc)(?:[^0-9]{0,40}?(\d\.\d))?"""), { m -> "CC-BY-NC-" + (m.groupValues[2].ifEmpty { "4.0" }) }, 0.85),
        Rule(Regex("""(?i)(attribution[- ]share ?alike|by-sa)(?:[^0-9]{0,40}?(\d\.\d))?"""), { m -> "CC-BY-SA-" + (m.groupValues[2].ifEmpty { "4.0" }) }, 0.85),
        Rule(Regex("""(?i)(creative commons attribution|creativecommons\.org/licenses/by/)(?:[^0-9]{0,40}?(\d\.\d))?"""), { m -> "CC-BY-" + (m.groupValues[2].ifEmpty { "4.0" }) }, 0.85),
        Rule(Regex("""(?i)SIL Open Font License"""), { "OFL-1.1" }, 0.9),
        Rule(Regex("""(?i)\bMIT License\b|Permission is hereby granted, free of charge"""), { "MIT" }, 0.9),
        Rule(Regex("""(?i)Apache License,? Version 2\.0"""), { "Apache-2.0" }, 0.9),
    )

    private val LICENSE_WORDS = Regex("""(?i)licen[cs]e|eula|terms of use|you (may|can|cannot|may not) (use|sell|redistribute|modify)|commercial|redistribut""")

    /** Wording that only appears in actual license terms; readmes must contain it to count. */
    private val STRONG = Regex(
        """(?i)commercial|redistribut|resell|royalty|terms of use|end user license|\bEULA\b|licen[cs]e:|""" +
            """you (may|cannot|can't|may not|are (not )?(allowed|permitted) to) (use|sell|share|modify|redistribute)""",
    )

    fun classify(text: String, sourceFile: Path, readme: Boolean = false): Detection? {
        val flat = text.replace(Regex("""\s+"""), " ")
        if (readme && !STRONG.containsMatchIn(flat)) return null
        for (rule in RULES) {
            val m = rule.pattern.find(flat) ?: continue
            val base = LicenseCatalog.resolve(rule.spdx(m))
            val info = base.copy(attributionText = attributionText(flat), flags = mergeFlags(base.flags, flagsFrom(flat)))
            return Detection(info, rule.confidence, sourceFile, excerpt(flat, m.range.first))
        }
        if (!LICENSE_WORDS.containsMatchIn(flat)) return null
        val flags = flagsFrom(flat)
        val info = LicenseCatalog.resolve(LicenseCatalog.CUSTOM).copy(flags = flags, attributionText = attributionText(flat))
        return Detection(info, 0.5, sourceFile, excerpt(flat, LICENSE_WORDS.find(flat)?.range?.first ?: 0))
    }

    /** Catalog flags win where they're definite; text fills in what the catalog leaves unknown. */
    private fun mergeFlags(catalog: LicenseFlags, text: LicenseFlags) = LicenseFlags(
        commercialOk = catalog.commercialOk ?: text.commercialOk,
        modificationOk = catalog.modificationOk ?: text.modificationOk,
        attributionRequired = catalog.attributionRequired ?: text.attributionRequired,
        noRedistribution = catalog.noRedistribution ?: text.noRedistribution,
        noExtraction = catalog.noExtraction ?: text.noExtraction,
        noLogoUse = catalog.noLogoUse ?: text.noLogoUse,
        noNft = catalog.noNft ?: text.noNft,
    )

    private val NON_COMMERCIAL = Regex("""(?i)non-?commercial (use|purposes|projects)? ?only|not (be used |allowed )?for commercial|personal use only""")
    private val COMMERCIAL = Regex("""(?i)commercial (use|purposes|projects|games|products)|free and commercial|monetized|commercial and non-?commercial|personal,? educational,? and commercial""")
    private val REDISTRIBUTION = Regex("""(?i)redistribut|resell|re-sell|sublicen[cs]e|share,? transfer|give away|reselling""")
    private val EXTRACTION = Regex("""(?i)extract (the )?(licensed )?asset|to extract""")
    private val LOGO = Regex("""(?i)\blogo\b|trademark|service mark""")
    private val NFT = Regex("""(?i)\bNFTs?\b|non-fungible|blockchain""")
    private val MODIFY = Regex("""(?i)modif(y|ied|ication)|derivative works?|adapt""")
    private val ATTRIBUTION_REQUIRED = Regex("""(?i)(must|required to|shall|need to) (give )?(credit|attribut)|attribution is required|credit is required""")
    private val ATTRIBUTION_OPTIONAL = Regex("""(?i)not (a )?requirement|not required|optional""")

    fun flagsFrom(text: String): LicenseFlags = LicenseFlags(
        commercialOk = when {
            NON_COMMERCIAL.containsMatchIn(text) -> false
            COMMERCIAL.containsMatchIn(text) -> true
            else -> null
        },
        modificationOk = if (MODIFY.containsMatchIn(text)) true else null,
        attributionRequired = when {
            ATTRIBUTION_REQUIRED.containsMatchIn(text) -> true
            Regex("""(?i)credit""").containsMatchIn(text) && ATTRIBUTION_OPTIONAL.containsMatchIn(text) -> false
            else -> null
        },
        noRedistribution = if (REDISTRIBUTION.containsMatchIn(text)) true else null,
        noExtraction = if (EXTRACTION.containsMatchIn(text)) true else null,
        noLogoUse = if (LOGO.containsMatchIn(text)) true else null,
        noNft = if (NFT.containsMatchIn(text)) true else null,
    )

    private val CREDIT_LINE = Regex("""(?i)\b(artist credits?|credits?|attribution|created by|made by)\s*:\s*(\p{L}[^.|•\n\[\]]{2,80}?)(?=\s+-\s|\s{2,}|[.|•\n]|$)""")
    private val NOT_A_CREDIT = Regex("""(?i)copyright|http|www\.|licen[cs]e|required|optional""")

    /** A "Credits: Name" style line, if the text has one. */
    fun attributionText(text: String): String? = CREDIT_LINE.findAll(text)
        .map { it.groupValues[2].trim().trimEnd(',', ';') }
        .firstOrNull { it.isNotEmpty() && !NOT_A_CREDIT.containsMatchIn(it) }

    private fun excerpt(text: String, at: Int): String {
        val start = (at - 200).coerceAtLeast(0)
        return text.substring(start, (start + 700).coerceAtMost(text.length)).trim()
    }
}
