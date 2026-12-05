package io.github.edwiny.assetbrowser.scan

import org.jaudiotagger.audio.AudioFileIO
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.logging.Level
import java.util.logging.Logger
import javax.imageio.ImageIO
import javax.imageio.stream.FileImageInputStream
import kotlin.math.roundToLong

data class FileMeta(
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
)

/** Cheap metadata extraction: reads headers only wherever possible. */
object Metadata {
    /** Held strongly: java.util.logging only keeps weak references, so the level would be lost on GC. */
    private val jaudiotaggerLog: Logger = Logger.getLogger("org.jaudiotagger").apply { level = Level.OFF }

    init {
        ImageIO.setUseCache(false)
    }

    val imageExts = setOf("png", "gif", "jpg", "jpeg", "webp", "bmp", "tga", "tif", "tiff", "psd", "ico", "pcx")
    val audioExts = setOf("wav", "ogg", "mp3", "m4a", "flac")

    fun extract(path: Path, ext: String): FileMeta? = when (ext) {
        "png" -> png(path)
        "gif" -> gif(path)
        "wav" -> wav(path) ?: audioTagger(path)
        in imageExts -> imageIo(path)
        in audioExts -> audioTagger(path)
        else -> null
    }

    private fun png(path: Path): FileMeta? = RandomAccessFile(path.toFile(), "r").use { f ->
        val buf = ByteArray(24)
        if (f.read(buf) < 24) return null
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
        if (bb.getLong(0) != -0x76afb1b8f2f5e5f6L) return imageIo(path) // not a real PNG signature
        FileMeta(width = bb.getInt(16), height = bb.getInt(20))
    }

    private fun gif(path: Path): FileMeta? = RandomAccessFile(path.toFile(), "r").use { f ->
        val buf = ByteArray(10)
        if (f.read(buf) < 10 || buf[0] != 'G'.code.toByte()) return null
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        FileMeta(width = bb.getShort(6).toInt() and 0xffff, height = bb.getShort(8).toInt() and 0xffff)
    }

    private fun imageIo(path: Path): FileMeta? = FileImageInputStream(path.toFile()).use { input ->
        val readers = ImageIO.getImageReaders(input)
        if (!readers.hasNext()) return null
        val reader = readers.next()
        try {
            reader.setInput(input, true, true)
            FileMeta(width = reader.getWidth(0), height = reader.getHeight(0))
        } finally {
            reader.dispose()
        }
    }

    /** Parses RIFF/WAVE chunks: fmt (rate, channels, byte rate) and data (size) → duration. */
    private fun wav(path: Path): FileMeta? = RandomAccessFile(path.toFile(), "r").use { f ->
        val header = ByteArray(12)
        if (f.read(header) < 12) return null
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" || String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var sampleRate = 0
        var channels = 0
        var byteRate = 0
        val chunk = ByteArray(8)
        while (f.filePointer + 8 <= f.length()) {
            f.readFully(chunk)
            val id = String(chunk, 0, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            when (id) {
                "fmt " -> {
                    val fmt = ByteArray(minOf(size, 16L).toInt())
                    f.readFully(fmt)
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    channels = bb.getShort(2).toInt()
                    sampleRate = bb.getInt(4)
                    byteRate = bb.getInt(8)
                    f.seek(f.filePointer + size - fmt.size + (size and 1))
                }
                "data" -> {
                    if (byteRate <= 0) return null
                    val dataSize = minOf(size, f.length() - f.filePointer)
                    return FileMeta(
                        durationMs = (dataSize * 1000.0 / byteRate).roundToLong(),
                        sampleRate = sampleRate,
                        channels = channels,
                    )
                }
                else -> f.seek(f.filePointer + size + (size and 1))
            }
        }
        null
    }

    private fun audioTagger(path: Path): FileMeta? {
        val header = AudioFileIO.read(path.toFile()).audioHeader ?: return null
        val seconds = header.preciseTrackLength.takeIf { it > 0 } ?: header.trackLength.toDouble()
        return FileMeta(
            durationMs = (seconds * 1000).roundToLong(),
            sampleRate = header.sampleRateAsNumber,
            channels = header.channels?.let { c -> Regex("""\d+""").find(c)?.value?.toIntOrNull() ?: if (c.contains("stereo", true)) 2 else 1 },
        )
    }
}
