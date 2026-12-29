package app.soniva.ui

import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import app.soniva.ui.SupernovaMath.ramp
import app.soniva.ui.SupernovaMotion.Companion.arrival
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin 3D perspective camera & projection math for placing the existing 2D Supernova layers
 * and starfield cleanly into a unified 3D coordinate space (JVM unit-testable, zero per-frame allocations).
 */
object SupernovaSpace3D {
    /** Matches android.graphics.Camera.setLocation(0f, 0f, -CAMERA_Z_UNITS) where 1 Camera unit = 72 px/units. */
    const val CAMERA_Z_UNITS = 22f
    const val CAM_DIST = CAMERA_Z_UNITS * 72f // 1584f in 512-unit artwork space
    const val NEAR_CLIP = 140f

    data class CameraPose(
        val yawDeg: Float,
        val pitchDeg: Float,
        val cosY: Float,
        val sinY: Float,
        val cosP: Float,
        val sinP: Float,
    )

    fun pose(tiltX: Float, tiltY: Float, age: Float, animated: Boolean = true): CameraPose {
        val driftYaw = if (animated) 4.8f * sin(age * 0.44f) else 0f
        val driftPitch = if (animated) 3.6f * cos(age * 0.32f) else 0f
        val yawDeg = (tiltX.coerceIn(-0.6f, 0.6f) * 28f + driftYaw).coerceIn(-22f, 22f)
        val pitchDeg = (-tiltY.coerceIn(-0.6f, 0.6f) * 24f + driftPitch).coerceIn(-18f, 18f)
        val yRad = yawDeg * (PI.toFloat() / 180f)
        val pRad = pitchDeg * (PI.toFloat() / 180f)
        return CameraPose(
            yawDeg = yawDeg,
            pitchDeg = pitchDeg,
            cosY = cos(yRad),
            sinY = sin(yRad),
            cosP = cos(pRad),
            sinP = sin(pRad),
        )
    }

    /**
     * Projects world point (wx, wy, wz) into 2D screen coordinates matching Android Camera's
     * rotateX(pitchDeg) -> rotateY(yawDeg) -> translate(0, 0, wz) convention (+Z = deeper into screen).
     * Writes [sx, sy, depth, scale, zView] into [out] and returns true if in front of [NEAR_CLIP].
     */
    fun project(
        wx: Float,
        wy: Float,
        wz: Float,
        pose: CameraPose,
        out: FloatArray,
        camDist: Float = CAM_DIST,
    ): Boolean {
        val x1 = wx * pose.cosY + wz * pose.sinY
        val z1 = -wx * pose.sinY + wz * pose.cosY
        val y2 = wy * pose.cosP + z1 * pose.sinP
        val z2 = -wy * pose.sinP + z1 * pose.cosP
        val depth = camDist + z2
        if (depth <= NEAR_CLIP) {
            out[0] = 0f; out[1] = 0f; out[2] = depth; out[3] = 0f; out[4] = z2
            return false
        }
        val scale = camDist / depth
        out[0] = x1 * scale
        out[1] = y2 * scale
        out[2] = depth
        out[3] = scale
        out[4] = z2
        return true
    }
}

/**
 * Material 3 Expressive SUPERNOVA Black Hole renderer preserving the exact 2D artwork & palette
 * dropped directly into a unified 3D perspective space (depth-layered 2D M3E backdrop planes,
 * volumetric 3D starfield with back/front depth separation, and 2-axis 3D camera orbit).
 */
internal class SupernovaArt {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val bounds = RectF()
    private val camera = Camera()
    private val planeMatrix = Matrix()
    private val projCur = FloatArray(5)
    private val projPrev = FloatArray(5)

    private val seal = polarOutline { angle -> 1.0 + 0.12 * cos(8.0 * angle) } // ControlShape.FLOWER
    private val clover = polarOutline { angle -> 1.0 + 0.24 * cos(4.0 * angle) } // ControlShape.CLOVER
    private val tile = polarOutline { angle ->
        (abs(cos(angle)).pow(4.0) + abs(sin(angle)).pow(4.0)).pow(-0.25) // ControlShape.SQUIRCLE
    }

