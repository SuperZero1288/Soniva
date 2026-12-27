package app.soniva.ui

import android.annotation.TargetApi
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.View

/** Android Choreographer (API 16+) / Handler (API 14-15) frame hook installed into :core [Ticker]. */
object AndroidTicker {
    private val handler = Handler(Looper.getMainLooper())

    fun install() {
        Ticker.frameScheduler = { run ->
            if (Build.VERSION.SDK_INT >= 16) Api16Choreo.post(run)
            else handler.postDelayed(run, 16)
        }
    }
}

@TargetApi(16)
private object Api16Choreo {
    fun post(run: () -> Unit) {
        Choreographer.getInstance().postFrameCallback { run() }
    }
}

/** Convenience springs for common Android view properties. */
class ViewSprings(val v: View) {
    var baseScale: Float = 1f
        set(value) { field = value; val s = value * scale.value; v.scaleX = s; v.scaleY = s }
    val scale = Spring(1f, Motion.liquid) { val s = baseScale * it; v.scaleX = s; v.scaleY = s }
    val alpha = Spring(v.alpha, Motion.effectsDefault) { v.alpha = it.coerceIn(0f, 1f) }
    val tx = Spring(0f, Motion.spatialDefault) { v.translationX = it }
    val ty = Spring(0f, Motion.spatialDefault) { v.translationY = it }
}

val View.springs: ViewSprings
    get() {
        val existing = getTag(app.soniva.R.id.tag_springs) as? ViewSprings
        if (existing != null) return existing
        val s = ViewSprings(this)
        setTag(app.soniva.R.id.tag_springs, s)
        return s
    }
