package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.player.DseeMode
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.ui.Ic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.AudioFormat
import kotlin.math.PI
import kotlin.math.sin

class DesktopMvpTest {
    @Test
    fun filePrefStorePersistsAllTypesAndRemovesCleanly() {
        val dir = Files.createTempDirectory("soniva-pref-test").toFile()
        try {
            val file = File(dir, "prefs.json")
            val store1 = FilePrefStore(file)
            store1.putString("k_str", "hello")
            store1.putInt("k_int", 42)
            store1.putLong("k_long", 1234567890123L)
            store1.putFloat("k_float", 3.25f)
            store1.putBoolean("k_bool", true)
            store1.flushSync()

            val store2 = FilePrefStore(file)
            assertEquals("hello", store2.getString("k_str", ""))
            assertEquals(42, store2.getInt("k_int", 0))
            assertEquals(1234567890123L, store2.getLong("k_long", 0L))
            assertEquals(3.25f, store2.getFloat("k_float", 0f), 0.001f)
            assertTrue(store2.getBoolean("k_bool", false))

            store2.remove("k_str")
            assertFalse(store2.contains("k_str"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jvmPcmDseeDeckPlaysWavThroughMasterAudioChainAndSpectrumTap() {
        val dir = Files.createTempDirectory("soniva-audio-test").toFile()
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            Prefs.dseeEnabled = true
            Prefs.dseeMode = DseeMode.DYNAMIC
            Prefs.eqEnabled = true
            Prefs.eqPreset = 3
            Prefs.spectrumEnabled = true
            SpectrumTap.activeReaders++

            // Generate 0.25s stereo 48kHz 16-bit PCM WAV (440 Hz tone)
            val wav = File(dir, "tone.wav")
            writeSineWav(wav, sampleRate = 48000, channels = 2, durationSec = 0.25, freqHz = 440.0)

            val capturedBytes = AtomicInteger(0)
            val completed = CountDownLatch(1)
            val deck = JvmPcmDseeDeck(sinkFactory = { _, _, bufBytes ->
                object : PcmAudioSink {
                    override val bufferFrames: Int = bufBytes / 4
                    override val queuedFrames: Int = 0
                    override fun start() {}
                    override fun pause() {}
                    override fun flush() {}
                    override fun drain() {}
                    override fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int {
                        capturedBytes.addAndGet(length)
                        return length
                    }
                    override fun close() {}
                }
            })
            deck.setOnPreparedListener { it.start() }
            deck.setOnCompletionListener { completed.countDown() }
            deck.setOnErrorListener { _, w, e -> throw AssertionError("Deck error $w/$e") }
            deck.setDataSourceFile(wav)
            deck.prepareAsync()

            assertTrue("Deck should finish playing synthetic WAV", completed.await(5, TimeUnit.SECONDS))
            assertTrue("Expected processed PCM bytes > 40000, got ${capturedBytes.get()}", capturedBytes.get() > 40_000)

            val win = FloatArray(SpectrumMath.FFT_SIZE)
            val sr = SpectrumTap.readSpeakerWindow(win, SpectrumMath.FFT_SIZE)
            assertEquals(48000, sr)
            val re = FloatArray(SpectrumMath.FFT_SIZE)
            val im = FloatArray(SpectrumMath.FFT_SIZE)
            val bands = FloatArray(32)
            SpectrumMath.fftLogBands(win, sr, re, im, bands, 32)
            assertTrue("Expected audible FFT energy in SpectrumTap", (bands.maxOrNull() ?: 0f) > 0.4f)
            deck.release()
        } finally {
            SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun svgPathParserHandlesAllCoreIcons() {
        val paths = listOf(
            Ic.PLAY, Ic.PAUSE, Ic.NEXT, Ic.PREV, Ic.SHUFFLE, Ic.REPEAT, Ic.REPEAT_ONE,
            Ic.SEARCH, Ic.HOME, Ic.LIBRARY, Ic.SETTINGS, Ic.EQUALIZER, Ic.LYRICS, Ic.FOLDER,
            Ic.OPEN_IN_NEW, Ic.DISCORD, Ic.GOOGLE_G, Ic.WAVEFORM, Ic.DOT_GRID,
        )
        for (p in paths) {
            val shape = SvgPath2D.parse(p)
            val bounds = shape.bounds2D
            assertTrue("Icon path produced empty bounds", bounds.width > 0.0 && bounds.height > 0.0)
        }
    }

    private fun writeSineWav(file: File, sampleRate: Int, channels: Int, durationSec: Double, freqHz: Double) {
        val totalFrames = (sampleRate * durationSec).toInt()
        val dataBytes = totalFrames * channels * 2
        val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataBytes)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1) // PCM
        bb.putShort(channels.toShort())
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * channels * 2)
        bb.putShort((channels * 2).toShort())
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataBytes)
        for (f in 0 until totalFrames) {
            val s = (sin(2.0 * PI * freqHz * f / sampleRate) * 18000.0).toInt().toShort()
            repeat(channels) { bb.putShort(s) }
        }
        file.writeBytes(bb.array())
    }
}
