package io.github.edwiny.assetbrowser.service

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class VendorConvertTest {
    /** A minimal RIFF/WAVE file: fmt chunk plus `dataBytes` of silence. */
    private fun wav(bits: Int, rate: Int, channels: Int, format: Int = 1, dataBytes: Int = 3 * 4800): ByteArray {
        val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16)
        bb.putShort(format.toShort()).putShort(channels.toShort()).putInt(rate)
        bb.putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
        bb.put("data".toByteArray()).putInt(dataBytes).put(ByteArray(dataBytes))
        return bb.array()
    }

    private fun temp(name: String, bytes: ByteArray): Path {
        val dir = Files.createTempDirectory("gab-vendor-test")
        return dir.resolve(name).also { Files.write(it, bytes) }
    }

    private fun ffmpegAvailable(): Boolean = try {
        ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor() == 0
    } catch (e: Exception) {
        false
    }

    @Test
    fun `reads the sample format of a wav header`() {
        val f = VendorService.wavFormat(temp("a.wav", wav(bits = 24, rate = 192000, channels = 1)))
        assertEquals(VendorService.Companion.WavFormat(pcm = true, bitsPerSample = 24, sampleRate = 192000, channels = 1), f)
    }

    @Test
    fun `warns about wav files libGDX cannot load and stays quiet about 16-bit PCM`() {
        val bad = temp("hit.wav", wav(bits = 24, rate = 192000, channels = 1))
        val warning = assertNotNull(VendorService.loadWarning(bad.toString()))
        assertTrue(warning.startsWith("hit.wav is 24-bit PCM WAV at 192.0 kHz"), warning)
        assertTrue(warning.contains("convert"), warning)
        assertNull(VendorService.loadWarning(temp("ok.wav", wav(bits = 16, rate = 44100, channels = 2)).toString()))
        assertTrue(VendorService.loadWarning(temp("float.wav", wav(bits = 32, rate = 48000, channels = 1, format = 3)).toString())!!.contains("non-PCM"))
    }

    @Test
    fun `converted copies get the new extension`() {
        assertEquals("hit.ogg", VendorService.outputName("hit.wav", AudioConvert(format = "ogg")))
        assertEquals("hit.wav", VendorService.outputName("hit.wav", null))
    }

    @Test
    fun `convert settings are validated before anything is written`() {
        assertFailsWith<IllegalArgumentException> { AudioConvert(format = "aiff").validate() }
        assertFailsWith<IllegalArgumentException> { AudioConvert(bitDepth = 8).validate() }
        assertFailsWith<IllegalArgumentException> { AudioConvert(sampleRate = 1000).validate() }
        assertFailsWith<IllegalArgumentException> { AudioConvert(format = "ogg", quality = 11.0).validate() }
        AudioConvert(format = "wav", bitDepth = 16, sampleRate = 44100).validate()
    }

    @Test
    fun `ffmpeg converts a 24-bit 192 kHz wav to 16-bit 44100 Hz`() {
        if (!ffmpegAvailable()) return // needs ffmpeg on PATH (or GAB_FFMPEG); the rest of the suite doesn't
        val src = temp("big.wav", wav(bits = 24, rate = 192000, channels = 1))
        val target = src.resolveSibling("big-converted.wav")
        try {
            VendorService.transcode(src, target, AudioConvert(format = "wav", bitDepth = 16, sampleRate = 44100))
            val f = assertNotNull(VendorService.wavFormat(target))
            assertTrue(f.pcm)
            assertEquals(16, f.bitsPerSample)
            assertEquals(44100, f.sampleRate)
        } finally {
            target.deleteIfExists()
        }
    }
}
