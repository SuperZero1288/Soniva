package app.soniva.ui

import android.annotation.TargetApi
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** Frame clock: Choreographer on API 16+, Handler fallback for Android 4.0. */
object Ticker {
    private val handler = Handler(Looper.getMainLooper())
    private val clients = ArrayList<(Float) -> Boolean>()
    private var last = 0L
    private var running = false
    private val handlerCb = Runnable { tick() }

    fun add(c: (Float) -> Boolean) {
        if (!clients.contains(c)) clients.add(c)
        if (!running) { running = true; last = SystemClock.uptimeMillis(); schedule() }
    }

    fun remove(c: (Float) -> Boolean) { clients.remove(c) }

    private fun schedule() {
        if (Build.VERSION.SDK_INT >= 16) Api16Choreo.post { tick() }
        else handler.postDelayed(handlerCb, 16)
    }

    private fun tick() {
        val now = SystemClock.uptimeMillis()
        val dt = min((now - last).coerceAtLeast(1L), 48L) / 1000f
        last = now
        val snapshot = clients.toTypedArray()
        for (c in snapshot) if (!c(dt)) clients.remove(c)
        if (clients.isNotEmpty()) schedule() else running = false
    }
}

@TargetApi(16)
private object Api16Choreo {
    fun post(run: () -> Unit) {
        Choreographer.getInstance().postFrameCallback { run() }
    }
}

/**
 * Physically based damped spring (mass = 1). Used for every motion in the app
 * to reproduce the M3 Expressive motion physics and the soft "liquid" feel.
 */
class Spring(initial: Float = 0f, var spec: SpringSpec = Motion.spatialDefault, val onUpdate: (Float) -> Unit) {
    var value = initial
        private set
    var velocity = 0f
    var target = initial
        private set
    private var endAction: (() -> Unit)? = null
    var isRunning = false
        private set
    var threshold = 0.001f

    private val step: (Float) -> Boolean = { dt -> advance(dt) }

    fun animateTo(t: Float, s: SpringSpec = spec, end: (() -> Unit)? = null): Spring {
        spec = s
        target = t
        endAction = end
        if (!isRunning) { isRunning = true; Ticker.add(step) }
        return this
    }

    fun snapTo(v: Float) {
        Ticker.remove(step)
        isRunning = false
        value = v; target = v; velocity = 0f
        onUpdate(v)
    }

    fun cancel() { Ticker.remove(step); isRunning = false }

    private fun advance(dt: Float): Boolean {
        val k = spec.stiffness
        val c = 2f * spec.damping * sqrt(k)
        var remaining = dt
        while (remaining > 0f) {
            val h = min(remaining, 0.004f)
            val a = -k * (value - target) - c * velocity
            velocity += a * h
            value += velocity * h
            remaining -= h
        }
        val scale = maxOf(1f, abs(target))
        if (abs(velocity) < threshold * 60f * scale && abs(value - target) < threshold * scale) {
            value = target; velocity = 0f
            onUpdate(value)
            isRunning = false
            val e = endAction; endAction = null
            e?.invoke()
            return isRunning
        }
        onUpdate(value)
        return true
    }
}

/** Convenience springs for common view properties. */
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

fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
