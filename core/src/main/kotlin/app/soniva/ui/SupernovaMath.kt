package app.soniva.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure Kotlin physics, motion, and Home-return flight math for the SUPERNOVA Easter Egg.
 * Ported faithfully from F Launcher's BlackHoleEasterEggMath, BlackHoleMotion, and HomeReturnFlight
 * and adapted for left-edge inflows (Home jackets, mini-player controls, per-character texts).
 */
object SupernovaMath {

    const val FIRST_LIFT = 0.215f
    const val LAST_LIFT = 0.37f

    /** Spawn metadata for one body flying in from the left edge or ripping out of the live Mini-Player. */
    data class OrbitSeed(
        val id: Int,
        val spawnNormX: Float,
        val spawnNormY: Float,
        val widthPx: Float,
        val heightPx: Float,
        val detachCharge: Float,
        val orbitDirection: Float,
        val angularBoost: Float,
        val launchSpin: Float,
        val launchX: Float,
        val launchY: Float,
        val fromMiniPlayer: Boolean = false,
    )

    /** Input spawn descriptor: null [exactX]/[exactY] spawns off-left; non-null rips out of that exact screen point. */
    data class SpawnSpec(
        val widthPx: Float,
        val heightPx: Float,
        val exactX: Float? = null,
        val exactY: Float? = null,
        val fromMiniPlayer: Boolean = false,
    )

    /**
     * Builds left-edge entry trajectories for [bodySizes] (widthPx, heightPx pairs).
     */
    fun buildLeftOrbitSeeds(
        bodySizes: List<Pair<Float, Float>>,
        screenW: Float,
        screenH: Float,
        seed: Long = 1337L,
    ): List<OrbitSeed> = buildOrbitSeedsFromSpecs(
        bodySizes.map { (w, h) -> SpawnSpec(w, h) },
        screenW,
        screenH,
        seed,
    )

    /**
     * Builds combined F Launcher-style orbital seeds for both:
     * - Left-edge Home jackets & Home text glyphs (`fromMiniPlayer == false`, spawning off-left), and
     * - Exact-slot live Mini-Player items (`fromMiniPlayer == true`, ripping straight up out of the mini bar).
     */
    fun buildOrbitSeedsFromSpecs(
        specs: List<SpawnSpec>,
        screenW: Float,
        screenH: Float,
        seed: Long = 1337L,
    ): List<OrbitSeed> {
        val count = specs.size
        if (count == 0) return emptyList()
        val rng = Random(seed)
        val w = screenW.coerceAtLeast(1f)
        val h = screenH.coerceAtLeast(1f)
        val spinSign = if (rng.nextBoolean()) 1f else -1f
        val spins = List(count) { if (it % 2 == 0) spinSign else -spinSign }.shuffled(rng)
        val leftCount = specs.count { it.exactX == null }.coerceAtLeast(1)
        val ySlots = List(leftCount) { i ->
            val base = 0.10f + 0.72f * ((i + 0.5f) / leftCount)
            (base + (rng.nextFloat() - 0.5f) * (0.42f / max(leftCount, 4))).coerceIn(0.08f, 0.84f)
        }.shuffled(rng)
        var leftCursor = 0
        return specs.indices.shuffled(rng).mapIndexed { idx, id ->
            val spec = specs[id]
            val bw = spec.widthPx
            val bh = spec.heightPx
            val progress = idx.toFloat() / max(1, count - 1)
            val normArea = ((bw * bh) / (w * h)).coerceIn(0.001f, 0.16f)
            val inertia = 1f / (1f + 1.6f * normArea)
            val orbitDir = if (rng.nextFloat() < 0.42f) -1f else 1f
            val kick = (80f + 165f * rng.nextFloat()) * inertia
            if (spec.exactX != null && spec.exactY != null) {
                // Rip straight out of the Mini-Player (upward bias matching F Launcher's launch kick).
                val angle = rng.nextFloat() * (2f * PI.toFloat())
                OrbitSeed(
                    id = id,
                    spawnNormX = spec.exactX / w,
                    spawnNormY = spec.exactY / h,
                    widthPx = bw.coerceAtLeast(10f),
                    heightPx = bh.coerceAtLeast(10f),
                    detachCharge = FIRST_LIFT + progress * (LAST_LIFT - FIRST_LIFT),
                    orbitDirection = orbitDir,
                    angularBoost = 0.85f + rng.nextFloat() * 0.65f,
                    launchSpin = spins[idx] * (285f + 455f * rng.nextFloat()) * inertia,
                    launchX = cos(angle) * kick,
                    launchY = -abs(sin(angle)) * kick - 72f * inertia,
                    fromMiniPlayer = spec.fromMiniPlayer,
                )
            } else {
                val spawnY = ySlots[leftCursor++ % ySlots.size]
                val angle = (rng.nextFloat() - 0.5f) * (PI.toFloat() * 0.82f)
                OrbitSeed(
                    id = id,
                    spawnNormX = -(bw * 0.54f + (4f + 22f * rng.nextFloat())) / w,
                    spawnNormY = spawnY,
                    widthPx = bw.coerceAtLeast(12f),
                    heightPx = bh.coerceAtLeast(12f),
                    detachCharge = FIRST_LIFT + progress * (LAST_LIFT - FIRST_LIFT),
                    orbitDirection = orbitDir,
                    angularBoost = 0.85f + rng.nextFloat() * 0.65f,
                    launchSpin = spins[idx] * (285f + 455f * rng.nextFloat()) * inertia,
                    launchX = abs(cos(angle)) * kick + 45f * inertia,
                    launchY = sin(angle) * kick - 32f,
                    fromMiniPlayer = false,
                )
            }
        }
    }