    private fun polarOutline(reach: (Double) -> Double): Path {
        val count = 192
        val radii = FloatArray(count)
        var farthest = 0.0
        for (i in 0 until count) {
            val d = reach(2.0 * PI * i / count)
            radii[i] = d.toFloat()
            farthest = max(farthest, d)
        }
        val path = Path()
        for (i in 0 until count) {
            val r = (radii[i] / farthest).toFloat()
            val angle = (2.0 * PI * i / count).toFloat()
            val x = r * cos(angle)
            val y = r * sin(angle)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    // Opposing tapered accretion streams wrapping around the event horizon (180-degree symmetric).
    private val stream = Path().apply {
        moveTo(-237f, 44f)
        cubicTo(-141f, 35f, -183f, -139f, -22f, -139f)
        cubicTo(55f, -139f, 113f, -93f, 126f, -23f)
        cubicTo(77f, -117f, -43f, -105f, -88f, -46f)
        cubicTo(-133f, 13f, -148f, 69f, -236f, 58f)
        quadTo(-247f, 51f, -237f, 44f)
        close()
    }
    private val filament = Path().apply {
        moveTo(-179f, 33f)
        cubicTo(-134f, 1f, -136f, -94f, -44f, -117f)
    }

    // 3D starfield distribution in 512-unit artwork space (golden-angle azimuth + multi-shell radius).
    private val starCount = 144
    private val starDirX = FloatArray(starCount) { cos(2.399963f * it) }
    private val starDirY = FloatArray(starCount) { sin(2.399963f * it) }
    private val starRadial = FloatArray(starCount) { i ->
        val frac = ((i * 0.618034f) % 1f)
        // Spread radially from outside the core halo out to deep corner space so wide & tall screens fill naturally.
        168f + frac * 540f
    }
    private val starPhase = FloatArray(starCount) { i -> (i * 0.17713f) % 1f }

    // Stationary arched MotorBlock wordmark (SUPERNOVA / 100,000,000) decoded asynchronously.
    var lettering: Bitmap? = null
    private val labelPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val diskLight = LinearGradient(
        -205f, 65f, 106f, -106f,
        intArrayOf(GOLD, RED, PINK, CORAL),
        floatArrayOf(0f, .36f, .72f, 1f),
        Shader.TileMode.CLAMP,
    )

    fun drawCore(canvas: Canvas, x: Float, y: Float, side: Float, charge: Float) {
        val progress = ramp(0.54f, 0.80f, charge)
        if (progress == 0f) return
        val saved = canvas.save()
        canvas.translate(x, y)
        val radius = side * 0.069f * progress
        sun(canvas, radius, 240f * progress, CORAL)
        dot(canvas, 0f, 0f, radius * 0.70f, INK)
        canvas.restoreToCount(saved)
    }

    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        age: Float,
        tilt: Float,
        compression: Float = 0f,
        travel: Float = 0f,
        novaAge: Float = -1f,
        tiltY: Float = 0f,
        animated: Boolean = true,
    ) {
        val side = min(w, h)
        if (side <= 0f) return
        if (novaAge >= SupernovaMotion.WHITE_FRAME) {
            finale(canvas, w, h, novaAge)
            return
        }
        val saved = canvas.save()
        canvas.translate(w / 2f, h / 2f)
        if (age < 0.94f) {
            val edge = hypot(w, h) * 0.51f
            dot(canvas, 0f, 0f, edge, WHITE)
            wave(canvas, edge, age, PEACH)
            wave(canvas, edge, age - 0.09f, CORAL)
            wave(canvas, edge, age - 0.17f, SPACE)
        }
        val intake = ramp(0f, SupernovaMotion.IGNITION, novaAge)
        if (intake < 1f) {
            val scale = 1f - intake
            canvas.scale(scale, scale)
            val pose = SupernovaSpace3D.pose(tilt, tiltY, age, animated)
            val unit = side / 512f * (1f - 0.14f * compression)
            val open = arrival(age - 0.19f)
            val spin = travel * 230f + intake * 132f

            // Enter normalized 512-unit 3D space so Camera perspective & starfield share one exact projection.
            val spaceSave = canvas.save()
            canvas.scale(unit, unit)
            val maxExtentUnits = hypot(w, h) * 0.54f / unit.coerceAtLeast(0.01f)

            // 1) Far 3D starfield behind the black hole & depth planes (zView >= 0)
            sky3D(canvas, pose, maxExtentUnits, age, compression, travel, foreground = false)

            if (open > 0f) {
                val shake = 512f * compression * compression * 0.022f
                canvas.translate(
                    shake * (0.7f * sin(age * 71f) + 0.3f * sin(age * 103f)),
                    shake * (0.7f * cos(age * 79f) + 0.3f * sin(age * 93f)),
                )

                // 2) Existing 2D M3E backdrop motifs projected onto deep Z planes behind the singularity
                drawDeepBackdrop3D(canvas, pose, open, age, spin)

                // 3) Primary 2D WINE 8-petal flower placed on its own Z plane behind the disk
                withPlane3D(canvas, pose, zPlane = 58f) {
                    sun(canvas, 157f * open, 38f * open + age * 4f + spin, WINE)
                }

                // 4) Main 2D accretion disk (ROSE / stream / filament / PINK / PEACH / arcs) tilted in 3D space
                val disk = arrival(age - 0.29f)
                if (disk > 0f) {
                    withPlane3D(canvas, pose, zPlane = 0f) {
                        val orbit = canvas.save()
                        canvas.scale(disk, disk)
                        canvas.rotate(6f * tilt + 1.6f * sin(age * .85f) - 12f * (1f - disk))
                        drawDiskOuter(canvas, age, spin)
                        canvas.restoreToCount(orbit)
                    }
                    // Spherical INK event horizon core stays crisp and round at the exact 3D origin (0, 0, 0)
                    dot(canvas, 0f, 0f, 96f * disk * arrival(age - 0.38f), INK)

                    // 5) Arched SUPERNOVA / 100,000,000 lettering floating cleanly on a near 3D plane
                    val reveal = ramp(.46f, .82f, age) * (1f - ramp(0f, .76f, intake))
                    lettering?.takeIf { !it.isRecycled }?.let { bitmap ->
                        withPlane3D(canvas, pose, zPlane = -40f) {
                            val extent = 224f * (.94f + .06f * reveal)
                            bounds.set(-extent, -extent, extent, extent)
                            labelPaint.alpha = (255f * reveal).roundToInt()
                            canvas.drawBitmap(bitmap, null, bounds, labelPaint)
                        }
                    }
                }
            }

            // 6) Near foreground 3D stars drifting past in front of the outer space field (zView < 0)
            sky3D(canvas, pose, maxExtentUnits, age, compression, travel, foreground = true)
            canvas.restoreToCount(spaceSave)
        }
        canvas.restoreToCount(saved)
        if (novaAge >= 0f) nova(canvas, w, h, novaAge)
    }

    /** Applies the unified 3D camera perspective transform for a 2D plane situated at depth [zPlane] (+Z = farther). */
    private inline fun withPlane3D(
        canvas: Canvas,
        pose: SupernovaSpace3D.CameraPose,
        zPlane: Float,
        block: () -> Unit,
    ) {
        camera.save()
        camera.setLocation(0f, 0f, -SupernovaSpace3D.CAMERA_Z_UNITS)
        camera.rotateX(pose.pitchDeg)
        camera.rotateY(pose.yawDeg)
        camera.translate(0f, 0f, zPlane)
        camera.getMatrix(planeMatrix)
        camera.restore()
        val saved = canvas.save()
        canvas.concat(planeMatrix)
        block()
        canvas.restoreToCount(saved)
    }

    /**
     * Drops the existing 2D M3E shapes (8-petal WINE flower, 4-leaf clover, and orbital rings/arcs)
     * into layered deep-Z planes so tilting & ambient drift reveal true 3D depth without altering the 2D art language.
     */
    private fun drawDeepBackdrop3D(
        canvas: Canvas,
        pose: SupernovaSpace3D.CameraPose,
        open: Float,
        age: Float,
        spin: Float,
    ) {
        val fade = ramp(0.22f, 0.58f, age) * open
        if (fade <= 0.005f) return

        // Far plane (z = +440): subtle oversized WINE flower silhouette + outer STAR orbit ring
        withPlane3D(canvas, pose, zPlane = 440f) {
            sun(canvas, 345f * open, -18f - age * 1.4f - spin * 0.25f, WINE, seal, opacity = 0.24f * fade)
            stroke(STAR, 2.2f, 0.14f * fade)
            canvas.drawCircle(0f, 0f, 330f * open, paint)
        }

        // Mid-far plane (z = +245): deeper WINE flower echo + opposing ROSE orbital arcs
        withPlane3D(canvas, pose, zPlane = 245f) {
            sun(canvas, 244f * open, 22f + age * 2.2f + spin * 0.45f, WINE, clover, opacity = 0.36f * fade)
            val a1 = age * 14f + spin * 0.55f
            arc(canvas, 266f * open, a1, 74f, 3.0f, ROSE, opacity = 0.28f * fade)
            arc(canvas, 266f * open, a1 + 180f, 56f, 3.0f, CORAL, opacity = 0.20f * fade)
        }

        // Near-back plane (z = +125): subtle ROSE orbit ring + delicate PEACH accent arcs bridging to the WINE core flower
        withPlane3D(canvas, pose, zPlane = 125f) {
            stroke(ROSE, 2.0f, 0.20f * fade)
            canvas.drawCircle(0f, 0f, 206f * open, paint)
            val a2 = -age * 22f - spin * 0.65f
            arc(canvas, 206f * open, a2, 46f, 3.2f, PEACH, opacity = 0.20f * fade)
            arc(canvas, 206f * open, a2 + 186f, 34f, 3.2f, CORAL, opacity = 0.22f * fade)
        }
    }

    /** Volumetric 3D perspective starfield using the exact existing STAR / PEACH palette and hyperspace streaks. */
    private fun sky3D(
        canvas: Canvas,
        pose: SupernovaSpace3D.CameraPose,
        maxExtentUnits: Float,
        age: Float,
        compression: Float,
        travel: Float,
        foreground: Boolean,
    ) {
        val fade = ramp(0.23f, 0.56f, age)
        if (fade == 0f) return
        val burst = SupernovaMotion.ease(0.2f, 1.22f, age, 0.2f, 0f)
        val zFar = 980f
        val zNear = -260f
        val zSpan = zFar - zNear
        val streakUnits = (1f - burst) * 260f + compression * compression * 220f
        val clipExtent = maxExtentUnits * 1.15f

        for (i in 0 until starCount) {
            val nearStar = i % 4 == 0
            val speed = if (nearStar) 0.030f else 0.014f
            val travelGain = if (nearStar) 3.4f else 1.78f
            val d = (starPhase[i] + age * speed + travel * travelGain) % 1f
            // Stars flow forward from deep +Z toward -Z (camera); d=0 is far, d=1 is closest.
            val wz = zFar - d * zSpan
            val r3d = starRadial[i] * (0.55f + 0.45f * burst)
            val wx = starDirX[i] * r3d
            val wy = starDirY[i] * r3d

            if (!SupernovaSpace3D.project(wx, wy, wz, pose, projCur)) continue
            val zView = projCur[4]
            val isFront = zView < 0f
            if (isFront != foreground) continue

            val sx = projCur[0]
            val sy = projCur[1]
            if (abs(sx) > clipExtent || abs(sy) > clipExtent) continue
            // Keep foreground stars cleanly outside the black event horizon sphere.
            if (foreground && hypot(sx, sy) < 124f) continue

            val persp = projCur[3]
            val opacity = fade * ramp(0f, 0.14f, d) * (1f - ramp(0.88f, 1f, d)) * (if (foreground) 0.92f else 1f)
            if (opacity <= 0.01f) continue

            val baseSize = if (nearStar) 2.15f else 1.25f
            val size = (baseSize * persp).coerceIn(0.65f, 4.6f)
            val color = if (nearStar || zView < 80f) PEACH else STAR

            if (streakUnits > 1.5f) {
                val prevZ = (wz + streakUnits * (if (nearStar) 1.15f else 0.85f)).coerceAtMost(zFar + 240f)
                if (SupernovaSpace3D.project(wx, wy, prevZ, pose, projPrev)) {
                    stroke(color, 1.85f * size, opacity)
                    canvas.drawLine(projPrev[0], projPrev[1], sx, sy, paint)
                } else {
                    dot(canvas, sx, sy, size, color, opacity)
                }
            } else {
                dot(canvas, sx, sy, size, color, opacity)
            }
        }
    }

    /** Each lobe of the disk's flower releases one rounded ray before the white core takes over. */
    private fun nova(canvas: Canvas, w: Float, h: Float, age: Float) {
        val saved = canvas.save()
        canvas.translate(w * 0.5f, h * 0.5f)
        val t = (age - SupernovaMotion.IGNITION) / (SupernovaMotion.WHITE_FRAME - SupernovaMotion.IGNITION)
        val radius = hypot(w, h) * 0.52f
        val seed = min(w, h) * 0.05f * ramp(0.06f, SupernovaMotion.IGNITION, age)
        val core = seed + (radius - seed) * SupernovaMotion.coreExpansion(age)
        if (t > 0f) {
            val open = SupernovaMotion.ease(0f, 0.62f, t, 0.25f, 0.18f)
            val front = radius * (0.32f * open + 0.68f * t)
            val release = SupernovaMotion.ease(0.1f, 0.56f, t)
            canvas.rotate(-18f + 30f * open)
            if (release < 1f) {
                val base = front * (1.19f + 0.35f * release)
                val tip = base + front * 0.4f * (1f - release)
                val thickness = front * 0.18f * (1f - release)
                repeat(8) {
                    stroke(RED, thickness, 1f)
                    canvas.drawLine(base, 0f, tip, 0f, paint)
                    canvas.rotate(22.5f)
                    dot(canvas, front * (0.96f + 0.42f * release), 0f, thickness * 0.44f, PEACH)
                    canvas.rotate(22.5f)
                }
            }
            sun(canvas, front, 0f, RED)
            val inner = front * 0.74f * SupernovaMotion.ease(0.06f, 0.39f, t)
            if (inner > core) dot(canvas, 0f, 0f, inner, CORAL)
        }
        dot(canvas, 0f, 0f, core, WHITE)
        canvas.restoreToCount(saved)
    }

    /** Fold the white surface to a pill, then to a single dot with 2 chromatic phosphor trails. */
    private fun finale(canvas: Canvas, w: Float, h: Float, age: Float) {
        canvas.drawColor(Color.BLACK)
        val saved = canvas.save()
        canvas.translate(w * 0.5f, h * 0.5f)
        val pin = (min(w, h) * 0.0025f).coerceAtLeast(1f)
        if (age < SupernovaMotion.NOVA_END) {
            val radius = min(w, h) * .021f
            val delay = .032f * (1f - SupernovaMotion.foldToDot(age))
            fold(canvas, w, h, radius, age - delay * 2f, PINK)
            fold(canvas, w, h, radius, age - delay, CORAL)
            fold(canvas, w, h, radius, age, WHITE)
        } else if (age >= SupernovaMotion.BANG) {
            val t = (age - SupernovaMotion.BANG) / (SupernovaMotion.HOME_END - SupernovaMotion.BANG)
            bigBang(canvas, hypot(w, h) * 0.52f, pin, t)
        }
        canvas.restoreToCount(saved)
    }

    private fun fold(canvas: Canvas, w: Float, h: Float, radius: Float, time: Float, color: Int) {
        val vertical = SupernovaMotion.foldToBar(time)
        val horizontal = SupernovaMotion.foldToDot(time)
        val pin = radius * SupernovaMotion.dotScale(time)
        val x = pin + (.5f * w - pin) * (1f - .24f * vertical) * (1f - horizontal)
        val y = pin + (.5f * h - pin) * (1f - vertical)
        val corner = min(x, y) * vertical
        bounds.set(-x, -y, x, y)
        fill(color)
        canvas.drawRoundRect(bounds, corner, corner, paint)
    }

    /** From a pinpoint -> 4-leaf clover -> rounded squircle, leaving center clear for Home. */
    private fun bigBang(canvas: Canvas, radius: Float, pin: Float, t: Float) {
        val bloom = SupernovaMotion.ease(0f, 0.52f, t, 0.28f, 0.21f)
        val unfold = SupernovaMotion.ease(0.06f, 0.63f, t, 0.30f, 0.23f)
        val settle = SupernovaMotion.ease(0.14f, 0.76f, t, 0.32f, 0.25f)
        if (settle < 1f) {
            if (unfold < 0.93f) {
                sun(canvas, pin + radius * 1.55f * bloom, -26f * (1f - bloom), RED, clover)
            }
            if (unfold > 0f) {
                sun(canvas, radius * 1.32f * unfold, 23f * (1f - unfold), CORAL, tile)
            }
        }
        if (settle > 0f) sun(canvas, radius * 1.32f * settle, 0f, SPACE, tile)
        dot(canvas, 0f, 0f, (pin + radius * bloom * 0.24f) * (1f - ramp(0.10f, 0.23f, t)), PEACH)
    }

    private fun wave(canvas: Canvas, radius: Float, time: Float, color: Int) {
        if (time > 0f) dot(canvas, 0f, 0f, radius * SupernovaMotion.ease(0f, 0.74f, time, 0.32f, 0.15f), color)
    }

    private fun drawDiskOuter(canvas: Canvas, age: Float, spin: Float) {
        dot(canvas, 0f, 0f, 143f, ROSE)
        for (half in 0..1) {
            fill(PINK)
            paint.shader = diskLight
            canvas.drawPath(stream, paint)
            paint.shader = null
            stroke(if (half == 0) GOLD else PEACH, 6f, 1f)
            canvas.drawPath(filament, paint)
            canvas.rotate(180f)
        }
        dot(canvas, 0f, 0f, 109f, PINK)
        dot(canvas, 0f, 0f, 103f, PEACH)
        val angle = age * 42f + spin
        arc(canvas, 110f, angle, 82f, 9f, CORAL)
        arc(canvas, 110f, angle + 174f, 44f, 9f, PEACH)
    }

    private fun arc(
        canvas: Canvas,
        r: Float,
        start: Float,
        length: Float,
        width: Float,
        color: Int,
        opacity: Float = 1f,
    ) {
        bounds.set(-r, -r, r, r)
        stroke(color, width, opacity)
        canvas.drawArc(bounds, start % 360f, length, false, paint)
    }

    private fun sun(
        canvas: Canvas,
        radius: Float,
        angle: Float,
        color: Int,
        shape: Path = seal,
        opacity: Float = 1f,
    ) {
        val saved = canvas.save()
        canvas.rotate(angle)
        canvas.scale(radius, radius)
        fill(color, opacity)
        canvas.drawPath(shape, paint)
        canvas.restoreToCount(saved)
    }

    private fun dot(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, opacity: Float = 1f) {
        if (r <= 0f) return
        fill(color, opacity)
        canvas.drawCircle(x, y, r, paint)
    }

    private fun stroke(color: Int, width: Float, opacity: Float) {
        fill(color, opacity)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
    }

    private fun fill(color: Int, opacity: Float = 1f) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.alpha = (opacity * 255f).roundToInt().coerceIn(0, 255)
    }

    companion object {
        const val SPACE = 0xFF120B19.toInt()
        const val WINE = 0xFF530D3A.toInt()
        const val PEACH = 0xFFFFDFEE.toInt()
        const val CORAL = 0xFFFF80B1.toInt()
        private const val GOLD = 0xFFFFB820.toInt()
        private const val ROSE = 0xFFAE0639.toInt()
        private const val RED = 0xFFFF2642.toInt()
        private const val PINK = 0xFFFF007F.toInt()
        private const val STAR = 0xFFB08AA4.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val INK = 0xFF190312.toInt()
    }
}
