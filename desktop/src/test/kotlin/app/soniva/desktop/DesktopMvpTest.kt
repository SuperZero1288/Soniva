package app.soniva.desktop

import app.soniva.AppTheme
import app.soniva.MemoryPrefStore
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.net.GitHubUpdater
import app.soniva.player.CustomEqStore
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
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
    fun windowsMediaFoundationDecoderAndDesktopDefaultsWork() {
        val fresh = MemoryPrefStore()
        DesktopBootstrap.ensureDesktopThemeDefaults(fresh)
        assertEquals(AppTheme.GRAPHITE, fresh.getInt("app_theme", -1))
        assertEquals(2, fresh.getInt("theme_mode", -1))
        assertEquals(0xFF6750A4.toInt(), fresh.getInt("seed", 0))
        assertTrue("Dynamic artwork accent must default to ON", fresh.getBoolean("dyn_player", false))
        assertEquals("Home category background must default to Gray (2)", 2, fresh.getInt("home_category_bg", -1))
        assertFalse("PC stream quality must default to highest (low_quality = false)", fresh.getBoolean("low_quality", true))
        assertEquals("PC stream mode must lock to direct high quality (1)", 1, fresh.getInt("stream_mode", 0))

        // Verify Soniva-Desktop updater selects trusted per-OS assets and evaluates FORM prerelease tags cleanly
        val relBase = "https://github.com/SuperZero1288/Soniva-Desktop/releases/download/FORM-00.02.000-beta.1"
        val multiOsAssets = listOf(
            GitHubUpdater.AssetInfo("Soniva-00.02.000-beta.1-windows-x64-setup.exe", "$relBase/Soniva-00.02.000-beta.1-windows-x64-setup.exe", 45_000_000L),
            GitHubUpdater.AssetInfo("Soniva-00.02.000-beta.1-macos-arm64.dmg", "$relBase/Soniva-00.02.000-beta.1-macos-arm64.dmg", 48_000_000L),
            GitHubUpdater.AssetInfo("Soniva-00.02.000-beta.1-linux-x64.tar.gz", "$relBase/Soniva-00.02.000-beta.1-linux-x64.tar.gz", 46_000_000L),
            GitHubUpdater.AssetInfo("evil.exe", "https://evil.example.com/evil.exe", 1000L),
        )
        assertEquals("Soniva-00.02.000-beta.1-windows-x64-setup.exe", DesktopEngineServer.pickDesktopReleaseAsset(multiOsAssets, "Windows 11")?.name)
        assertEquals("Soniva-00.02.000-beta.1-macos-arm64.dmg", DesktopEngineServer.pickDesktopReleaseAsset(multiOsAssets, "Mac OS X")?.name)
        assertEquals("Soniva-00.02.000-beta.1-linux-x64.tar.gz", DesktopEngineServer.pickDesktopReleaseAsset(multiOsAssets, "Linux")?.name)
        assertFalse(DesktopEngineServer.isTrustedDesktopDownloadUrl("https://github.com/SuperZero1288/Soniva-Desktop/releases/download/../evil.exe"))
        val evalRel = listOf(
            GitHubUpdater.ReleaseInfo(
                tag = "FORM-00.02.000-beta.1",
                title = "Soniva Desktop — FORM 00.02.000-beta.1",
                body = "Desktop release",
                prerelease = true,
                draft = false,
                assets = multiOsAssets,
            ),
        )
        val avail = DesktopEngineServer.evaluateDesktopReleases("00.01.000-beta.1", evalRel, "Linux") as GitHubUpdater.UpdateResult.Available
        assertEquals("https://github.com/SuperZero1288/Soniva-Desktop/releases/tag/FORM-00.02.000-beta.1", avail.htmlUrl)
        assertEquals("Soniva-00.02.000-beta.1-linux-x64.tar.gz", avail.apkName)
        val upToDate = DesktopEngineServer.evaluateDesktopReleases("00.02.000-beta.1", evalRel, "Linux")
        assertTrue(upToDate is GitHubUpdater.UpdateResult.UpToDate)

        if (System.getProperty("os.name", "").lowercase().contains("win")) {
            val dir = Files.createTempDirectory("soniva-wmf-test").toFile()
            try {
                val store = FilePrefStore(File(dir, "prefs.json"))
                SonivaRuntime.init(DesktopPlatformBridge(dir, File(dir, "cache"), headless = true), store)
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
                deck.setDataSourceUrl(wav.toURI().toString())
                deck.prepareAsync()
                assertTrue("Windows Media Foundation decoder should decode URL stream", done.await(6, TimeUnit.SECONDS))
                assertEquals(null, errRef.get())
                assertTrue("Expected decoded PCM bytes > 20000, got ${captured.get()}", captured.get() > 20_000)
                deck.release()
            } finally {
                dir.deleteRecursively()
            }
        }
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
    fun realtimePcmBpmTrackerFollowsLiveTempoShift() {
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

            // 3) Authorized POST /api/action updates prefs cleanly and builds all 4 mobile AppTheme schemes!
            fun postCmd(body: String): org.json.JSONObject {
                val c = (java.net.URL("$base/api/action").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-Soniva-Token", srv.token)
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                assertEquals(200, c.responseCode)
                return org.json.JSONObject(c.inputStream.bufferedReader().readText()).also { c.disconnect() }
            }

            // Everything (2): OLED #000000, pure white primary, NOTHING_RED error, ignores seed, keeps playerScheme Material!
            val evRes = postCmd("""{"cmd":"set_prefs","prefs":{"app_theme":2,"theme_mode":2,"dyn_player":false,"seed":${0xFF1976D2.toInt()},"speed_dial_rows":4}}""")
            assertTrue(evRes.optBoolean("ok"))
            val evState = evRes.getJSONObject("state")
            assertEquals(2, evState.getJSONObject("prefs").getInt("app_theme"))
            assertEquals(4, evState.getJSONObject("prefs").getInt("speed_dial_rows"))
            val evCore = evState.getJSONObject("coreScheme")
            val evPlayer = evState.getJSONObject("playerScheme")
            assertEquals(AppTheme.EVERYTHING, evCore.getInt("appTheme"))
            assertEquals(0xFF000000.toInt(), evCore.getInt("surface"))
            assertEquals(0xFFFFFFFF.toInt(), evCore.getInt("primary"))
            assertEquals(app.soniva.ui.Scheme.NOTHING_RED, evCore.getInt("error"))
            assertEquals(AppTheme.MATERIAL, evPlayer.getInt("appTheme"))
            assertTrue("Player scheme must stay independent Material while Everything is active", evPlayer.getInt("surface") != 0xFF000000.toInt())

            // Graphite (3): #0A0A0A pure neutral surface, muted low-chroma primary
            val grCore = postCmd("""{"cmd":"set_prefs","prefs":{"app_theme":3,"theme_mode":2}}""")
                .getJSONObject("state").getJSONObject("coreScheme")
            assertEquals(AppTheme.GRAPHITE, grCore.getInt("appTheme"))
            assertEquals(0xFF0A0A0A.toInt(), grCore.getInt("surface"))
            assertEquals(0xFF161616.toInt(), grCore.getInt("surfaceContainer"))

            // Solid (1): Apple HIG #000000 canvas + #1C1C1E containers
            val solCore = postCmd("""{"cmd":"set_prefs","prefs":{"app_theme":1,"theme_mode":2}}""")
                .getJSONObject("state").getJSONObject("coreScheme")
            assertEquals(AppTheme.SOLID, solCore.getInt("appTheme"))
            assertEquals(0xFF000000.toInt(), solCore.getInt("surface"))
            assertEquals(0xFF1C1C1E.toInt(), solCore.getInt("surfaceContainer"))

            // Material (0): tinted M3E canvas
            val matCore = postCmd("""{"cmd":"set_prefs","prefs":{"app_theme":0,"theme_mode":2}}""")
                .getJSONObject("state").getJSONObject("coreScheme")
            assertEquals(AppTheme.MATERIAL, matCore.getInt("appTheme"))
            assertTrue(matCore.getInt("surface") != 0xFF000000.toInt())

            // PC-exclusive Everything foreground inverted dots pref & Player Jacket/Controls themes
            val playerRes = postCmd("""{"cmd":"set_prefs","prefs":{"app_theme":2,"player_art_theme":3,"player_ctrl_theme":2,"desktop_ev_foreground_invert_dots":true,"theme_mode":1}}""")
                .getJSONObject("state")
            assertTrue(playerRes.getJSONObject("prefs").getBoolean("desktop_ev_foreground_invert_dots"))
            assertEquals(3, playerRes.getJSONObject("prefs").getInt("player_art_theme"))
            assertEquals(2, playerRes.getJSONObject("prefs").getInt("player_ctrl_theme"))
            val evLightPlayer = playerRes.getJSONObject("playerScheme")
            assertEquals(3, evLightPlayer.getInt("artTheme"))
            assertEquals(2, evLightPlayer.getInt("ctrlTheme"))
            assertFalse("Everything Jacket respects Light mode", evLightPlayer.getBoolean("dark"))
            assertEquals(app.soniva.ui.Scheme.NOTHING_RED, evLightPlayer.getInt("error"))
            // Reset player themes back to Material dark
            postCmd("""{"cmd":"set_prefs","prefs":{"player_art_theme":0,"player_ctrl_theme":0,"theme_mode":2,"desktop_ev_foreground_invert_dots":false}}""")

            // Verify Http.client is initialized synchronously by DesktopBootstrap.init(asyncServices = true)
            DesktopBootstrap.init(filesDir = dir, cacheDir = File(dir, "cache"), headless = true, asyncServices = true)
            assertNotNull("Http.client must be live before SONIVA_ENGINE_READY", app.soniva.net.Http.client)

            // Verify custom EQ create -> update -> delete immediately updates CustomEqStore memCache & state JSON!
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

    @Test
    fun engineActorSerializesCallbacksAndMixerRecoversFromSinkDisconnect() {
        val dir = Files.createTempDirectory("soniva-resilience-test").toFile()
        try {
            val store = FilePrefStore(File(dir, "prefs.json"))
            val bridge = DesktopPlatformBridge(dir, File(dir, "cache"), headless = true)
            SonivaRuntime.init(bridge, store)

            // 1) All runOnUi calls from multiple concurrent threads must serialize onto ONE single actor thread!
            val seenThreads = java.util.Collections.synchronizedSet(HashSet<String>())
            val counter = AtomicInteger(0)
            val allDone = CountDownLatch(40)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
            repeat(40) {
                pool.execute {
                    bridge.runOnUi {
                        seenThreads.add(Thread.currentThread().name)
                        counter.incrementAndGet()
                        allDone.countDown()
                    }
                }
            }
            assertTrue("Engine actor must finish all 40 queued callbacks", allDone.await(5, TimeUnit.SECONDS))
            pool.shutdownNow()
            assertEquals(40, counter.get())
            assertEquals("All callbacks must execute on one actor thread", 1, seenThreads.size)

            // 2) MasterMixer must survive an audio device disconnect exception and auto-recover onto next sink!
            val openCount = AtomicInteger(0)
            val capturedBytes = AtomicInteger(0)
            val mixer = DesktopMasterMixer(sinkFactory = { _, _, _ ->
                val attempt = openCount.incrementAndGet()
                if (attempt == 1) {
                    object : PcmAudioSink {
                        override val bufferFrames: Int = 4096
                        override val queuedFrames: Int = 0
                        override fun start() {}
                        override fun pause() {}
                        override fun flush() {}
                        override fun drain() {}
                        override fun close() {}
                        override fun writePcm16LE(data: ByteArray, offset: Int, length: Int): Int {
                            throw RuntimeException("Simulated Bluetooth disconnect")
                        }
                    }
                } else {
                    captureSink(capturedBytes)
                }
            })
            try {
                Prefs.dseeEnabled = false
                Prefs.eqEnabled = false
                val wav = File(dir, "recover.wav")
                writeSineWav(wav, sampleRate = 48000, channels = 2, durationSec = 0.25, freqHz = 440.0)
                val done = CountDownLatch(1)
                val deck = JvmPcmDseeDeck(mixer = mixer)
                deck.setOnPreparedListener { it.start() }
                deck.setOnCompletionListener { done.countDown() }
                deck.setDataSourceFile(wav)
                deck.prepareAsync()
                assertTrue("Mixer should recover from sink exception and finish track", done.await(6, TimeUnit.SECONDS))
                assertTrue("Mixer must reopen sink after disconnect (opens=${openCount.get()})", openCount.get() >= 2)
                assertTrue("Recovered sink must receive decoded PCM bytes (${capturedBytes.get()})", capturedBytes.get() > 10_000)
                deck.release()
            } finally {
                mixer.shutdown()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `Pcm24Quantizer encodes 24-bit TPDF dithered stereo PCM with sub-LSB precision`() {
        val src = floatArrayOf(0.0f, 0.5f, -0.5f, 1.0f, -1.0f, 0.0001f)
        val out = ByteArray(src.size * 3)
        val rng = longArrayOf(0x123456789ABCDEF0L)
        val written = Pcm24Quantizer.quantizeTpdf24LE(src, out, src.size, rng)
        assertEquals(src.size * 3, written)
        for (i in src.indices) {
            val b0 = out[i * 3].toInt() and 0xFF
            val b1 = out[i * 3 + 1].toInt() and 0xFF
            val b2 = out[i * 3 + 2].toInt() // sign-extended high byte
            val v24 = (b2 shl 16) or (b1 shl 8) or b0
            val recon = v24.toDouble() / 8388607.0
            assertTrue("24-bit roundtrip drift too high at idx=$i: $recon vs ${src[i]}",
                kotlin.math.abs(recon - src[i].toDouble()) < 1e-5)
        }
    }

    @Test
    fun `LinuxAudioSystem parses PipeWire pactl JSON, legacy pactl text, and pw-dump sinks cleanly`() {
        val pactlJson = """
            [
              {
                "name": "alsa_output.usb-JBL_Quantum_Stream-00.analog-stereo",
                "description": "JBL Quantum Stream Analog Stereo",
                "active_port": "analog-output-headphones",
                "ports": [
                  {"name": "analog-output-headphones", "description": "Headphones"}
                ],
                "properties": {"object.id": "61"}
              },
              {
                "name": "alsa_output.pci-0000_01_00.1.hdmi-stereo",
                "description": "HDA NVidia Digital Stereo",
                "active_port": "hdmi-output-0",
                "ports": [
                  {"name": "hdmi-output-0", "description": "LCD-MF225X"}
                ],
                "properties": {"object.id": "52"}
              },
              {
                "name": "alsa_output.pci-0000_01_00.1.hdmi-stereo.monitor",
                "description": "Monitor of HDA NVidia",
                "properties": {"object.id": "53"}
              }
            ]
        """.trimIndent()
        val parsedJson = LinuxAudioSystem.parsePactlSinksJson(
            pactlJson,
            defaultSinkName = "alsa_output.usb-JBL_Quantum_Stream-00.analog-stereo",
        )
        assertEquals(2, parsedJson.size)
        assertEquals("JBL Quantum Stream Analog Stereo (Headphones)", parsedJson[0].label)
        assertTrue(parsedJson[0].isDefault)
        assertEquals("61", parsedJson[0].pwNodeId)
        assertEquals("HDA NVidia Digital Stereo (LCD-MF225X)", parsedJson[1].label)

        val pactlText = """
            Sink #52
            	State: SUSPENDED
            	Name: alsa_output.pci-0000_0c_00.4.analog-stereo
            	Description: HD-Audio Generic ALC1220 Analog
            	Properties:
            		object.id = "55"
            	Ports:
            		analog-output-lineout: Line Out (type: Line, priority: 9000)
            	Active Port: analog-output-lineout
        """.trimIndent()
        val parsedText = LinuxAudioSystem.parsePactlSinksText(pactlText)
        assertEquals(1, parsedText.size)
        assertEquals("HD-Audio Generic ALC1220 Analog (Line Out)", parsedText[0].label)
        assertEquals("55", parsedText[0].pwNodeId)

        val pwDump = """
            [
              {"id": 77, "type": "PipeWire:Interface:Node", "info": {"props": {"media.class": "Audio/Sink", "node.name": "bluez_output.AA", "node.description": "WH-1000XM5"}}},
              {"id": 78, "type": "PipeWire:Interface:Node", "info": {"props": {"media.class": "Audio/Source", "node.name": "mic_in", "node.description": "Mic"}}}
            ]
        """.trimIndent()
        val parsedPw = LinuxAudioSystem.parsePwDumpSinksJson(pwDump)
        assertEquals(1, parsedPw.size)
        assertEquals("WH-1000XM5", parsedPw[0].label)
        assertEquals("77", parsedPw[0].pwNodeId)

        val pacatCmd = LinuxAudioSystem.buildPacatCommand("/usr/bin/pacat", "alsa_output.usb-JBL")
        assertTrue(pacatCmd.contains("--format=s24le"))
        assertTrue(pacatCmd.contains("--device=alsa_output.usb-JBL"))
        assertTrue(pacatCmd.contains("--client-name=Soniva"))

        val pwCmd = LinuxAudioSystem.buildPwCatCommand("/usr/bin/pw-cat", "61")
        assertTrue(pwCmd.contains("s24"))
        assertTrue(pwCmd.contains("--target"))
        assertTrue(pwCmd.contains("61"))
        assertEquals("-", pwCmd.last())
    }

    @Test
    fun `DesktopLogin builds safe Win32 browser URL command and parses SoundCloud CDP cookies`() {
        // Windows MUST use url.dll,FileProtocolHandler (NEVER explorer.exe which opens File Explorer on query URLs!)
        val winCmd = DesktopLogin.buildOpenBrowserCommand(
            "https://www.google.com/device?user_code=ABCD-EFGH",
            osName = "Windows 11",
        )
        assertNotNull(winCmd)
        assertFalse("Must never invoke explorer.exe for URLs", winCmd!![0].contains("explorer", ignoreCase = true))
        assertEquals("url.dll,FileProtocolHandler", winCmd[1])
        assertEquals("https://www.google.com/device?user_code=ABCD-EFGH", winCmd[2])

        // Reject blank or non-http(s) URLs so OS shell never opens arbitrary local paths
        assertEquals(null, DesktopLogin.buildOpenBrowserCommand("", osName = "Windows 11"))
        assertEquals(null, DesktopLogin.buildOpenBrowserCommand("C:\\Users", osName = "Windows 11"))
        assertEquals(listOf("open", "https://example.com"), DesktopLogin.buildOpenBrowserCommand("https://example.com", "Mac OS X"))
        assertEquals(listOf("xdg-open", "https://example.com"), DesktopLogin.buildOpenBrowserCommand("https://example.com", "Linux"))

        // SoundCloud CDP cookie extraction
        val cdpJson = """
            {"id":1,"result":{"cookies":[
              {"name":"sc_anonymous_id","domain":".soundcloud.com","value":"123456"},
              {"name":"oauth_token","domain":".soundcloud.com","value":"2-298412-12345678-AbCdEfGhIjKlMnOp"}
            ]}}
        """.trimIndent()
        assertEquals(
            "2-298412-12345678-AbCdEfGhIjKlMnOp",
            DesktopLogin.extractSoundCloudOAuthTokenFromCdpJson(cdpJson),
        )
        // Ignore oauth_token from unrelated domains
        val evilCdp = """{"id":1,"result":{"cookies":[{"name":"oauth_token","domain":"evil.example","value":"12345678901234567890"}]}}"""
        assertEquals(null, DesktopLogin.extractSoundCloudOAuthTokenFromCdpJson(evilCdp))

        // Cross-OS Chromium login flags: loopback bind on all OSes, mock keychain on macOS, basic keyring + Wayland on Linux
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "soniva-test-prof")
        val macCmd = DesktopLogin.buildChromiumLoginCommand("/Applications/Chrome", "https://soundcloud.com/signin", tmpDir, 9222, osName = "Mac OS X")
        assertTrue(macCmd.contains("--remote-debugging-address=127.0.0.1"))
        assertTrue(macCmd.contains("--use-mock-keychain"))
        val linuxWaylandCmd = DesktopLogin.buildChromiumLoginCommand("/usr/bin/chromium", "https://soundcloud.com/signin", tmpDir, 9222, osName = "Linux", waylandDisplay = "wayland-1")
        assertTrue(linuxWaylandCmd.contains("--password-store=basic"))
        assertTrue(linuxWaylandCmd.contains("--ozone-platform-hint=auto"))
        val linuxX11Cmd = DesktopLogin.buildChromiumLoginCommand("/usr/bin/chromium", "https://soundcloud.com/signin", tmpDir, 9222, osName = "Linux", waylandDisplay = "")
        assertTrue(linuxX11Cmd.contains("--password-store=basic"))
        assertFalse(linuxX11Cmd.contains("--ozone-platform-hint=auto"))
    }

    @Test
    fun `PlayPauseFadeEnvelope fades smoothly in and out with drain tail and click-free reversal`() {
        val sr = 48_000
        val env = PlayPauseFadeEnvelope()
        env.beginPlay(fromSilence = true)
        val block = FloatArray(512 * 2) { 1f }
        assertFalse(env.processStereoInPlace(block, 512, sr))
        // First sample must start near silence and increase monotonically across the fade-in
        assertTrue("Fade-in must begin near 0, got ${block[0]}", block[0] < 0.01f)
        assertTrue("Fade-in must rise across block", block[511 * 2] > block[0])
        assertTrue("Mid-fade must still be < 1.0", block[511 * 2] < 0.5f)
        // Finish fade-in (10 blocks = ~106ms > 85ms)
        repeat(10) {
            block.fill(1f)
            assertFalse(env.processStereoInPlace(block, 512, sr))
        }
        assertEquals(1f, block[511 * 2], 0.0001f)

        // Pause fade-out must ramp smoothly down to 0 and drain hardware tail before returning done=true
        env.beginPause(sr, sinkQueuedFrames = 2048L)
        block.fill(1f)
        assertFalse(env.processStereoInPlace(block, 512, sr))
        assertTrue("Fade-out must descend cleanly from 1.0", block[511 * 2] < block[0])
        // Mid-fade resume must NOT snap back to 0 (prevents click on rapid Pause->Play!)
        val midProgress = env.progress
        assertTrue("Mid-fade progress expected in (0.1..0.95), got $midProgress", midProgress in 0.1f..0.95f)
        env.beginPlay(fromSilence = false)
        assertEquals(midProgress, env.progress, 0.0001f)
        repeat(10) {
            block.fill(1f)
            env.processStereoInPlace(block, 512, sr)
        }
        assertEquals(1f, env.progress, 0.0001f)

        // Full pause fade-out + drain tail completes cleanly at silence
        env.beginPause(sr, sinkQueuedFrames = 4096L)
        var finished = false
        var steps = 0
        while (!finished && steps < 40) {
            block.fill(1f)
            finished = env.processStereoInPlace(block, 512, sr)
            steps++
        }
        assertTrue("Pause fade-out + silence tail must finish within 40 blocks", finished)
        assertEquals(0f, env.progress, 0.0001f)
        assertEquals(0f, block[511 * 2], 0.0001f)
    }

    @Test
    fun `extractLibraryPlaylists filters TV FElibrary non-music noise and derives unique albums and artists`() {
        val raw = listOf<app.soniva.model.Item>(
            app.soniva.model.Song("vid1", "Random Watch History Video", emptyList(), null, 120, null),
            app.soniva.model.Playlist("FEhistory", "もっと", "", null),
            app.soniva.model.Playlist("FEmy_youtube", "もっと", "", null),
            app.soniva.model.Playlist("VLLL", "高く評価した動画", "非公開", null),
            app.soniva.model.Playlist("VLYS", "保存したショート動画", "非公開", null),
            app.soniva.model.Playlist("VLPL_A", "ぜろのテンション上げ", "限定公開", "https://img/a"),
            app.soniva.model.Playlist("VLPL_A", "ぜろのテンション上げ (dup)", "限定公開", "https://img/a"),
            app.soniva.model.Playlist("VLPL_B", "すべあな", "非公開", "https://img/b"),
            app.soniva.model.Playlist("", "Invalid empty id", "", null),
        )
        val clean = DesktopEngineServer.extractLibraryPlaylists(raw)
        assertEquals(listOf("VLPL_A", "VLPL_B"), clean.map { it.browseId })

        val songs = listOf(
            app.soniva.model.Song(
                "dkYHgxfQZBA",
                "crystallized",
                listOf(app.soniva.model.Ref("かめりあ", "UCcamellia")),
                app.soniva.model.Ref("crystallized", "MPREb_cryst"),
                277,
                "https://img/cryst",
            ),
            app.soniva.model.Song(
                "abc123",
                "Another Track",
                listOf(app.soniva.model.Ref("かめりあ", "UCcamellia")),
                app.soniva.model.Ref("crystallized", "MPREb_cryst"),
                200,
                "https://img/cryst2",
            ),
            app.soniva.model.Song("sc:123", "SC Track", listOf(app.soniva.model.Ref("SC", "UCignored")), null, 180, null),
        )
        val (albums, artists) = DesktopEngineServer.deriveLibraryAlbumsAndArtists(songs)
        assertEquals(1, albums.size)
        assertEquals("MPREb_cryst", albums[0].browseId)
        assertEquals(1, artists.size)
        assertEquals("UCcamellia", artists[0].browseId)
    }

    @Test
    fun `DesktopTvHome parses TVHTML5 FEtopics_music shelves and personalizes clean-install Speed Dial and Home`() {
        val tvJson = org.json.JSONObject(
            """
            {
              "contents": {
                "tvBrowseRenderer": {
                  "content": {
                    "tvSurfaceContentRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "shelfRenderer": {
                                "headerRenderer": { "heroCarouselHeaderRenderer": {} },
                                "content": {
                                  "horizontalListRenderer": {
                                    "items": [
                                      {
                                        "tileRenderer": {
                                          "onSelectCommand": { "watchEndpoint": { "videoId": "promo999" } },
                                          "onLongPressCommand": { "showMenuCommand": { "title": { "simpleText": "Promo Banner" } } }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            },
                            {
                              "shelfRenderer": {
                                "headerRenderer": {
                                  "shelfHeaderRenderer": {
                                    "avatarLockup": {
                                      "avatarLockupRenderer": {
                                        "title": { "runs": [{ "text": "もう一度聴く" }] }
                                      }
                                    }
                                  }
                                },
                                "content": {
                                  "horizontalListRenderer": {
                                    "items": [
                                      {
                                        "tileRenderer": {
                                          "header": {
                                            "tileHeaderRenderer": {
                                              "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/art=w544-h544", "width": 544 }] },
                                              "thumbnailOverlays": [
                                                { "thumbnailOverlayTimeStatusRenderer": { "text": { "simpleText": "4:37" }, "icon": { "iconType": "AUDIO" } } }
                                              ]
                                            }
                                          },
                                          "metadata": {
                                            "tileMetadataRenderer": {
                                              "title": { "simpleText": "crystallized" },
                                              "lines": [
                                                { "lineRenderer": { "items": [{ "lineItemRenderer": { "text": { "simpleText": "かめりあ" } } }] } },
                                                { "lineRenderer": { "items": [{ "lineItemRenderer": { "text": { "simpleText": "100万回視聴" } } }] } }
                                              ]
                                            }
                                          },
                                          "onSelectCommand": { "watchEndpoint": { "videoId": "dkYHgxfQZBA", "playlistId": "RDdkYHgxfQZBA" } }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            },
                            {
                              "shelfRenderer": {
                                "headerRenderer": {
                                  "shelfHeaderRenderer": {
                                    "avatarLockup": {
                                      "avatarLockupRenderer": {
                                        "title": { "runs": [{ "text": "人気ランキング" }] }
                                      }
                                    }
                                  }
                                },
                                "content": {
                                  "horizontalListRenderer": {
                                    "items": [
                                      {
                                        "tileRenderer": {
                                          "metadata": { "tileMetadataRenderer": { "title": { "simpleText": "Guest Top 100" } } },
                                          "onSelectCommand": { "watchEndpoint": { "videoId": "guestChart1" } }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            }
                          ]
                        }
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        )

        val (parsedShelves, _) = DesktopTvHome.parseTvBrowsePage(tvJson)
        // Nameless hero carousel is dropped; named shelves (with avatarLockup title) are parsed cleanly
        assertEquals(listOf("もう一度聴く", "人気ランキング"), parsedShelves.map { it.title })
        val firstSong = parsedShelves[0].items.first() as app.soniva.model.Song
        assertEquals("dkYHgxfQZBA", firstSong.videoId)
        assertEquals("crystallized", firstSong.title)
        assertEquals("かめりあ", firstSong.artistText)
        assertEquals(277, firstSong.durationSec)
        assertFalse(firstSong.isVideo)

        // Music history filter keeps YTM art tracks, Topic channels & MV songs, drops long non-music videos
        val rawHistory = listOf(
            app.soniva.model.Song("ytm1", "エヌ", listOf(app.soniva.model.Ref("Artist - Topic", null)), null, 210, "https://lh3.googleusercontent.com/x", isVideo = false),
            app.soniva.model.Song("vlog1", "マイクラ実況 Part 42", listOf(app.soniva.model.Ref("Gamer", null)), null, 2400, "https://i.ytimg.com/vi/vlog1/hqdefault.jpg", isVideo = true),
            app.soniva.model.Song("mv1", "新曲 Official Music Video", listOf(app.soniva.model.Ref("IndieBand", null)), null, 240, "https://i.ytimg.com/vi/mv1/hqdefault.jpg", isVideo = true),
        )
        val filteredHist = DesktopTvHome.filterMusicHistorySongs(rawHistory)
        assertEquals(listOf("ytm1", "mv1"), filteredHist.map { it.videoId })

        // Clean-install assembly: empty local history -> Speed Dial & Home use user's own tracks, never guest charts
        val liked = listOf(
            app.soniva.model.Song("like1", "俤", listOf(app.soniva.model.Ref("Or_Should_I", "UC1")), null, 283, "https://i.ytimg.com/vi/like1/hqdefault.jpg"),
        )
        val mix = listOf(
            app.soniva.model.Song("mix1", "Recommended Track", listOf(app.soniva.model.Ref("SimilarArtist", "UC2")), null, 220, "https://lh3.googleusercontent.com/m"),
        )
        val guestPage = app.soniva.model.HomePage(
            chips = listOf(app.soniva.model.Chip("リラックス", "p1")),
            shelves = listOf(
                app.soniva.model.Shelf(
                    "ゲスト急上昇",
                    listOf(app.soniva.model.Song("guest99", "Guest Pop", emptyList(), null, 180, null)),
                ),
            ),
            continuation = null,
        )
        val assembled = DesktopTvHome.assembleHome(
            chips = guestPage.chips,
            localHistory = emptyList(),
            musicHistory = filteredHist,
            likedSongs = liked,
            userPlaylists = listOf(app.soniva.model.Playlist("VLPL1", "My Playlist", "10曲", null)),
            mixSongs = mix,
            relatedShelves = emptyList(),
            tvTopicsShelves = parsedShelves,
            tvMixedShelves = emptyList(),
            guestFallback = guestPage,
        )
        assertEquals(listOf("リラックス"), assembled.chips.map { it.title })
        assertTrue(assembled.speedDialSongs.map { it.videoId }.containsAll(listOf("ytm1", "mv1", "like1", "mix1", "dkYHgxfQZBA")))
        assertFalse("Guest songs must not pollute logged-in Speed Dial", assembled.speedDialSongs.any { it.videoId == "guest99" || it.videoId == "guestChart1" })
        assertEquals("曲のミックス", assembled.shelves[0].title)
        assertEquals("曲からラジオを開始", assembled.shelves[0].strapline)
        assertTrue(assembled.shelves[0].listStyle)
        assertEquals("もう一度聴く", assembled.shelves[1].title)
        assertTrue(assembled.shelves[1].listStyle)
        assertFalse("最近再生した動画 must be omitted from Home", assembled.shelves.any { it.title == "最近再生した動画" })
        assertFalse("Guest fallback shelves must not appear when personalized shelves exist", assembled.shelves.any { it.title == "ゲスト急上昇" })
    }

    @Test
    fun discordListenButtons_respectPerServicePrefsAndSanitizeUrls() {
        Prefs.init(MemoryPrefStore())
        val ytmSong = app.soniva.model.Song("dkYHgxfQZBA", "crystallized", listOf(app.soniva.model.Ref("かめりあ", null)), null, 277, null)
        val scSong = app.soniva.model.Song("sc:12345", "SC Track", listOf(app.soniva.model.Ref("Artist", null)), null, 200, null, extra = "https://soundcloud.com/artist/sc-track")

        val prevYtm = Prefs.discordBtnYtm
        val prevSc = Prefs.discordBtnSc
        try {
            Prefs.discordBtnYtm = true
            Prefs.discordBtnSc = false
            val ytmBtns = app.soniva.discord.DiscordRpc.resolveButtons(ytmSong)
            assertEquals(1, ytmBtns.size)
            assertEquals("YouTube Musicで聴く", ytmBtns[0].first)
            assertTrue(ytmBtns[0].second.contains("dkYHgxfQZBA"))
            assertTrue(app.soniva.discord.DiscordRpc.resolveButtons(scSong).isEmpty())

            Prefs.discordBtnYtm = false
            Prefs.discordBtnSc = true
            assertTrue(app.soniva.discord.DiscordRpc.resolveButtons(ytmSong).isEmpty())
            val scBtns = app.soniva.discord.DiscordRpc.resolveButtons(scSong)
            assertEquals(1, scBtns.size)
            assertEquals("SoundCloudで聴く", scBtns[0].first)
            assertEquals("https://soundcloud.com/artist/sc-track", scBtns[0].second)
        } finally {
            Prefs.discordBtnYtm = prevYtm
            Prefs.discordBtnSc = prevSc
        }
    }

    @Test
    fun setlistMixEngine_autoMixAndCamelotSortWorkEndToEnd() {
        val s1 = app.soniva.model.Song("v1", "Track 1", listOf(app.soniva.model.Ref("A", null)), null, 200, null)
        val s2 = app.soniva.model.Song("v2", "Track 2", listOf(app.soniva.model.Ref("B", null)), null, 210, null)
        val sl = app.soniva.model.Setlist(id = "sl_test", title = "DJ Set", songs = listOf(s1, s2))
        val mixed = sl.withAutoMixAll(mapOf("v1" to 128f, "v2" to 128f))
        assertEquals(1, mixed.transitions.values.count { it.enabled })
        assertTrue(mixed.transitions[0]?.enabled == true)
        assertEquals(app.soniva.model.MixPreset.AUTO, mixed.transitions[0]?.preset)
        val compat = app.soniva.model.CamelotKey.compatibility("8A", "8A")
        assertEquals(3, compat?.level)
    }

    @Test
    fun confirmCloseWhilePlayingPrefPersistsAndPausePreservesCrossfadeState() {
        val dir = Files.createTempDirectory("soniva-close-xf-test").toFile()
        val srv = DesktopEngineServer(requestedPort = 0, token = "closexftoken")
        try {
            DesktopBootstrap.init(filesDir = dir, cacheDir = File(dir, "cache"), headless = true)
            srv.start()
            val port = srv.port
            val token = srv.token
            fun postCmd(body: String): org.json.JSONObject {
                val c = (java.net.URL("http://127.0.0.1:$port/api/action").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("X-Soniva-Token", token)
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                return org.json.JSONObject(c.inputStream.bufferedReader().readText()).also { c.disconnect() }
            }
            // Default is true, and toggling false/true persists cleanly
            val s0 = postCmd("""{"cmd":"set_prefs","prefs":{}}""").getJSONObject("state").getJSONObject("prefs")
            assertTrue(s0.getBoolean("desktop_confirm_close_playing"))
            val s1 = postCmd("""{"cmd":"set_prefs","prefs":{"desktop_confirm_close_playing":false}}""")
                .getJSONObject("state").getJSONObject("prefs")
            assertFalse(s1.getBoolean("desktop_confirm_close_playing"))
            val s2 = postCmd("""{"cmd":"set_prefs","prefs":{"desktop_confirm_close_playing":true}}""")
                .getJSONObject("state").getJSONObject("prefs")
            assertTrue(s2.getBoolean("desktop_confirm_close_playing"))
            assertTrue(s2.getBoolean("desktop_motion_blur"))
            val s3 = postCmd("""{"cmd":"set_prefs","prefs":{"desktop_motion_blur":false}}""")
                .getJSONObject("state").getJSONObject("prefs")
            assertFalse(s3.getBoolean("desktop_motion_blur"))
            val s4 = postCmd("""{"cmd":"set_prefs","prefs":{"desktop_motion_blur":true}}""")
                .getJSONObject("state").getJSONObject("prefs")
            assertTrue(s4.getBoolean("desktop_motion_blur"))

            // Universal macOS asset selection prefers universal -> matching arch -> fallback
            val prefix = DesktopEngineServer.DESKTOP_TRUSTED_DOWNLOAD_PREFIX + "FORM-00.02.000-beta.1/"
            val macAssets = listOf(
                app.soniva.net.GitHubUpdater.AssetInfo("Soniva-00.02.000-beta.1-macos-arm64.dmg", "${prefix}Soniva-00.02.000-beta.1-macos-arm64.dmg", 50_000_000L),
                app.soniva.net.GitHubUpdater.AssetInfo("Soniva-00.02.000-beta.1-macos-universal.dmg", "${prefix}Soniva-00.02.000-beta.1-macos-universal.dmg", 72_000_000L),
                app.soniva.net.GitHubUpdater.AssetInfo("Soniva-00.02.000-beta.1-macos-x64.dmg", "${prefix}Soniva-00.02.000-beta.1-macos-x64.dmg", 50_000_000L),
            )
            assertEquals(
                "Soniva-00.02.000-beta.1-macos-universal.dmg",
                DesktopEngineServer.pickDesktopReleaseAsset(macAssets, osName = "Mac OS X", osArch = "x86_64")?.name,
            )
            val splitAssets = macAssets.filterNot { "universal" in it.name }
            assertEquals(
                "Soniva-00.02.000-beta.1-macos-x64.dmg",
                DesktopEngineServer.pickDesktopReleaseAsset(splitAssets, osName = "Mac OS X", osArch = "x86_64")?.name,
            )
            assertEquals(
                "Soniva-00.02.000-beta.1-macos-arm64.dmg",
                DesktopEngineServer.pickDesktopReleaseAsset(splitAssets, osName = "Mac OS X", osArch = "aarch64")?.name,
            )

            // Verify pausing mid-crossfade preserves dual-deck crossfade state & resumes cleanly
            val wavA = File(dir, "mixA.wav")
            val wavB = File(dir, "mixB.wav")
            writeSineWav(wavA, 44100, 1, 8.0, 440.0)
            writeSineWav(wavB, 44100, 1, 8.0, 660.0)
            val songA = app.soniva.model.Song("local:${wavA.absolutePath}", "MixA", emptyList(), null, 8, null, extra = wavA.absolutePath)
            val songB = app.soniva.model.Song("local:${wavB.absolutePath}", "MixB", emptyList(), null, 8, null, extra = wavB.absolutePath)
            val sl = app.soniva.model.Setlist(
                id = "sl_pause_xf",
                title = "Pause Mix Test",
                songs = listOf(songA, songB),
                transitions = mapOf(0 to app.soniva.model.MixTransition(outStartMs = 4000, inStartMs = 0, durationMs = 3500, enabled = true)),
            )
            Player.playSetlist(sl, 0)
            var t0 = System.currentTimeMillis()
            while (Player.state != app.soniva.player.PState.PLAYING && System.currentTimeMillis() - t0 < 5000) Thread.sleep(40)
            if (Player.state == app.soniva.player.PState.PLAYING) {
                // Seek slightly before outStartMs so crossfade triggers quickly
                Player.seekTo(3200)
                t0 = System.currentTimeMillis()
                while (!Player.isCrossfading && System.currentTimeMillis() - t0 < 5000) Thread.sleep(40)
                if (Player.isCrossfading) {
                    val progBefore = Player.crossfadeProgress
                    Player.pause()
                    assertEquals(app.soniva.player.PState.PAUSED, Player.state)
                    assertTrue("Crossfading must remain true when paused mid-mix", Player.isCrossfading)
                    assertEquals("MixA", Player.outgoingSong?.title)
                    Thread.sleep(200)
                    assertEquals("Crossfade progress must stay frozen while paused", progBefore, Player.crossfadeProgress, 0.05f)
                    Player.play()
                    assertEquals(app.soniva.player.PState.PLAYING, Player.state)
                    assertTrue("Crossfading must continue seamlessly on resume", Player.isCrossfading)
                }
            }
            Player.stop()
        } finally {
            srv.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `MacCoreAudioLocator resolves bundled Universal decoder relative to runtime java home`() {
        assertTrue(MacCoreAudioLocator.isMacHost("Mac OS X"))
        assertFalse(MacCoreAudioLocator.isMacHost("Windows 11"))
        assertFalse(MacCoreAudioLocator.isMacHost("Linux"))

        val fakeRes = File("/Applications/Soniva.app/Contents/Resources")
        val paths = MacCoreAudioLocator.candidatePaths(
            envOverride = null,
            javaHome = File(fakeRes, "runtime-x64").path,
            filesDir = File("/tmp/soniva-files"),
            workDir = File("/tmp/work"),
        )
        assertEquals(
            File(fakeRes, "bin/soniva-mac-dec").path,
            paths.first().path,
        )
        val envPaths = MacCoreAudioLocator.candidatePaths(
            envOverride = "/custom/soniva-mac-dec",
            javaHome = File(fakeRes, "runtime-arm64").path,
            filesDir = null,
        )
        assertEquals(File("/custom/soniva-mac-dec").path, envPaths.first().path)
    }

    @Test
    fun `evaluateDesktopReleases upgrades cleanly from legacy FORM 1_0 to new FORM 00_beta_6 and 01_rl_0`() {
        val prefix = DesktopEngineServer.DESKTOP_TRUSTED_DOWNLOAD_PREFIX
        val beta6 = app.soniva.net.GitHubUpdater.ReleaseInfo(
            tag = "FORM-00.beta.6",
            title = "Soniva Desktop — FORM 00.beta.6",
            body = "notes",
            prerelease = true,
            draft = false,
            assets = listOf(
                app.soniva.net.GitHubUpdater.AssetInfo(
                    "Soniva-00.beta.6-windows-x64-setup.exe",
                    "${prefix}FORM-00.beta.6/Soniva-00.beta.6-windows-x64-setup.exe",
                    46_000_000L,
                ),
            ),
        )
        val upgrade = DesktopEngineServer.evaluateDesktopReleases("00.02.000-beta.2", listOf(beta6), "Windows 11")
        assertTrue("Legacy 00.02.000-beta.2 must detect FORM-00.beta.6 as available", upgrade is app.soniva.net.GitHubUpdater.UpdateResult.Available)
        assertEquals("FORM-00.beta.6", (upgrade as app.soniva.net.GitHubUpdater.UpdateResult.Available).tag)

        val same = DesktopEngineServer.evaluateDesktopReleases("00.beta.6", listOf(beta6), "Windows 11")
        assertTrue("00.beta.6 against FORM-00.beta.6 must be UpToDate", same is app.soniva.net.GitHubUpdater.UpdateResult.UpToDate)

        val rl0 = app.soniva.net.GitHubUpdater.ReleaseInfo(
            tag = "FORM-01.rl.0",
            title = "Soniva Desktop — FORM 01.rl.0",
            body = "stable",
            prerelease = false,
            draft = false,
            assets = listOf(
                app.soniva.net.GitHubUpdater.AssetInfo(
                    "Soniva-01.rl.0-windows-x64-setup.exe",
                    "${prefix}FORM-01.rl.0/Soniva-01.rl.0-windows-x64-setup.exe",
                    46_000_000L,
                ),
            ),
        )
        val toRl = DesktopEngineServer.evaluateDesktopReleases("00.beta.6", listOf(beta6, rl0), "Windows 11")
        assertTrue("00.beta.6 must promote to FORM-01.rl.0", toRl is app.soniva.net.GitHubUpdater.UpdateResult.Available)
        assertEquals("FORM-01.rl.0", (toRl as app.soniva.net.GitHubUpdater.UpdateResult.Available).tag)
    }
}
