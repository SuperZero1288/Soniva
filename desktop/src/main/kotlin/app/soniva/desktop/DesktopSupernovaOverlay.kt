package app.soniva.desktop

import app.soniva.player.History
import app.soniva.player.Player
import app.soniva.ui.HomeReturnFlight
import app.soniva.ui.Ic
import app.soniva.ui.SupernovaMath
import app.soniva.ui.SupernovaMath.ramp
import app.soniva.ui.SupernovaMotion
import app.soniva.ui.SupernovaMotion.Companion.arrival
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.Timer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Shared Soniva scallop & play logo paths (108x108 space), identical to Android SonivaLogoPaths. */
object DesktopSonivaLogo {
    const val SCALLOP_PATH =
        "M54,30 C57.5,30 59,33.5 62,35 C65,36.5 69,35 71,38 C73,41 71,44.5 72,48 C73,51.5 77,53.5 77,57 C77,60.5 73,62 71.5,65 C70,68 71.5,72 68.5,74 C65.5,76 62,73.5 58.5,74 C55,74.5 53,78 49.5,77.5 C46,77 45,72.5 42,70.5 C39,68.5 35,69 33.5,65.5 C32,62 35.5,59.5 35.5,56 C35.5,52.5 31.5,49.5 33,46 C34.5,42.5 38.5,42.5 40.5,39.5 C42.5,36.5 42,32.5 45.5,31 C49,29.5 50.5,30 54,30 Z"
    const val PLAY_PATH =
        "M49,44 L49,66 C49,67.5 50.5,68.3 52,67.5 L66.5,56.6 C67.6,55.8 67.6,54.2 66.5,53.4 L52,42.5 C50.5,41.7 49,42.5 49,44 Z"

    val scallopShape: Path2D.Float by lazy { SvgPath2D.parse(SCALLOP_PATH) }
    val playShape: Path2D.Float by lazy { SvgPath2D.parse(PLAY_PATH) }

    fun drawBadge(g2: Graphics2D, cx: Float, cy: Float, size: Float, badgeCol: Int, playCol: Int) {
        val old = g2.transform
        g2.translate((cx - size * 0.5f).toDouble(), (cy - size * 0.5f).toDouble())
        val sc = size / 56.0
        g2.scale(sc, sc)
        g2.translate(-26.0, -26.0)
        g2.color = badgeCol.toAwtColor()
        g2.fill(scallopShape)
        g2.color = playCol.toAwtColor()
        g2.fill(playShape)
        g2.transform = old
    }
}

/**
 * Exact Java2D port of Android Soniva's SUPERNOVA Black Hole artwork renderer (SupernovaArt.kt):
 * 512-unit coordinate space, lensed accretion streams, starfield, bundled MotorBlock lettering PNG,
 * supernova burst, CRT phosphor collapse to dot, and Big Bang clover/squircle bloom!
 */
internal class DesktopSupernovaArt {
    private val seal = polarOutline { angle -> 1.0 + 0.12 * cos(8.0 * angle) }
    private val clover = polarOutline { angle -> 1.0 + 0.24 * cos(4.0 * angle) }
    private val tile = polarOutline { angle -> (abs(cos(angle)).pow(4.0) + abs(sin(angle)).pow(4.0)).pow(-0.25) }

