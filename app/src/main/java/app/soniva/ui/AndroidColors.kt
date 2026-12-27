package app.soniva.ui

import android.graphics.Bitmap

/** Android Bitmap helper delegating pixel scoring to pure-JVM [ColorMath.seedFromPixels]. */
fun ColorMath.seedFromBitmap(bmp: Bitmap?): Int? {
    if (bmp == null || bmp.isRecycled) return null
    val small = try { Bitmap.createScaledBitmap(bmp, 48, 48, true) } catch (_: Throwable) { return null }
    val px = IntArray(48 * 48)
    small.getPixels(px, 0, 48, 0, 0, 48, 48)
    if (small != bmp) small.recycle()
    return seedFromPixels(px)
}
