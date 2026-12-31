package app.soniva.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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

/** The shadow and the lensed image of the disk share a 512-unit coordinate system. */
internal class SupernovaArt {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val bounds = RectF()
    private val seal = outline(Shape.FLOWER)
    private val clover = outline(Shape.CLOVER)
    private val tile = outline(Shape.SQUIRCLE)

    private enum class Shape {
        FLOWER,
        CLOVER,
        SQUIRCLE;

        private fun reach(angle: Double): Double = when (this) {
            FLOWER -> 1.0 + 0.12 * cos(8 * angle)
            CLOVER -> 1.0 + 0.24 * cos(4 * angle)
            SQUIRCLE -> (abs(cos(angle)).pow(4.0) + abs(sin(angle)).pow(4.0)).pow(-0.25)
        }

        fun fill(out: FloatArray) {
            var farthest = 0.0
            for (i in out.indices) {
                val distance = reach(2 * PI * i / out.size)
                out[i] = distance.toFloat()
                farthest = max(farthest, distance)
            }
            for (i in out.indices) out[i] = (out[i] / farthest).toFloat()
        }
    }

    private fun outline(shape: Shape) = Path().apply {
        val radii = FloatArray(192)
        shape.fill(radii)
        for (i in radii.indices) {
            val angle = (2.0 * PI * i / radii.size).toFloat()
            val x = radii[i] * cos(angle)
            val y = radii[i] * sin(angle)
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    // Opposing, tapered streams wrap around the event horizon. Rotating one path through a
    // half turn keeps the visual centre anchored to the shadow, even under tilt.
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
    private val starsX = FloatArray(92) { cos(2.399963f * it) }
    private val starsY = FloatArray(starsX.size) { sin(2.399963f * it) }

    // One finished MotorBlock wordmark (Ben Branum), with both arcs baked into the artwork.
    // It shares the disk's centre, but never inherits its rotation or touch tilt.
    var lettering: Bitmap? = null
    private val labelPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val diskLight = LinearGradient(
        -205f, 65f, 106f, -106f, intArrayOf(GOLD, RED, PINK, CORAL),
        floatArrayOf(0f, .36f, .72f, 1f), Shader.TileMode.CLAMP,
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
        canvas: Canvas, w: Float, h: Float, age: Float, tilt: Float,
        compression: Float = 0f, travel: Float = 0f, novaAge: Float = -1f,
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
            // Expand from the very last white silhouette frame, without another flash.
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
            sky(canvas, w, h, side, age, tilt, compression, travel)
            val open = arrival(age - 0.19f)
            if (open > 0f) {
                val shake = side * compression * compression * 0.022f
                canvas.translate(
                    shake * (0.7f * sin(age * 71f) + 0.3f * sin(age * 103f)),
                    shake * (0.7f * cos(age * 79f) + 0.3f * sin(age * 93f)),
                )
                val unit = side / 512f * (1f - 0.14f * compression)
                canvas.scale(unit, unit)
                val spin = travel * 230f + intake * 132f
                sun(canvas, 157f * open, 38f * open + age * 4f + spin, WINE)
                val disk = arrival(age - 0.29f)
                if (disk > 0f) {
                    val orbit = canvas.save()
                    canvas.scale(disk, disk)
                    // Keep both stream tips clear of the fixed S and final zero at full tilt.
                    canvas.rotate(6f * tilt + 1.6f * sin(age * .85f) - 12f * (1f - disk))
                    drawDisk(canvas, age, spin)
                    canvas.restoreToCount(orbit)
                    val reveal = ramp(.46f, .82f, age) * (1f - ramp(0f, .76f, intake))
                    lettering?.takeIf { !it.isRecycled }?.let { bitmap ->
                        val extent = 224f * (.94f + .06f * reveal)
                        bounds.set(-extent, -extent, extent, extent)
                        labelPaint.alpha = (255f * reveal).roundToInt()
                        canvas.drawBitmap(bitmap, null, bounds, labelPaint)
                    }
                }
            }
        }
        canvas.restoreToCount(saved)
        if (novaAge >= 0f) nova(canvas, w, h, novaAge)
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

    /** Fold the white surface to a pill, then to a single dot. Each layer trails by two frames. */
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

    /** From a point to four leaves to a rounded tile. Leave the centre clear for Home. */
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

    /** A brief burst of trails settles into two layers drifting at different speeds. */
    private fun sky(
        canvas: Canvas, w: Float, h: Float, side: Float, age: Float, tilt: Float,
        compression: Float, travel: Float,
    ) {
        val fade = ramp(0.23f, 0.56f, age)
        if (fade == 0f) return
        val burst = SupernovaMotion.ease(0.2f, 1.22f, age, 0.2f, 0f)
        val radius = hypot(w, h) * 0.52f
        val inner = 0.34f * side
        for (i in starsX.indices) {
            val near = i % 4 == 0
            val d = (i * 0.17713f + age * (if (near) 0.026f else 0.011f) +
                travel * (if (near) 3.4f else 1.78f)) % 1f
            val r = (inner + (radius - inner) * d) * burst
            val opacity = fade * ramp(0f, 0.09f, d) * (1f - ramp(0.89f, 1f, d))
            val x = starsX[i]
            val y = starsY[i]
            val offset = tilt * side * (if (near) 0.08f else 0.025f)
            val size = side * (if (near) 0.004f else 0.0022f)
            val color = if (near) PEACH else STAR
            if (burst < 1f || compression > 0f) {
                val tail = r * (1f - (1f - burst) * 0.78f - compression * compression * 0.33f)
                stroke(color, 2f * size, opacity)
                canvas.drawLine(x * tail + offset, y * tail, x * r + offset, y * r, paint)
            } else {
                dot(canvas, x * r + offset, y * r, size, color, opacity)
            }
        }
    }

    private fun drawDisk(canvas: Canvas, age: Float, spin: Float) {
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
        dot(canvas, 0f, 0f, 96f * arrival(age - 0.38f), INK)
    }

    private fun arc(canvas: Canvas, r: Float, start: Float, length: Float, width: Float, color: Int) {
        bounds.set(-r, -r, r, r)
        stroke(color, width, 1f)
        canvas.drawArc(bounds, start % 360f, length, false, paint)
    }

    private fun sun(canvas: Canvas, radius: Float, angle: Float, color: Int, shape: Path = seal) {
        val saved = canvas.save()
        canvas.rotate(angle)
        canvas.scale(radius, radius)
        fill(color)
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
