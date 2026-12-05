package io.github.edwiny.assetbrowser.media

import io.github.edwiny.assetbrowser.service.AssetDetail
import io.github.edwiny.assetbrowser.service.AssetService
import org.slf4j.LoggerFactory
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.io.path.exists
import kotlin.math.max
import kotlin.math.min

/** A rendered preview image for an AI client. */
data class PreviewImage(val bytes: ByteArray, val mimeType: String, val caption: String)

/**
 * Renders compact previews that an AI model can look at: image thumbnails, animation contact sheets,
 * audio waveforms and font specimens. Everything is kept small (≤ 768 px) to save context.
 */
class PreviewRenderer(private val assets: AssetService, private val thumbs: Thumbnailer) {
    private val log = LoggerFactory.getLogger(PreviewRenderer::class.java)

    companion object {
        private val CHECKER_A = Color(0x3a, 0x3a, 0x3a)
        private val CHECKER_B = Color(0x2c, 0x2c, 0x2c)
        private val ffmpeg: String? by lazy { findOnPath("ffmpeg") }

        private fun findOnPath(exe: String): String? = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator)
            .flatMap { listOf(Path.of(it, "$exe.exe"), Path.of(it, exe)) }
            .firstOrNull { runCatching { Files.isRegularFile(it) }.getOrDefault(false) }?.toString()
    }

    fun render(a: AssetDetail): PreviewImage? = try {
        when (a.kind) {
            "image", "vector", "source" -> imagePreview(a)
            "animation" -> contactSheet(a)
            "audio" -> waveform(a)
            "font" -> fontSpecimen(a)
            else -> null
        }
    } catch (e: Exception) {
        log.debug("Preview failed for {}: {}", a.id, e.message)
        null
    }

    /** Several assets in one labelled grid, so a model can classify a batch from a single image. */
    fun grid(items: List<AssetDetail>, cell: Int = 160): PreviewImage? {
        val tiles = items.mapNotNull { a -> loadTile(a, cell)?.let { a to it } }
        if (tiles.isEmpty()) return null
        val cols = min(6, tiles.size)
        val rows = (tiles.size + cols - 1) / cols
        val label = 18
        val out = BufferedImage(cols * cell, rows * (cell + label), BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics().apply { hints() }
        g.color = Color(0x20, 0x20, 0x20); g.fillRect(0, 0, out.width, out.height)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 12)
        tiles.forEachIndexed { i, (a, img) ->
            val x = (i % cols) * cell
            val y = (i / cols) * (cell + label)
            checker(g, x, y, cell, cell)
            g.drawImage(img, x + (cell - img.width) / 2, y + (cell - img.height) / 2, null)
            g.color = Color.WHITE
            g.drawString(clip("#${a.id} ${a.name}", g, cell - 6), x + 3, y + cell + 13)
        }
        g.dispose()
        return PreviewImage(png(out), "image/png", "Grid of ${tiles.size} assets, labelled #id name")
    }

    // ---- images ---------------------------------------------------------------------------------

    private fun preferred(a: AssetDetail) = a.files.firstOrNull { it.id == a.preferredFileId } ?: a.files.firstOrNull()

    private fun decode(fileId: Long, max: Int): BufferedImage? {
        val f = assets.resolveFile(fileId) ?: return null
        if (!f.path.exists()) return null
        if (f.ext == "svg") return null
        val src = when (val r = thumbs.thumbnail(f, max)) {
            is Thumbnailer.Result.Original -> r.path
            is Thumbnailer.Result.Cached -> r.path
            Thumbnailer.Result.Unsupported -> return null
        }
        val img = ImageIO.read(src.toFile()) ?: return null
        return fit(img, max)
    }

    private fun imagePreview(a: AssetDetail): PreviewImage? {
        val f = preferred(a) ?: return null
        val img = decode(f.id, 512) ?: return null
        val out = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        checker(g, 0, 0, img.width, img.height)
        g.drawImage(img, 0, 0, null); g.dispose()
        val dims = if (f.width != null && f.height != null) " (${f.width}x${f.height})" else ""
        return PreviewImage(png(out), "image/png", "${a.name}$dims on a checkerboard (transparent areas)")
    }

    private fun loadTile(a: AssetDetail, cell: Int): BufferedImage? = when (a.kind) {
        "audio" -> waveformImage(a, cell, cell / 2)
        else -> preferred(a)?.let { decode(it.id, cell) }
    }

    private fun contactSheet(a: AssetDetail): PreviewImage? {
        val chosen = preferred(a) ?: return null
        val frames = a.files.filter { it.role == "frame" && it.variant == chosen.variant }.sortedBy { it.frameIndex ?: 0 }
        if (frames.isEmpty()) return imagePreview(a)
        val pick = if (frames.size <= 12) frames else (0 until 12).map { frames[it * (frames.size - 1) / 11] }
        val cell = 128
        val imgs = pick.mapNotNull { decode(it.id, cell) }
        if (imgs.isEmpty()) return null
        val cols = min(6, imgs.size)
        val rows = (imgs.size + cols - 1) / cols
        val out = BufferedImage(cols * cell, rows * cell, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics().apply { hints() }
        imgs.forEachIndexed { i, img ->
            val x = (i % cols) * cell
            val y = (i / cols) * cell
            checker(g, x, y, cell, cell)
            g.drawImage(img, x + (cell - img.width) / 2, y + (cell - img.height) / 2, null)
        }
        g.dispose()
        return PreviewImage(png(out), "image/png", "${a.name}: ${imgs.size} of ${frames.size} frames, left to right, top to bottom")
    }

    // ---- audio ----------------------------------------------------------------------------------

    /** Mono samples in -1..1, downsampled to ~8 kHz, at most 60 s. */
    private fun samples(path: Path, ext: String): FloatArray? {
        if (ext in setOf("wav", "aif", "aiff", "au")) {
            runCatching { return javaSound(path) }.onFailure { log.debug("javax.sound can't read {}: {}", path, it.message) }
        }
        val exe = ffmpeg ?: return null
        val proc = ProcessBuilder(exe, "-v", "quiet", "-t", "60", "-i", path.toString(), "-ac", "1", "-ar", "8000", "-f", "s16le", "-")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val bytes = proc.inputStream.use { it.readBytes() }
        if (!proc.waitFor(30, TimeUnit.SECONDS)) { proc.destroyForcibly(); return null }
        if (bytes.size < 4) return null
        return FloatArray(bytes.size / 2) { i -> ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort() / 32768f }
    }

    private fun javaSound(path: Path): FloatArray {
        AudioSystem.getAudioInputStream(path.toFile()).use { raw ->
            val target = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, raw.format.sampleRate, 16, raw.format.channels, raw.format.channels * 2, raw.format.sampleRate, false)
            AudioSystem.getAudioInputStream(target, raw).use { pcm ->
                val ch = target.channels
                val step = max(1, (target.sampleRate / 8000f).toInt())
                val maxFrames = (target.sampleRate * 60).toLong()
                val buf = pcm.readNBytes((maxFrames * ch * 2).coerceAtMost(Int.MAX_VALUE.toLong() - 8).toInt())
                val frames = buf.size / (ch * 2)
                return FloatArray(frames / step) { i ->
                    val off = i * step * ch * 2
                    var sum = 0f
                    for (c in 0 until ch) {
                        val o = off + c * 2
                        sum += ((buf[o].toInt() and 0xff) or (buf[o + 1].toInt() shl 8)).toShort() / 32768f
                    }
                    sum / ch
                }
            }
        }
    }

    private fun waveformImage(a: AssetDetail, w: Int, h: Int): BufferedImage? {
        val f = preferred(a) ?: return null
        val resolved = assets.resolveFile(f.id) ?: return null
        val s = samples(resolved.path, resolved.ext) ?: return null
        if (s.isEmpty()) return null
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics().apply { hints() }
        g.color = Color(0x1c, 0x22, 0x2b); g.fillRect(0, 0, w, h)
        g.color = Color(0x3a, 0x44, 0x52); g.drawLine(0, h / 2, w, h / 2)
        g.color = Color(0x5c, 0xc8, 0xff)
        val per = max(1, s.size / w)
        for (x in 0 until w) {
            val from = x * s.size / w
            val to = min(s.size, from + per)
            var lo = 0f; var hi = 0f
            for (i in from until to) { lo = min(lo, s[i]); hi = max(hi, s[i]) }
            val y1 = (h / 2 - hi * (h / 2 - 2)).toInt()
            val y2 = (h / 2 - lo * (h / 2 - 2)).toInt()
            g.drawLine(x, y1, x, max(y1, y2))
        }
        g.dispose()
        return out
    }

    private fun waveform(a: AssetDetail): PreviewImage? {
        val img = waveformImage(a, 640, 140) ?: return null
        val dur = a.durationMs?.let { "%.2f s".format(it / 1000.0) } ?: "unknown length"
        return PreviewImage(png(img), "image/png", "Waveform of ${a.name} ($dur, amplitude envelope over time)")
    }

    // ---- fonts ----------------------------------------------------------------------------------

    private fun fontSpecimen(a: AssetDetail): PreviewImage? {
        val f = a.files.firstOrNull { it.ext in setOf("ttf", "otf") } ?: return null
        val path = assets.resolveFile(f.id)?.path ?: return null
        val font = Font.createFont(Font.TRUETYPE_FONT, path.toFile())
        val out = BufferedImage(640, 220, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics().apply { hints() }
        g.color = Color.WHITE; g.fillRect(0, 0, out.width, out.height)
        g.color = Color.BLACK
        var y = 50
        for ((size, text) in listOf(40f to "The Quick Brown Fox", 26f to "jumps over the lazy dog", 22f to "0123456789 !?&@#")) {
            g.font = font.deriveFont(size)
            g.drawString(text, 12, y)
            y += (size * 1.6f).toInt()
        }
        g.dispose()
        return PreviewImage(png(out), "image/png", "Specimen of ${font.fontName}")
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun Graphics2D.hints() {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        stroke = BasicStroke(1f)
    }

    private fun checker(g: Graphics2D, x: Int, y: Int, w: Int, h: Int, sq: Int = 8) {
        var yy = 0
        while (yy < h) {
            var xx = 0
            while (xx < w) {
                g.color = if (((xx / sq) + (yy / sq)) % 2 == 0) CHECKER_A else CHECKER_B
                g.fillRect(x + xx, y + yy, min(sq, w - xx), min(sq, h - yy))
                xx += sq
            }
            yy += sq
        }
    }

    /** Scales to fit [max]; tiny pixel art is enlarged with nearest-neighbour so it stays readable. */
    private fun fit(img: BufferedImage, max: Int): BufferedImage {
        val longest = max(img.width, img.height)
        val scale = when {
            longest > max -> max.toDouble() / longest
            longest * 2 <= max -> (max / longest).coerceAtMost(8).toDouble()
            else -> return img
        }
        val w = max(1, (img.width * scale).toInt())
        val h = max(1, (img.height * scale).toInt())
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(
            RenderingHints.KEY_INTERPOLATION,
            if (scale > 1) RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR else RenderingHints.VALUE_INTERPOLATION_BILINEAR,
        )
        g.drawImage(img, 0, 0, w, h, null); g.dispose()
        return out
    }

    private fun clip(s: String, g: Graphics2D, width: Int): String {
        val fm = g.fontMetrics
        if (fm.stringWidth(s) <= width) return s
        var t = s
        while (t.isNotEmpty() && fm.stringWidth("$t…") > width) t = t.dropLast(1)
        return "$t…"
    }

    private fun png(img: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
}
