package app.soniva.ui

/** Pure ARGB IntArray Gaussian box blur & edge-fade math shared by Android Bitmap blur and Desktop BufferedImage blur. */
object BlurMath {
    fun shouldRenderOpaqueMaterial(materialAppWeight: Float, blurEnabled: Boolean, blurMix: Float, fadeEdge: Int = 0): Boolean =
        fadeEdge == 0 && materialAppWeight > 0.5f && !blurEnabled && blurMix <= 0.01f

    /** In-place premultiplied-alpha Gaussian box blur (zero dark halo around transparent edges). */
    fun blurPremultipliedPixels(px: IntArray, tmp: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3) {
        if (radius < 1 || w <= 1 || h <= 1) return
        val n = w * h
        for (i in 0 until n) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) {
                px[i] = 0
            } else if (a < 255) {
                val r = (((p shr 16) and 0xFF) * a + 127) / 255
                val g = (((p shr 8) and 0xFF) * a + 127) / 255
                val b = ((p and 0xFF) * a + 127) / 255
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        blurPixels(px, tmp, w, h, radius, passes)
        for (i in 0 until n) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) {
                px[i] = 0
            } else if (a < 255) {
                val half = a ushr 1
                val r = ((((p shr 16) and 0xFF) * 255 + half) / a).coerceIn(0, 255)
                val g = ((((p shr 8) and 0xFF) * 255 + half) / a).coerceIn(0, 255)
                val b = (((p and 0xFF) * 255 + half) / a).coerceIn(0, 255)
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** In-place 3-pass separable box blur approximating a Gaussian kernel. */
    fun blurPixels(px: IntArray, tmp: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3) {
        if (radius < 1 || w <= 1 || h <= 1) return
        repeat(passes) {
            boxH(px, tmp, w, h, radius)
            boxV(tmp, px, w, h, radius)
        }
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
                val pOut = src[row + (x - r).coerceIn(0, w - 1)]
                val pIn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                a += (pIn ushr 24) - (pOut ushr 24)
                rr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
                val pOut = src[(y - r).coerceIn(0, h - 1) * w + x]
                val pIn = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                a += (pIn ushr 24) - (pOut ushr 24)
                rr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    /** Alpha multiplier for edge-fade gradient (fadeTop=false: 1 at top -> 0 at bottom; fadeTop=true: 0 at top -> 1 at bottom). */
    fun edgeFadeFactor(y: Int, h: Int, fadeTop: Boolean = false): Float {
        if (h <= 1) return 1f
        val raw = (y.toFloat() / (h - 1)).coerceIn(0f, 1f)
        val t = if (fadeTop) 1f - raw else raw
        if (t <= 0.35f) return 1f
        val u = (t - 0.35f) / 0.65f
        return (1f - u) * (1f - u)
    }

    fun bottomFadeFactor(y: Int, h: Int): Float = edgeFadeFactor(y, h, false)

    fun applyEdgeFadePixels(px: IntArray, w: Int, h: Int, fadeTop: Boolean) {
        if (h <= 1) return
        for (y in 0 until h) {
            val fade = edgeFadeFactor(y, h, fadeTop)
            val row = y * w
            if (fade < 0.999f) {
                for (x in 0 until w) {
                    val p = px[row + x]
                    val a = ((p ushr 24) * fade).toInt()
                    px[row + x] = (a shl 24) or (p and 0x00FFFFFF)
                }
            }
        }
    }
}
