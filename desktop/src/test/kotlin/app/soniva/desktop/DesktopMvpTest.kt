package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.player.DseeMode
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.ui.Ic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class DesktopMvpTest {
    private fun captureSink(bytesCounter: AtomicInteger, rmsOut: AtomicReference<Double>? = null): PcmAudioSink =
        object : PcmAudioSink {
            override val bufferFrames: Int = 2048
            override val queuedFrames: Int = 0
            private var sumSq = 0.0
            private var samples = 0L
            override fun start() {}
            override fun pause() {}
            override fun flush() {}
            override fun drain() {}
            override fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int {
                bytesCounter.addAndGet(length)
                if (rmsOut != null) {
                    var i = offset
                    while (i + 1 < offset + length) {
                        val s = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xFF)).toShort() / 32768.0
                        sumSq += s * s
                        samples++
                        i += 2
                    }
                    if (samples > 0) rmsOut.set(sqrt(sumSq / samples))
                }
                return length
            }
            override fun close() {}
        }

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

            val wav = File(dir, "tone.wav")
            writeSineWav(wav, sampleRate = 48000, channels = 2, durationSec = 0.25, freqHz = 440.0)

            val capturedBytes = AtomicInteger(0)
            val completed = CountDownLatch(1)
            val deck = JvmPcmDseeDeck(sinkFactory = { _, _, _ -> captureSink(capturedBytes) })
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
    fun masterMixerSumsDualDecksSimultaneouslyForCrossfade() {
        val dir = Files.createTempDirectory("soniva-mix-test").toFile()
        val capturedBytes = AtomicInteger(0)
        val rmsRef = AtomicReference(0.0)
        val mixer = DesktopMasterMixer(sinkFactory = { _, _, _ -> captureSink(capturedBytes, rmsRef) })
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            Prefs.dseeEnabled = false
            Prefs.eqEnabled = false

            val wavA = File(dir, "a.wav")
            val wavB = File(dir, "b.wav")
            // Different sample rates (44.1 kHz + 48 kHz) verify simultaneous SRC + tempo + crossfade mixing!
            writeSineWav(wavA, sampleRate = 44100, channels = 2, durationSec = 0.25, freqHz = 330.0)
            writeSineWav(wavB, sampleRate = 48000, channels = 2, durationSec = 0.25, freqHz = 660.0)

            val done = CountDownLatch(2)
            val deckA = JvmPcmDseeDeck(mixer = mixer)
            val deckB = JvmPcmDseeDeck(mixer = mixer)
            deckA.setVolume(0.5f, 0.5f)
            deckB.setVolume(0.5f, 0.5f)
            deckB.setSpeedIfPlaying(1.06f)
            deckA.setOnPreparedListener { it.start() }
            deckB.setOnPreparedListener { it.start() }
            deckA.setOnCompletionListener { done.countDown() }
            deckB.setOnCompletionListener { done.countDown() }
            deckA.setDataSourceFile(wavA)
            deckB.setDataSourceFile(wavB)
            deckA.prepareAsync()
            deckB.prepareAsync()

            assertTrue("Both decks should finish through shared master mixer", done.await(6, TimeUnit.SECONDS))
            assertTrue("Expected audible mixed RMS > 0.10, got ${rmsRef.get()}", rmsRef.get() > 0.10)
            deckA.release()
            deckB.release()
        } finally {
            mixer.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun deckMixEqAttenuatesBassAndTrebleCleanly() {
        fun measureGain(freqHz: Double, low: Float, high: Float): Double {
            val eq = DeckMixEq(48000.0)
            eq.setLevels(low, high)
            val block = FloatArray(512 * 2)
            var phase = 0.0
            val inc = 2.0 * PI * freqHz / 48000.0
            var sumOut = 0.0
            repeat(12) { rep ->
                for (f in 0 until 512) {
                    val v = sin(phase).toFloat()
                    block[f * 2] = v; block[f * 2 + 1] = v
                    phase += inc
                }
                eq.processStereoInPlace(block, 512)
                if (rep >= 6) {
                    for (f in 0 until 512) sumOut += abs(block[f * 2].toDouble())
                }
            }
            return sumOut / (6 * 512)
        }
        val bassFull = measureGain(75.0, low = 1f, high = 1f)
        val bassCut = measureGain(75.0, low = 0f, high = 1f)
        assertTrue("Expected strong bass cut ($bassCut vs $bassFull)", bassCut < bassFull * 0.20)

        val highFull = measureGain(8000.0, low = 1f, high = 1f)
        val highCut = measureGain(8000.0, low = 1f, high = 0f)
        assertTrue("Expected strong treble cut ($highCut vs $highFull)", highCut < highFull * 0.20)

        val midDuringBassCut = measureGain(1200.0, low = 0f, high = 1f)
        assertTrue("Midrange should stay intact during bass cut ($midDuringBassCut)", midDuringBassCut > 0.45)
    }

    @Test
    fun desktopMediaProbeExtractsWavMetaWaveformAndOutroSilence() {
        val dir = Files.createTempDirectory("soniva-probe-test").toFile()
        try {
            // 28s WAV: 22s audible 440Hz tone + 6s trailing silence
            val wav = File(dir, "Artist Name - Song Title.wav")
            writeTonePlusSilenceWav(wav, sampleRate = 8000, toneSec = 22.0, silenceSec = 6.0)

            val meta = DesktopMediaProbe.probeMetadata(wav)
            assertEquals("Song Title", meta.title)
            assertEquals("Artist Name", meta.artist)
            assertEquals(28, meta.durationSec)

            val wave = DesktopMediaProbe.extractWaveform(wav, 28_000L, bins = 64)
            assertNotNull("Waveform should be extracted from WAV", wave)
            assertEquals(64, wave!!.size)
            assertTrue("Audible section should have high energy", wave[10] > 0.8f)
            assertTrue("Trailing silence should sit at WaveformMath floor (0.08), got ${wave[60]}", wave[60] <= 0.10f)

            val trimMs = DesktopMediaProbe.analyzeOutroSilence(wav, 28_000L)
            assertNotNull("Outro silence trim point should be detected", trimMs)
            assertTrue("Expected trim near 22-23s, got $trimMs", trimMs!! in 21_500L..23_800L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corePlayerWithDesktopPlayerHostPlaysLocalQueue() {
        val dir = Files.createTempDirectory("soniva-player-test").toFile()
        val capturedBytes = AtomicInteger(0)
        val mixer = DesktopMasterMixer(sinkFactory = { _, _, _ -> captureSink(capturedBytes) })
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            Player.installHost(DesktopPlayerHost(mixer = mixer))
            Prefs.dseeEnabled = false
            Prefs.eqEnabled = false

            val wav1 = File(dir, "Track One.wav")
            writeSineWav(wav1, sampleRate = 48000, channels = 2, durationSec = 0.25, freqHz = 520.0)
            val song = DesktopLocalLibrary.registerFile(wav1, persist = false)

            val playingLatch = CountDownLatch(1)
            val listener = object : PlayerListener {
                override fun onPlayerState() {
                    if (Player.state == PState.PLAYING) playingLatch.countDown()
                }
            }
            Player.addListener(listener)
            try {
                Player.playQueue(listOf(song), 0, "Test")
                assertTrue("Player should reach PLAYING via DesktopPlayerHost", playingLatch.await(5, TimeUnit.SECONDS))
                assertEquals(song.videoId, Player.current?.videoId)
            } finally {
                Player.removeListener(listener)
                Player.stop()
            }
        } finally {
            mixer.shutdown()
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

    @Test
    fun desktopImageLoaderAndSupernovaRenderCleanlyOffscreen() {
        val src = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply {
            val g = createGraphics()
            g.color = java.awt.Color(240, 80, 140)
            g.fillRect(0, 0, 64, 64)
            g.color = java.awt.Color(40, 180, 255)
            g.fillOval(12, 12, 40, 40)
            g.dispose()
        }
        assertNotNull("Artwork seed should be extracted", DesktopImageLoader.extractSeed(src))
        val blur = DesktopImageLoader.makeBlurredBackdrop(src, 32, 3)
        assertEquals(32, blur.width)
        val solid = DesktopImageLoader.composeSolidBleed(src, 160, 100)
        assertEquals(160, solid.width)
        val frostDark = DesktopImageLoader.makeNothingFrosted(src, dark = true, size = 48)
        val frostLight = DesktopImageLoader.makeNothingFrosted(src, dark = false, size = 48)
        assertEquals(48, frostDark.width)
        assertEquals(48, frostLight.width)

        val lettering = DesktopImageLoader.loadBundledPng("soniva_supernova.png")
        assertNotNull("Bundled soniva_supernova.png should load from desktop resources", lettering)

        val canvas = java.awt.image.BufferedImage(320, 240, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val g2 = canvas.createGraphics()
        try {
            val novaArt = DesktopSupernovaArt()
            novaArt.draw(g2, 320f, 240f, age = 1.2f, tilt = 0.2f)
            novaArt.draw(g2, 320f, 240f, age = 2.0f, tilt = 0f, compression = 0.8f, novaAge = 0.5f)
            novaArt.draw(g2, 320f, 240f, age = 3.0f, tilt = 0f, novaAge = 1.8f)
            DesktopSonivaLogo.drawBadge(g2, 160f, 120f, 64f, 0xFF6750A4.toInt(), 0xFFFFFFFF.toInt())
        } finally {
            g2.dispose()
        }

        val qr = SonivaQrPanel("https://www.google.com/device", 140)
        assertNotNull("QR grid should encode device URL", qr.grid)
    }

    @Test
    fun desktopThemeTransitionsAcrossAllFourThemes() {
        val dir = Files.createTempDirectory("soniva-theme-test").toFile()
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            for (t in app.soniva.AppTheme.PICKER_ORDER) {
                Prefs.appTheme = t
                DesktopTheme.transitionTo(animate = false)
                assertTrue("Theme scheme should remain opaque surface", (DesktopTheme.scheme.surface ushr 24) == 0xFF)
            }
        } finally {
            dir.deleteRecursively()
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
        bb.putShort(1)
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

    private fun writeTonePlusSilenceWav(file: File, sampleRate: Int, toneSec: Double, silenceSec: Double) {
        val toneFrames = (sampleRate * toneSec).toInt()
        val silFrames = (sampleRate * silenceSec).toInt()
        val totalFrames = toneFrames + silFrames
        val dataBytes = totalFrames * 2
        val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataBytes)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1)
        bb.putShort(1)
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)
        bb.putShort(2)
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataBytes)
        for (f in 0 until toneFrames) {
            bb.putShort((sin(2.0 * PI * 440.0 * f / sampleRate) * 18000.0).toInt().toShort())
        }
        for (f in 0 until silFrames) bb.putShort(0)
        file.writeBytes(bb.array())
    }
}