    /** Live 2D orbital state of a flying jacket, mini-player control, or character glyph. */
    data class OrbitState(
        var x: Float,
        var y: Float,
        var angle: Float,
        var radius: Float,
        var rotationDeg: Float,
        var scale: Float,
        var alpha: Float,
        var absorbed: Boolean = false,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var spin: Float = 0f,
        var halfW: Float = 0f,
        var halfH: Float = 0f,
    ) {
        var axisX = 1f
        var axisY = 0f

        fun setFootprint(width: Float, height: Float) {
            halfW = width * 0.5f * scale
            halfH = height * 0.5f * scale
            val rad = rotationDeg * (PI.toFloat() / 180f)
            axisX = cos(rad)
            axisY = sin(rad)
        }

        fun extent(nx: Float, ny: Float): Float =
            abs(nx * axisX + ny * axisY) * halfW + abs(ny * axisX - nx * axisY) * halfH

        /**
         * Keeps rotating bodies inside the viewport once entered.
         * Set [clampLeft] = false while a left-edge body is still flying onto the screen.
         */
        fun confine(left: Float, top: Float, right: Float, bottom: Float, clampLeft: Boolean = true) {
            val w = extent(1f, 0f)
            val h = extent(0f, 1f)
            val fit = min(
                1f,
                min((right - left) / max(2f * w, 0.01f), (bottom - top) / max(2f * h, 0.01f)),
            ).coerceAtLeast(0f)
            halfW *= fit
            halfH *= fit
            scale *= fit
            val x0 = left + w * fit
            val y0 = top + h * fit
            val x1 = max(x0, right - w * fit)
            val y1 = max(y0, bottom - h * fit)
            if (clampLeft) {
                if ((x < x0 && vx < 0f) || (x > x1 && vx > 0f)) vx *= -0.54f
                x = x.coerceIn(x0, x1)
            } else {
                if (x > x1 && vx > 0f) vx *= -0.54f
                if (x > x1) x = x1
            }
            if ((y < y0 && vy < 0f) || (y > y1 && vy > 0f)) vy *= -0.54f
            y = y.coerceIn(y0, y1)
        }
    }