    private fun polarOutline(reach: (Double) -> Double): Path2D.Float {
        val count = 192
        val radii = FloatArray(count)
        var farthest = 0.0
        for (i in 0 until count) {
            val d = reach(2.0 * PI * i / count)
            radii[i] = d.toFloat()
            farthest = max(farthest, d)
        }
        val path = Path2D.Float()
        for (i in 0 until count) {
            val r = (radii[i] / farthest).toFloat()
            val angle = (2.0 * PI * i / count).toFloat()
            val x = r * cos(angle); val y = r * sin(angle)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.closePath()
        return path
    }

    private val stream = Path2D.Float().apply {
        moveTo(-237f, 44f)
        curveTo(-141f, 35f, -183f, -139f, -22f, -139f)
        curveTo(55f, -139f, 113f, -93f, 126f, -23f)
        curveTo(77f, -117f, -43f, -105f, -88f, -46f)
        curveTo(-133f, 13f, -148f, 69f, -236f, 58f)
        quadTo(-247f, 51f, -237f, 44f)
        closePath()
    }
    private val filament = Path2D.Float().apply {
        moveTo(-179f, 33f)
        curveTo(-134f, 1f, -136f, -94f, -44f, -117f)
    }
    private val starsX = FloatArray(92) { cos(2.399963f * it) }
    private val starsY = FloatArray(starsX.size) { sin(2.399963f * it) }
    private val diskLight = LinearGradientPaint(
        -205f, 65f, 106f, -106f,
        floatArrayOf(0f, 0.36f, 0.72f, 1f),
        arrayOf(GOLD.toAwtColor(), RED.toAwtColor(), PINK.toAwtColor(), CORAL.toAwtColor()),
    )

    val lettering: BufferedImage? by lazy { DesktopImageLoader.loadBundledPng("soniva_supernova.png") }

    fun drawCore(g2: Graphics2D, x: Float, y: Float, side: Float, charge: Float) {
        val progress = ramp(0.54f, 0.80f, charge)
        if (progress == 0f) return
        val old = g2.transform
        g2.translate(x.toDouble(), y.toDouble())
        val radius = side * 0.069f * progress
        sun(g2, radius, 240f * progress, CORAL)
        dot(g2, 0f, 0f, radius * 0.70f, INK)
        g2.transform = old
    }

    fun draw(
        g2: Graphics2D,
        w: Float,
        h: Float,
        age: Float,
        tilt: Float,
        compression: Float = 0f,
        travel: Float = 0f,
        novaAge: Float = -1f,
    ) {
        val side = min(w, h)
        if (side <= 0f) return
        if (novaAge >= SupernovaMotion.WHITE_FRAME) {
            finale(g2, w, h, novaAge)
            return
        }
        val old = g2.transform
        g2.translate(w * 0.5, h * 0.5)
        if (age < 0.94f) {
            val edge = hypot(w, h) * 0.51f
            dot(g2, 0f, 0f, edge, WHITE)
            wave(g2, edge, age, PEACH)
            wave(g2, edge, age - 0.09f, CORAL)
            wave(g2, edge, age - 0.17f, SPACE)
        } else {
            g2.color = SPACE.toAwtColor()
            g2.fillRect((-w).toInt(), (-h).toInt(), (w * 2).toInt(), (h * 2).toInt())
        }
        val intake = ramp(0f, SupernovaMotion.IGNITION, novaAge)
        if (intake < 1f) {
            val sc = (1f - intake).toDouble()
            g2.scale(sc, sc)
            sky(g2, w, h, side, age, tilt, compression, travel)
            val open = arrival(age - 0.19f)
            if (open > 0f) {
                val shake = side * compression * compression * 0.022f
                g2.translate(
                    (shake * (0.7f * sin(age * 71f) + 0.3f * sin(age * 103f))).toDouble(),
                    (shake * (0.7f * cos(age * 79f) + 0.3f * sin(age * 93f))).toDouble(),
                )
                val unit = (side / 512f * (1f - 0.14f * compression)).toDouble()
                g2.scale(unit, unit)
                val spin = travel * 230f + intake * 132f
                sun(g2, 157f * open, 38f * open + age * 4f + spin, WINE)
                val disk = arrival(age - 0.29f)
                if (disk > 0f) {
                    val orb = g2.transform
                    g2.scale(disk.toDouble(), disk.toDouble())
                    g2.rotate(Math.toRadians((6f * tilt + 1.6f * sin(age * 0.85f) - 12f * (1f - disk)).toDouble()))
                    drawDisk(g2, age, spin)
                    g2.transform = orb
                    val reveal = ramp(0.46f, 0.82f, age) * (1f - ramp(0f, 0.76f, intake))
                    lettering?.let { img ->
                        if (reveal > 0.01f) {
                            val ext = (224f * (0.94f + 0.06f * reveal)).roundToInt()
                            val oc = g2.composite
                            g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, reveal.coerceIn(0f, 1f))
                            g2.drawImage(img, -ext, -ext, ext * 2, ext * 2, null)
                            g2.composite = oc
                        }
                    }
                }
            }
        }
        g2.transform = old
        if (novaAge >= 0f) nova(g2, w, h, novaAge)
    }

