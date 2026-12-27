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
}