    /** Smoothstep ramp joining consecutive stages, including in reverse. */
    fun ramp(start: Float, end: Float, value: Float): Float {
        val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Units are pixels and seconds. The singularity exerts force, never position snapping. */
    fun stepOrbit(
        state: OrbitState,
        focusX: Float,
        focusY: Float,
        charge: Float,
        direction: Float,
        angularBoost: Float,
        dtSec: Float,
        density: Float = 1f,
        launchSpin: Float = 180f * direction,
    ) {
        if (state.absorbed || dtSec <= 0f) return
        val progress = ramp(FIRST_LIFT, 1f, charge)
        val windup = progress * (0.32f + 0.68f * progress)
        // Keep a legible ring of silhouettes during the whiteout before the last inward pull.
        val fall = ramp(0.805f, 0.995f, charge)
        val omega = (4.5f + 10.4f * windup) * angularBoost * direction
        val speedLimit = (430f + 700f * windup) * density
        val targetSpin = launchSpin * (1f + 0.5f * windup) +
            sign(launchSpin) * 320f * angularBoost * windup
        val damping = 7f + 17f * fall
        val stepCount = (dtSec.coerceAtMost(0.06f) * 120f).toInt().coerceAtLeast(1)
        val dt = dtSec.coerceAtMost(0.06f) / stepCount
        repeat(stepCount) {
            val x = state.x - focusX
            val y = state.y - focusY
            val distance = hypot(x, y).coerceAtLeast(0.1f)
            val drive = omega * min(1f, speedLimit / (distance * abs(omega)).coerceAtLeast(1f))
            val pull = drive * drive + 8f + 23f * windup + 430f * fall
            state.vx += (-x * pull - (state.vx + y * drive) * damping) * dt
            state.vy += (-y * pull - (state.vy - x * drive) * damping) * dt
            state.x += state.vx * dt
            state.y += state.vy * dt
            state.spin += (targetSpin - state.spin) * min(1f, 4f * dt)
            state.rotationDeg += state.spin * dt
        }
        state.radius = hypot(state.x - focusX, state.y - focusY)
        state.angle = atan2(state.y - focusY, state.x - focusX)
        val near = ramp(0f, 65f * density, state.radius)
        val size = (0.48f + near * 0.4f) * (1f - fall)
        state.scale += (size - state.scale) * (1f - exp(-(9f + 16f * fall) * dtSec))
        state.alpha = 1f - ramp(0.985f, 0.996f, charge)
        state.absorbed = state.alpha == 0f
    }

    /** Short-range spring repulsion before contact, followed by a mass-weighted OBB impact. */
    fun collide(
        a: OrbitState,
        b: OrbitState,
        gap: Float = 0f,
        dt: Float = 0f,
        contactScale: Float = 1f,
    ): Boolean {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val reach = (a.halfW + a.halfH + b.halfW + b.halfH) * contactScale + gap
        if (abs(dx) >= reach || abs(dy) >= reach || a.absorbed || b.absorbed) return false
        var overlap = Float.MAX_VALUE
        var nx = 0f
        var ny = 0f
        for (axis in 0..3) {
            val body = if (axis < 2) a else b
            val x = if (axis % 2 == 0) body.axisX else -body.axisY
            val y = if (axis % 2 == 0) body.axisY else body.axisX
            val distance = dx * x + dy * y
            val penetration = (a.extent(x, y) + b.extent(x, y)) * contactScale - abs(distance)
            if (penetration <= -gap) return false
            if (penetration < overlap) {
                overlap = penetration
                nx = if (distance < 0f) -x else x
                ny = if (distance < 0f) -y else y
            }
        }
        val massA = max(1f, a.halfW * a.halfH)
        val massB = max(1f, b.halfW * b.halfH)
        val shareA = massB / (massA + massB)
        val shareB = 1f - shareA
        if (gap > 0f) {
            val push = (gap + min(overlap, 0f)) * 360f * dt
            a.vx -= nx * push * shareA
            a.vy -= ny * push * shareA
            b.vx += nx * push * shareB
            b.vy += ny * push * shareB
            if (overlap <= 0f) return false
        }
        a.x -= nx * overlap * shareA
        a.y -= ny * overlap * shareA
        b.x += nx * overlap * shareB
        b.y += ny * overlap * shareB
        val vx = b.vx - a.vx
        val vy = b.vy - a.vy
        val closing = -(vx * nx + vy * ny)
        if (closing > 0f) {
            val normal = (1.18f + 0.5f * ramp(0f, 180f, closing)) * closing
            val tangent = ((vx * ny - vy * nx) * 0.22f).coerceIn(-normal * 0.24f, normal * 0.24f)
            val ix = normal * nx - tangent * ny
            val iy = normal * ny + tangent * nx
            a.vx -= ix * shareA
            a.vy -= iy * shareA
            b.vx += ix * shareB
            b.vy += iy * shareB
            a.spin = (a.spin - tangent * shareA * 32f / sqrt(massA)).coerceIn(-1600f, 1600f)
            b.spin = (b.spin - tangent * shareB * 32f / sqrt(massB)).coerceIn(-1600f, 1600f)
        }
        return true
    }
}

/** Reversible hold, in seconds. The supernova is the point of commitment. */
class SupernovaMotion {
    var charge = 0f
        private set
    var returning = false
        private set
    var age = 0f
        private set
    var tilt = 0f
        private set
    private var targetTilt = 0f
    private var tiltSpeed = 0f
    var tiltY = 0f
        private set
    private var targetTiltY = 0f
    private var tiltYSpeed = 0f
    var elapsed = 0f
        private set
    var pressingCore = false
        private set
    var compression = 0f
        private set
    var travel = 0f
        private set
    var novaAge = -1f
        private set
    val exploding get() = novaAge >= 0f
    val empty get() = novaAge >= NOVA_END && novaAge < BANG
    val homeProgress get() = ((novaAge - BANG) / (HOME_END - BANG)).coerceIn(0f, 1f)
    val born get() = charge >= 1f
    val finished get() = returning && charge <= 0f
    private var releasedAt = 0f
    private var releaseTime = 0f