    private fun nova(g2: Graphics2D, w: Float, h: Float, age: Float) {
        val old = g2.transform
        g2.translate(w * 0.5, h * 0.5)
        val t = (age - SupernovaMotion.IGNITION) / (SupernovaMotion.WHITE_FRAME - SupernovaMotion.IGNITION)
        val radius = hypot(w, h) * 0.52f
        val seed = min(w, h) * 0.05f * ramp(0.06f, SupernovaMotion.IGNITION, age)
        val core = seed + (radius - seed) * SupernovaMotion.coreExpansion(age)
        if (t > 0f) {
            val open = SupernovaMotion.ease(0f, 0.62f, t, 0.25f, 0.18f)
            val front = radius * (0.32f * open + 0.68f * t)
            val release = SupernovaMotion.ease(0.1f, 0.56f, t)
            g2.rotate(Math.toRadians((-18f + 30f * open).toDouble()))
            if (release < 1f) {
                val base = front * (1.19f + 0.35f * release)
                val tip = base + front * 0.4f * (1f - release)
                val thickness = (front * 0.18f * (1f - release)).coerceAtLeast(1f)
                repeat(8) {
                    g2.color = RED.toAwtColor()
                    g2.stroke = BasicStroke(thickness, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.draw(Line2D.Float(base, 0f, tip, 0f))
                    g2.rotate(Math.toRadians(22.5))
                    dot(g2, front * (0.96f + 0.42f * release), 0f, thickness * 0.44f, PEACH)
                    g2.rotate(Math.toRadians(22.5))
                }
            }
            sun(g2, front, 0f, RED)
            val inner = front * 0.74f * SupernovaMotion.ease(0.06f, 0.39f, t)
            if (inner > core) dot(g2, 0f, 0f, inner, CORAL)
        }
        dot(g2, 0f, 0f, core, WHITE)
        g2.transform = old
    }

    private fun finale(g2: Graphics2D, w: Float, h: Float, age: Float) {
        g2.color = Color.BLACK
        g2.fillRect(0, 0, w.roundToInt() + 2, h.roundToInt() + 2)
        val old = g2.transform
        g2.translate(w * 0.5, h * 0.5)
        val pin = (min(w, h) * 0.0025f).coerceAtLeast(1f)
        if (age < SupernovaMotion.NOVA_END) {
            val radius = min(w, h) * 0.021f
            val delay = 0.032f * (1f - SupernovaMotion.foldToDot(age))
            fold(g2, w, h, radius, age - delay * 2f, PINK)
            fold(g2, w, h, radius, age - delay, CORAL)
            fold(g2, w, h, radius, age, WHITE)
        } else if (age >= SupernovaMotion.BANG) {
            val t = (age - SupernovaMotion.BANG) / (SupernovaMotion.HOME_END - SupernovaMotion.BANG)
            bigBang(g2, hypot(w, h) * 0.52f, pin, t)
        }
        g2.transform = old
    }

    private fun fold(g2: Graphics2D, w: Float, h: Float, radius: Float, time: Float, color: Int) {
        val vertical = SupernovaMotion.foldToBar(time)
        val horizontal = SupernovaMotion.foldToDot(time)
        val pin = radius * SupernovaMotion.dotScale(time)
        val x = pin + (0.5f * w - pin) * (1f - 0.24f * vertical) * (1f - horizontal)
        val y = pin + (0.5f * h - pin) * (1f - vertical)
        val corner = min(x, y) * vertical * 2f
        g2.color = color.toAwtColor()
        g2.fill(RoundRectangle2D.Float(-x, -y, x * 2f, y * 2f, corner, corner))
    }

    private fun bigBang(g2: Graphics2D, radius: Float, pin: Float, t: Float) {
        val bloom = SupernovaMotion.ease(0f, 0.52f, t, 0.28f, 0.21f)
        val unfold = SupernovaMotion.ease(0.06f, 0.63f, t, 0.30f, 0.23f)
        val settle = SupernovaMotion.ease(0.14f, 0.76f, t, 0.32f, 0.25f)
        if (settle < 1f) {
            if (unfold < 0.93f) sun(g2, pin + radius * 1.55f * bloom, -26f * (1f - bloom), RED, clover)
            if (unfold > 0f) sun(g2, radius * 1.32f * unfold, 23f * (1f - unfold), CORAL, tile)
        }
        if (settle > 0f) sun(g2, radius * 1.32f * settle, 0f, SPACE, tile)
        dot(g2, 0f, 0f, (pin + radius * bloom * 0.24f) * (1f - ramp(0.10f, 0.23f, t)), PEACH)
    }

    private fun wave(g2: Graphics2D, radius: Float, time: Float, color: Int) {
        if (time > 0f) dot(g2, 0f, 0f, radius * SupernovaMotion.ease(0f, 0.74f, time, 0.32f, 0.15f), color)
    }

    private fun sky(g2: Graphics2D, w: Float, h: Float, side: Float, age: Float, tilt: Float, compression: Float, travel: Float) {
        val fade = ramp(0.23f, 0.56f, age)
        if (fade == 0f) return
        val burst = SupernovaMotion.ease(0.2f, 1.22f, age, 0.2f, 0f)
        val radius = hypot(w, h) * 0.52f
        val inner = 0.34f * side
        for (i in starsX.indices) {
            val near = i % 4 == 0
            val d = (i * 0.17713f + age * (if (near) 0.026f else 0.011f) + travel * (if (near) 3.4f else 1.78f)) % 1f
            val r = (inner + (radius - inner) * d) * burst
            val opacity = (fade * ramp(0f, 0.09f, d) * (1f - ramp(0.89f, 1f, d))).coerceIn(0f, 1f)
            val x = starsX[i]; val y = starsY[i]
            val offset = tilt * side * (if (near) 0.08f else 0.025f)
            val size = side * (if (near) 0.004f else 0.0022f)
            val color = if (near) PEACH else STAR
            if (burst < 1f || compression > 0f) {
                val tail = r * (1f - (1f - burst) * 0.78f - compression * compression * 0.33f)
                g2.color = withA(color, opacity)
                g2.stroke = BasicStroke((2f * size).coerceAtLeast(1f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.draw(Line2D.Float(x * tail + offset, y * tail, x * r + offset, y * r))
            } else {
                dot(g2, x * r + offset, y * r, size, color, opacity)
            }
        }
    }

    private fun drawDisk(g2: Graphics2D, age: Float, spin: Float) {
        dot(g2, 0f, 0f, 143f, ROSE)
        for (half in 0..1) {
            val op = g2.paint
            g2.paint = diskLight
            g2.fill(stream)
            g2.paint = op
            g2.color = (if (half == 0) GOLD else PEACH).toAwtColor()
            g2.stroke = BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g2.draw(filament)
            g2.rotate(PI)
        }
        dot(g2, 0f, 0f, 109f, PINK)
        dot(g2, 0f, 0f, 103f, PEACH)
        val angle = age * 42f + spin
        arc(g2, 110f, angle, 82f, 9f, CORAL)
        arc(g2, 110f, angle + 174f, 44f, 9f, PEACH)
        dot(g2, 0f, 0f, 96f * arrival(age - 0.38f), INK)
    }

    private fun arc(g2: Graphics2D, r: Float, start: Float, length: Float, width: Float, color: Int) {
        g2.color = color.toAwtColor()
        g2.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g2.draw(Arc2D.Float(-r, -r, r * 2f, r * 2f, -(start % 360f), -length, Arc2D.OPEN))
    }

    private fun sun(g2: Graphics2D, radius: Float, angle: Float, color: Int, shape: Path2D.Float = seal) {
        if (radius <= 0.1f) return
        val old = g2.transform
        g2.rotate(Math.toRadians(angle.toDouble()))
        g2.scale(radius.toDouble(), radius.toDouble())
        g2.color = color.toAwtColor()
        g2.fill(shape)
        g2.transform = old
    }

    private fun dot(g2: Graphics2D, x: Float, y: Float, r: Float, color: Int, opacity: Float = 1f) {
        if (r <= 0.1f || opacity <= 0.005f) return
        g2.color = withA(color, opacity)
        g2.fill(Ellipse2D.Float(x - r, y - r, r * 2f, r * 2f))
    }

    private fun withA(argb: Int, op: Float): Color {
        val a = (op.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return Color((argb ushr 16) and 0xFF, (argb ushr 8) and 0xFF, argb and 0xFF, a)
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

/**
 * Interactive full-window SUPERNOVA Easter Egg overlay ported from Android Soniva:
 *  - Phase 1 (Charge): Hold mouse/auto-charge -> jackets, mini-controls & letters orbit with OBB collisions into singularity
 *  - Phase 2 (Black Hole): Move mouse to tilt accretion disk & starfield; PRESS & HOLD the center black hole to trigger SUPERNOVA!
 *  - Phase 3 (Supernova -> CRT fold -> Big Bang): Explosive nova burst, phosphor collapse & Big Bang return to Home!
 */
class DesktopSupernovaOverlay(
    private val onFinished: () -> Unit,
) : JComponent() {
    private sealed class Visual {
        class Jacket(val img: BufferedImage?, val bg: Int, val fg: Int, val w: Float, val h: Float) : Visual()
        class Glyph(val text: String, val col: Int, val size: Float, val w: Float, val h: Float) : Visual()
    }

    private val art = DesktopSupernovaArt()
    private val motion = SupernovaMotion()
    private val items = ArrayList<Pair<SupernovaMotion.Item, Visual>>()
    private val flights = ArrayList<HomeReturnFlight>()
    private var lastNs = System.nanoTime()
    private var autoCharge = true
    private var finishedCalled = false

    private val timer = Timer(16) { tick() }

    init {
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                if (width > 0) motion.steer(e.x.toFloat() / width)
            }
            override fun mouseDragged(e: MouseEvent) {
                if (width > 0 && !motion.pressingCore) motion.steer(e.x.toFloat() / width)
            }
        })
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (motion.born && !motion.exploding) {
                    val dx = e.x - width * 0.5f
                    val dy = e.y - height * 0.5f
                    if (hypot(dx, dy) < min(width, height) * 0.28f) {
                        motion.pressCore()
                    }
                }
            }
            override fun mouseReleased(e: MouseEvent) {
                if (motion.born) motion.release()
            }
        })
    }

