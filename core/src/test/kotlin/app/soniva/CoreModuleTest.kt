package app.soniva

import app.soniva.net.GitHubUpdater
import app.soniva.net.LrcParser
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.LocalTrackMeta
import app.soniva.player.MasterAudioChain
import app.soniva.player.SpectrumMath
import app.soniva.ui.BlurMath
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.ImageUrls
import app.soniva.ui.Motion
import app.soniva.ui.QrCode
import app.soniva.ui.Scheme
import app.soniva.ui.Spring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class CoreModuleTest {
    @Before
    fun resetPrefs() {
        Prefs.init(MemoryPrefStore())
    }

    @Test
    fun prefsRealTimeMirrorsStaySynced() {
        Prefs.dseeEnabled = true
        Prefs.dseeMode = DseeMode.DYNAMIC
        Prefs.eqEnabled = true
        Prefs.eqPreset = 3
        Prefs.eqCustomBands = "3,2,1,0,0,0,1,2,3,4"

        assertTrue(Prefs.rtDseeEnabled)
        assertEquals(DseeMode.DYNAMIC, Prefs.rtDseeMode)
        assertTrue(Prefs.rtEqEnabled)
        assertEquals(3, Prefs.rtEqPreset)
        assertEquals("3,2,1,0,0,0,1,2,3,4", Prefs.rtEqCustomBands)
    }

    @Test
    fun masterAudioChainProcessesPcmWithDseeAndEqWithoutClipping() {
        val sr = 48000
        val frames = 1024
        val pcm = ShortArray(frames * 2) { i ->
            val t = (i / 2).toDouble() / sr
            (sin(2.0 * PI * 440.0 * t) * 16000.0).toInt().toShort()
        }
        val out = FloatArray(pcm.size)
        val chain = MasterAudioChain(sr)
        chain.processToFloat(
            inPcm = pcm,
            offset = 0,
            sampleCount = pcm.size,
            outFloat = out,
            channels = 2,
            eqEnabled = true,
            eqPresetId = 3,
            eqCustomRaw = "0,0,0,0,0,0,0,0,0,0",
            dseeEnabled = true,
            dseeMode = DseeMode.CLEAR,
        )
        var maxAbs = 0f
        var energy = 0.0
        for (v in out) {
            assertTrue("non-finite output", v.isFinite())
            val a = kotlin.math.abs(v)
            if (a > maxAbs) maxAbs = a
            energy += v * v
        }
        assertTrue("output should be audible", energy > 1.0)
        assertTrue("limiter ceiling violated: $maxAbs", maxAbs <= 0.999f)
    }

    @Test
    fun spectrumMathComputesLogBandsFromSineWave() {
        val sr = 48000
        val pcm = FloatArray(SpectrumMath.FFT_SIZE) { i ->
            sin(2.0 * PI * 1000.0 * i / sr).toFloat() * 0.7f
        }
        val re = FloatArray(SpectrumMath.FFT_SIZE)
        val im = FloatArray(SpectrumMath.FFT_SIZE)
        val bands = FloatArray(32)
        SpectrumMath.fftLogBands(pcm, sr, re, im, bands, 32)
        assertTrue("expected non-zero spectrum energy", bands.maxOrNull()!! > 0.5f)
    }

    @Test
    fun schemesAndPixelSeedWorkWithoutAndroidGraphics() {
        val pixels = IntArray(48 * 48) { 0xFF3366CC.toInt() }
        val seed = ColorMath.seedFromPixels(pixels)
        assertNotNull(seed)
        val m = Scheme(seed!!, dark = true)
        val s = Scheme.solid(seed, dark = true)
        val g = Scheme.graphite(seed, dark = true)
        val e = Scheme.everything(dark = true)
        assertTrue(m.primary != 0 && s.surface == 0xFF000000.toInt() && g.surface == 0xFF0A0A0A.toInt() && e.error == Scheme.NOTHING_RED)
        assertTrue(Ic.PLAY.isNotEmpty())
        assertEquals("https://lh3.googleusercontent.com/abc=w512-h512-l90-rj", ImageUrls.sized("https://lh3.googleusercontent.com/abc=w120-h120", 512))
    }

    @Test
    fun updaterParsesFormVersionsAndPicksDesktopAssets() {
        val base = "https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.02.000-beta.1/"
        val assets = listOf(
            GitHubUpdater.AssetInfo("Soniva-FORM-00.02.000-beta.1.apk", "${base}Soniva.apk", 8_000_000),
            GitHubUpdater.AssetInfo("Soniva-FORM-00.02.000-beta.1-setup.exe", "${base}Soniva-setup.exe", 28_000_000),
            GitHubUpdater.AssetInfo("Soniva-FORM-00.02.000-beta.1.dmg", "${base}Soniva.dmg", 33_000_000),
            GitHubUpdater.AssetInfo("Soniva-FORM-00.02.000-beta.1.AppImage", "${base}Soniva.AppImage", 34_000_000),
        )
        assertEquals("Soniva-FORM-00.02.000-beta.1-setup.exe", GitHubUpdater.pickBestDesktopAsset(assets, "Windows 11")?.name)
        assertEquals("Soniva-FORM-00.02.000-beta.1.dmg", GitHubUpdater.pickBestDesktopAsset(assets, "Mac OS X")?.name)
        assertEquals("Soniva-FORM-00.02.000-beta.1.AppImage", GitHubUpdater.pickBestDesktopAsset(assets, "Linux")?.name)

        // Prerelease badge splitting uses simple channel tag ("BETA", "ALPHA", etc.) and full FORM version body
        val newFormFull = GitHubUpdater.splitDisplay("FORM 00.beta.6", compact = false)
        assertEquals(GitHubUpdater.VersionBadge("FORM 00.beta.6", "BETA", "beta"), newFormFull)
        val newFormCompact = GitHubUpdater.splitDisplay("FORM 00.beta.6", compact = true)
        assertEquals(GitHubUpdater.VersionBadge("00.beta.6", "BETA", "beta"), newFormCompact)
        val newFormPatch = GitHubUpdater.splitDisplay("FORM 01.beta.2-1", compact = true)
        assertEquals(GitHubUpdater.VersionBadge("01.beta.2-1", "BETA", "beta"), newFormPatch)
        val newFormRl = GitHubUpdater.splitDisplay("FORM 01.rl.0", compact = false)
        assertEquals(GitHubUpdater.VersionBadge("FORM 01.rl.0", null, ""), newFormRl)

        val betaFull = GitHubUpdater.splitDisplay("FORM 00.01.000-beta.1", compact = false)
        assertEquals(GitHubUpdater.VersionBadge("FORM 00.01.000", "BETA", "beta"), betaFull)
        val betaCompact = GitHubUpdater.splitDisplay("FORM 00.01.000-beta.1", compact = true)
        assertEquals(GitHubUpdater.VersionBadge("00.01.000", "BETA", "beta"), betaCompact)
        val alphaFull = GitHubUpdater.splitDisplay("FORM 00.02.003-alpha.4", compact = false)
        assertEquals(GitHubUpdater.VersionBadge("FORM 00.02.003", "ALPHA", "alpha"), alphaFull)
        val stableFull = GitHubUpdater.splitDisplay("FORM 01.00.000", compact = false)
        assertEquals(GitHubUpdater.VersionBadge("FORM 01.00.000", null, ""), stableFull)
        val looseAlpha = GitHubUpdater.splitDisplay("1.2.0-alpha", compact = false, addVPrefix = false)
        assertEquals(GitHubUpdater.VersionBadge("1.2.0", "ALPHA", "alpha"), looseAlpha)

        // New FORM ordering rules & legacy FORM 1.0 -> new FORM upgrade continuity
        val legacyBeta2 = GitHubUpdater.parseVersion("FORM 00.04.000-beta.2")!!
        val formBeta6 = GitHubUpdater.parseVersion("FORM 00.beta.6")!!
        val formBeta6P1 = GitHubUpdater.parseVersion("FORM 00.beta.6-1")!!
        val formRl0 = GitHubUpdater.parseVersion("FORM 01.rl.0")!!
        val form1Beta1 = GitHubUpdater.parseVersion("FORM 01.beta.1")!!
        val form1Beta1P1 = GitHubUpdater.parseVersion("FORM 01.beta.1-1")!!
        val form1Rl1 = GitHubUpdater.parseVersion("FORM 01.rl.1")!!
        val form1Rl1P1 = GitHubUpdater.parseVersion("FORM 01.rl.1-1")!!
        val form1Rl9 = GitHubUpdater.parseVersion("FORM 01.rl.9")!!
        val form1Rl10 = GitHubUpdater.parseVersion("FORM 01.rl.10")!!
        assertTrue(legacyBeta2 < formBeta6)
        assertTrue(formBeta6 < formBeta6P1)
        assertTrue(formBeta6P1 < formRl0)
        assertTrue(formRl0 < form1Beta1)
        assertTrue(form1Beta1 < form1Beta1P1)
        assertTrue(form1Beta1P1 < form1Rl1)
        assertTrue(form1Rl1 < form1Rl1P1)
        assertTrue(form1Rl9 < form1Rl10)
        assertEquals(null, GitHubUpdater.parseVersion("FORM 00.rl.0"))
        assertEquals(null, GitHubUpdater.parseVersion("FORM 01.beta.0"))
        assertEquals(null, GitHubUpdater.parseVersion("FORM 00.beta.06"))
        assertEquals(null, GitHubUpdater.parseVersion("FORM 00.beta.6-0"))
        assertEquals("FORM 00.beta.6", formBeta6.displayForm())
        assertEquals("00.beta.6", formBeta6.displayForm(includePrefix = false))
    }

    @Test
    fun qrCodeSpringAndBlurMathWorkOnPureJvm() {
        val qr = QrCode.encode("https://www.google.com/device?user_code=ABCD-EFGH")
        assertTrue(qr.size >= 21 && qr.size == qr[0].size)

        var lastVal = 0f
        val sp = Spring(0f, Motion.spatialDefault) { lastVal = it }
        sp.animateTo(1f)
        repeat(120) { if (sp.isRunning) sp.stepDt(0.016f) }
        assertEquals(1f, lastVal, 0.01f)

        val px = IntArray(16 * 16) { 0xFF8040C0.toInt() }
        val tmp = IntArray(16 * 16)
        BlurMath.blurPremultipliedPixels(px, tmp, 16, 16, radius = 2)
        assertEquals(0xFF8040C0.toInt(), px[8 * 16 + 8])
        assertEquals(1f, BlurMath.bottomFadeFactor(0, 16), 0.001f)
        assertEquals(0f, BlurMath.bottomFadeFactor(15, 16), 0.001f)
    }

    @Test
    fun localMetadataAndLyricsParserWorkOnPureJvm() {
        val meta = LocalTrackMeta.parseMetadata(null, null, null, "01 - Artist Name - Track Title.flac")
        assertEquals("Artist Name", meta.artist)
        assertEquals("Track Title", meta.title)
        val lines = LrcParser.parse("[00:01.50]Hello world\n[00:05.00]Second line")
        assertEquals(2, lines.size)
        assertEquals(1500L, lines[0].startMs)
    }

    @Test
    fun watchtimeSessionTracksSegmentedIntervalsAcrossPauseResumeSeekAndFinish() {
        val sess = app.soniva.net.WatchtimeSession(
            videoId = "dQw4w9WgXcQ",
            cpn = "1234567890abcdef",
            playbackUrl = "https://s.youtube.com/api/stats/playback?ns=yt",
            watchtimeUrl = "https://s.youtube.com/api/stats/watchtime?ns=yt",
            durationSec = 180,
            startUptimeMs = 1_000L,
            initialPosMs = 0L,
        )
        val init = sess.initialPing()
        assertTrue(init.isInitial && !init.isFinal)

        // 10s initial heartbeat: [0.0 -> 10.0], state=playing
        val p1 = sess.flush(posMs = 10_000L, nowMs = 11_000L, nextState = "playing", isFinal = false)!!
        assertEquals(0.0, p1.startSec, 0.01)
        assertEquals(10.0, p1.endSec, 0.01)
        assertEquals(10.0, p1.rtSec, 0.01)
        assertEquals("playing", p1.state)
        assertTrue(!p1.isFinal)

        // Pause at 15s: flushes [10.0 -> 15.0], state=paused, NOT final (so resuming continues reporting!)
        val pPause = sess.flush(posMs = 15_000L, nowMs = 16_000L, nextState = "paused", isFinal = false)!!
        assertEquals(10.0, pPause.startSec, 0.01)
        assertEquals(15.0, pPause.endSec, 0.01)
        assertEquals("paused", pPause.state)
        assertTrue(!pPause.isFinal && !sess.finished)

        // Wait 60s paused, resume at 15s, then 30s heartbeat at 45s -> [15.0 -> 45.0], rt=105.0
        sess.onResume(posMs = 15_000L, nowMs = 76_000L)
        val pResumeHb = sess.flush(posMs = 45_000L, nowMs = 106_000L, nextState = "playing", isFinal = false)!!
        assertEquals(15.0, pResumeHb.startSec, 0.01)
        assertEquals(45.0, pResumeHb.endSec, 0.01)
        assertEquals(105.0, pResumeHb.rtSec, 0.01)

        // Seek at 50s -> 120s: flushes [45.0 -> 50.0] before jumping
        val pSeek = sess.onSeek(fromPosMs = 50_000L, toPosMs = 120_000L, nowMs = 111_000L)!!
        assertEquals(45.0, pSeek.startSec, 0.01)
        assertEquals(50.0, pSeek.endSec, 0.01)

        // Finish at 150s -> [120.0 -> 150.0], final=true; subsequent flushes return null
        val pFinal = sess.flush(posMs = 150_000L, nowMs = 141_000L, nextState = "paused", isFinal = true)!!
        assertEquals(120.0, pFinal.startSec, 0.01)
        assertEquals(150.0, pFinal.endSec, 0.01)
        assertTrue(pFinal.isFinal && sess.finished)
        assertEquals(null, sess.flush(posMs = 160_000L, nowMs = 151_000L, nextState = "paused", isFinal = true))

        // Verify segmented URL formatting on music.youtube.com
        val url = app.soniva.net.YTM.buildTrackingUrl(
            baseUrl = "https://s.youtube.com/api/stats/watchtime?ns=yt",
            videoId = "dQw4w9WgXcQ",
            cpn = "1234567890abcdef",
            clientName = "WEB_REMIX",
            clientVersion = app.soniva.net.YTM.WEB_REMIX_VERSION,
            useMusicHost = true,
            durationSec = 180,
            isFinal = pFinal.isFinal,
            startSec = pFinal.startSec,
            endSec = pFinal.endSec,
            cmtSec = pFinal.cmtSec,
            rtSec = pFinal.rtSec,
            stateOverride = pFinal.state,
        )
        assertTrue(url.startsWith("https://music.youtube.com/api/stats/watchtime?"))
        assertTrue(url.contains("st=120.000"))
        assertTrue(url.contains("et=150.000"))
        assertTrue(url.contains("cmt=150.000"))
        assertTrue(url.contains("rt=140.000"))
        assertTrue(url.contains("final=1"))
    }

    @Test
    fun autoUpdateCheckPolicyCooldownSkipAndTimestampRules() {
        // 1) Pref defaults: auto-check ON, zero last check timestamp, no skipped tag
        assertTrue(Prefs.autoUpdateCheck)
        assertEquals(0L, Prefs.lastAutoUpdateCheckMs)
        assertEquals("", Prefs.skippedUpdateTag)

        // 2) Cooldown & enablement logic
        val interval = GitHubUpdater.AUTO_CHECK_INTERVAL_MS
        val t0 = 1_700_000_000_000L
        assertEquals(false, GitHubUpdater.shouldAutoCheck(enabled = false, lastCheckedMs = 0L, nowMs = t0))
        assertEquals(true, GitHubUpdater.shouldAutoCheck(enabled = true, lastCheckedMs = 0L, nowMs = t0))
        assertEquals(false, GitHubUpdater.shouldAutoCheck(enabled = true, lastCheckedMs = t0, nowMs = t0 + interval - 1L))
        assertEquals(true, GitHubUpdater.shouldAutoCheck(enabled = true, lastCheckedMs = t0, nowMs = t0 + interval))
        // Clock rollback still permits check instead of locking out forever
        assertEquals(true, GitHubUpdater.shouldAutoCheck(enabled = true, lastCheckedMs = t0 + 60_000L, nowMs = t0))

        // 3) Notification filtering respects user-skipped tag while allowing newer tags
        val beta2 = GitHubUpdater.UpdateResult.Available(
            version = "FORM 00.01.000-beta.2",
            tag = "FORM-00.01.000-beta.2",
            title = "Beta 2",
            notes = "Fixes",
            htmlUrl = "https://github.com/SuperZero1288/Soniva/releases/tag/FORM-00.01.000-beta.2",
            apkUrl = "https://github.com/SuperZero1288/Soniva/releases/download/FORM-00.01.000-beta.2/Soniva.apk",
            apkName = "Soniva.apk",
            apkSizeBytes = 8_500_000L,
        )
        val beta3 = beta2.copy(version = "FORM 00.01.000-beta.3", tag = "FORM-00.01.000-beta.3")
        assertEquals(beta2, GitHubUpdater.shouldNotifyAutoUpdate(beta2, skippedTag = ""))
        assertEquals(null, GitHubUpdater.shouldNotifyAutoUpdate(beta2, skippedTag = "FORM-00.01.000-beta.2"))
        assertEquals(beta3, GitHubUpdater.shouldNotifyAutoUpdate(beta3, skippedTag = "FORM-00.01.000-beta.2"))
        assertEquals(null, GitHubUpdater.shouldNotifyAutoUpdate(GitHubUpdater.UpdateResult.UpToDate("FORM 00.01.000-beta.1", "FORM 00.01.000-beta.1"), ""))
        assertEquals(null, GitHubUpdater.shouldNotifyAutoUpdate(GitHubUpdater.UpdateResult.Failed("offline"), ""))

        // 4) Timestamp recording skips transient offline failures so next launch retries, stamps everything else
        assertEquals(true, GitHubUpdater.shouldRecordCheckTimestamp(beta2))
        assertEquals(true, GitHubUpdater.shouldRecordCheckTimestamp(GitHubUpdater.UpdateResult.UpToDate("1.0.0", "1.0.0")))
        assertEquals(true, GitHubUpdater.shouldRecordCheckTimestamp(GitHubUpdater.UpdateResult.NoReleases))
        assertEquals(true, GitHubUpdater.shouldRecordCheckTimestamp(GitHubUpdater.UpdateResult.RateLimited))
        assertEquals(false, GitHubUpdater.shouldRecordCheckTimestamp(GitHubUpdater.UpdateResult.Failed("timeout")))
    }

    @Test
    fun releaseNotesMarkdownParsesHeadingsBulletsNestedStylesLinksAndStripsDetails() {
        val sample = """
            Soniva の次期ベータ版（`FORM 00.02.000-beta.1`）です。

            ## 主な新機能・変更点

            - **レコードウィジェット**　回転する *Material 3* 盤面
              - 針の表示 ON/OFF に対応
            1. [APK を開く](https://github.com/SuperZero1288/Soniva/releases) して更新
            - 安全確認: [unsafe](javascript:alert(1))

            **`FORM 00.01.000-beta.1` をお使いの方**

            ---

            <details>
            <summary>APK の SHA-256</summary>

            `abcdef123456`

            </details>
        """.trimIndent()

        val parsed = app.soniva.net.ReleaseNotesMarkdown.parse(sample)
        assertEquals(false, parsed.truncated)
        // <details> block must be completely stripped
        assertTrue(parsed.blocks.none { b -> b.toString().contains("SHA-256") || b.toString().contains("abcdef123456") })

        // Intro paragraph with inline code
        val p0 = parsed.blocks[0] as app.soniva.net.ReleaseNotesMarkdown.Block.Paragraph
        assertTrue(p0.spans.any { it.code && it.text == "FORM 00.02.000-beta.1" })

        // H2 heading
        val h = parsed.blocks[1] as app.soniva.net.ReleaseNotesMarkdown.Block.Heading
        assertEquals(2, h.level)
        assertEquals("主な新機能・変更点", h.spans.joinToString("") { it.text })

        // Top-level bullet with bold + italic
        val b0 = parsed.blocks[2] as app.soniva.net.ReleaseNotesMarkdown.Block.Bullet
        assertEquals(0, b0.indent)
        assertTrue(b0.spans.any { it.bold && it.text == "レコードウィジェット" })
        assertTrue(b0.spans.any { it.italic && it.text == "Material 3" })

        // Nested sub-bullet
        val b1 = parsed.blocks[3] as app.soniva.net.ReleaseNotesMarkdown.Block.Bullet
        assertEquals(1, b1.indent)

        // Numbered item with trusted https link
        val n0 = parsed.blocks[4] as app.soniva.net.ReleaseNotesMarkdown.Block.Numbered
        assertEquals("1", n0.number)
        assertTrue(n0.spans.any { it.text == "APK を開く" && it.linkUrl == "https://github.com/SuperZero1288/Soniva/releases" })

        // Unsafe javascript: scheme is NOT parsed as a clickable link
        val bUnsafe = parsed.blocks[5] as app.soniva.net.ReleaseNotesMarkdown.Block.Bullet
        assertTrue(bUnsafe.spans.all { it.linkUrl == null })

        // Code nested inside bold preserves both bold & code flags without stray backticks
        val boldCode = parsed.blocks[6] as app.soniva.net.ReleaseNotesMarkdown.Block.Paragraph
        assertTrue(boldCode.spans.any { it.bold && it.code && it.text == "FORM 00.01.000-beta.1" })
        assertTrue(boldCode.spans.any { it.bold && !it.code && it.text.contains("をお使いの方") })

        // Divider
        assertTrue(parsed.blocks[7] is app.soniva.net.ReleaseNotesMarkdown.Block.Divider)

        // Truncation respects maxBlocks cleanly
        val capped = app.soniva.net.ReleaseNotesMarkdown.parse(sample, maxBlocks = 3)
        assertEquals(3, capped.blocks.size)
        assertEquals(true, capped.truncated)
    }

    @Test
    fun soundCloudLikedIdsPlayHistoryPayloadAndSyncedLikesMerge() {
        val ids = app.soniva.net.SoundCloud.parseLikedIdsJson("""{"collection":[101, 202, 0, -9], "next_href": null}""")
        assertEquals(setOf("sc:101", "sc:202"), ids)

        val pPlain = org.json.JSONObject(app.soniva.net.SoundCloud.buildPlayHistoryPayload("555123", "sc_radio"))
        assertEquals("soundcloud:tracks:555123", pPlain.getString("track_urn"))
        assertTrue(!pPlain.has("context_urn"))

        val pCtx = org.json.JSONObject(app.soniva.net.SoundCloud.buildPlayHistoryPayload("555123", "sc_pl:998877"))
        assertEquals("soundcloud:tracks:555123", pCtx.getString("track_urn"))
        assertEquals("soundcloud:playlists:998877", pCtx.getString("context_urn"))

        // Account switch to empty SC likes clears old SC hearts while preserving offline YTM hearts (ytFetched = null)
        val merged = app.soniva.player.Player.mergeSyncedLikes(
            existing = setOf("yt_old_1", "sc:101"),
            ytLogged = true,
            ytFetched = null,
            scLogged = true,
            scFetched = emptySet(),
        )
        assertEquals(setOf("yt_old_1"), merged)

        // Logging out of YTM prunes YTM hearts while hydrating fresh SC hearts
        val scOnly = app.soniva.player.Player.mergeSyncedLikes(
            existing = setOf("yt_old_1", "sc:101"),
            ytLogged = false,
            ytFetched = null,
            scLogged = true,
            scFetched = setOf("sc:303"),
        )
        assertEquals(setOf("sc:303"), scOnly)
    }

    @Test
    fun sonivaRuntimeScheduledCallbacksCancelCleanly() {
        val fired = java.util.concurrent.atomic.AtomicInteger(0)
        val task = Runnable { fired.incrementAndGet() }
        SonivaRuntime.postDelayed(task, 60L)
        SonivaRuntime.removeCallbacks(task)
        Thread.sleep(110L)
        assertEquals(0, fired.get())

        val latch = java.util.concurrent.CountDownLatch(1)
        val task2 = Runnable { fired.incrementAndGet(); latch.countDown() }
        SonivaRuntime.postDelayed(task2, 20L)
        assertTrue(latch.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS))
        assertEquals(1, fired.get())
    }
}