    val tremor
        get() = (SupernovaMath.ramp(0f, 0.11f, charge) + 3.8f * SupernovaMath.ramp(0.17f, 0.40f, charge)) *
            (1f - SupernovaMath.ramp(0.54f, 0.755f, charge))
    val dim get() = SupernovaMath.ramp(0.12f, 0.37f, charge)
    val logoToCenter get() = SupernovaMath.ramp(0.08f, 0.50f, charge)
    val converge get() = SupernovaMath.ramp(0.61f, 0.90f, charge)
    val whiteout get() = SupernovaMath.ramp(0.735f, 0.865f, charge)
    val silhouette get() = SupernovaMath.ramp(0.755f, 0.855f, charge)
    val tremble get() = SupernovaMath.ramp(0.21f, 0.82f, charge) * (1f - SupernovaMath.ramp(0.93f, 0.998f, charge))
    val exposure get() = 0.024f * SupernovaMath.ramp(0.28f, 0.88f, charge) * (1f - SupernovaMath.ramp(0f, 0.11f, releaseTime))

    fun advance(dt: Float) {
        elapsed += dt
        when {
            born -> {
                age += dt
                tiltSpeed += ((targetTilt - tilt) * 175f - 19f * tiltSpeed) * dt
                tilt += tiltSpeed * dt
                tiltYSpeed += ((targetTiltY - tiltY) * 175f - 19f * tiltYSpeed) * dt
                tiltY += tiltYSpeed * dt
                if (exploding) {
                    novaAge += dt
                } else {
                    val rate = if (pressingCore) 1f / CORE_HOLD_SECONDS else -2.1f
                    compression = (compression + rate * dt).coerceIn(0f, 1f)
                    if (compression >= 1f) {
                        novaAge = 0f
                        pressingCore = false
                    }
                }
                travel += dt * compression * compression * (1f - SupernovaMath.ramp(0f, IGNITION, novaAge))
            }
            returning -> {
                releaseTime += dt
                val t = (releaseTime / (0.24f + 1.48f * releasedAt)).coerceIn(0f, 1f)
                val carry = min(0.999f - releasedAt, releasedAt * 0.22f).coerceAtLeast(0f)
                charge = releasedAt * (1f - SupernovaMath.ramp(0f, 1f, t)) + carry * t * (1f - t) * (1f - t)
            }
            else -> charge = (charge + dt / HOLD_SECONDS).coerceAtMost(1f)
        }
    }

    fun steer(horizontalFraction: Float, verticalFraction: Float = 0.5f) {
        if (born && !exploding) {
            targetTilt = horizontalFraction.coerceIn(0f, 1f) - 0.5f
            targetTiltY = verticalFraction.coerceIn(0f, 1f) - 0.5f
        }
    }

    /** Only a new long press after the reveal may start the supernova explosion. */
    fun pressCore() {
        if (born && !exploding) {
            targetTilt = 0f
            targetTiltY = 0f
            pressingCore = true
        }
    }