    fun start(w: Int, h: Int) {
        val sw = w.coerceAtLeast(640).toFloat()
        val sh = h.coerceAtLeast(480).toFloat()
        items.clear()
        flights.clear()

        val s = DesktopTheme.scheme
        val visuals = ArrayList<Visual>()
        val seenThumbs = HashSet<String>()
        val songs = buildList {
            Player.current?.let { add(it) }
            addAll(History.list().take(10))
            addAll(Player.queue.take(6))
        }
        for (sg in songs) {
            if (visuals.size >= 10) break
            val t = sg.thumb
            if (!t.isNullOrBlank() && seenThumbs.add(t)) {
                val img = DesktopImageLoader.getCached(t, 128) ?: DesktopImageLoader.getCached(t, 304)
                visuals.add(Visual.Jacket(img, s.primaryContainer, s.onPrimaryContainer, 76f, 76f))
            }
        }
        while (visuals.size < 6) {
            visuals.add(Visual.Jacket(null, s.primaryContainer, s.onPrimaryContainer, 72f, 72f))
        }
        "SONIVA100M".forEach { ch ->
            visuals.add(Visual.Glyph(ch.toString(), s.onSurface, 26f, 28f, 34f))
        }

        val specs = visuals.map { v ->
            when (v) {
                is Visual.Jacket -> SupernovaMath.SpawnSpec(v.w, v.h)
                is Visual.Glyph -> SupernovaMath.SpawnSpec(v.w, v.h)
            }
        }
        val seeds = SupernovaMath.buildOrbitSeedsFromSpecs(specs, sw, sh, System.nanoTime())
        seeds.forEach { seed ->
            items.add(SupernovaMotion.Item(seed) to visuals[seed.id])
        }
        repeat(14) { i ->
            flights.add(HomeReturnFlight((i % 5 + 0.5f) / 5f, (i / 5 + 0.5f) / 3f, i, paper = i < 6))
        }
        lastNs = System.nanoTime()
        timer.start()
    }

