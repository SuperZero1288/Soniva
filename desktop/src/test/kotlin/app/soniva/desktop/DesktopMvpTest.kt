package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.desktop.ui.AppThemeWeights
import app.soniva.desktop.ui.DesktopEqStudioLogic
import app.soniva.desktop.ui.DesktopMaterialThemeState
import app.soniva.desktop.ui.DesktopPreviewMath
import app.soniva.desktop.ui.DesktopSettingsCat
import app.soniva.desktop.ui.DesktopTitleScrollMath
import app.soniva.desktop.ui.PlayerThemeWeights
import app.soniva.desktop.ui.SonivaBrandIcon
import app.soniva.desktop.ui.SonivaIconCache
import app.soniva.desktop.ui.SonivaSnackController
import app.soniva.player.CustomEqStore
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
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
        assertTrue(measureGain(75.0, 0f, 1f) < measureGain(75.0, 1f, 1f) * 0.20)
        assertTrue(measureGain(8000.0, 1f, 0f) < measureGain(8000.0, 1f, 1f) * 0.20)
        assertTrue(measureGain(1200.0, 0f, 1f) > 0.45)
    }

    @Test
    fun desktopMediaProbeExtractsWavMetaWaveformAndOutroSilence() {
        val dir = Files.createTempDirectory("soniva-probe-test").toFile()
        try {
            val wav = File(dir, "Artist Name - Song Title.wav")
            writeTonePlusSilenceWav(wav, sampleRate = 8000, toneSec = 22.0, silenceSec = 6.0)

            val meta = DesktopMediaProbe.probeMetadata(wav)
            assertEquals("Song Title", meta.title)
            assertEquals("Artist Name", meta.artist)
            assertEquals(28, meta.durationSec)

            val wave = DesktopMediaProbe.extractWaveform(wav, 28_000L, bins = 64)
            assertNotNull(wave)
            assertEquals(64, wave!!.size)
            assertTrue(wave[10] > 0.8f)
            assertTrue(wave[60] <= 0.10f)

            val trimMs = DesktopMediaProbe.analyzeOutroSilence(wav, 28_000L)
            assertNotNull(trimMs)
            assertTrue("Expected trim near 22-23s, got $trimMs", trimMs!! in 21_500L..23_800L)

            val beatWav = File(dir, "128bpm_click.wav")
            writeBeatPulseWav(beatWav, sampleRate = 22050, bpm = 128.0, durationSec = 24.0)
            // Verify automatic BPM analysis works even when durationMs == 0L (unprobed local or stream file)!
            val detectedBpm = DesktopMediaProbe.analyzeLocalBpm(beatWav, durationMs = 0L)
            assertNotNull("Automatic local BPM analysis must detect rhythmic pulse", detectedBpm)
            assertTrue("Expected BPM near 128, got $detectedBpm", detectedBpm!! in 125f..131f)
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
    fun composeVectorIconCacheAndMaterialThemeResolveCleanly() {
        val dir = Files.createTempDirectory("soniva-compose-test").toFile()
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            DesktopMaterialThemeState.syncFromPrefs()
            DesktopMaterialThemeState.themeMode = 2
            val darkSch = DesktopMaterialThemeState.currentCoreScheme()
            assertTrue(darkSch.dark)
            DesktopMaterialThemeState.themeMode = 1
            val lightSch = DesktopMaterialThemeState.currentCoreScheme()
            assertFalse(lightSch.dark)
            assertTrue("Player scheme must stay dark in Material mode", DesktopMaterialThemeState.currentPlayerScheme().dark)

            listOf(AppTheme.MATERIAL, AppTheme.SOLID, AppTheme.GRAPHITE, AppTheme.EVERYTHING).forEach { th ->
                Prefs.appTheme = th
                DesktopMaterialThemeState.syncFromPrefs()
                assertNotNull(DesktopMaterialThemeState.currentCoreScheme())
            }
            Prefs.appTheme = AppTheme.MATERIAL
            DesktopMaterialThemeState.syncFromPrefs()

            assertEquals(72f, SonivaBrandIcon.vector.viewportWidth, 0.01f)
            assertEquals(7, DesktopSettingsCat.entries.size)

            listOf(Ic.PLAY, Ic.PAUSE, Ic.HOME, Ic.HOME_O, Ic.SEARCH, Ic.LIBRARY, Ic.LIBRARY_O, Ic.SETTINGS, Ic.LYRICS, Ic.QUEUE, Ic.EXPLORE, Ic.DISCORD, Ic.PALETTE, Ic.EQUALIZER, Ic.GOOGLE_G, Ic.CLOUD, Ic.FAV).forEach { path ->
                val vec = SonivaIconCache.vectorFor(path)
                assertEquals(24f, vec.viewportWidth, 0.01f)
            }
            listOf(
                "fonts/Geist-Regular.ttf",
                "fonts/Geist-SemiBold.ttf",
                "fonts/GeistMono-Regular.ttf",
                "fonts/GenZenGothicKai.ttf",
                "soniva_icon.png",
                "soniva_supernova.png",
            ).forEach { res ->
                assertNotNull("Missing bundled resource $res", javaClass.classLoader.getResource(res))
            }
            assertFalse("WM influence toggle must default to OFF (false)", DesktopMaterialThemeState.wmManaged)
            assertEquals(10f, DesktopTitleScrollMath.wrapOffset(210f, 200f), 0.01f)
            assertEquals(175f, DesktopTitleScrollMath.wrapOffset(-25f, 200f), 0.01f)

            // Verify single-spring 4-theme simplex weights & Light/Dark Everything player isolation!
            val wMid = AppThemeWeights.lerp(AppThemeWeights.targetFor(AppTheme.MATERIAL), AppThemeWeights.targetFor(AppTheme.SOLID), 0.5f)
            assertEquals(1f, wMid.material + wMid.solid + wMid.graphite + wMid.everything, 0.001f)
            assertEquals(0.5f, wMid.solid, 0.001f)
            Prefs.playerArtTheme = PlayerTheme.EVERYTHING
            DesktopMaterialThemeState.themeMode = 1 // Light mode
            DesktopMaterialThemeState.syncFromPrefs()
            DesktopMaterialThemeState.themeMode = 1
            assertTrue("Everything jacket must honor Light mode plinth", DesktopMaterialThemeState.isEverythingPlayerLight())
            assertFalse("Light Everything player scheme must be light", DesktopMaterialThemeState.currentPlayerScheme().dark)
            Prefs.playerArtTheme = PlayerTheme.MATERIAL
            DesktopMaterialThemeState.syncFromPrefs()
            val pw = PlayerThemeWeights.targetFor(PlayerTheme.EVERYTHING, PlayerTheme.LEAN)
            assertEquals(1f, pw.evArt, 0.001f)
            assertEquals(1f, pw.leanCtrl, 0.001f)

            // Verify horizontal-first dual preview framing math
            assertTrue(DesktopPreviewMath.DEFAULT_LANDSCAPE_ASPECT > 1.6f)
            assertTrue(DesktopPreviewMath.stackHorizontalsVertically(480f, 540f))
            assertFalse(DesktopPreviewMath.stackHorizontalsVertically(760f, 232f))

            // Verify PC Studio EQ zero-popup auto-forking from built-in preset & in-place custom update!
            CustomEqStore.initAndSyncActive()
            val boosted = FloatArray(EqPresets.BAND_COUNT) { if (it == 0) 6.5f else 0f }
            val forked = DesktopEqStudioLogic.ensureEditableCustomPreset(selectedId = 0, newBands = boosted, preferredColorIdx = 2)
            assertTrue("Built-in preset edit must auto-fork to custom ID", EqPresets.isCustomId(forked.id))
            assertEquals(2, forked.colorIdx)
            assertEquals(6.5f, EqPresets.parseBands(forked.bandsRaw)[0], 0.01f)
            val tweaked = FloatArray(EqPresets.BAND_COUNT) { if (it == 9) 4.0f else 0f }
            val updatedInPlace = DesktopEqStudioLogic.ensureEditableCustomPreset(selectedId = forked.id, newBands = tweaked, preferredColorIdx = 2)
            assertEquals("Editing an active custom preset must update in-place without extra forks", forked.id, updatedInPlace.id)
            assertEquals(4.0f, EqPresets.parseBands(updatedInPlace.bandsRaw)[9], 0.01f)
            assertEquals(Ic.FAV to false, SonivaSnackController.inferMobileSnackIcon("高く評価しました"))
            assertEquals(Ic.WARNING to true, SonivaSnackController.inferMobileSnackIcon("読み込みに失敗しました"))
            assertEquals(Ic.EQUALIZER to false, SonivaSnackController.inferMobileSnackIcon("イコライザを更新"))
            if (System.getProperty("os.name", "").lowercase().contains("win")) {
                val wmf = WinMediaFoundationLocator.find()
                assertNotNull("Bundled Windows Media Foundation decoder must extract cleanly", wmf)
                val wav = File(dir, "wmf_url_test.wav")
                writeSineWav(wav, sampleRate = 44100, channels = 2, durationSec = 0.2, freqHz = 440.0)
                val captured = AtomicInteger(0)
                val errRef = AtomicReference<String?>(null)
                val done = CountDownLatch(1)
                val deck = JvmPcmDseeDeck(sinkFactory = { _, _, _ -> captureSink(captured) })
                deck.setOnPreparedListener { it.start() }
                deck.setOnCompletionListener { done.countDown() }
                deck.setOnErrorListener { _, w, e -> errRef.set("WMF deck error $w/$e"); done.countDown(); true }
                // Use setDataSourceUrl (routes through openFfmpegStream -> WinMediaFoundationLocator when FFmpeg is absent)
                deck.setDataSourceUrl(wav.toURI().toString())
                deck.prepareAsync()
                assertTrue("Windows Media Foundation decoder should decode URL stream", done.await(6, TimeUnit.SECONDS))
                assertEquals(null, errRef.get())
                assertTrue("Expected decoded PCM bytes > 20000, got ${captured.get()}", captured.get() > 20_000)
                deck.release()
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

    private fun writeBeatPulseWav(file: File, sampleRate: Int, bpm: Double, durationSec: Double) {
        val totalFrames = (sampleRate * durationSec).toInt()
        val framesPerBeat = sampleRate * 60.0 / bpm
        val pulseFrames = (sampleRate * 0.045).toInt()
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
        for (f in 0 until totalFrames) {
            val posInBeat = (f % framesPerBeat).toInt()
            val sample = if (posInBeat < pulseFrames) {
                val env = 1.0 - (posInBeat.toDouble() / pulseFrames)
                (sin(2.0 * PI * 140.0 * f / sampleRate) * 26000.0 * env).toInt().toShort()
            } else 0
            bb.putShort(sample)
        }
        file.writeBytes(bb.array())
    }
}