    fun release() {
        pressingCore = false
        targetTilt = 0f
        targetTiltY = 0f
        if (returning || born) return
        returning = true
        releasedAt = charge
    }

    /** All bodies return smoothly off the left edge on early release, last launched returning first. */
    fun returnFraction(detach: Float): Float {
        val end = detach - 0.075f
        return ((releasedAt - charge) / (releasedAt - end)).coerceIn(0f, 1f)
    }

    /** One flying item entering from the left edge and orbiting into the singularity. */
    class Item(val seed: SupernovaMath.OrbitSeed) {
        val state = SupernovaMath.OrbitState(0f, 0f, 0f, 0f, 0f, 1f, 1f)
        private var release: SupernovaMath.OrbitState? = null
        var detached = false
            private set
        var entered = false
            private set
        var jitterX = 0f
            private set
        var jitterY = 0f
            private set

        fun edgeSpeed(): Float = with(state) {
            val spinSpeed = abs(spin) * (PI.toFloat() / 180f) * hypot(halfW, halfH)
            hypot(vx, vy) + spinSpeed
        }

        fun shake(motion: SupernovaMotion, amplitude: Float) {
            val phase = seed.id * 2.4f
            val t = motion.elapsed * (74f + seed.angularBoost * 14f)
            val strength = amplitude * SupernovaMath.ramp(seed.detachCharge, seed.detachCharge + 0.07f, motion.charge)
            jitterX = strength * (0.74f * sin(t + phase) + 0.26f * cos(t * 1.35f - phase))
            jitterY = strength * (0.68f * cos(t * 0.91f + phase) - 0.32f * sin(t * 1.22f + phase))
        }

        fun step(
            motion: SupernovaMotion,
            spawnX: Float,
            spawnY: Float,
            focusX: Float,
            focusY: Float,
            dt: Float,
            density: Float,
        ) {
            if (motion.returning) {
                if (!detached) return
                val from = release ?: state.copy().also { release = it }
                val u = motion.returnFraction(seed.detachCharge)
                val t = u * (2f - u)
                val drift = (1f - exp(-motion.releaseTime * 14f)) * (1f - t) * 0.072f
                val curve = seed.orbitDirection * t * (1f - t) * 0.66f
                state.x = from.x + (spawnX - from.x) * t + from.vx * drift - (spawnY - from.y) * curve
                state.y = from.y + (spawnY - from.y) * t + from.vy * drift + (spawnX - from.x) * curve
                val angle = (from.rotationDeg % 360f + 540f) % 360f - 180f
                state.rotationDeg = angle * (1f - t) + from.spin * drift
                state.scale = from.scale + (1f - from.scale) * t
                state.alpha = if (seed.fromMiniPlayer) from.alpha + (1f - from.alpha) * t else from.alpha * (1f - t)
                state.absorbed = false
                if (u >= 1f) {
                    detached = false
                    entered = seed.fromMiniPlayer
                }
                return
            }
            if (!detached) {
                if (motion.charge < seed.detachCharge) return
                detached = true
                entered = seed.fromMiniPlayer
                state.x = spawnX
                state.y = spawnY
                state.vx = seed.launchX * density
                state.vy = seed.launchY * density
                state.spin = seed.launchSpin
                state.scale = 1f
                state.alpha = 1f
                return
            }
            SupernovaMath.stepOrbit(
                state,
                focusX,
                focusY,
                motion.charge,
                seed.orbitDirection,
                seed.angularBoost,
                dt,
                density,
                launchSpin = seed.launchSpin,
            )
        }

        fun markEnteredIfInside(leftBound: Float) {
            if (!entered && state.x >= leftBound + state.extent(1f, 0f)) {
                entered = true
            }
        }
    }