    fun stopAndDispose() {
        timer.stop()
    }

    private fun tick() {
        val now = System.nanoTime()
        val dt = ((now - lastNs) / 1e9f).coerceIn(0.004f, 0.05f)
        lastNs = now

        if (autoCharge && motion.born) autoCharge = false
        motion.advance(dt)

        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val cx = w * 0.5f; val cy = h * 0.5f
        if (!motion.born) {
            for ((item, vis) in items) {
                val sx = item.seed.spawnNormX * w
                val sy = item.seed.spawnNormY * h
                item.step(motion, sx, sy, cx, cy, dt, density = 1f)
                val vw = when (vis) { is Visual.Jacket -> vis.w; is Visual.Glyph -> vis.w }
                val vh = when (vis) { is Visual.Jacket -> vis.h; is Visual.Glyph -> vis.h }
                item.state.setFootprint(vw, vh)
                item.markEnteredIfInside(0f)
                item.state.confine(0f, 0f, w, h, clampLeft = item.entered)
                item.shake(motion, amplitude = 5f * motion.tremble)
            }
            // Pairwise OBB collisions
            for (i in items.indices) {
                val a = items[i].first
                if (!a.detached || a.state.absorbed) continue
                for (j in i + 1 until items.size) {
                    val b = items[j].first
                    if (!b.detached || b.state.absorbed) continue
                    SupernovaMath.collide(a.state, b.state, gap = 6f, dt = dt)
                }
            }
        }
        if (motion.novaAge >= SupernovaMotion.HOME_END && !finishedCalled) {
            finishedCalled = true
            timer.stop()
            onFinished()
            return
        }
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.enableHq()
            val w = width.toFloat(); val h = height.toFloat()
            val side = min(w, h)
            val cx = w * 0.5f; val cy = h * 0.5f

            if (motion.born) {
                art.draw(g2, w, h, motion.age, motion.tilt, motion.compression, motion.travel, motion.novaAge)
                // Hint label while hovering black hole before supernova explosion
                if (!motion.exploding && motion.age > 0.9f) {
                    val hint = if (motion.pressingCore) "臨界圧縮中…" else "中心のブラックホールを長押しで超新星爆発 (Esc で閉じる)"
                    g2.font = DesktopFonts.themed(13f, textSample = hint)
                    val fm = g2.fontMetrics
                    g2.color = Color(255, 223, 238, 175)
                    g2.drawString(hint, (width - fm.stringWidth(hint)) / 2, height - 30)
                }
                return
            }

            // Phase 1: Darken backdrop -> orbiting jackets/glyphs -> glowing singularity -> whiteout
            val dimA = (motion.dim * 225f).roundToInt().coerceIn(0, 235)
            g2.color = Color(12, 8, 18, dimA)
            g2.fillRect(0, 0, width, height)

            // Draw orbiting items
            val s = DesktopTheme.scheme
            for ((item, vis) in items) {
                if (!item.detached || item.state.absorbed || item.state.alpha <= 0.01f) continue
                val st = item.state
                val old = g2.transform
                val oc = g2.composite
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, st.alpha.coerceIn(0f, 1f))
                g2.translate((st.x + item.jitterX).toDouble(), (st.y + item.jitterY).toDouble())
                g2.rotate(Math.toRadians(st.rotationDeg.toDouble()))
                g2.scale(st.scale.toDouble(), st.scale.toDouble())
                when (vis) {
                    is Visual.Jacket -> {
                        val rr = RoundRectangle2D.Float(-vis.w * 0.5f, -vis.h * 0.5f, vis.w, vis.h, 16f, 16f)
                        if (motion.silhouette > 0.5f) {
                            g2.color = Color(25, 3, 18)
                            g2.fill(rr)
                        } else if (vis.img != null) {
                            g2.clip(rr)
                            g2.drawImage(vis.img, (-vis.w * 0.5f).roundToInt(), (-vis.h * 0.5f).roundToInt(), vis.w.roundToInt(), vis.h.roundToInt(), null)
                        } else {
                            g2.color = vis.bg.toAwtColor()
                            g2.fill(rr)
                            VectorIcon(Ic.NOTE, 28, vis.fg.toAwtColor()).paintIcon(this, g2, -14, -14)
                        }
                    }
                    is Visual.Glyph -> {
                        g2.font = DesktopFonts.semiBold(vis.size)
                        val fm = g2.fontMetrics
                        g2.color = if (motion.silhouette > 0.5f) Color(25, 3, 18) else vis.col.toAwtColor()
                        g2.drawString(vis.text, -fm.stringWidth(vis.text) / 2, (fm.ascent - fm.descent) / 2)
                    }
                }
                g2.composite = oc
                g2.transform = old
            }

            // Whiteout wash + center scallop badge morphing into singularity core
            if (motion.whiteout > 0.01f) {
                g2.color = Color(255, 255, 255, (motion.whiteout * 255f).roundToInt().coerceIn(0, 255))
                g2.fillRect(0, 0, width, height)
            }
            val logoFade = 1f - ramp(0.55f, 0.72f, motion.charge)
            if (logoFade > 0.01f) {
                val oc = g2.composite
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, logoFade)
                val tremor = motion.tremor * 4f
                val tx = cx + sin(motion.elapsed * 85f) * tremor
                val ty = cy + cos(motion.elapsed * 97f) * tremor
                DesktopSonivaLogo.drawBadge(g2, tx, ty, 84f * (1f + 0.15f * motion.charge), s.primary, s.onPrimary)
                g2.composite = oc
            }
            art.drawCore(g2, cx, cy, side, motion.charge)
        } finally { g2.dispose() }
    }
}
