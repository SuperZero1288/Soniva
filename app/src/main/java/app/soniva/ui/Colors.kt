package app.soniva.ui

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Material 3 colour system approximation.
 * Tones are CIE L* (exactly like HCT), hue/chroma are taken from CIE LCh(ab),
 * which closely approximates CAM16 hue/chroma for UI purposes.
 */
object ColorMath {
    private fun lin(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun delin(v: Double): Int {
        val c = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055
        return (c * 255.0 + 0.5).toInt().coerceIn(0, 255)
    }

    private fun f(t: Double) = if (t > 216.0 / 24389.0) cbrt(t) else (24389.0 / 27.0 * t + 16) / 116
    private fun finv(t: Double): Double {
        val t3 = t * t * t
        return if (t3 > 216.0 / 24389.0) t3 else (116 * t - 16) / (24389.0 / 27.0)
    }

    private const val XN = 0.95047
    private const val YN = 1.0
    private const val ZN = 1.08883

    private fun chA(c: Int) = (c ushr 24) and 0xFF
    private fun chR(c: Int) = (c ushr 16) and 0xFF
    private fun chG(c: Int) = (c ushr 8) and 0xFF
    private fun chB(c: Int) = c and 0xFF
    private fun packArgb(a: Int, r: Int, g: Int, b: Int) =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    /** returns [L, C, H(deg)] */
    fun toLch(color: Int): DoubleArray {
        val r = lin(chR(color)); val g = lin(chG(color)); val b = lin(chB(color))
        val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b
        val fx = f(x / XN); val fy = f(y / YN); val fz = f(z / ZN)
        val l = 116 * fy - 16
        val a = 500 * (fx - fy)
        val bb = 200 * (fy - fz)
        var h = Math.toDegrees(atan2(bb, a))
        if (h < 0) h += 360.0
        return doubleArrayOf(l, hypot(a, bb), h)
    }

    /** returns rgb or null if out of gamut */
    private fun lchToRgbOrNull(l: Double, c: Double, h: Double): Int? {
        val hr = Math.toRadians(h)
        val a = c * cos(hr); val b = c * sin(hr)
        val fy = (l + 16) / 116
        val fx = fy + a / 500
        val fz = fy - b / 200
        val x = XN * finv(fx); val y = YN * finv(fy); val z = ZN * finv(fz)
        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        val e = 0.0001
        if (r < -e || r > 1 + e || g < -e || g > 1 + e || bl < -e || bl > 1 + e) return null
        return packArgb(255, delin(r.coerceIn(0.0, 1.0)), delin(g.coerceIn(0.0, 1.0)), delin(bl.coerceIn(0.0, 1.0)))
    }

    /** HCT-like solve: keep hue & tone, reduce chroma until in sRGB gamut. */
    fun fromHct(hue: Double, chroma: Double, tone: Double): Int {
        if (tone <= 0.0) return Color.BLACK
        if (tone >= 100.0) return Color.WHITE
        lchToRgbOrNull(tone, chroma, hue)?.let { return it }
        var lo = 0.0; var hi = chroma
        var best = lchToRgbOrNull(tone, 0.0, hue) ?: Color.GRAY
        repeat(14) {
            val mid = (lo + hi) / 2
            val c = lchToRgbOrNull(tone, mid, hue)
            if (c != null) { best = c; lo = mid } else hi = mid
        }
        return best
    }

    fun blend(a: Int, b: Int, t: Float): Int {
        val it = 1 - t
        return packArgb(
            (chA(a) * it + chA(b) * t).toInt(),
            (chR(a) * it + chR(b) * t).toInt(),
            (chG(a) * it + chG(b) * t).toInt(),
            (chB(a) * it + chB(b) * t).toInt()
        )
    }

    fun withAlpha(c: Int, a: Float): Int = (c and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    /** Simple "quantize + score" seed extraction from an image, similar in spirit to Material's Score. */
    fun seedFromBitmap(bmp: Bitmap?): Int? {
        if (bmp == null || bmp.isRecycled) return null
        val small = try { Bitmap.createScaledBitmap(bmp, 48, 48, true) } catch (e: Throwable) { return null }
        val px = IntArray(48 * 48)
        small.getPixels(px, 0, 48, 0, 0, 48, 48)
        if (small != bmp) small.recycle()
        // hue histogram in 36 buckets weighted by chroma
        val weight = DoubleArray(36); val sumC = DoubleArray(36); val sumL = DoubleArray(36); val count = IntArray(36)
        for (p in px) {
            val lch = toLch(p)
            if (lch[1] < 8 || lch[0] < 12 || lch[0] > 95) continue
            val bucket = ((lch[2] / 10).toInt()).coerceIn(0, 35)
            weight[bucket] += lch[1]
            sumC[bucket] += lch[1]; sumL[bucket] += lch[0]; count[bucket]++
        }
        var best = -1; var bestScore = 0.0
        for (i in 0 until 36) {
            // neighbourhood smoothing
            val w = weight[i] + 0.5 * (weight[(i + 35) % 36] + weight[(i + 1) % 36])
            val avgC = if (count[i] > 0) sumC[i] / count[i] else 0.0
            val score = w * (0.6 + min(avgC, 60.0) / 100.0)
            if (score > bestScore) { bestScore = score; best = i }
        }
        if (best < 0 || count[best] < 12) {
            // mostly grey artwork – fall back to average colour hue with low chroma
            var r = 0L; var g = 0L; var b = 0L
            for (p in px) { r += Color.red(p); g += Color.green(p); b += Color.blue(p) }
            val n = px.size
            return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
        }
        val avgC = sumC[best] / count[best]
        val hue = best * 10 + 5.0
        return fromHct(hue, max(avgC, 36.0), 50.0)
    }
}

class TonalPalette(val hue: Double, val chroma: Double) {
    private val cache = HashMap<Int, Int>()
    fun tone(t: Int): Int = cache.getOrPut(t) { ColorMath.fromHct(hue, chroma, t.toDouble()) }
}

/** Material 3 "Tonal Spot / Expressive-ish" scheme with full surface-container roles. */
class Scheme private constructor(
    val seed: Int,
    val dark: Boolean,
    val hue: Double,
    val primaryP: TonalPalette,
    val secondaryP: TonalPalette,
    val tertiaryP: TonalPalette,
    val neutralP: TonalPalette,
    val neutralVariantP: TonalPalette,
    val errorP: TonalPalette,
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val inversePrimary: Int,
    val primaryFixedDim: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val onTertiary: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val error: Int,
    val onError: Int,
    val errorContainer: Int,
    val surface: Int,
    val surfaceDim: Int,
    val surfaceBright: Int,
    val surfaceContainerLowest: Int,
    val surfaceContainerLow: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val outlineVariant: Int,
    val inverseSurface: Int,
    val inverseOnSurface: Int,
) {
    val scrim = Color.BLACK

    companion object {
        operator fun invoke(seed: Int, dark: Boolean, vibrant: Boolean = true): Scheme {
            val lch = ColorMath.toLch(seed)
            val hue = lch[2]
            val seedChroma = lch[1]
            val primaryP = TonalPalette(hue, if (vibrant) max(seedChroma, 48.0) else 36.0)
            val secondaryP = TonalPalette(hue, 16.0)
            val tertiaryP = TonalPalette((hue + 60) % 360, 24.0)
            val neutralP = TonalPalette(hue, 5.0)
            val neutralVariantP = TonalPalette(hue, 9.0)
            val errorP = TonalPalette(25.0, 84.0)
            fun p(l: Int, d: Int) = primaryP.tone(if (dark) d else l)
            fun s(l: Int, d: Int) = secondaryP.tone(if (dark) d else l)
            fun t(l: Int, d: Int) = tertiaryP.tone(if (dark) d else l)
            fun n(l: Int, d: Int) = neutralP.tone(if (dark) d else l)
            fun nv(l: Int, d: Int) = neutralVariantP.tone(if (dark) d else l)
            return Scheme(
                seed, dark, hue, primaryP, secondaryP, tertiaryP, neutralP, neutralVariantP, errorP,
                primary = p(40, 80), onPrimary = p(100, 20), primaryContainer = p(90, 30), onPrimaryContainer = p(10, 90),
                inversePrimary = p(80, 40), primaryFixedDim = primaryP.tone(80),
                secondary = s(40, 80), onSecondary = s(100, 20), secondaryContainer = s(90, 30), onSecondaryContainer = s(10, 90),
                tertiary = t(40, 80), onTertiary = t(100, 20), tertiaryContainer = t(90, 30), onTertiaryContainer = t(10, 90),
                error = errorP.tone(if (dark) 80 else 40), onError = errorP.tone(if (dark) 20 else 100), errorContainer = errorP.tone(if (dark) 30 else 90),
                surface = n(98, 6), surfaceDim = n(87, 6), surfaceBright = n(98, 24),
                surfaceContainerLowest = n(100, 4), surfaceContainerLow = n(96, 10), surfaceContainer = n(94, 12),
                surfaceContainerHigh = n(92, 17), surfaceContainerHighest = n(90, 22),
                onSurface = n(10, 90), onSurfaceVariant = nv(30, 80), outline = nv(50, 60), outlineVariant = nv(80, 30),
                inverseSurface = n(20, 90), inverseOnSurface = n(95, 20)
            )
        }

        /**
         * Apple Human Interface Guidelines (iOS / iPadOS Liquid Glass & Inset Grouped) "Solid" scheme:
         *  - System Grouped Canvas: #F2F2F7 (Light) / #000000 (Dark)
         *  - Secondary Grouped Container: #FFFFFF (Light) / #1C1C1E (Dark)
         *  - Liquid Glass Translucent Material Base: #F9F9FB (Light) / #161618 (Dark)
         *  - WCAG-legible Secondary Label: #6C6C70 (Light) / #98989D (Dark)
         *  - Subordinate Hairline Separator: #C6C6C8 (Light) / #38383A (Dark)
         */
        fun solid(seed: Int, dark: Boolean): Scheme {
            val lch = ColorMath.toLch(seed)
            val hue = lch[2]
            val seedChroma = max(lch[1], 58.0)
            val primaryP = TonalPalette(hue, seedChroma)
            val secondaryP = TonalPalette(hue, 14.0)
            val tertiaryP = TonalPalette((hue + 28.0) % 360.0, 44.0)
            val neutralP = TonalPalette(240.0, 1.5)
            val neutralVariantP = TonalPalette(240.0, 2.5)
            val errorP = TonalPalette(25.0, 84.0)
            val prim = if (dark) primaryP.tone(64) else primaryP.tone(48)
            val onPrim = Color.WHITE
            val primCont = if (dark) ColorMath.blend(0xFF1C1C1E.toInt(), prim, 0.24f) else ColorMath.blend(Color.WHITE, prim, 0.13f)
            val onPrimCont = prim
            val secCont = if (dark) 0xFF2C2C2E.toInt() else 0xFFE5E5EA.toInt()
            val onSecCont = if (dark) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
            val tert = if (dark) tertiaryP.tone(66) else tertiaryP.tone(50)
            val tertCont = if (dark) ColorMath.blend(0xFF1C1C1E.toInt(), tert, 0.22f) else ColorMath.blend(Color.WHITE, tert, 0.13f)
            return Scheme(
                seed, dark, hue, primaryP, secondaryP, tertiaryP, neutralP, neutralVariantP, errorP,
                primary = prim,
                onPrimary = onPrim,
                primaryContainer = primCont,
                onPrimaryContainer = onPrimCont,
                inversePrimary = if (dark) primaryP.tone(48) else primaryP.tone(68),
                primaryFixedDim = primaryP.tone(66),
                secondary = if (dark) 0xFF98989D.toInt() else 0xFF6C6C70.toInt(),
                onSecondary = onPrim,
                secondaryContainer = secCont,
                onSecondaryContainer = onSecCont,
                tertiary = tert,
                onTertiary = onPrim,
                tertiaryContainer = tertCont,
                onTertiaryContainer = tert,
                error = if (dark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt(),
                onError = Color.WHITE,
                errorContainer = if (dark) 0xFF3A1A1A.toInt() else 0xFFFFE5E5.toInt(),
                surface = if (dark) 0xFF000000.toInt() else 0xFFF2F2F7.toInt(),
                surfaceDim = if (dark) 0xFF000000.toInt() else 0xFFE5E5EA.toInt(),
                surfaceBright = if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerLowest = if (dark) 0xFF0A0A0C.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerLow = if (dark) 0xFF161618.toInt() else 0xFFF9F9FB.toInt(),
                surfaceContainer = if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerHigh = if (dark) 0xFF2C2C2E.toInt() else 0xFFE5E5EA.toInt(),
                surfaceContainerHighest = if (dark) 0xFF3A3A3C.toInt() else 0xFFD1D1D6.toInt(),
                onSurface = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(),
                onSurfaceVariant = if (dark) 0xFF98989D.toInt() else 0xFF6C6C70.toInt(),
                outline = if (dark) 0xFF636366.toInt() else 0xFF8E8E93.toInt(),
                outlineVariant = if (dark) 0xFF38383A.toInt() else 0xFFC6C6C8.toInt(),
                inverseSurface = if (dark) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt(),
                inverseOnSurface = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
            )
        }

        /** Pure achromatic monochrome M3 scheme (chroma = 0) for Subeana dynamic accent mode. */
        fun monochrome(dark: Boolean): Scheme {
            val mono = TonalPalette(0.0, 0.0)
            val errP = TonalPalette(25.0, 84.0)
            fun m(l: Int, d: Int) = mono.tone(if (dark) d else l)
            return Scheme(
                0xFF000000.toInt(), dark, 0.0, mono, mono, mono, mono, mono, errP,
                primary = m(12, 92), onPrimary = m(98, 8), primaryContainer = m(88, 24), onPrimaryContainer = m(10, 94),
                inversePrimary = m(85, 25), primaryFixedDim = mono.tone(80),
                secondary = m(28, 78), onSecondary = m(98, 12), secondaryContainer = m(90, 22), onSecondaryContainer = m(14, 90),
                tertiary = m(36, 72), onTertiary = m(98, 14), tertiaryContainer = m(86, 28), onTertiaryContainer = m(14, 90),
                error = errP.tone(if (dark) 80 else 40), onError = errP.tone(if (dark) 20 else 100), errorContainer = errP.tone(if (dark) 30 else 90),
                surface = m(98, 5), surfaceDim = m(88, 5), surfaceBright = m(98, 22),
                surfaceContainerLowest = m(100, 3), surfaceContainerLow = m(96, 9), surfaceContainer = m(93, 12),
                surfaceContainerHigh = m(90, 16), surfaceContainerHighest = m(87, 21),
                onSurface = m(8, 94), onSurfaceVariant = m(32, 76), outline = m(50, 56), outlineVariant = m(80, 26),
                inverseSurface = m(16, 92), inverseOnSurface = m(96, 12)
            )
        }

        const val NOTHING_RED = 0xFFD71921.toInt()
        const val NOTHING_RED_BRIGHT = 0xFFD71921.toInt()
        const val NOTHING_RED_FG_DARK = 0xFFFF4438.toInt()
        const val NOTHING_RED_FG_LIGHT = 0xFFC2141C.toInt()

        /**
         * Nothing OS / vibe-nothing-ui-design "Everything" scheme:
         * Pure OLED black (#000000) / warm industrial paper (#F2F2F2) canvas, crisp modular cards (#0E0E0E / #FFFFFF),
         * strict black<->white inversion on active controls, and scarce signal-red (#D71921) for genuine live/alert signals only.
         * Completely ignores user/artwork accent seeds.
         */
        fun everything(dark: Boolean): Scheme {
            val redP = TonalPalette(16.0, 82.0)
            val mono = TonalPalette(0.0, 0.0)
            return Scheme(
                seed = 0xFF000000.toInt(), dark = dark, hue = 0.0,
                primaryP = mono, secondaryP = mono, tertiaryP = mono,
                neutralP = mono, neutralVariantP = mono, errorP = redP,
                primary = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(),
                onPrimary = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
                primaryContainer = if (dark) 0xFF171717.toInt() else 0xFFEDEDED.toInt(),
                onPrimaryContainer = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(),
                inversePrimary = if (dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt(),
                primaryFixedDim = 0xFFCCCCCC.toInt(),
                secondary = if (dark) 0xFFEDEDED.toInt() else 0xFF1C1C1C.toInt(),
                onSecondary = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
                secondaryContainer = if (dark) 0xFF171717.toInt() else 0xFFEDEDED.toInt(),
                onSecondaryContainer = if (dark) 0xFFEDEDED.toInt() else 0xFF1C1C1C.toInt(),
                tertiary = if (dark) 0xFF8C8C8C.toInt() else 0xFF585A5A.toInt(),
                onTertiary = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
                tertiaryContainer = if (dark) 0xFF1F1F1F.toInt() else 0xFFE5E5E5.toInt(),
                onTertiaryContainer = if (dark) 0xFFEDEDED.toInt() else 0xFF1C1C1C.toInt(),
                error = NOTHING_RED,
                onError = Color.WHITE,
                errorContainer = if (dark) 0xFF2A0D0F.toInt() else 0xFFFDE8E9.toInt(),
                // Exact monochrome neutral ladder: bg (#000 / #F2F2F2) -> card (#0E0E0E / #FFF) -> raised (#171717 / #EDEDED)
                surface = if (dark) 0xFF000000.toInt() else 0xFFF2F2F2.toInt(),
                surfaceDim = if (dark) 0xFF000000.toInt() else 0xFFE8E8E8.toInt(),
                surfaceBright = if (dark) 0xFF171717.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerLowest = if (dark) 0xFF070707.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerLow = if (dark) 0xFF0C0C0C.toInt() else 0xFFF7F7F7.toInt(),
                surfaceContainer = if (dark) 0xFF0E0E0E.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerHigh = if (dark) 0xFF171717.toInt() else 0xFFEDEDED.toInt(),
                surfaceContainerHighest = if (dark) 0xFF222222.toInt() else 0xFFE2E2E2.toInt(),
                onSurface = if (dark) 0xFFEDEDED.toInt() else 0xFF1C1C1C.toInt(),
                onSurfaceVariant = if (dark) 0xFF8C8C8C.toInt() else 0xFF585A5A.toInt(),
                outline = if (dark) 0xFF3A3A3A.toInt() else 0xFFCFCFCF.toInt(),
                outlineVariant = if (dark) 0xFF262626.toInt() else 0xFFE2E2E2.toInt(),
                inverseSurface = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(),
                inverseOnSurface = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
            )
        }

        /**
         * "Graphite" modern non-Material scheme (bridging Solid's calm clarity and Everything's modern industrial edge):
         *  - 100% achromatic neutral surfaces & cards (zero Material pastel tinting: #0A0A0A / #161616 dark, #F4F4F4 / #FFFFFF light)
         *  - Pure achromatic secondary containers (#222222 / #E8E8E8) so unselected chips/badges stay completely monochrome
         *  - Understated, muted/smoky accent colour (low chroma ~13..22) for a refined, restrained aesthetic.
         */
        fun graphite(seed: Int, dark: Boolean): Scheme {
            val lch = ColorMath.toLch(seed)
            val hue = lch[2]
            // Compress chroma strongly into a refined, understated mineral/mist register (渋い・淡い)
            val mutedChroma = (lch[1] * 0.24 + 9.0).coerceIn(12.0, 21.0)
            val primaryP = TonalPalette(hue, mutedChroma)
            val neutralP = TonalPalette(0.0, 0.0)
            val tertiaryP = TonalPalette((hue + 20.0) % 360.0, (mutedChroma * 0.78).coerceIn(10.0, 16.0))
            val errorP = TonalPalette(25.0, 62.0)

            val prim = if (dark) primaryP.tone(74) else primaryP.tone(42)
            val onPrim = if (ColorMath.toLch(prim)[0] > 66.0) 0xFF101012.toInt() else 0xFFFAFAFA.toInt()
            val cardBase = if (dark) 0xFF161616.toInt() else 0xFFFFFFFF.toInt()
            val primCont = ColorMath.blend(cardBase, prim, if (dark) 0.14f else 0.09f)
            val onPrimCont = if (dark) primaryP.tone(82) else primaryP.tone(36)
            val tert = if (dark) tertiaryP.tone(72) else tertiaryP.tone(44)
            val tertCont = ColorMath.blend(cardBase, tert, if (dark) 0.12f else 0.08f)
            val secCont = if (dark) 0xFF222222.toInt() else 0xFFE8E8E8.toInt()
            val onSurf = if (dark) 0xFFF2F2F2.toInt() else 0xFF141414.toInt()
            val onSurfVar = if (dark) 0xFF969696.toInt() else 0xFF6B6B6B.toInt()

            return Scheme(
                seed = seed, dark = dark, hue = hue,
                primaryP = primaryP, secondaryP = neutralP, tertiaryP = tertiaryP,
                neutralP = neutralP, neutralVariantP = neutralP, errorP = errorP,
                primary = prim,
                onPrimary = onPrim,
                primaryContainer = primCont,
                onPrimaryContainer = onPrimCont,
                inversePrimary = if (dark) primaryP.tone(44) else primaryP.tone(72),
                primaryFixedDim = primaryP.tone(70),
                secondary = onSurfVar,
                onSecondary = onPrim,
                secondaryContainer = secCont,
                onSecondaryContainer = onSurf,
                tertiary = tert,
                onTertiary = onPrim,
                tertiaryContainer = tertCont,
                onTertiaryContainer = if (dark) tertiaryP.tone(80) else tertiaryP.tone(38),
                error = if (dark) 0xFFE57373.toInt() else 0xFFC64747.toInt(),
                onError = Color.WHITE,
                errorContainer = if (dark) 0xFF2E181A.toInt() else 0xFFF7E7E7.toInt(),
                surface = if (dark) 0xFF0A0A0A.toInt() else 0xFFF4F4F4.toInt(),
                surfaceDim = if (dark) 0xFF0A0A0A.toInt() else 0xFFE8E8E8.toInt(),
                surfaceBright = if (dark) 0xFF1F1F1F.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerLowest = if (dark) 0xFF060606.toInt() else 0xFFFFFFFF.toInt(),
                surfaceContainerLow = if (dark) 0xFF101010.toInt() else 0xFFFAFAFA.toInt(),
                surfaceContainer = cardBase,
                surfaceContainerHigh = if (dark) 0xFF1F1F1F.toInt() else 0xFFECECEC.toInt(),
                surfaceContainerHighest = if (dark) 0xFF292929.toInt() else 0xFFE0E0E0.toInt(),
                onSurface = onSurf,
                onSurfaceVariant = onSurfVar,
                outline = if (dark) 0xFF545454.toInt() else 0xFF8E8E8E.toInt(),
                outlineVariant = if (dark) 0xFF2C2C2C.toInt() else 0xFFD8D8D8.toInt(),
                inverseSurface = if (dark) 0xFFF4F4F4.toInt() else 0xFF161616.toInt(),
                inverseOnSurface = if (dark) 0xFF0A0A0A.toInt() else 0xFFFFFFFF.toInt(),
            )
        }

        fun lerp(a: Scheme, b: Scheme, tRaw: Float): Scheme {
            val t = tRaw.coerceIn(0f, 1f)
            if (t <= 0.001f) return a
            if (t >= 0.999f) return b
            fun m(x: Int, y: Int) = ColorMath.blend(x, y, t)
            return Scheme(
                b.seed, b.dark, b.hue, b.primaryP, b.secondaryP, b.tertiaryP, b.neutralP, b.neutralVariantP, b.errorP,
                m(a.primary, b.primary), m(a.onPrimary, b.onPrimary), m(a.primaryContainer, b.primaryContainer), m(a.onPrimaryContainer, b.onPrimaryContainer),
                m(a.inversePrimary, b.inversePrimary), m(a.primaryFixedDim, b.primaryFixedDim),
                m(a.secondary, b.secondary), m(a.onSecondary, b.onSecondary), m(a.secondaryContainer, b.secondaryContainer), m(a.onSecondaryContainer, b.onSecondaryContainer),
                m(a.tertiary, b.tertiary), m(a.onTertiary, b.onTertiary), m(a.tertiaryContainer, b.tertiaryContainer), m(a.onTertiaryContainer, b.onTertiaryContainer),
                m(a.error, b.error), m(a.onError, b.onError), m(a.errorContainer, b.errorContainer),
                m(a.surface, b.surface), m(a.surfaceDim, b.surfaceDim), m(a.surfaceBright, b.surfaceBright),
                m(a.surfaceContainerLowest, b.surfaceContainerLowest), m(a.surfaceContainerLow, b.surfaceContainerLow), m(a.surfaceContainer, b.surfaceContainer),
                m(a.surfaceContainerHigh, b.surfaceContainerHigh), m(a.surfaceContainerHighest, b.surfaceContainerHighest),
                m(a.onSurface, b.onSurface), m(a.onSurfaceVariant, b.onSurfaceVariant), m(a.outline, b.outline), m(a.outlineVariant, b.outlineVariant),
                m(a.inverseSurface, b.inverseSurface), m(a.inverseOnSurface, b.inverseOnSurface)
            )
        }
    }
}
