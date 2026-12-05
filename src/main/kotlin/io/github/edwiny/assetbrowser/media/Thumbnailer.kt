package io.github.edwiny.assetbrowser.media

import io.github.edwiny.assetbrowser.scan.Kinds
import io.github.edwiny.assetbrowser.service.AssetService
import io.github.edwiny.assetbrowser.service.VendorService
import org.slf4j.LoggerFactory
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Semaphore
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Produces cached PNG thumbnails and browser-safe previews. Small browser-native images are served
 * as-is (the UI scales them with `image-rendering: pixelated`); everything else is decoded via
 * ImageIO + TwelveMonkeys and downscaled.
 */
class Thumbnailer(private val cacheDir: Path) {
    private val log = LoggerFactory.getLogger(Thumbnailer::class.java)
    /** Bounds concurrent decodes so a page of huge PSDs can't exhaust the heap. */
    private val decodeSlots = Semaphore(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))

    sealed interface Result {
        data class Original(val path: Path, val contentType: String) : Result
        data class Cached(val path: Path) : Result
        data object Unsupported : Result
    }

    fun thumbnail(file: AssetService.ResolvedFile, size: Int = 256): Result {
        val ext = file.ext
        if (ext == "svg") return Result.Original(file.path, Kinds.mimeType(ext))
        val small = file.width != null && file.height != null && max(file.width, file.height) <= size
        if (ext in Kinds.browserImage && (small || file.size < 48_000)) return Result.Original(file.path, Kinds.mimeType(ext))
        if (ext !in Kinds.browserImage && ext !in Kinds.convertibleImage) return Result.Unsupported
        return render(file, "t$size", size)
    }

    /** Full-size (capped) PNG rendition for formats browsers can't display, e.g. PSD/TGA/TIFF. */
    fun preview(file: AssetService.ResolvedFile): Result {
        if (file.ext in Kinds.browserImage) return Result.Original(file.path, Kinds.mimeType(file.ext))
        if (file.ext !in Kinds.convertibleImage) return Result.Unsupported
        return render(file, "p", 2048)
    }

    private fun render(file: AssetService.ResolvedFile, variant: String, maxSize: Int): Result {
        val hash = VendorService.sha1("${file.path}|${file.size}|${file.mtime}|$variant")
        val out = cacheDir.resolve("thumbs").resolve(hash.take(2)).resolve("$hash.png")
        if (out.exists()) return Result.Cached(out)
        decodeSlots.acquire()
        try {
            if (out.exists()) return Result.Cached(out)
            val img = try { ImageIO.read(file.path.toFile()) } catch (e: Exception) {
                log.debug("Cannot decode {}: {}", file.path, e.message); null
            } ?: return Result.Unsupported
            val scaled = scaleToFit(img, maxSize)
            out.parent.createDirectories()
            val tmp = Files.createTempFile(out.parent, "t", ".tmp")
            ImageIO.write(scaled, "png", tmp.toFile())
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return Result.Cached(out)
        } finally {
            decodeSlots.release()
        }
    }

    companion object {
        /** Downscales with repeated halving (good quality without a dependency); never upscales. */
        fun scaleToFit(src: BufferedImage, maxSize: Int): BufferedImage {
            val longest = max(src.width, src.height)
            if (longest <= maxSize) return toArgb(src)
            val scale = maxSize.toDouble() / longest
            val targetW = (src.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (src.height * scale).roundToInt().coerceAtLeast(1)
            var img = toArgb(src)
            var w = img.width
            var h = img.height
            while (w > targetW || h > targetH) {
                w = max(targetW, w / 2)
                h = max(targetH, h / 2)
                val next = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                val g = next.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                g.drawImage(img, 0, 0, w, h, null)
                g.dispose()
                img = next
            }
            return img
        }

        private fun toArgb(src: BufferedImage): BufferedImage {
            if (src.type == BufferedImage.TYPE_INT_ARGB) return src
            val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
            val g = out.createGraphics()
            g.drawImage(src, 0, 0, null)
            g.dispose()
            return out
        }
    }
}