    companion object {
        const val HOLD_SECONDS = 4.6f
        const val CORE_HOLD_SECONDS = 2.35f
        const val IGNITION = 0.21f
        const val WHITE_FRAME = 0.78f
        const val COLLAPSE = 0.84f
        const val LINE = 1.07f
        const val PIN = 1.29f
        const val NOVA_END = 1.43f
        const val BANG = 1.62f
        const val HOME_END = BANG + 2.05f

        fun coreExpansion(age: Float): Float {
            val t = ((age - IGNITION) / (WHITE_FRAME - IGNITION)).coerceIn(0f, 1f)
            return t * (0.24f + 0.76f * t)
        }

        fun foldToBar(time: Float): Float = ease(COLLAPSE, LINE, time, 0.32f, 0.12f)
        fun foldToDot(time: Float): Float = ease(LINE + 0.02f, PIN, time, 0.34f, 0.16f)

        fun dotScale(time: Float): Float {
            val pop = PIN + 0.04f
            return (1f + 0.08f * SupernovaMath.ramp(PIN, pop, time)) *
                (1f - ease(pop, NOVA_END, time, 0.42f, 0.25f))
        }

        /** Unit step of a damped spring, sampled in seconds so all refresh rates share the same arc. */
        fun arrival(seconds: Float): Float {
            if (seconds <= 0f) return 0f
            if (seconds >= 1.25f) return 1f
            val phase = 10f * seconds
            return 1f - exp(-7.8f * seconds) * (cos(phase) + 0.78f * sin(phase))
        }

        /** Cubic bezier with horizontal end tangents for stages that start and stop on screen. */
        fun ease(start: Float, end: Float, progress: Float, x1: Float = 0.42f, x2: Float = 0.26f): Float {
            val x = ((progress - start) / (end - start)).coerceIn(0f, 1f)
            if (x == 0f || x == 1f) return x
            var t = x
            repeat(6) {
                val s = 1f - t
                val error = 3f * s * s * t * x1 + 3f * s * t * t * x2 + t * t * t - x
                val derivative = 3f * (s * s * x1 + 2f * s * t * (x2 - x1) + t * t * (1f - x2))
                if (abs(derivative) > 0.0001f) t = (t - error / derivative).coerceIn(0f, 1f)
            }
            return t * t * (3f - 2f * t)
        }
    }
}

/**
 * One fragment of Home returning after the Big Bang. Positions are window fractions.
 * Deterministic for any instant in [0, 1].
 */
class HomeReturnFlight(
    private val targetX: Float,
    private val targetY: Float,
    index: Int,
    paper: Boolean,
) {
    private val random = Random(index * 137 + if (paper) 3 else 59)
    private val phase = random.nextFloat()
    private val angle = index * (PI * (3.0 - sqrt(5.0))) + phase * .54
    private val reach = if (paper) .40f + random.nextFloat() * .22f else .28f + random.nextFloat() * .20f
    private val dx = cos(angle).toFloat() * reach
    private val dy = sin(angle).toFloat() * reach
    private val spin = (if (paper) 44f else 66f) * (if (index % 2 == 0) 1f else -1f)
    private val delay = if (paper) .105f + phase * .06f else .165f + phase * .11f
    private val peak = delay + if (paper) .21f else .24f
    private val land = if (paper) .55f + phase * .12f else .725f + phase * .245f
    private val flightSize = if (paper) .54f else .48f + random.nextFloat() * .28f

    var x = .5f
        private set
    var y = .5f
        private set
    var size = 0f
        private set
    var rotation = 0f
        private set
    var settled = 0f
        private set

    fun sample(time: Float) {
        if (time >= land) {
            x = targetX
            y = targetY
            size = 1f
            rotation = 0f
            settled = 1f
            return
        }
        val out = ((time - delay) / (peak - delay)).coerceIn(0f, 1f)
        val radius = out * (2f - out)
        val turn = SupernovaMath.ramp(delay, land, time)
        val attraction = SupernovaMotion.ease(peak - .04f, land, time, .34f, .21f)
        val arc = (turn - .36f) * spin * .019f
        val c = cos(arc)
        val s = sin(arc)
        val px = .5f + (dx * c - dy * s) * radius
        val py = .5f + (dx * s + dy * c) * radius
        val tail = SupernovaMath.ramp(.89f, 1f, attraction)
        val pull = attraction + (1f - tail) * tail * .28f
        x = px + (targetX - px) * pull
        y = py + (targetY - py) * pull
        rotation = spin * radius * (1f - pull)
        size = flightSize * radius + (1f - flightSize) * pull
        settled = attraction
    }

    companion object {
        const val PAPER_JOINED = .68f
        const val BARS_RETURN = .82f
    }
}
