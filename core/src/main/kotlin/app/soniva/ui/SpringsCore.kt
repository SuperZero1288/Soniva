package app.soniva.ui

import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.SonivaRuntime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** Spring specs: dynamically adapts between Material 3 Expressive liquid, Apple HIG Solid fluid, Graphite, and Nothing Everything springs. */
class SpringSpec(val stiffness: Float, val damping: Float)

object Motion {
    private val matSpatialFast = SpringSpec(300f, 0.90f)
    private val matSpatialDefault = SpringSpec(170f, 0.92f)
    private val matSpatialSlow = SpringSpec(105f, 0.95f)
    private val matEffectsFast = SpringSpec(900f, 1f)
    private val matEffectsDefault = SpringSpec(380f, 1f)
    private val matEffectsSlow = SpringSpec(170f, 1f)
    private val matLiquid = SpringSpec(140f, 0.88f)
    private val matLiquidSoft = SpringSpec(100f, 0.92f)

    // Apple HIG SwiftUI/UIKit fluid critically-damped springs for Solid app theme
    private val solSpatialFast = SpringSpec(410f, 1.0f)
    private val solSpatialDefault = SpringSpec(275f, 1.0f)
    private val solSpatialSlow = SpringSpec(170f, 1.0f)
    private val solEffectsFast = SpringSpec(1050f, 1f)
    private val solEffectsDefault = SpringSpec(480f, 1f)
    private val solEffectsSlow = SpringSpec(230f, 1f)
    private val solLiquid = SpringSpec(265f, 0.99f)
    private val solLiquidSoft = SpringSpec(190f, 1.0f)

    // Snappy modern critically-damped precision springs for Graphite
    private val grSpatialFast = SpringSpec(465f, 1.0f)
    private val grSpatialDefault = SpringSpec(320f, 1.0f)
    private val grSpatialSlow = SpringSpec(195f, 1.0f)
    private val grEffectsFast = SpringSpec(1150f, 1f)
    private val grEffectsDefault = SpringSpec(530f, 1f)
    private val grEffectsSlow = SpringSpec(255f, 1f)
    private val grLiquid = SpringSpec(295f, 0.99f)
    private val grLiquidSoft = SpringSpec(215f, 1.0f)

    // Mechanical critically-damped hardware springs for Everything (Nothing OS)
    private val evSpatialFast = SpringSpec(520f, 0.99f)
    private val evSpatialDefault = SpringSpec(360f, 1.0f)
    private val evSpatialSlow = SpringSpec(220f, 1.0f)
    private val evEffectsFast = SpringSpec(1250f, 1f)
    private val evEffectsDefault = SpringSpec(580f, 1f)
    private val evEffectsSlow = SpringSpec(280f, 1f)
    private val evLiquid = SpringSpec(320f, 0.99f)
    private val evLiquidSoft = SpringSpec(240f, 1.0f)

    val spatialFast: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evSpatialFast; AppTheme.GRAPHITE -> grSpatialFast; AppTheme.SOLID -> solSpatialFast; else -> matSpatialFast }
    val spatialDefault: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evSpatialDefault; AppTheme.GRAPHITE -> grSpatialDefault; AppTheme.SOLID -> solSpatialDefault; else -> matSpatialDefault }
    val spatialSlow: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evSpatialSlow; AppTheme.GRAPHITE -> grSpatialSlow; AppTheme.SOLID -> solSpatialSlow; else -> matSpatialSlow }
    val effectsFast: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evEffectsFast; AppTheme.GRAPHITE -> grEffectsFast; AppTheme.SOLID -> solEffectsFast; else -> matEffectsFast }
    val effectsDefault: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evEffectsDefault; AppTheme.GRAPHITE -> grEffectsDefault; AppTheme.SOLID -> solEffectsDefault; else -> matEffectsDefault }
    val effectsSlow: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evEffectsSlow; AppTheme.GRAPHITE -> grEffectsSlow; AppTheme.SOLID -> solEffectsSlow; else -> matEffectsSlow }
    val liquid: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evLiquid; AppTheme.GRAPHITE -> grLiquid; AppTheme.SOLID -> solLiquid; else -> matLiquid }
    val liquidSoft: SpringSpec get() = when (Prefs.appTheme) { AppTheme.EVERYTHING -> evLiquidSoft; AppTheme.GRAPHITE -> grLiquidSoft; AppTheme.SOLID -> solLiquidSoft; else -> matLiquidSoft }
}

/** Platform-neutral frame clock: Android plugs in Choreographer/Handler, Desktop uses 16ms UI scheduler. */
object Ticker {
    @Volatile var frameScheduler: ((() -> Unit) -> Unit)? = null

    private val defaultExec by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "soniva-ticker").apply { isDaemon = true } }
    }
    private val clients = ArrayList<(Float) -> Boolean>()
    private var last = 0L
    private var running = false

    fun add(c: (Float) -> Boolean) {
        if (!clients.contains(c)) clients.add(c)
        if (!running) {
            running = true
            last = SonivaRuntime.uptimeMs()
            schedule()
        }
    }

    fun remove(c: (Float) -> Boolean) { clients.remove(c) }

    private fun schedule() {
        val custom = frameScheduler
        if (custom != null) {
            custom { tick() }
        } else {
            defaultExec.schedule({ SonivaRuntime.ui { tick() } }, 16L, TimeUnit.MILLISECONDS)
        }
    }

    private fun tick() {
        val now = SonivaRuntime.uptimeMs()
        val dt = min((now - last).coerceAtLeast(1L), 48L) / 1000f
        last = now
        val snapshot = clients.toTypedArray()
        for (c in snapshot) if (!c(dt)) clients.remove(c)
        if (clients.isNotEmpty()) schedule() else running = false
    }
}

/**
 * Physically based damped spring (mass = 1). Used across Android and Desktop
 * to reproduce M3 Expressive / Solid / Graphite / Everything motion physics.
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

    /** Deterministic single step helper (also useful for unit tests without a frame clock). */
    fun stepDt(dt: Float): Boolean = advance(dt)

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

fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
