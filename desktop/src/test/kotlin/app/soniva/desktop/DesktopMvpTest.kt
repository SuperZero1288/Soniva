package app.soniva.desktop

import androidx.compose.ui.geometry.Rect
import app.soniva.AppTheme
import app.soniva.MemoryPrefStore
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.desktop.ui.AppThemeWeights
import app.soniva.desktop.ui.DesktopEqStudioLogic
import app.soniva.desktop.ui.DesktopHomePreviewGridMath
import app.soniva.desktop.ui.DesktopJacketSwipeMath
import app.soniva.desktop.ui.DesktopMaterialThemeState
import app.soniva.desktop.ui.DesktopNothingAtmosphere
import app.soniva.desktop.ui.DesktopOdometerMath
import app.soniva.desktop.ui.DesktopOnboardingGate
import app.soniva.desktop.ui.DesktopPlayerMorphMath
import app.soniva.desktop.ui.DesktopPreviewMath
import app.soniva.desktop.ui.DesktopSeekWaveformRenderer
import app.soniva.desktop.ui.DesktopSettingsCat
import app.soniva.desktop.ui.DesktopSmoothScrollMath
import app.soniva.desktop.ui.DesktopSolidBleed
import app.soniva.desktop.ui.DesktopSongMixColumnsMath
import app.soniva.desktop.ui.DesktopStageGeometry
import app.soniva.desktop.ui.DesktopSupernovaShakeMath
import app.soniva.desktop.ui.DesktopTitleScrollMath
import app.soniva.desktop.ui.DesktopWaveformDensityMath
import app.soniva.desktop.ui.LaunchOverlayMode
import app.soniva.desktop.ui.PlayerThemeWeights
import app.soniva.desktop.ui.SONIVA_DESKTOP_VERSION
import app.soniva.desktop.ui.SonivaBrandIcon
import app.soniva.desktop.ui.SonivaIconCache
import app.soniva.desktop.ui.SonivaSnackController
import app.soniva.WaveformPos
import app.soniva.net.GitHubUpdater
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

            // Verify mobile-parity ~48ms local RMS window preserves beat valleys inside a 180s track!
            val sr = 8000
            val pcm = ShortArray(sr * 180) { idx ->
                val binIdx = (idx.toLong() * 64 / (sr * 180)).toInt()
                val inBin = idx - ((binIdx.toLong() * sr * 180) / 64).toInt()
                val binMid = (sr * 180 / 64) / 2
                // Make odd bins quiet specifically at their center (~48ms window) while loud elsewhere
                val quietCenter = (binIdx % 2 == 1) && abs(inBin - binMid) < 300
                if (quietCenter) 150 else 20000
            }
            val dynBins = DesktopMediaProbe.computeWaveformBinsFromPcm(pcm, bins = 64, sampleRate = sr)
            assertTrue("Even bins should remain loud, got ${dynBins[10]}", dynBins[10] > 0.85f)
            assertTrue("Odd bins should capture local ~48ms dynamic dip, got ${dynBins[11]}", dynBins[11] < 0.25f)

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
            assertTrue("Player scheme must reflect Dark mode", DesktopMaterialThemeState.currentPlayerScheme().dark)
            DesktopMaterialThemeState.themeMode = 1
            val lightSch = DesktopMaterialThemeState.currentCoreScheme()
            assertFalse(lightSch.dark)
            assertFalse("Player scheme must reflect Light mode", DesktopMaterialThemeState.currentPlayerScheme().dark)

            listOf(AppTheme.MATERIAL, AppTheme.SOLID, AppTheme.GRAPHITE, AppTheme.EVERYTHING).forEach { th ->
                Prefs.appTheme = th
                DesktopMaterialThemeState.syncFromPrefs()
                assertNotNull(DesktopMaterialThemeState.currentCoreScheme())
            }
            Prefs.appTheme = AppTheme.MATERIAL
            DesktopMaterialThemeState.syncFromPrefs()

            assertEquals(72f, SonivaBrandIcon.vector.viewportWidth, 0.01f)
            assertEquals(56f, SonivaBrandIcon.logoOnlyVector.viewportWidth, 0.01f)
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

    @Test
    fun odometerDrumCounterPropagatesCarriesAndStaysC0Continuous() {
        // 1) Single-digit roll (158 -> 159 at 158.4): hundreds & tens stay locked, ones drum rotates 40%
        val c158 = DesktopOdometerMath.sampleColumns(158.4f)
        assertEquals(3, c158.size)
        assertEquals('1', c158[0].lowerChar); assertEquals(0f, c158[0].fraction, 0.001f)
        assertEquals('5', c158[1].lowerChar); assertEquals(0f, c158[1].fraction, 0.001f)
        assertEquals('8', c158[2].lowerChar); assertEquals('9', c158[2].upperChar); assertEquals(0.4f, c158[2].fraction, 0.001f)

        // 2) Carry propagation (159 -> 160 at 159.65): tens & ones roll together, hundreds stays locked
        val c159 = DesktopOdometerMath.sampleColumns(159.65f)
        assertEquals(3, c159.size)
        assertEquals('1', c159[0].lowerChar); assertEquals(0f, c159[0].fraction, 0.001f)
        assertEquals('5', c159[1].lowerChar); assertEquals('6', c159[1].upperChar); assertEquals(0.65f, c159[1].fraction, 0.001f)
        assertEquals('9', c159[2].lowerChar); assertEquals('0', c159[2].upperChar); assertEquals(0.65f, c159[2].fraction, 0.001f)

        // 3) Digit-count expansion & collapse (0 -> 100 -> 0 across 250 steps): verify C0 width & drum projection invariants
        var prevTotalWidth = DesktopOdometerMath.sampleColumns(0f).sumOf { it.widthFrac.toDouble() }.toFloat()
        for (step in 1..200) {
            val v = step * 0.5f // 0.5 .. 100.0
            val cols = DesktopOdometerMath.sampleColumns(v)
            assertTrue("Columns must never be empty at v=$v", cols.isNotEmpty())
            val totalWidth = cols.sumOf { it.widthFrac.toDouble() }.toFloat()
            assertTrue("Total digit slot width must change smoothly at v=$v (prev=$prevTotalWidth, cur=$totalWidth)", abs(totalWidth - prevTotalWidth) < 0.65f)
            prevTotalWidth = totalWidth
        }

        // Verify boundary continuity right across 99.999 -> 100.000
        val near100 = DesktopOdometerMath.sampleColumns(99.999f)
        val exact100 = DesktopOdometerMath.sampleColumns(100.0f)
        assertEquals(3, near100.size)
        assertEquals(3, exact100.size)
        assertEquals('1', near100[0].upperChar); assertEquals(1f, near100[0].widthFrac, 0.002f)
        assertEquals('1', exact100[0].lowerChar); assertEquals(1f, exact100[0].widthFrac, 0.002f)

        // 4) Tenths reveal & carry (159.95 -> 160.0 in BPM popup mode)
        val tenthsCols = DesktopOdometerMath.sampleColumns(159.95f, tenthsReveal = 1f)
        assertEquals(5, tenthsCols.size) // '1', '5'->'6', '9'->'0', '.', '9'->'0'
        assertEquals('.', tenthsCols[3].lowerChar)
        assertEquals('9', tenthsCols[4].lowerChar); assertEquals('0', tenthsCols[4].upperChar)
        assertTrue(tenthsCols[1].fraction > 0.4f) // Carry propagated from .9 -> .0 into integer 159 -> 160!

        // 5) 3D cylindrical drum foreshortening & roll-scale invariants
        assertEquals(1f, DesktopOdometerMath.drumScaleY(0f), 0.001f)
        assertEquals(0.78f, DesktopOdometerMath.drumScaleY(1f), 0.001f)
        assertEquals(0f, DesktopOdometerMath.drumOffsetY(0f, 20f), 0.001f)
        assertEquals(1f, DesktopOdometerMath.drumGlyphAlpha(0f), 0.001f)
        assertEquals(0f, DesktopOdometerMath.drumGlyphAlpha(1f), 0.001f)
        assertTrue(DesktopOdometerMath.chipRollScale(1f) in 0.90f..0.96f)
    }

    @Test
    fun sevenPartSharedPlayerMorphMatchesEndpointsAndAvoidsCollisions() {
        val barShell = Rect(480f, 768f, 812f, 826f)
        val barArt = Rect(489f, 777f, 529f, 817f)
        val barTitle = Rect(539f, 780f, 700f, 797f)
        val barArtist = Rect(539f, 797f, 700f, 813f)
        val barProg = Rect(500f, 821f, 792f, 824f)
        val barPrev = Rect(706f, 782f, 736f, 812f)
        val barPlay = Rect(738f, 779f, 774f, 815f)
        val barNext = Rect(776f, 782f, 806f, 812f)

        val fullShell = Rect(0f, 0f, 1360f, 840f)
        val fullArt = Rect(80f, 140f, 600f, 660f)
        val fullTitle = Rect(710f, 310f, 1180f, 346f)
        val fullArtist = Rect(710f, 350f, 1180f, 374f)
        val fullSeek = Rect(710f, 430f, 1280f, 468f)
        val fullPrev = Rect(910f, 510f, 960f, 560f)
        val fullPlay = Rect(976f, 501f, 1044f, 569f)
        val fullNext = Rect(1060f, 510f, 1110f, 560f)

        fun eval(p: Float) = DesktopPlayerMorphMath.compute(
            p = p,
            barShell = barShell, barArt = barArt, barTitle = barTitle, barArtist = barArtist,
            barProg = barProg, barPrev = barPrev, barPlay = barPlay, barNext = barNext,
            fullShell = fullShell, fullArt = fullArt, fullTitle = fullTitle, fullArtist = fullArtist,
            fullSeek = fullSeek, fullPrev = fullPrev, fullPlay = fullPlay, fullNext = fullNext,
            arcLiftPx = 16f, clearanceGapPx = 14f,
        )

        val atZero = eval(0f)
        assertEquals(barShell, atZero.shell)
        assertEquals(barArt, atZero.art)
        assertEquals(barTitle, atZero.title)
        assertEquals(barArtist, atZero.artist)
        assertEquals(barProg, atZero.seek)
        assertEquals(barPrev, atZero.prev)
        assertEquals(barPlay, atZero.play)
        assertEquals(barNext, atZero.next)

        val atOne = eval(1f)
        assertEquals(fullShell, atOne.shell)
        assertEquals(fullArt, atOne.art)
        assertEquals(fullTitle, atOne.title)
        assertEquals(fullArtist, atOne.artist)
        assertEquals(fullSeek, atOne.seek)
        assertEquals(fullPrev, atOne.prev)
        assertEquals(fullPlay, atOne.play)
        assertEquals(fullNext, atOne.next)

        // Mid-flight arc lifts transport upward above pure linear path, and C0 continuity holds across 100 steps
        val atMid = eval(0.5f)
        val linearPlayCy = (barPlay.center.y + fullPlay.center.y) * 0.5f
        assertEquals(linearPlayCy - 16f, atMid.play.center.y, 0.05f)

        var prev = atZero
        for (i in 1..100) {
            val cur = eval(i / 100f)
            assertTrue(cur.art.width > 0f && cur.seek.width > 0f && cur.play.width > 0f)
            assertTrue("Smooth C0 step on play button X", abs(cur.play.center.x - prev.play.center.x) < 12f)
            assertTrue("Smooth C0 step on title X", abs(cur.title.left - prev.title.left) < 18f)
            prev = cur
        }
    }

    @Test
    fun graphiteDarkMonochromeDefaultsFhdScaleAndOnboardingUpdateGatesWork() {
        val fresh = MemoryPrefStore()
        DesktopBootstrap.ensureDesktopThemeDefaults(fresh)
        assertEquals(AppTheme.GRAPHITE, fresh.getInt("app_theme", -1))
        assertEquals(2, fresh.getInt("theme_mode", -1))
        assertEquals(0xFF6750A4.toInt(), fresh.getInt("seed", 0))
        assertTrue("Dynamic artwork accent must default to ON", fresh.getBoolean("dyn_player", false))
        assertFalse("PC stream quality must default to highest (low_quality = false)", fresh.getBoolean("low_quality", true))
        assertEquals("PC stream mode must lock to direct high quality (1)", 1, fresh.getInt("stream_mode", 0))

        // Verify Graphite dark scheme keeps dark neutral monochrome surface while preserving purple primary accent
        val dir = Files.createTempDirectory("soniva-graphite-test").toFile()
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            DesktopBootstrap.ensureDesktopThemeDefaults(store)
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            DesktopMaterialThemeState.syncFromPrefs()

            assertEquals(AppTheme.GRAPHITE, DesktopMaterialThemeState.appTheme)
            assertEquals(1.16f, DesktopMaterialThemeState.DEFAULT_FHD_UI_SCALE, 0.001f)
            assertEquals(1.16f, DesktopMaterialThemeState.uiScaleFactor, 0.001f)
            DesktopMaterialThemeState.setUiScaleIndexPref(2)
            assertEquals(1.28f, DesktopMaterialThemeState.uiScaleFactor, 0.001f)
            DesktopMaterialThemeState.setUiScaleIndexPref(1)

            val sch = DesktopMaterialThemeState.currentCoreScheme()
            assertTrue(sch.dark)
            val sr = (sch.surface ushr 16) and 0xFF
            val sg = (sch.surface ushr 8) and 0xFF
            val sb = sch.surface and 0xFF
            assertTrue("Graphite dark surface must be dark neutral monochrome, got rgb($sr,$sg,$sb)", sr <= 20 && abs(sr - sb) <= 4 && abs(sr - sg) <= 4)

            val pr = (sch.primary ushr 16) and 0xFF
            val pg = (sch.primary ushr 8) and 0xFF
            val pb = sch.primary and 0xFF
            assertTrue("Graphite primary accent must remain purple (B > G and R > G), got rgb($pr,$pg,$pb)", pb > pg + 18 && pr > pg + 8)

            val tokBefore = DesktopMaterialThemeState.themeTransitionToken
            Prefs.appTheme = AppTheme.MATERIAL
            DesktopMaterialThemeState.syncFromPrefs(triggerThemePulse = true)
            assertTrue("Theme switch must increment themeTransitionToken for 0.986->1.0 pulse", DesktopMaterialThemeState.themeTransitionToken > tokBefore)
        } finally {
            dir.deleteRecursively()
        }

        // Verify Initial Setup, Update Complete, and Latest Mobile Version Badge Channel Chips
        assertEquals(
            LaunchOverlayMode.INITIAL_SETUP,
            DesktopOnboardingGate.resolveLaunchOverlay(setupDone = false, lastAppVersion = ""),
        )
        assertEquals(
            LaunchOverlayMode.UPDATE_COMPLETE,
            DesktopOnboardingGate.resolveLaunchOverlay(setupDone = true, lastAppVersion = "FORM 00.00.900-alpha.2"),
        )
        assertEquals(
            LaunchOverlayMode.NONE,
            DesktopOnboardingGate.resolveLaunchOverlay(setupDone = true, lastAppVersion = "FORM $SONIVA_DESKTOP_VERSION"),
        )

        val (prevB, currB) = DesktopOnboardingGate.splitTransitionBadges("FORM 00.01.000-beta.1", "FORM 00.01.002-rc.1")
        assertEquals("FORM 00.01.000", prevB.base)
        assertEquals("BETA 1", prevB.chip)
        assertEquals("00.01.002", currB.base)
        assertEquals("RC 1", currB.chip)

        // Verify GitHubUpdater desktop asset selection prioritizes Windows -setup.exe
        val picked = GitHubUpdater.pickBestDesktopAsset(
            assets = listOf(
                GitHubUpdater.AssetInfo("Soniva-0.1.0-beta.1.apk", "https://github.com/SuperZero1288/Soniva/releases/download/v0.1.0-beta.1/Soniva-0.1.0-beta.1.apk", 10_000_000L),
                GitHubUpdater.AssetInfo("Soniva-00.01.000-beta.1-windows-x64-setup.exe", "https://github.com/SuperZero1288/Soniva/releases/download/v0.1.0-beta.1/Soniva-00.01.000-beta.1-windows-x64-setup.exe", 92_000_000L),
            ),
            osName = "Windows 11",
        )
        assertNotNull(picked)
        assertEquals("Soniva-00.01.000-beta.1-windows-x64-setup.exe", picked!!.name)
    }

    @Test
    fun windowedSincResamplerPreserves15kHzTrebleAndUnityDc() {
        // 1) Unity DC response across 44.1 kHz -> 48 kHz
        val dcIn = FloatArray(2048) { 0.75f }
        val dcOut = WindowedSincResampler.resampleMono(dcIn, 44100, 48000)
        for (i in 128 until dcOut.size - 128) {
            assertEquals("Polyphase Kaiser sinc must maintain exact unity DC gain", 0.75f, dcOut[i], 0.0015f)
        }

        // 2) 15 kHz high-treble sine wave (44.1 kHz -> 48 kHz): must preserve >97% amplitude (<0.25 dB loss vs linear's -3.5 dB!)
        val nIn = 4410 // 100 ms @ 44.1 kHz
        val freq = 15000.0
        val sineIn = FloatArray(nIn) { i -> sin(2.0 * PI * freq * i / 44100.0).toFloat() }
        val sineOut = WindowedSincResampler.resampleMono(sineIn, 44100, 48000)
        var sumSqIn = 0.0
        for (i in 200 until nIn - 200) sumSqIn += sineIn[i] * sineIn[i]
        val rmsIn = sqrt(sumSqIn / (nIn - 400))

        var sumSqOut = 0.0
        val start = 240
        val end = sineOut.size - 240
        for (i in start until end) sumSqOut += sineOut[i] * sineOut[i]
        val rmsOut = sqrt(sumSqOut / (end - start))
        val gainRatio = rmsOut / rmsIn
        assertTrue("Expected 15 kHz sinc resampler gain ratio > 0.97, got $gainRatio", gainRatio in 0.97..1.02)
    }

    @Test
    fun winWmExemptionStylesPreviewLayoutDensityAndSwipeShakeMathHold() {
        // 1) D:\MverseXR Win32 tiling-WM exemption style bitmasks
        val rawStyle = DesktopWinWmStyleMath.WS_CAPTION or DesktopWinWmStyleMath.WS_THICKFRAME or DesktopWinWmStyleMath.WS_MAXIMIZEBOX or DesktopWinWmStyleMath.WS_BORDER
        val rawEx = DesktopWinWmStyleMath.WS_EX_TOOLWINDOW or DesktopWinWmStyleMath.WS_EX_WINDOWEDGE
        val (st, ex) = DesktopWinWmStyleMath.computeWmExemptStyles(rawStyle, rawEx)
        assertEquals(0, st and DesktopWinWmStyleMath.WS_CAPTION)
        assertEquals(0, st and DesktopWinWmStyleMath.WS_THICKFRAME)
        assertEquals(0, st and DesktopWinWmStyleMath.WS_MAXIMIZEBOX)
        assertTrue((st and DesktopWinWmStyleMath.WS_POPUP) != 0)
        assertTrue((st and DesktopWinWmStyleMath.WS_MINIMIZEBOX) != 0)
        assertEquals(0, ex and DesktopWinWmStyleMath.WS_EX_TOOLWINDOW)
        assertTrue((ex and DesktopWinWmStyleMath.WS_EX_APPWINDOW) != 0)

        // 2) Dual Preview Portrait <-> Landscape interpolation: strictly zero overlap across all t in [0, 1]
        for ((aw, ah) in listOf(520f to 580f, 880f to 260f)) {
            for (step in 0..50) {
                val t = step / 50f
                val boxes = DesktopPreviewMath.computePairLayout(aw, ah, t, gapPx = 14f)
                val overlapX = minOf(boxes.home.right, boxes.player.right) - maxOf(boxes.home.left, boxes.player.left)
                val overlapY = minOf(boxes.home.bottom, boxes.player.bottom) - maxOf(boxes.home.top, boxes.player.top)
                assertFalse(
                    "Preview cards must never overlap at t=$t (${aw}x$ah): home=${boxes.home}, player=${boxes.player}",
                    overlapX > 0.5f && overlapY > 0.5f,
                )
            }
        }
        // Speed Dial preview height grows monotonically with row count 1..4 without squishing tiles
        val h1 = DesktopPreviewMath.speedDialSectionHeightDp(34f, 1, 4f)
        val h2 = DesktopPreviewMath.speedDialSectionHeightDp(34f, 2, 4f)
        val h4 = DesktopPreviewMath.speedDialSectionHeightDp(34f, 4, 4f)
        assertTrue(h1 < h2 && h2 < h4)

        // 3) PC-calibrated Waveform & Audio Spectrum density + Multi-column Song Mix
        val narrowBins = DesktopWaveformDensityMath.targetWaveformBins(260f, 1f)
        val wideBins = DesktopWaveformDensityMath.targetWaveformBins(680f, 1f)
        assertTrue("Wide PC seekbar must render denser waveform bins ($wideBins vs $narrowBins)", wideBins >= narrowBins * 2)
        val wideSpec = DesktopWaveformDensityMath.targetSpectrumBars(1440f, 1f, 48)
        assertTrue("Wide PC spectrum must scale above mobile 48-bar cap, got $wideSpec", wideSpec > 96)
        assertEquals(1, DesktopSongMixColumnsMath.columnsForWidthDp(680f))
        assertEquals(2, DesktopSongMixColumnsMath.columnsForWidthDp(960f))
        assertEquals(3, DesktopSongMixColumnsMath.columnsForWidthDp(1400f))

        // 4) Jacket mouse-drag swipe skip thresholds & pose
        assertEquals(1, DesktopJacketSwipeMath.shouldCommitSkip(-120f, 420f))
        assertEquals(-1, DesktopJacketSwipeMath.shouldCommitSkip(120f, 420f))
        assertEquals(0, DesktopJacketSwipeMath.shouldCommitSkip(30f, 420f))
        val pose = DesktopJacketSwipeMath.dragPose(-100f, 400f, tiltEnabled = true)
        assertTrue(pose.translationX < -80f && pose.rotationDeg < 0f && pose.scale < 1f)

        // 5) Supernova gradual monotonic shake curve peaking right before Black Hole birth (charge -> 0.98)
        assertEquals(0f, DesktopSupernovaShakeMath.shakeAmplitudePx(0f, false, 0f, false, 6f), 0.001f)
        var prevAmp = 0f
        for (s in 10..98 step 4) {
            val c = s / 100f
            val amp = DesktopSupernovaShakeMath.shakeAmplitudePx(c, false, 0f, false, 6f)
            assertTrue("Shake must grow monotonically toward Black Hole birth at c=$c ($amp >= $prevAmp)", amp >= prevAmp)
            prevAmp = amp
        }
        assertTrue("Peak shake before Black Hole birth must reach near maxPx, got $prevAmp", prevAmp > 5.4f)
        assertEquals("Shake must settle to 0 once Black Hole is born", 0f, DesktopSupernovaShakeMath.shakeAmplitudePx(1f, true, 0f, false, 6f), 0.001f)
        assertTrue("Core compression must gradually build shake before Act 3 supernova",
            DesktopSupernovaShakeMath.shakeAmplitudePx(1f, true, 0.95f, false, 6f) >
                DesktopSupernovaShakeMath.shakeAmplitudePx(1f, true, 0.35f, false, 6f))
        assertEquals("Act 3 Home reassembly must have zero shake", 0f, DesktopSupernovaShakeMath.shakeAmplitudePx(1f, true, 1f, true, 6f), 0.001f)

        // 6) macOS smooth vertical wheel scroll integrator converges monotonically at 120Hz/240Hz without overshoot
        var rem = 240f
        var traveled = 0f
        var prevStep = Float.MAX_VALUE
        repeat(60) {
            val (step, nextRem) = DesktopSmoothScrollMath.step(rem, dtSec = 1f / 144f)
            assertTrue("Smooth scroll step must stay positive and non-overshooting", step >= 0f && nextRem >= 0f)
            if (rem > DesktopSmoothScrollMath.SETTLE_EPS_PX * 2f) {
                assertTrue("Exponential velocity must decay smoothly", step <= prevStep + 0.01f)
            }
            prevStep = step
            traveled += step
            rem = nextRem
        }
        assertEquals("Smooth scroll must converge to exact target distance", 240f, traveled + rem, 0.05f)
        assertTrue("Most of 240px impulse should settle within ~0.42s", rem < 1.5f)

        // 7) Home preview Speed Dial tiles must overflow past the right edge of the Home card (`外まで並んでる感じ`)
        for (lp in listOf(0f, 1f)) {
            val grid = DesktopHomePreviewGridMath.computeOverflowing(
                cardW = 320f, u = 1f, lp = lp, leftPad = 11f, gridTop = 60f, maxGridH = 140f, rows = 3,
            )
            val rightmost = grid.tiles.maxOf { it.left + it.size }
            assertTrue("Preview Speed Dial must extend past card right edge (320f) at lp=$lp, got $rightmost", rightmost > 320f)
            assertTrue("Preview Speed Dial must include the Dice tile", grid.tiles.any { it.id == DesktopHomePreviewGridMath.DICE_ID })
        }
    }

    @Test
    fun solidBleedNothingAtmosphereSeparatedWaveformSwipeAndRealtimeBpmWork() {
        // 1) Mobile SolidBleed Skia pre-composite & expandMorph schedule
        val sz = 64
        val srcPx = IntArray(sz * sz) { i ->
            val x = i % sz; val y = i / sz
            val r = (40 + (x * 180) / sz).coerceIn(0, 255)
            val g = (60 + (y * 160) / sz).coerceIn(0, 255)
            val b = 210
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val solidPair = DesktopSolidBleed.argbToSkiaImage(srcPx, sz, sz).use { img ->
            DesktopSolidBleed.compose(img, null, cw = 240, ch = 140, cxFrac = 0.25f, cyFrac = 0.50f, landscape = true)
        }
        assertNotNull("DesktopSolidBleed.compose must return (blurOut, sharpOut) bitmaps", solidPair)
        assertEquals(240, solidPair!!.blurOut.width)
        assertEquals(140, solidPair.sharpOut.height)
        val morphMid = DesktopSolidBleed.expandMorph(0.50f)
        val morphEnd = DesktopSolidBleed.expandMorph(1.00f)
        assertTrue("Mid-expand SolidBleed stays ambient-only to prevent double image", morphMid.bleedBlurMix >= 0.99f && morphMid.artHide <= 0.01f)
        assertTrue("Settled SolidBleed reveals sharpOut and hides flying card cleanly", morphEnd.bleedBlurMix <= 0.01f && morphEnd.artHide >= 0.99f)

        // 2) Mobile NothingAtmosphere Dark/Light grading + 1:1 physical-pixel subtle grain
        val darkPx = DesktopNothingAtmosphere.frostedGlassPixels(srcPx, sz, sz, dark = true)
        val lightPx = DesktopNothingAtmosphere.frostedGlassPixels(srcPx, sz, sz, dark = false)
        assertEquals(srcPx.size, darkPx.size)
        val maxDarkCh = darkPx.maxOf { maxOf((it ushr 16) and 0xFF, maxOf((it ushr 8) and 0xFF, it and 0xFF)) }
        val minLightCh = lightPx.minOf { minOf((it ushr 16) and 0xFF, minOf((it ushr 8) and 0xFF, it and 0xFF)) }
        assertTrue("Dark Everything frost must stay moody (max channel <= 122), got $maxDarkCh", maxDarkCh <= 122)
        assertTrue("Light Everything frost must stay airy bright (min channel >= 168), got $minLightCh", minLightCh >= 168)
        val grainPx = DesktopNothingAtmosphere.generateGrainPixels(64)
        val maxGrainAlpha = grainPx.maxOf { (it ushr 24) and 0xFF }
        assertTrue("1px micro-grain alpha must stay subtle (<= 14/255), got $maxGrainAlpha", maxGrainAlpha in 1..14)

        // 3) Separated Seekbar Waveform geometry (upper & lower bars strictly separated around cy by 2*gap)
        val split = DesktopSeekWaveformRenderer.computeBarSplit(
            top = 0f, bottom = 48f, waveformPos = WaveformPos.BOTH, amp = 0.85f, unitPx = 1.5f, matW = 1f,
        )
        assertTrue("Upper bar must stay strictly above center baseline (${split.upperBottom} < ${split.cy})", split.upperBottom < split.cy)
        assertTrue("Lower bar must stay strictly below center baseline (${split.lowerTop} > ${split.cy})", split.lowerTop > split.cy)
        assertEquals("Physical separation gap must equal 2 * gapPx", split.gapPx * 2f, split.lowerTop - split.upperBottom, 0.01f)

        // 4) 2-Phase Jacket Swipe: Phase 1 flings completely off-screen, Phase 2 enters from opposite side!
        assertTrue("Next track flings off left (< 0)", DesktopJacketSwipeMath.flingOutTargetTx(1, 500f) == -500f)
        assertTrue("Next track incoming starts on right (> 0)", DesktopJacketSwipeMath.incomingStartTx(1, 500f, isMaterial = true) > 300f)
        assertTrue("Prev track flings off right (> 0)", DesktopJacketSwipeMath.flingOutTargetTx(-1, 500f) == 500f)
        assertTrue("Prev track incoming starts on left (< 0)", DesktopJacketSwipeMath.incomingStartTx(-1, 500f, isMaterial = false) == -500f)

        // 5) Resize invalidation on DesktopStageGeometry immediately discards stale pre-resize rects
        val geo = DesktopStageGeometry()
        geo.markFullLayout(1280f, 800f, isPortrait = false, stageTab = 0)
        geo.fullJacketRect = Rect(40f, 100f, 440f, 500f)
        assertTrue(geo.hasValidFullFor(1280f, 800f, isPortrait = false, stageTab = 0))
        geo.markFullLayout(1600f, 900f, isPortrait = false, stageTab = 0)
        assertFalse("Resizing window must invalidate stale full player rects before next animation", geo.hasValidFullFor(1600f, 900f, isPortrait = false, stageTab = 0))
        assertTrue(geo.fullJacketRect.isEmpty)

        // 6) Real-time PCM BPM tracker detects 118 BPM and tracks live tempo shift up to 152 BPM!
        DesktopRealtimeBpmTracker.reset()
        fun feedBeats(bpm: Double, seconds: Double) {
            val sr = 48_000
            val totalFrames = (sr * seconds).toInt()
            val beatFrames = sr * 60.0 / bpm
            val pulseFrames = (sr * 0.045).toInt()
            val blockFrames = 512
            val block = FloatArray(blockFrames * 2)
            var frame = 0
            while (frame < totalFrames) {
                val n = minOf(blockFrames, totalFrames - frame)
                for (i in 0 until n) {
                    val f = frame + i
                    val inBeat = (f % beatFrames).toInt()
                    val v = if (inBeat < pulseFrames) {
                        val env = 1.0 - (inBeat.toDouble() / pulseFrames)
                        (sin(2.0 * PI * 95.0 * f / sr) * 0.85 * env).toFloat()
                    } else 0f
                    block[i * 2] = v
                    block[i * 2 + 1] = v
                }
                DesktopRealtimeBpmTracker.pushInterleaved(block, n * 2, 2, sr)
                frame += n
            }
        }
        feedBeats(118.0, 6.5)
        val est1 = DesktopRealtimeBpmTracker.estimateLiveBpm()
        assertNotNull("Live BPM tracker must detect 118 BPM stream", est1)
        assertTrue("Expected live BPM near 118, got $est1", est1!! in 114f..122f)

        // Now shift the live playing tempo to 152 BPM across subsequent windows
        repeat(4) {
            feedBeats(152.0, 2.0)
            DesktopRealtimeBpmTracker.estimateLiveBpm()
        }
        val est2 = DesktopRealtimeBpmTracker.estimateLiveBpm()
        assertNotNull("Live BPM tracker must stay active after tempo change", est2)
        assertTrue("Expected live BPM to track shift near 152, got $est2", est2!! in 146f..158f)
        DesktopRealtimeBpmTracker.reset()
    }

    @Test
    fun headlessEngineServerAuthenticatesAndServesStateAndActions() {
        val dir = Files.createTempDirectory("soniva-engine-ipc-test").toFile()
        val srv = DesktopEngineServer(requestedPort = 0, token = "testtoken123")
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
            srv.start()
            val base = "http://127.0.0.1:${srv.port}"

            // 1) Unauthorized request must be rejected with HTTP 403
            val unauth = java.net.URL("$base/api/state").openConnection() as java.net.HttpURLConnection
            assertEquals(403, unauth.responseCode)
            unauth.disconnect()

            // 2) Authorized GET /api/state returns coreScheme, playerScheme, prefs, eqBuiltins
            val authConn = (java.net.URL("$base/api/state").openConnection() as java.net.HttpURLConnection).apply {
                setRequestProperty("X-Soniva-Token", "testtoken123")
            }
            assertEquals(200, authConn.responseCode)
            val stateJson = org.json.JSONObject(authConn.inputStream.bufferedReader().readText())
            authConn.disconnect()
            assertTrue(stateJson.has("coreScheme"))
            assertTrue(stateJson.has("playerScheme"))
            assertTrue(stateJson.getJSONArray("eqBuiltins").length() >= 10)

            // 3) Authorized POST /api/action updates prefs cleanly
            val postConn = (java.net.URL("$base/api/action").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("X-Soniva-Token", "testtoken123")
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write("""{"cmd":"set_prefs","prefs":{"app_theme":2,"speed_dial_rows":4}}""".toByteArray()) }
            }
            assertEquals(200, postConn.responseCode)
            val actJson = org.json.JSONObject(postConn.inputStream.bufferedReader().readText())
            postConn.disconnect()
            assertTrue(actJson.optBoolean("ok"))
            assertEquals(2, actJson.getJSONObject("state").getJSONObject("prefs").getInt("app_theme"))
            assertEquals(4, actJson.getJSONObject("state").getJSONObject("prefs").getInt("speed_dial_rows"))

            // Verify custom EQ create -> update -> delete immediately updates CustomEqStore memCache & state JSON!
            fun postCmd(body: String): org.json.JSONObject {
                val c = (java.net.URL("http://127.0.0.1:${srv.port}/api/action").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-Soniva-Token", srv.token)
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                assertEquals(200, c.responseCode)
                return org.json.JSONObject(c.inputStream.bufferedReader().readText()).also { c.disconnect() }
            }
            val created = postCmd("""{"cmd":"eq_create_custom","name":"LiveDeleteTest","colorIdx":1,"bands":"3,2,1,0,0,0,0,1,2,3"}""")
            val createdId = created.getInt("id")
            val afterCreateArr = created.getJSONObject("state").getJSONArray("eqCustoms")
            assertTrue((0 until afterCreateArr.length()).any { afterCreateArr.getJSONObject(it).getInt("id") == createdId })

            val updated = postCmd("""{"cmd":"eq_update_custom","id":$createdId,"bands":"6,5,4,3,2,1,0,-1,-2,-3"}""")
            assertTrue(updated.optBoolean("ok"))
            assertEquals(6.0, CustomEqStore.get(createdId)?.let { EqPresets.parseBands(it.bandsRaw)[0].toDouble() } ?: -99.0, 0.05)

            val deleted = postCmd("""{"cmd":"eq_delete_custom","id":$createdId}""")
            assertTrue(deleted.optBoolean("ok"))
            val afterDeleteArr = deleted.getJSONObject("state").getJSONArray("eqCustoms")
            assertFalse((0 until afterDeleteArr.length()).any { afterDeleteArr.getJSONObject(it).getInt("id") == createdId })
            assertEquals(null, CustomEqStore.get(createdId))
        } finally {
            srv.stop()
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

    @Test
    fun masterVolumeAndContinuousUiScalePersistAcrossRestarts() {
        val dir = Files.createTempDirectory("soniva-vol-scale-test").toFile()
        try {
            val prefFile = File(dir, "prefs.json")
            val store1 = FilePrefStore(prefFile)
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store1)

            // Persist custom volume (0.42) & continuous UI scale (1.28)
            store1.putFloat(DesktopEngineServer.KEY_MASTER_VOLUME, 0.42f)
            store1.putFloat(DesktopEngineServer.KEY_UI_SCALE, 1.28f)
            store1.flushSync()

            // Simulate fresh app restart reading persisted prefs.json
            val store2 = FilePrefStore(prefFile)
            SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store2)
            Player.setMasterVolume(1.0f)
            DesktopBootstrap.restoreSavedVolume(store2)

            assertEquals(0.42f, Player.masterVolume, 0.005f)
            assertEquals(1.28f, DesktopEngineServer.resolveDesktopUiScale(), 0.005f)

            // Verify legacy desktop_ui_scale_idx fallback when desktop_ui_scale is absent
            store2.remove(DesktopEngineServer.KEY_UI_SCALE)
            store2.putInt("desktop_ui_scale_idx", 2)
            assertEquals(1.26f, DesktopEngineServer.resolveDesktopUiScale(), 0.005f)
        } finally {
            Player.setMasterVolume(1.0f)
            dir.deleteRecursively()
        }
    }
}
