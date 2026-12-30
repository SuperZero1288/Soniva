package app.soniva

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.soniva.auth.AccountUi
import app.soniva.auth.Accounts
import app.soniva.discord.DiscordRpc
import app.soniva.player.Player
import app.soniva.ui.ArtView
import app.soniva.ui.BackDispatcher
import app.soniva.ui.BtnSize
import app.soniva.ui.BtnStyle
import app.soniva.ui.Collapsible
import app.soniva.ui.ColorMath
import app.soniva.ui.ConnectedGroup
import app.soniva.ui.EdgeFadeFrame
import app.soniva.ui.GlassLayout
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.Insets
import app.soniva.ui.M3Button
import app.soniva.ui.M3Dialog
import app.soniva.ui.M3Switch
import app.soniva.ui.MATCH
import app.soniva.ui.MorphBlob
import app.soniva.ui.Motion
import app.soniva.ui.NothingCanvasFrame
import app.soniva.ui.PlayerThemePreviewView
import app.soniva.ui.Press
import app.soniva.ui.PreviewFocus
import app.soniva.ui.ScallopedBadge
import app.soniva.ui.Shape
import app.soniva.ui.Snack
import app.soniva.ui.StepCounter
import app.soniva.ui.StepIndicator
import app.soniva.ui.Swatch
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.WavySeek
import app.soniva.ui.bgd
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lerp
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.vbox

object UpdateNotice {
    fun split(fromVersion: String, toVersion: String): Pair<String, String> {
        val prev = fromVersion.trim().ifEmpty { "1.0.0" }
        val nextRaw = toVersion.trim().ifEmpty { prev }
        val next = if (prev.startsWith("FORM ") && nextRaw.startsWith("FORM ")) {
            nextRaw.removePrefix("FORM ")
        } else {
            nextRaw
        }
        return prev to next
    }

    /** Splits previous and current versions into clean bases + prerelease chips (omitting duplicate `FORM ` on target). */
    fun splitBadges(fromVersion: String, toVersion: String): Pair<app.soniva.net.GitHubUpdater.VersionBadge, app.soniva.net.GitHubUpdater.VersionBadge> {
        val prev = fromVersion.trim().ifEmpty { "1.0.0" }
        val nextRaw = toVersion.trim().ifEmpty { prev }
        val bothForm = prev.startsWith("FORM ") && nextRaw.startsWith("FORM ")
        val prevBadge = app.soniva.net.GitHubUpdater.splitDisplay(prev, compact = false, addVPrefix = false)
        val nextBadge = app.soniva.net.GitHubUpdater.splitDisplay(nextRaw, compact = bothForm, addVPrefix = false)
        return prevBadge to nextBadge
    }

    fun format(fromVersion: String, toVersion: String): String {
        val (prev, next) = split(fromVersion, toVersion)
        return "$prev → $next"
    }
}

/** OOBE: playful Material 3 Expressive setup wizard for Soniva. */
class SetupActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    private lateinit var stepperBar: FrameLayout
    private lateinit var stepper: StepIndicator
    private var skipAllBtn: M3Button? = null
    private var skippable = false
    private var updateMode = false
    private var fromVersion = ""
    private var toVersion = ""
    private var current: View? = null
    private var page = 0
    private lateinit var back: BackDispatcher
    private val pages = ArrayList<() -> View>()
    private var liveThemeUpdater: (() -> Unit)? = null
    private var launcherStatusUpdater: (() -> Unit)? = null
    private val themeListener: () -> Unit = { applyLiveSetupTheme() }
    private val isLand: Boolean
        get() = app.soniva.ui.HigLayout.isWideLandscape(resources.configuration, resources.displayMetrics)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.init(this)
        skippable = intent?.getBooleanExtra("skippable", false) == true
        updateMode = intent?.getBooleanExtra("update_mode", false) == true
        fromVersion = intent?.getStringExtra("from_version") ?: ""
        toVersion = intent?.getStringExtra("to_version")?.takeIf { it.isNotBlank() } ?: App.versionName(this)
        pages.clear()
        if (updateMode) {
            pages.add(::finishPage)
        } else {
            pages.add(::welcome)
            pages.add(::style)
            pages.add(::playerTheme)
            pages.add(::permissions)
            pages.add(::playbackAndDevice)
            pages.add(::serviceMode)
            pages.add(::musicAccounts)
            pages.add(::discord)
            pages.add(::finishPage)
        }
        page = (savedInstanceState?.getInt("page") ?: 0).coerceIn(0, pages.lastIndex)
        build()
        Theme.listeners.add(themeListener)
        back = BackDispatcher(this, { goBack() })
    }

    override fun onResume() {
        super.onResume()
        launcherStatusUpdater?.invoke()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Theme.init(this)
        Insets.setup(this)
        updateStepperBarMetrics()
        refresh()
    }

    override fun onDestroy() {
        Theme.listeners.remove(themeListener)
        super.onDestroy()
    }

    private fun applyLiveSetupTheme() {
        if (!::root.isInitialized) return
        val s = Theme.scheme
        root.setBackgroundColor(s.surface)
        root.invalidate()
        stepperBar.setBackgroundColor(s.surface)
        stepper.invalidate()
        skipAllBtn?.applyColors(s)
        liveThemeUpdater?.invoke()
        Theme.refreshTree(current)
        GlassLayout.markAllDirty()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("page", page) }

    private fun updateStepperBarMetrics() {
        if (!::stepperBar.isInitialized) return
        val barH = dp(if (isLand) 40 else 48)
        (stepperBar.layoutParams as? FrameLayout.LayoutParams)?.height = Insets.top + barH
        stepperBar.setPadding(Insets.left, 0, Insets.right, 0)
        stepperBar.requestLayout()
    }

    private fun build() {
        val s = Theme.scheme
        Insets.setup(this)
        root = NothingCanvasFrame(this).apply { setBackgroundColor(s.surface) }
        stage = FrameLayout(this)
        root.addView(stage, flp(MATCH, MATCH))
        // Solid top band for dot-to-pill stepper (+ skip-to-finish button when launched from update or Settings)
        stepperBar = FrameLayout(this).apply { setBackgroundColor(s.surface) }
        stepper = StepIndicator(this, (pages.size - 1).coerceAtLeast(1))
        stepperBar.addView(stepper, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.START, l = dp(24), b = dp(10)))
        if (skippable) {
            skipAllBtn = M3Button(this, "完了へスキップ", BtnStyle.TEXT, BtnSize.XS).apply {
                setOnClickListener { skipToFinish() }
            }
            stepperBar.addView(skipAllBtn, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.END, r = dp(12), b = dp(2)))
        }
        root.addView(stepperBar, flp(MATCH, dp(if (isLand) 40 else 48), Gravity.TOP))
        Insets.listen { updateStepperBarMetrics() }
        updateStepperBarMetrics()
        setContentView(root)
        show(page, 0)
    }

    private fun show(i: Int, dir: Int) {
        page = i
        liveThemeUpdater = null
        launcherStatusUpdater = null
        val v = pages[i]()
        val old = current
        current = v
        stage.addView(v, flp(MATCH, MATCH))
        val w = dpf(80f)
        if (dir != 0) {
            v.alpha = 0f
            v.springs.tx.snapTo(w * dir); v.springs.tx.animateTo(0f, Motion.spatialDefault)
            v.springs.alpha.animateTo(1f, Motion.effectsDefault)
        }
        if (old != null) {
            old.springs.tx.animateTo(-w * dir, Motion.spatialDefault)
            old.springs.alpha.animateTo(0f, Motion.effectsFast) { stage.removeView(old) }
        }
        if (i == 0) {
            if (stepperBar.visibility == View.VISIBLE) {
                if (dir != 0) {
                    stepperBar.springs.ty.animateTo(-dpf(12f), Motion.spatialFast)
                    stepperBar.springs.alpha.animateTo(0f, Motion.effectsDefault) { if (page == 0) stepperBar.visibility = View.GONE }
                } else stepperBar.visibility = View.GONE
            }
        } else {
            val wasHidden = stepperBar.visibility != View.VISIBLE
            stepperBar.visibility = View.VISIBLE
            if (wasHidden && dir != 0) {
                stepperBar.alpha = 0f; stepperBar.springs.alpha.snapTo(0f)
                stepperBar.springs.ty.snapTo(-dpf(12f))
                stepperBar.springs.ty.animateTo(0f, Motion.spatialDefault)
                stepperBar.springs.alpha.animateTo(1f, Motion.effectsDefault)
            } else {
                stepperBar.alpha = 1f; stepperBar.translationY = 0f
            }
            stepper.setStep(i - 1, animate = dir != 0)
            skipAllBtn?.let { b ->
                val showSkip = i < pages.size - 1
                if (showSkip) { b.visibility = View.VISIBLE; b.springs.alpha.animateTo(1f, Motion.effectsDefault) }
                else b.springs.alpha.animateTo(0f, Motion.effectsDefault) { if (page == pages.size - 1) b.visibility = View.GONE }
            }
        }
        if (::back.isInitialized) back.setEnabled(i > 0)
    }

    private fun skipToFinish() {
        val last = pages.size - 1
        if (page < last) show(last, 1)
    }

    private fun next() { if (page < pages.size - 1) show(page + 1, 1) }
    private fun goBack() { if (page > 0) show(page - 1, -1) else finish() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (page > 0) goBack() else super.onBackPressed() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        AccountUi.handleResult(this, requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun refresh() {
        val old = current ?: return
        stage.removeView(old)
        current = null
        show(page, 0)
    }

    // ------------------------------------------------------------------ scaffolding

    /** Clean M3E setup page: adaptive 2-column split in landscape, classic vertical scroll in portrait. */
    private fun scaffold(
        icon: String,
        title: String,
        desc: String,
        primary: String = "次へ",
        secondary: String? = "スキップ",
        onPrimary: () -> Unit = { next() },
        onSecondary: () -> Unit = { next() },
        leftExtra: (LinearLayout.() -> Unit)? = null,
        content: LinearLayout.() -> Unit,
    ): View {
        val s = Theme.scheme
        val land = isLand
        val frame = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val animCol: LinearLayout

        if (land) {
            val split = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(44), 0, 0)
            }
            val leftScroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
            }
            val leftCol = vbox {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(8), dp(14), dp(8))
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    val badge = ScallopedBadge(context, icon, 46, 22, 8).apply {
                        containerColor = s.primaryContainer; iconColor = s.onPrimaryContainer
                    }
                    addView(badge, lp(WRAP, WRAP, r = dp(12)))
                    addView(text(title, Type.HeadlineSmallE, s.onSurface, 2), lp(0, WRAP, 1f))
                }, lp(b = dp(10)))
                addView(text(desc, Type.BodyMedium, s.onSurfaceVariant), lp(b = if (leftExtra != null) dp(14) else 0))
                leftExtra?.invoke(this)
            }
            leftScroll.addView(leftCol)
            split.addView(leftScroll, LinearLayout.LayoutParams(0, MATCH, 0.40f))

            val rightScroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
            }
            val rightCol = vbox {
                setPadding(dp(10), dp(10), dp(24), dp(14))
                content()
            }
            animCol = rightCol
            rightScroll.addView(rightCol)
            val rightFade = EdgeFadeFrame(this, topDp = 12f, bottomDp = 16f).apply {
                addView(rightScroll, flp(MATCH, MATCH))
            }
            split.addView(rightFade, LinearLayout.LayoutParams(0, MATCH, 0.60f))
            frame.addView(split, lp(MATCH, 0, 1f))
        } else {
            val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
            val col = vbox {
                // Room for the top-left dot stepper
                setPadding(dp(24), dp(52), dp(24), dp(20))
                addView(hbox {
                    val badge = ScallopedBadge(context, icon, 52, 24, 8).apply {
                        containerColor = s.primaryContainer; iconColor = s.onPrimaryContainer
                    }
                    addView(badge, lp(WRAP, WRAP, r = dp(14)))
                    addView(text(title, Type.HeadlineMediumE, s.onSurface, 2), lp(0, WRAP, 1f))
                }, lp(b = dp(12)))
                addView(text(desc, Type.BodyMedium, s.onSurfaceVariant), lp(b = dp(20)))
                leftExtra?.invoke(this)
                content()
            }
            animCol = col
            scroll.addView(col)
            frame.addView(scroll, lp(MATCH, 0, 1f))
        }

        val bar = hbox {
            setPadding(dp(24), dp(if (land) 6 else 10), dp(24), dp(if (land) 10 else 18))
            if (secondary != null) addView(M3Button(context, secondary, BtnStyle.TEXT, BtnSize.M).apply { setOnClickListener { onSecondary() } })
            addView(View(context), lp(0, 1, 1f))
            addView(M3Button(context, primary, BtnStyle.FILLED, BtnSize.M).apply { setOnClickListener { onPrimary() } })
        }
        frame.addView(bar, lp())
        Insets.applyPadding(frame, left = true, top = true, right = true, bottom = true)
        if (Build.VERSION.SDK_INT >= 21) {
            animCol.post {
                for (k in 0 until animCol.childCount) {
                    val c = animCol.getChildAt(k)
                    c.alpha = 0f
                    c.springs.ty.snapTo(dpf(18f + k * 6))
                    c.postDelayed({ c.springs.ty.animateTo(0f, Motion.spatialDefault); c.springs.alpha.animateTo(1f, Motion.effectsSlow) }, 35L * k)
                }
            }
        }
        return frame
    }

    private fun optionRow(icon: String, title: String, sub: String, action: () -> Unit): View {
        val s = Theme.scheme
        return hbox {
            bgd = shape(s.surfaceContainerHigh, Shape.L)
            setPadding(dp(16), dp(14), dp(14), dp(14))
            val ib = FrameLayout(context).apply { bgd = shape(s.secondaryContainer, 999f) }
            ib.addView(View(context).apply { bgd = IconDrawable(icon, s.onSecondaryContainer) }, flp(dp(20), dp(20), Gravity.CENTER))
            addView(ib, lp(dp(42), dp(42), r = dp(14)))
            addView(vbox {
                addView(text(title, Type.TitleMedium, s.onSurface))
                addView(text(sub, Type.BodySmall, s.onSurfaceVariant))
            }, lp(0, WRAP, 1f))
            addView(View(context).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(22), dp(22)))
            setOnClickListener { action() }
            Press.attach(this, 0.97f)
        }
    }

    private fun accountCard(icon: String, name: String, sub: String, photo: String?, onRemove: () -> Unit): View {
        val s = Theme.scheme
        return hbox {
            bgd = shape(s.primaryContainer, Shape.XL)
            setPadding(dp(16), dp(14), dp(8), dp(14))
            val av = ArtView(context).apply { circle = true; placeholderIcon = icon }
            addView(av, lp(dp(46), dp(46), r = dp(14)))
            if (!photo.isNullOrEmpty()) av.load(photo, dp(46))
            addView(vbox {
                addView(text(name, Type.TitleMedium, s.onPrimaryContainer, 1))
                addView(text(sub, Type.BodySmall, ColorMath.withAlpha(s.onPrimaryContainer, 0.8f), 1))
            }, lp(0, WRAP, 1f))
            addView(IconBtn(context, Ic.CLOSE, IconStyle.STANDARD, 40).apply { tint = s.onPrimaryContainer; setOnClickListener { onRemove() } })
        }
    }

    private fun switchRow(icon: String, title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit): View {
        val s = Theme.scheme
        return hbox {
            setPadding(dp(12), dp(11), dp(12), dp(11))
            addView(View(context).apply { bgd = IconDrawable(icon, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(10)))
            addView(vbox {
                addView(text(title, Type.TitleSmall, s.onSurface))
                addView(text(sub, Type.BodySmall, s.onSurfaceVariant))
            }, lp(0, WRAP, 1f, r = dp(8)))
            val sw = M3Switch(context).apply { setInitial(value); this.onChange = onChange }
            addView(sw)
            setOnClickListener { sw.performClick() }
        }
    }

    // ------------------------------------------------------------------ pages

    private fun welcome(): View {
        val s = Theme.scheme
        val land = isLand
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (skippable) {
            f.addView(hbox(Gravity.END) {
                setPadding(dp(16), dp(if (land) 4 else 8), dp(12), 0)
                addView(M3Button(context, "完了へスキップ", BtnStyle.TEXT, BtnSize.XS).apply { setOnClickListener { skipToFinish() } })
            })
        }
        val hero = FrameLayout(this)
        val blob = MorphBlob(this).apply {
            colorCycle = true
            lobes = 10
            wobble = 0.08f
        }
        hero.addView(blob, flp(MATCH, MATCH))
        val greetings = listOf("こんにちは", "Hello", "Bonjour", "Hola", "안녕하세요", "你好", "Ciao", "Hallo")
        val hello = text(greetings[0], Type.DisplayLargeE, if (s.dark) 0xFFF3ECFF.toInt() else 0xFF211834.toInt()) { gravity = Gravity.CENTER }
        hello.setSingleLine()
        if (land || resources.configuration.screenWidthDp < 400) hello.textSize = if (land) 40f else 42f
        hero.addView(hello, flp(MATCH, WRAP, Gravity.CENTER))
        var gi = 0
        val cycle = object : Runnable {
            override fun run() {
                if (current !== f) return
                hello.springs.alpha.animateTo(0f, Motion.effectsDefault) {
                    gi = (gi + 1) % greetings.size
                    hello.text = greetings[gi]
                    hello.springs.ty.snapTo(dpf(14f)); hello.springs.ty.animateTo(0f, Motion.spatialDefault)
                    hello.springs.alpha.animateTo(1f, Motion.effectsSlow)
                }
                hello.postDelayed(this, 2600)
            }
        }
        hello.postDelayed(cycle, 2200)

        val bottom = vbox(Gravity.CENTER_HORIZONTAL) {
            gravity = Gravity.CENTER
            addView(text("Soniva へようこそ", Type.HeadlineSmallE, s.onSurface) { gravity = Gravity.CENTER }, lp(b = dp(if (land) 18 else 24)))
            val start = M3Button(context, "開始", BtnStyle.FILLED, BtnSize.L, Ic.PLAY)
            start.setOnClickListener { next() }
            addView(start, lp(WRAP, dp(if (land) 72 else 88)))
            addView(text("Android ${Build.VERSION.RELEASE} • API ${Build.VERSION.SDK_INT}", Type.LabelMedium, s.outline) { gravity = Gravity.CENTER }, lp(t = dp(if (land) 14 else 20)))
        }
        if (land) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(8), dp(24), dp(12))
            }
            row.addView(hero, LinearLayout.LayoutParams(0, MATCH, 0.48f))
            row.addView(bottom, LinearLayout.LayoutParams(0, WRAP, 0.52f))
            f.addView(row, lp(MATCH, 0, 1f))
        } else {
            f.addView(hero, lp(MATCH, 0, 1f, l = dp(16), r = dp(16), t = dp(16)))
            f.addView(bottom, lp(MATCH, WRAP, t = dp(12), b = dp(28)))
        }
        Insets.applyPadding(f, left = true, top = true, right = true, bottom = true)
        blob.scaleX = 0.5f; blob.scaleY = 0.5f; blob.alpha = 0f
        blob.springs.scale.snapTo(0.5f)
        blob.springs.scale.animateTo(1f, Motion.spatialSlow)
        blob.springs.alpha.animateTo(1f, Motion.effectsSlow)
        bottom.alpha = 0f; bottom.springs.ty.snapTo(dpf(if (land) 24f else 44f))
        bottom.postDelayed({ bottom.springs.ty.animateTo(0f, Motion.spatialDefault); bottom.springs.alpha.animateTo(1f, Motion.effectsSlow) }, 200)
        return f
    }

    private fun style(): View {
        val s = Theme.scheme
        val land = isLand
        val onSurfTexts = ArrayList<TextView>()
        val varTexts = ArrayList<TextView>()
        lateinit var card: LinearLayout
        lateinit var previewBg: View
        lateinit var previewGlass: GlassLayout
        lateinit var previewArt: FrameLayout
        lateinit var previewArtIcon: View
        lateinit var previewPlay: ScallopedBadge
        lateinit var previewWave: WavySeek
        lateinit var headerBadge: ScallopedBadge

        // Interactive player widget preview with live Material Blur backdrop so both color & blur animate visibly
        var playing = true
        val previewWrap = FrameLayout(this)
        previewBg = View(this).apply {
            bgd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(s.primaryContainer, s.tertiaryContainer, s.surfaceContainerHigh)).apply {
                cornerRadius = dpf(Shape.XL)
            }
        }
        previewWrap.addView(previewBg, flp(MATCH, MATCH))
        previewGlass = GlassLayout(this).apply {
            source = previewBg; radius = dpf(Shape.XL); tint = Theme.frostTint(s); tintAlpha = 0.72f
        }
        val pInner = vbox {
            setPadding(dp(16), dp(14), dp(16), dp(10))
            previewWave = WavySeek(context).apply { progress = 0.44f }
            previewPlay = ScallopedBadge(context, Ic.PAUSE, 52, 24, 10).apply {
                containerColor = s.primary; iconColor = s.onPrimary
                isClickable = true
                Press.attach(this, 0.88f)
                setOnClickListener {
                    playing = !playing
                    setIcon(if (playing) Ic.PAUSE else Ic.PLAY)
                    previewWave.playing = playing
                }
            }
            addView(hbox {
                previewArt = FrameLayout(context).apply {
                    bgd = shape(s.tertiaryContainer, Shape.L)
                    previewArtIcon = View(context).apply { bgd = IconDrawable(Ic.NOTE, s.onTertiaryContainer) }
                    addView(previewArtIcon, flp(dp(26), dp(26), Gravity.CENTER))
                }
                addView(previewArt, lp(dp(52), dp(52), r = dp(14)))
                addView(vbox {
                    addView(text("Morning Lo-Fi", Type.TitleMedium, s.onSurface, 1).also { onSurfTexts.add(it) })
                    addView(text("Soniva Sound", Type.BodySmall, s.onSurfaceVariant, 1).also { varTexts.add(it) })
                }, lp(0, WRAP, 1f))
                addView(previewPlay)
            })
            addView(previewWave, lp(t = dp(6)))
            previewWave.post { previewWave.playing = true }
        }
        previewGlass.addView(pInner, flp(MATCH, MATCH))
        previewWrap.addView(previewGlass, flp(MATCH, MATCH))

        fun buildControls(target: LinearLayout) {
            val mode = when (Prefs.themeMode) { 1 -> 0; 2 -> 1; else -> 2 }
            target.addView(ConnectedGroup(this, listOf("ライト" to Ic.LIGHT, "ダーク" to Ic.DARK, "自動" to Ic.AUTO), mode) { i ->
                Prefs.themeMode = when (i) { 0 -> 1; 1 -> 2; else -> 0 }
                Theme.transitionTo(this@SetupActivity)
                Insets.setup(this@SetupActivity)
            }, lp(b = dp(14)))

            val swatches = ArrayList<Swatch>()
            val swatchBox = vbox()
            swatchBox.addView(text("アクセントカラー", Type.LabelLarge, s.onSurfaceVariant).also { varTexts.add(it) }, lp(l = dp(4), b = dp(10)))
            var row: LinearLayout? = null
            Theme.seeds.forEachIndexed { i, seed ->
                if (i % 5 == 0) { row = hbox(Gravity.CENTER_VERTICAL); swatchBox.addView(row, lp(b = dp(10))) }
                val sw = Swatch(this, seed)
                sw.checked = seed == Prefs.seedColor
                swatches.add(sw)
                sw.setOnClickListener {
                    Prefs.seedColor = seed
                    swatches.forEach { other -> other.checked = other.seed == seed }
                    Theme.transitionTo(this@SetupActivity)
                }
                row!!.addView(sw, lp(WRAP, WRAP, r = dp(10)))
            }
            val accentOff = Theme.isAccentDisabled()
            val swatchWrap = Collapsible(this, swatchBox, initiallyExpanded = !accentOff && !Prefs.dynamicPlayer)
            card = vbox {
                val initSol = Theme.appThemeP.coerceIn(0f, 1f)
                val initGr = Theme.graphiteAppP.coerceIn(0f, 1f)
                val initEv = Theme.everythingAppP.coerceIn(0f, 1f)
                bgd = shape(s.surfaceContainer, Shape.XL * Theme.materialAppP + 16f * initSol + 14f * initGr + 12f * initEv)
                setPadding(0, dp(4), 0, dp(4))
            }
            fun trackedSwitch(icon: String, title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit): View {
                val sc = Theme.scheme
                return hbox {
                    setPadding(dp(12), dp(11), dp(12), dp(11))
                    addView(View(context).apply { bgd = IconDrawable(icon, sc.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(10)))
                    addView(vbox {
                        addView(text(title, Type.TitleSmall, sc.onSurface).also { onSurfTexts.add(it) })
                        addView(text(sub, Type.BodySmall, sc.onSurfaceVariant).also { varTexts.add(it) })
                    }, lp(0, WRAP, 1f, r = dp(8)))
                    val sw = M3Switch(context).apply { setInitial(value); this.onChange = onChange }
                    addView(sw)
                    setOnClickListener { sw.performClick() }
                }
            }
            val dynRow = trackedSwitch(Ic.SPARKLE, "アートワークの色を使う", "ジャケットの色でアプリ全体を自動配色", Prefs.dynamicPlayer) { on ->
                Prefs.dynamicPlayer = on
                swatchWrap.setExpanded(!Theme.isAccentDisabled() && !on, animate = true)
                Theme.transitionTo(this@SetupActivity)
            }
            val dynRowWrap = Collapsible(this, dynRow, initiallyExpanded = !accentOff)
            card.addView(dynRowWrap, lp(MATCH, if (accentOff) 0 else WRAP))
            if (accentOff) {
                card.addView(hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    val alert = hbox(Gravity.CENTER_VERTICAL) {
                        bgd = shape(ColorMath.withAlpha(app.soniva.ui.Scheme.NOTHING_RED, 0.09f), 6f)
                        addView(View(context).apply { bgd = shape(app.soniva.ui.Scheme.NOTHING_RED, 2f) }, lp(dp(3), dp(24), r = dp(10)))
                        addView(text("Everything テーマではアクセントカラーは無効です", Type.BodySmall, s.onSurfaceVariant, 2).also { varTexts.add(it) }, lp(0, WRAP, 1f, t = dp(7), b = dp(7), r = dp(10)))
                    }
                    addView(alert, lp(MATCH, WRAP))
                })
            }
            card.addView(trackedSwitch(Ic.BLUR, "マテリアルブラー", "ナビゲーションやシートを柔らかいブラーで表示", Prefs.blur) { on ->
                Prefs.blur = on
                GlassLayout.animateBlur(on)
            })
            target.addView(card, lp(b = dp(14)))
            target.addView(swatchWrap, lp(MATCH, if (accentOff || Prefs.dynamicPlayer) 0 else WRAP))
        }

        val frame: View
        if (land) {
            val split = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val symV = maxOf(Insets.top + dp(42), Insets.bottom + dp(42))
            val leftScroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                setPadding(0, symV, 0, symV)
                clipToPadding = false
            }
            val leftCol = vbox {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(4), dp(14), dp(4))
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    headerBadge = ScallopedBadge(context, Ic.PALETTE, 46, 22, 8).apply {
                        containerColor = s.primaryContainer; iconColor = s.onPrimaryContainer
                    }
                    addView(headerBadge, lp(WRAP, WRAP, r = dp(12)))
                    addView(text("テーマカラー", Type.HeadlineSmallE, s.onSurface, 2).also { onSurfTexts.add(it) }, lp(0, WRAP, 1f))
                }, lp(b = dp(8)))
                addView(text("気分に合う色とモードを選びましょう。", Type.BodyMedium, s.onSurfaceVariant).also { varTexts.add(it) }, lp(b = dp(14)))
                addView(previewWrap, lp(MATCH, dp(130)))
            }
            leftScroll.addView(leftCol)
            split.addView(leftScroll, LinearLayout.LayoutParams(0, MATCH, 0.44f))

            val rightPane = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, Insets.top + dp(42), 0, Insets.bottom)
            }
            val rightScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
            val rightCol = vbox {
                setPadding(dp(10), dp(10), dp(24), dp(14))
                buildControls(this)
            }
            rightScroll.addView(rightCol)
            val rightFade = EdgeFadeFrame(this, topDp = 12f, bottomDp = 16f).apply {
                addView(rightScroll, flp(MATCH, MATCH))
            }
            rightPane.addView(rightFade, lp(MATCH, 0, 1f))
            val bar = hbox {
                setPadding(dp(10), dp(6), dp(24), dp(10))
                addView(View(context), lp(0, 1, 1f))
                addView(M3Button(context, "次へ", BtnStyle.FILLED, BtnSize.M).apply { setOnClickListener { next() } })
            }
            rightPane.addView(bar, lp())
            split.addView(rightPane, LinearLayout.LayoutParams(0, MATCH, 0.56f))
            Insets.applyPadding(split, left = true, top = false, right = true, bottom = false)
            frame = split
        } else {
            val portFrame = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
            val col = vbox {
                setPadding(dp(24), dp(54), dp(24), dp(20))
                addView(hbox {
                    headerBadge = ScallopedBadge(context, Ic.PALETTE, 52, 24, 8).apply {
                        containerColor = s.primaryContainer; iconColor = s.onPrimaryContainer
                    }
                    addView(headerBadge, lp(WRAP, WRAP, r = dp(14)))
                    addView(text("テーマカラー", Type.HeadlineMediumE, s.onSurface, 2).also { onSurfTexts.add(it) }, lp(0, WRAP, 1f))
                }, lp(b = dp(12)))
                addView(text("気分に合う色とモードを選びましょう。", Type.BodyMedium, s.onSurfaceVariant).also { varTexts.add(it) }, lp(b = dp(18)))
                addView(previewWrap, lp(MATCH, dp(130), b = dp(18)))
                buildControls(this)
            }
            scroll.addView(col)
            portFrame.addView(scroll, lp(MATCH, 0, 1f))
            val bar = hbox {
                setPadding(dp(24), dp(10), dp(24), dp(18))
                addView(View(context), lp(0, 1, 1f))
                addView(M3Button(context, "次へ", BtnStyle.FILLED, BtnSize.M).apply { setOnClickListener { next() } })
            }
            portFrame.addView(bar, lp())
            Insets.applyPadding(portFrame, left = true, top = true, right = true, bottom = true)
            frame = portFrame
        }

        liveThemeUpdater = {
            val sc = Theme.scheme
            headerBadge.containerColor = sc.primaryContainer; headerBadge.iconColor = sc.onPrimaryContainer
            previewBg.bgd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(sc.primaryContainer, sc.tertiaryContainer, sc.surfaceContainerHigh)).apply {
                cornerRadius = dpf(Shape.XL)
            }
            previewGlass.tint = Theme.frostTint(sc)
            previewGlass.markDirty()
            previewArt.bgd = shape(sc.tertiaryContainer, Shape.L)
            previewArtIcon.bgd = IconDrawable(Ic.NOTE, sc.onTertiaryContainer)
            previewPlay.containerColor = sc.primary; previewPlay.iconColor = sc.onPrimary
            previewWave.activeColor = sc.primary; previewWave.inactiveColor = sc.secondaryContainer; previewWave.invalidate()
            val sSol = Theme.appThemeP.coerceIn(0f, 1f)
            val sGr = Theme.graphiteAppP.coerceIn(0f, 1f)
            val sEv = Theme.everythingAppP.coerceIn(0f, 1f)
            card.bgd = shape(sc.surfaceContainer, Shape.XL * Theme.materialAppP + 16f * sSol + 14f * sGr + 12f * sEv)
            onSurfTexts.forEach { it.setTextColor(sc.onSurface) }
            varTexts.forEach { it.setTextColor(sc.onSurfaceVariant) }
        }
        return frame
    }

    /** Modular Now Playing theme picker (pinned left live preview in landscape, stacked preview in portrait). */
    private fun playerTheme(): View {
        val s = Theme.scheme
        val land = isLand
        val preview = PlayerThemePreviewView(this)
        val initSol = Theme.appThemeP.coerceIn(0f, 1f)
        val initGr = Theme.graphiteAppP.coerceIn(0f, 1f)
        val initEv = Theme.everythingAppP.coerceIn(0f, 1f)

        val themeCard = vbox {
            bgd = shape(s.surfaceContainer, Shape.XL * Theme.materialAppP + 16f * initSol + 14f * initGr + 12f * initEv)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(text("アプリ全体のテーマ", Type.LabelLarge, s.onSurfaceVariant), lp(b = dp(8)))
            addView(
                ConnectedGroup(
                    context,
                    listOf("Material" to Ic.PALETTE, "Solid" to Ic.FULLSCREEN, "Graphite" to Ic.SQUARE, "Everything" to Ic.DOT_GRID),
                    AppTheme.pickerIndex(Prefs.appTheme),
                ) { i ->
                    Prefs.appTheme = AppTheme.fromPickerIndex(i)
                    preview.syncState(animate = true, focus = PreviewFocus.FULL)
                    Theme.transitionTo(this@SetupActivity)
                    Insets.setup(this@SetupActivity)
                },
                lp(b = dp(14)),
            )
            addView(text("タブのデザイン", Type.LabelLarge, s.onSurfaceVariant), lp(b = dp(8)))
            addView(ConnectedGroup(context, listOf("デフォルト" to null, "フローティング" to null), Prefs.tabBarStyle) { i ->
                Prefs.tabBarStyle = i
                preview.syncState(animate = true, focus = PreviewFocus.TAB_BAR)
            }, lp(b = dp(14)))
            addView(text("ジャケット表示", Type.LabelLarge, s.onSurfaceVariant), lp(b = dp(8)))
            addView(ConnectedGroup(context, listOf("Material" to Ic.ALBUM, "Solid" to Ic.FULLSCREEN, "Lean" to Ic.SQUARE, "Everything" to Ic.DOT_GRID), Prefs.playerArtTheme) { i ->
                Prefs.playerArtTheme = i
                preview.syncState(animate = true, focus = PreviewFocus.ARTWORK)
            }, lp(b = dp(14)))
            addView(text("コントロール", Type.LabelLarge, s.onSurfaceVariant), lp(b = dp(8)))
            addView(ConnectedGroup(context, listOf("Material" to Ic.NOTE, "Solid" to Ic.PLAY, "Lean" to Ic.CIRCLE_PLAY, "Everything" to Ic.DOT_GRID), Prefs.playerCtrlTheme) { i ->
                Prefs.playerCtrlTheme = i
                preview.syncState(animate = true, focus = PreviewFocus.CONTROLS)
            }, lp(b = dp(10)))

            val wavePosBox = vbox {
                addView(text("波形の表示位置", Type.LabelLarge, s.onSurfaceVariant), lp(t = dp(4), b = dp(8)))
                addView(ConnectedGroup(context, listOf("上側のみ" to null, "下側のみ" to null, "両方" to null), Prefs.seekWaveformPos) { i ->
                    Prefs.seekWaveformPos = i
                    preview.syncState(animate = true, focus = PreviewFocus.CONTROLS)
                }, lp(b = dp(4)))
            }
            val wavePosWrap = Collapsible(context, wavePosBox, initiallyExpanded = Prefs.seekWaveform)
            val waveRow = hbox {
                setPadding(dp(2), dp(10), dp(2), dp(6))
                addView(View(context).apply { bgd = IconDrawable(Ic.WAVEFORM, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(10)))
                addView(vbox {
                    addView(text("シークバーに音量波形を表示", Type.TitleSmall, s.onSurface))
                    addView(text("どのテーマでも曲の音量に合わせた波形を表示", Type.BodySmall, s.onSurfaceVariant))
                }, lp(0, WRAP, 1f, r = dp(8)))
                val sw = M3Switch(context).apply {
                    setInitial(Prefs.seekWaveform)
                    onChange = { on ->
                        Prefs.seekWaveform = on
                        wavePosWrap.setExpanded(on, animate = true)
                        preview.syncState(animate = true, focus = PreviewFocus.CONTROLS)
                    }
                }
                addView(sw)
                setOnClickListener { sw.performClick() }
            }
            addView(waveRow)
            addView(wavePosWrap, lp(MATCH, if (Prefs.seekWaveform) WRAP else 0))

            addView(
                app.soniva.screens.SettingsScreen.buildSpectrumSettingsSection(
                    ctx = context,
                    horizontalInsetDp = 0,
                    onChanged = {
                        preview.syncState(animate = true, focus = PreviewFocus.SPECTRUM)
                    },
                    onResetDone = {
                        Snack.show(root, "スペクトラム設定をリセットしました")
                    },
                ),
                lp(MATCH, WRAP, t = dp(4)),
            )
        }

        val view: View = if (land) {
            val split = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            // Symmetric top/bottom padding places the dual-phone preview at exact vertical center (H / 2)
            // while clearing both the top stepper bar and bottom gesture indicator.
            val symV = maxOf(Insets.top + dp(42), Insets.bottom + dp(42))
            val pStage = EdgeFadeFrame(this, topDp = 0f, bottomDp = 0f, rightDp = 16f).apply {
                setPadding(dp(12), symV, 0, symV)
                addView(preview, flp(MATCH, MATCH, Gravity.CENTER))
            }
            split.addView(pStage, LinearLayout.LayoutParams(0, MATCH, 0.43f))

            val rightPane = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, Insets.top + dp(42), 0, Insets.bottom)
            }
            val rightScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
            val rightCol = vbox {
                setPadding(dp(10), dp(6), dp(24), dp(14))
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    val badge = ScallopedBadge(context, Ic.ALBUM, 44, 20, 8).apply {
                        containerColor = s.primaryContainer; iconColor = s.onPrimaryContainer
                    }
                    addView(badge, lp(WRAP, WRAP, r = dp(12)))
                    addView(vbox {
                        addView(text("再生画面のテーマ", Type.HeadlineSmallE, s.onSurface, 1))
                        addView(text("ジャケットとコントロールを自由に組み合わせられます。", Type.BodySmall, s.onSurfaceVariant, 2))
                    }, lp(0, WRAP, 1f))
                }, lp(b = dp(12)))
                addView(themeCard)
            }
            rightScroll.addView(rightCol)
            val rightFade = EdgeFadeFrame(this, topDp = 12f, bottomDp = 16f, leftDp = 12f).apply {
                addView(rightScroll, flp(MATCH, MATCH))
            }
            rightPane.addView(rightFade, lp(MATCH, 0, 1f))

            val bar = hbox {
                setPadding(dp(10), dp(6), dp(24), dp(10))
                addView(View(context), lp(0, 1, 1f))
                addView(M3Button(context, "次へ", BtnStyle.FILLED, BtnSize.M).apply { setOnClickListener { next() } })
            }
            rightPane.addView(bar, lp())
            split.addView(rightPane, LinearLayout.LayoutParams(0, MATCH, 0.57f))
            Insets.applyPadding(split, left = true, top = false, right = true, bottom = false)
            split
        } else {
            val previewH = (resources.displayMetrics.heightPixels * 0.30f).toInt().coerceIn(dp(180), dp(255))
            scaffold(
                Ic.ALBUM,
                "再生画面のテーマ",
                "ジャケット表示とコントロールのデザインをそれぞれ自由に組み合わせられます。",
                secondary = null,
            ) {
                val stage = EdgeFadeFrame(context, topDp = 14f, bottomDp = 18f).apply {
                    setPadding(0, dp(2), 0, dp(6))
                    addView(preview, flp(MATCH, MATCH, Gravity.CENTER))
                }
                addView(stage, lp(MATCH, previewH, b = dp(12)))
                addView(themeCard)
            }
        }

        liveThemeUpdater = {
            val sc = Theme.scheme
            val solP = Theme.appThemeP.coerceIn(0f, 1f)
            val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
            val evP = Theme.everythingAppP.coerceIn(0f, 1f)
            themeCard.bgd = shape(sc.surfaceContainer, Shape.XL * Theme.materialAppP + 16f * solP + 14f * grP + 12f * evP)
            preview.refreshTheme()
        }
        return view
    }

    /** Unified notification permission setup step. */
    private fun permissions(): View {
        val s = Theme.scheme
        val needNotif = Build.VERSION.SDK_INT >= 33
        val notifGranted = !needNotif || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED
        return scaffold(Ic.NOTIF, "通知とロック画面", "再生中の曲を通知やロック画面から操作できるようにします。", secondary = null) {
            // Notification preview + grant card (copyright-free sample)
            addView(vbox {
                bgd = shape(s.surfaceContainerHigh, Shape.XL)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                addView(hbox {
                    val cover = FrameLayout(context).apply {
                        bgd = shape(s.primaryContainer, Shape.M)
                        addView(View(context).apply { bgd = IconDrawable(Ic.NOTE, s.onPrimaryContainer) }, flp(dp(20), dp(20), Gravity.CENTER))
                    }
                    addView(cover, lp(dp(42), dp(42), r = dp(12)))
                    addView(vbox {
                        addView(text("Morning Lo-Fi", Type.TitleSmall, s.onSurface, 1))
                        addView(text("Soniva Sound", Type.BodySmall, s.onSurfaceVariant, 1))
                    }, lp(0, WRAP, 1f))
                    addView(View(context).apply { bgd = IconDrawable(Ic.PREV, s.onSurface) }, lp(dp(22), dp(22), r = dp(10)))
                    addView(View(context).apply { bgd = IconDrawable(Ic.PAUSE, s.onSurface) }, lp(dp(22), dp(22), r = dp(10)))
                    addView(View(context).apply { bgd = IconDrawable(Ic.NEXT, s.onSurface) }, lp(dp(22), dp(22)))
                })
                addView(hbox {
                    addView(text(
                        if (notifGranted) "✓ 通知・ロック画面コントロールは利用できます" else "通知の許可が必要です（Android 13+）",
                        Type.LabelMedium, if (notifGranted) s.primary else s.onSurfaceVariant
                    ), lp(0, WRAP, 1f))
                    if (!notifGranted && Build.VERSION.SDK_INT >= 33) {
                        addView(M3Button(context, "許可する", BtnStyle.TONAL, BtnSize.XS).apply {
                            setOnClickListener { requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 11) }
                        })
                    }
                }, lp(t = dp(12)))
            }, lp(b = dp(12)))
        }
    }

    /** Playback, Stream/Region (matching Settings -> 再生と動作) and opt-in Dedicated Device Launcher mode. */
    private fun playbackAndDevice(): View {
        val s = Theme.scheme
        return scaffold(
            Ic.EQUALIZER,
            "再生と端末設定",
            "オーディオ再生・ストリーム方式・専用端末ランチャー設定をまとめて整えます（あとから設定で変更できます）。",
            secondary = null
        ) {
            fun sectionTitle(label: String) = addView(text(label, Type.LabelLarge, s.primary), lp(l = dp(8), t = dp(4), b = dp(8)))
            fun card(block: LinearLayout.() -> Unit) = addView(vbox {
                bgd = shape(s.surfaceContainer, Shape.XL)
                setPadding(0, dp(4), 0, dp(4))
                block()
            }, lp(MATCH, WRAP, b = dp(14)))

            // 1) オーディオと再生 (exact mirror of SettingsScreen)
            sectionTitle("オーディオと再生")
            card {
                val dseeModeBox = vbox {
                    addView(text("高音質補完モード", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(2), b = dp(8)))
                    addView(ConnectedGroup(context, listOf("ナチュラル" to null, "クリア" to null, "ダイナミック" to null), Prefs.dseeMode) { i ->
                        Prefs.dseeMode = i
                        Player.refreshAudioEffects()
                    }, lp(l = dp(16), r = dp(16), b = dp(10)))
                }
                val dseeModeWrap = Collapsible(context, dseeModeBox, initiallyExpanded = Prefs.dseeEnabled)
                addView(switchRow(Ic.SPARKLE, "DSEE 高音質補完", "圧縮音源で削られた高域倍音とアタック感をリアルタイム復元", Prefs.dseeEnabled) { on ->
                    Prefs.dseeEnabled = on
                    dseeModeWrap.setExpanded(on, animate = true)
                    Player.refreshAudioEffects()
                })
                addView(dseeModeWrap, lp(MATCH, if (Prefs.dseeEnabled) WRAP else 0))

                addView(switchRow(Ic.EQUALIZER, "音量の平均化", "曲ごとの音量差を自動で均一化", Prefs.normalizeAudio) {
                    Prefs.normalizeAudio = it
                    Player.refreshAudioEffects()
                })
                addView(switchRow(Ic.FAST_FORWARD, "アウトロ後の空白をスキップ", "曲末の長い無音を自動検出して次の曲へ進みます", Prefs.skipOutroSilence) {
                    Prefs.skipOutroSilence = it
                    Player.refreshAudioEffects()
                })
                addView(hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    addView(View(context).apply { bgd = IconDrawable(Ic.HISTORY, s.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(14)))
                    addView(vbox {
                        addView(text("ダブルタップのスキップ秒数", Type.BodyLarge, s.onSurface))
                        addView(text("ジャケット端の送り・戻し幅（長押しで ±5秒）", Type.BodySmall, s.onSurfaceVariant, 2))
                    }, lp(0, WRAP, 1f, r = dp(10)))
                    addView(StepCounter(context, Prefs.seekStepSec, 1, 60, "秒") {
                        Prefs.seekStepSec = it
                    }, lp(WRAP, WRAP))
                }, lp(MATCH, WRAP))
                addView(switchRow(Ic.CLOSE, "タスクキルで再生を停止", "アプリを履歴から終了すると再生も停止します", Prefs.stopOnTaskKill) {
                    Prefs.stopOnTaskKill = it
                })
            }

            // 1b) 歌詞表示 (center alignment & font size)
            sectionTitle("歌詞")
            card {
                addView(switchRow(Ic.LYRICS, "歌詞を中央揃えにする", "再生画面の歌詞を中央寄せで表示します", Prefs.lyricsCenterAlign) {
                    Prefs.lyricsCenterAlign = it
                })
                addView(text("歌詞の文字サイズ", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(6), b = dp(8)))
                addView(
                    ConnectedGroup(
                        context,
                        listOf("小" to null, "標準" to null, "大" to null, "特大" to null),
                        Prefs.lyricsFontSize,
                    ) { idx ->
                        Prefs.lyricsFontSize = idx
                    },
                    lp(l = dp(16), r = dp(16), b = dp(10)),
                )
            }

            // 2) ストリームと地域 (exact mirror of SettingsScreen)
            sectionTitle("ストリームと地域")
            card {
                addView(text("コンテンツの地域・言語", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(10), b = dp(8)))
                addView(ConnectedGroup(context, listOf("日本 (JP)" to null, "米国 (US)" to null, "端末設定" to null), Prefs.contentRegion) {
                    Prefs.contentRegion = it
                }, lp(l = dp(16), r = dp(16), b = dp(8)))
                addView(switchRow(Ic.QUALITY, "データセーバー", "低ビットレートで再生", Prefs.lowQuality) {
                    Prefs.lowQuality = it
                    Player.clearStreamCache()
                })
                addView(text("ストリーム方式", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(10), b = dp(8)))
                addView(ConnectedGroup(context, listOf("自動", "高音質", "AAC").map { it to null }, Prefs.streamMode) {
                    Prefs.streamMode = it
                    Player.clearStreamCache()
                }, lp(l = dp(16), r = dp(16), b = dp(8)))
                addView(text("自動: Android 5.0 以上は高音質 Opus/MP4 先読み、4.x は AAC (ADTS) 変換で再生します。", Type.BodySmall, s.onSurfaceVariant), lp(l = dp(16), r = dp(16), b = dp(10)))
            }

            // 3) 専用端末モード（ホームランチャー） — disabled by default so normal devices never see launcher prompts
            sectionTitle("専用端末モード（ホームランチャー）")
            lateinit var launcherSubWrap: Collapsible
            val statusTv = text("", Type.LabelMedium, s.primary)
            fun updateStatus() {
                val isDef = LauncherMode.isDefaultHome(this@SetupActivity)
                statusTv.text = if (isDef) "✓ デフォルトのホームアプリに設定済み（ライブラリ右上にアプリ一覧が表示されます）"
                else "下のボタンから Soniva をホームアプリに選ぶと専用端末として使えます"
                statusTv.setTextColor(if (isDef) s.primary else s.onSurfaceVariant)
            }
            launcherStatusUpdater = ::updateStatus
            updateStatus()

            val subBox = vbox {
                setPadding(dp(14), dp(2), dp(14), dp(12))
                addView(statusTv, lp(MATCH, WRAP, b = dp(10)))
                addView(M3Button(context, "デフォルトのホームアプリに設定", BtnStyle.TONAL, BtnSize.S, Ic.HOME).apply {
                    setOnClickListener { LauncherMode.openHomeChooser(this@SetupActivity) }
                }, lp(MATCH, dp(42)))
            }
            launcherSubWrap = Collapsible(this@SetupActivity, subBox, initiallyExpanded = Prefs.launcherMode)
            card {
                addView(switchRow(
                    Ic.HOME,
                    "Soniva をホームランチャーにする",
                    "OFF の間はホーム操作時にランチャー選択確認は出ません。古い端末を音楽専用機にする場合のみ ON にしてください。",
                    Prefs.launcherMode
                ) { on ->
                    LauncherMode.setEnabled(this@SetupActivity, on)
                    launcherSubWrap.setExpanded(on, animate = true)
                    updateStatus()
                })
                addView(launcherSubWrap, lp(MATCH, if (Prefs.launcherMode) WRAP else 0))
            }
        }
    }

    private fun serviceMode(): View {
        val s = Theme.scheme
        return scaffold(
            Ic.EXPLORE,
            "音楽サービスの使い方",
            "YouTube Music と SoundCloud の表示方法を選びます（あとから設定で変更できます）。",
            primary = "次へ",
            secondary = null
        ) {
            val modes = listOf(
                ServicePolicy.MODE_MIX to Triple(Ic.GRID, "すべて混ぜる（おすすめ）", "ホームや検索結果に両方の曲をまとめて表示"),
                ServicePolicy.MODE_SWITCH to Triple(Ic.SWAP, "モード切替", "上部のスイッチでサービスを切り替え"),
                ServicePolicy.MODE_SINGLE to Triple(Ic.CHECK, "どちらかに絞る", "片方のサービスだけを表示（ソース表記も自動で非表示）")
            )
            val cards = ArrayList<LinearLayout>()
            val iconBoxes = ArrayList<FrameLayout>()
            val iconViews = ArrayList<View>()
            val checks = ArrayList<View>()

            lateinit var singleWrap: Collapsible

            fun refreshCards() {
                val cur = Prefs.serviceMode
                modes.forEachIndexed { idx, (modeId, info) ->
                    val on = modeId == cur
                    cards[idx].bgd = if (on) shape(s.primaryContainer, Shape.XL) else shape(s.surfaceContainerHigh, Shape.XL)
                    iconBoxes[idx].bgd = shape(if (on) s.primary else s.secondaryContainer, 999f)
                    iconViews[idx].bgd = IconDrawable(info.first, if (on) s.onPrimary else s.onSecondaryContainer)
                    checks[idx].visibility = if (on) View.VISIBLE else View.INVISIBLE
                }
                singleWrap.setExpanded(cur == ServicePolicy.MODE_SINGLE, animate = true)
            }

            modes.forEach { (modeId, info) ->
                val (ic, title, sub) = info
                lateinit var ib: FrameLayout
                lateinit var iv: View
                lateinit var ck: View
                val card = hbox {
                    setPadding(dp(16), dp(14), dp(14), dp(14))
                    ib = FrameLayout(context)
                    iv = View(context)
                    ib.addView(iv, flp(dp(20), dp(20), Gravity.CENTER))
                    addView(ib, lp(dp(42), dp(42), r = dp(14)))
                    addView(vbox {
                        addView(text(title, Type.TitleMedium, s.onSurface))
                        addView(text(sub, Type.BodySmall, s.onSurfaceVariant))
                    }, lp(0, WRAP, 1f, r = dp(8)))
                    ck = View(context).apply { bgd = IconDrawable(Ic.CHECK, s.primary) }
                    addView(ck, lp(dp(22), dp(22)))
                    setOnClickListener {
                        Prefs.serviceMode = modeId
                        refreshCards()
                    }
                    Press.attach(this, 0.97f)
                }
                cards.add(card); iconBoxes.add(ib); iconViews.add(iv); checks.add(ck)
                addView(card, lp(b = dp(10)))
            }

            val singleBox = vbox {
                setPadding(0, dp(6), 0, dp(4))
                addView(text("使用するサービスを選択", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(4), b = dp(10)))
                addView(ConnectedGroup(context, listOf("YouTube Music" to Ic.PLAY, "SoundCloud" to Ic.CLOUD), Prefs.singleService) { i ->
                    Prefs.singleService = i
                })
            }
            singleWrap = Collapsible(context, singleBox, initiallyExpanded = Prefs.serviceMode == ServicePolicy.MODE_SINGLE)
            addView(singleWrap, lp(MATCH, if (Prefs.serviceMode == ServicePolicy.MODE_SINGLE) WRAP else 0))

            addView(vbox {
                bgd = shape(s.surfaceContainerHigh, Shape.XL)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                addView(switchRow(Ic.FOLDER, "ローカルメディアを使用", "端末内の音声ファイルを表示・再生できるようにします", Prefs.localMediaEnabled) { on ->
                    Prefs.localMediaEnabled = on
                    if (!on && Prefs.activeService == ServicePolicy.SVC_LOCAL) {
                        Prefs.activeService = ServicePolicy.SVC_YTM
                    }
                })
            }, lp(MATCH, WRAP, t = dp(8)))

            refreshCards()
        }
    }

    /** Option A: adapts to Step 4 — single dedicated page when restricted, or 1 unified 2-card page when both are enabled. */
    private fun musicAccounts(): View {
        if (Prefs.serviceMode == ServicePolicy.MODE_SINGLE) {
            return if (Prefs.singleService == ServicePolicy.SVC_SC) soundcloud() else google()
        }
        val s = Theme.scheme
        val anyLogged = Prefs.loggedIn || Prefs.scLoggedIn
        val ytmDone: (Result<String>) -> Unit = { r ->
            r.onSuccess { app.soniva.player.Player.syncLikedIds(); refresh(); Snack.show(root, "$it としてログインしました") }
            r.onFailure { if (it !is AccountUi.CancelledException) Snack.show(root, it.message ?: "ログインに失敗しました") }
        }
        val scDone: (Result<String>) -> Unit = { r ->
            r.onSuccess { app.soniva.player.Player.syncLikedIds(); refresh(); Snack.show(root, "SoundCloud: $it としてログインしました") }
            r.onFailure { if (it !is AccountUi.CancelledException) Snack.show(root, it.message ?: "ログインに失敗しました") }
        }
        return scaffold(
            Ic.ACCOUNT,
            "アカウント連携",
            "利用するサービスにログインすると、ライブラリやいいねが同期されます（未ログインでも再生できます）。",
            primary = "次へ",
            secondary = if (anyLogged) null else "スキップ"
        ) {
            if (Prefs.loggedIn) {
                val sub = "YouTube Music 連携済み" + if (Prefs.ytHandle.isNotEmpty()) " • ${Prefs.ytHandle}" else ""
                addView(accountCard(Ic.PLAY, Prefs.ytName, sub, Prefs.ytPhoto) { Accounts.signOutGoogle(); app.soniva.player.Player.syncLikedIds(); refresh() }, lp(b = dp(12)))
            } else {
                addView(optionRow(Ic.PLAY, "YouTube Music にログイン", "Google・外部ブラウザ・QRコードなどから選択") {
                    showYtmLoginSheet(ytmDone)
                }, lp(b = dp(12)))
            }

            if (Prefs.scLoggedIn) {
                addView(accountCard(Ic.CLOUD, Prefs.scName.ifEmpty { "SoundCloud" }, "SoundCloud 連携済み • いいね・プレイリスト同期", Prefs.scAvatar) {
                    Accounts.signOutSoundCloud(); app.soniva.player.Player.syncLikedIds(); refresh()
                }, lp(b = dp(12)))
            } else {
                addView(optionRow(Ic.CLOUD, "SoundCloud にログイン", "アプリ内ログイン・OAuth トークン貼り付け") {
                    showScLoginSheet(scDone)
                }, lp(b = dp(12)))
            }

            addView(text("ログイン情報は端末内にのみ保存されます。", Type.BodySmall, s.onSurfaceVariant), lp(t = dp(4)))
        }
    }

    private fun showYtmLoginSheet(done: (Result<String>) -> Unit) {
        var dlg: M3Dialog? = null
        val picker = AccountUi.buildGoogleLoginChoices(
            act = this@SetupActivity,
            isAddAccount = false,
            onDismiss = { dlg?.dismiss() },
            onDiscord = { Snack.show(root, "Discord: $it") },
            done = done,
        )
        dlg = M3Dialog(this).icon(Ic.PLAY).title("YouTube Music にログイン").view(picker)
            .button("キャンセル") { it.dismiss() }.show()
    }

    private fun showScLoginSheet(done: (Result<String>) -> Unit) {
        var dlg: M3Dialog? = null
        val list = vbox {
            addView(optionRow(Ic.CLOUD, "SoundCloud でログイン", if (Build.VERSION.SDK_INT >= 21) "アプリ内ブラウザでログイン" else "Android 5.0 以上推奨") {
                dlg?.dismiss(); AccountUi.soundCloudLogin(this@SetupActivity, done)
            }, lp(b = dp(8)))
            addView(optionRow(Ic.PASTE, "OAuth トークンを貼り付け", "PC ブラウザの oauth_token Cookie で連携") {
                dlg?.dismiss(); AccountUi.pasteSoundCloudToken(this@SetupActivity, done)
            })
        }
        dlg = M3Dialog(this).icon(Ic.CLOUD).title("SoundCloud にログイン").view(list)
            .button("キャンセル") { it.dismiss() }.show()
    }

    private fun google(): View {
        val s = Theme.scheme
        val logged = Prefs.loggedIn
        return scaffold(Ic.ACCOUNT, "YouTube Music", "Google アカウントでログインするとライブラリ・高評価・プレイリストが同期されます。",
            primary = "次へ", secondary = if (logged) null else "スキップ") {
            if (logged) {
                addView(accountCard(Ic.ACCOUNT, Prefs.ytName, Prefs.ytHandle.ifEmpty { "ログイン済み" }, Prefs.ytPhoto) { Accounts.signOutGoogle(); app.soniva.player.Player.syncLikedIds(); refresh() }, lp(b = dp(12)))
                addView(text("✓ ライブラリを同期できます", Type.LabelLarge, s.primary))
            } else {
                val done: (Result<String>) -> Unit = { r ->
                    r.onSuccess { app.soniva.player.Player.syncLikedIds(); refresh(); Snack.show(root, "$it としてログインしました") }
                    r.onFailure { if (it !is AccountUi.CancelledException) Snack.show(root, it.message ?: "ログインに失敗しました") }
                }
                addView(
                    AccountUi.buildGoogleLoginChoices(
                        act = this@SetupActivity,
                        isAddAccount = false,
                        onDismiss = null,
                        onDiscord = { Snack.show(root, "Discord: $it") },
                        done = done,
                    ),
                    lp(b = dp(16)),
                )
                addView(text("ログイン情報は端末内にのみ保存されます。", Type.BodySmall, s.onSurfaceVariant))
            }
        }
    }

    private fun soundcloud(): View {
        val s = Theme.scheme
        val logged = Prefs.scLoggedIn
        return scaffold(Ic.CLOUD, "SoundCloud", "SoundCloud アカウントでログインすると、いいねした曲やプレイリストを同期できます（未ログインでも検索・再生できます）。",
            primary = "次へ", secondary = if (logged) null else "スキップ") {
            if (logged) {
                addView(accountCard(Ic.CLOUD, Prefs.scName.ifEmpty { "SoundCloud" }, "連携済み • いいね・プレイリスト同期", Prefs.scAvatar) {
                    Accounts.signOutSoundCloud(); app.soniva.player.Player.syncLikedIds(); refresh()
                }, lp(b = dp(12)))
                addView(text("✓ SoundCloud ライブラリを同期できます", Type.LabelLarge, s.primary))
            } else {
                val done: (Result<String>) -> Unit = { r ->
                    r.onSuccess { app.soniva.player.Player.syncLikedIds(); refresh(); Snack.show(root, "SoundCloud: $it としてログインしました") }
                    r.onFailure { if (it !is AccountUi.CancelledException) Snack.show(root, it.message ?: "ログインに失敗しました") }
                }
                addView(optionRow(Ic.CLOUD, "SoundCloud でログイン", if (Build.VERSION.SDK_INT >= 21) "アプリ内ブラウザでログイン" else "Android 5.0 以上推奨") {
                    AccountUi.soundCloudLogin(this@SetupActivity, done)
                }, lp(b = dp(10)))
                addView(optionRow(Ic.PASTE, "OAuth トークンを貼り付け", "PC ブラウザの oauth_token Cookie で連携") {
                    AccountUi.pasteSoundCloudToken(this@SetupActivity, done)
                }, lp(b = dp(16)))
                addView(text("ログイン情報は端末内にのみ保存されます。", Type.BodySmall, s.onSurfaceVariant))
            }
        }
    }

    private fun discord(): View {
        val s = Theme.scheme
        val logged = Prefs.discordToken.isNotEmpty()
        return scaffold(
            Ic.DISCORD,
            "Discord 連携",
            "聴いている曲をプロフィールに「リスニング中」として表示できます。",
            secondary = if (logged) null else "スキップ",
            leftExtra = { addView(rpcPreview(), lp(b = if (isLand) 0 else dp(16))) },
        ) {
            if (logged) {
                addView(accountCard(Ic.DISCORD, Prefs.discordName.ifEmpty { "Discord" }, "接続済み", Prefs.discordAvatar) { DiscordRpc.logout(); refresh() }, lp(b = dp(8)))
                addView(vbox {
                    bgd = shape(s.surfaceContainer, Shape.XL)
                    addView(switchRow(Ic.GAME, "リッチプレゼンスを表示", "再生中の曲を Discord に共有", Prefs.discordRpc) { Prefs.discordRpc = it })
                })
            } else {
                val done: (Result<String>) -> Unit = { r ->
                    r.onSuccess { refresh(); Snack.show(root, "Discord: $it と連携しました") }
                    r.onFailure { if (it !is AccountUi.CancelledException) Snack.show(root, it.message ?: "連携に失敗しました") }
                }
                addView(optionRow(Ic.DISCORD, "Discord でログイン", if (Build.VERSION.SDK_INT >= 21) "アプリ内で直接ログイン" else "Android 5.0 以上推奨") { AccountUi.discordLogin(this@SetupActivity, done) }, lp(b = dp(10)))
                addView(optionRow(Ic.WIFI, "PC から設定", "同じ Wi-Fi の PC からトークンを送信") {
                    AccountUi.pcSetup(this@SetupActivity) { g, d -> d?.let(done); g?.onSuccess { Snack.show(root, "Google: $it") } }
                }, lp(b = dp(10)))
                addView(optionRow(Ic.PASTE, "トークンを貼り付け", "クリップボードから読み込み") { AccountUi.pasteToken(this@SetupActivity, done) }, lp(b = dp(14)))
                addView(text("⚠ ユーザートークンによるステータス更新は Discord の利用規約に抵触する可能性があります。自己責任でご利用ください。", Type.BodySmall, s.error))
            }
        }
    }

    /** Copyright-free Discord Rich Presence preview card. */
    private fun rpcPreview(): View {
        val dc = 0xFF5865F2.toInt()
        return vbox {
            bgd = shape(0xFF232428.toInt(), Shape.L)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(text("Soniva・YTMを再生中", Type.LabelMedium, 0xFFB5BAC1.toInt()), lp(b = dp(10)))
            addView(hbox {
                val art = FrameLayout(context).apply {
                    bgd = shape(dc, Shape.M)
                    addView(View(context).apply { bgd = IconDrawable(Ic.NOTE, 0xFFFFFFFF.toInt()) }, flp(dp(28), dp(28), Gravity.CENTER))
                }
                addView(art, lp(dp(58), dp(58), r = dp(14)))
                addView(vbox {
                    addView(text("Midnight Breeze", Type.TitleSmall, 0xFFF2F3F5.toInt()))
                    addView(text("Soniva Sound", Type.BodySmall, 0xFFDBDEE1.toInt()))
                    addView(hbox {
                        addView(text("1:12", Type.LabelSmall, 0xFFB5BAC1.toInt()))
                        addView(FrameLayout(context).apply {
                            bgd = shape(0xFF4E5058.toInt(), 2f)
                            addView(View(context).apply { bgd = shape(0xFFF2F3F5.toInt(), 2f) }, flp(dp(56), dp(4)))
                        }, lp(0, dp(4), 1f, l = dp(8), r = dp(8)))
                        addView(text("3:28", Type.LabelSmall, 0xFFB5BAC1.toInt()))
                    }, lp(t = dp(8)))
                }, lp(0, WRAP, 1f))
            })
        }
    }

    private fun finishPage(): View {
        val s = Theme.scheme
        val land = isLand
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hero = FrameLayout(this)
        val blob = MorphBlob(this).apply {
            colorCycle = true
            lobes = 10
            wobble = 0.08f
        }
        hero.addView(blob, flp(MATCH, MATCH))
        val ready = text(if (updateMode) "更新完了" else "準備完了", Type.DisplayLargeE, if (s.dark) 0xFFF3ECFF.toInt() else 0xFF211834.toInt()) { gravity = Gravity.CENTER }
        ready.setSingleLine()
        if (land || resources.configuration.screenWidthDp < 400) ready.textSize = if (land) 40f else 42f
        hero.addView(ready, flp(MATCH, WRAP, Gravity.CENTER))

        val parts = ArrayList<String>()
        parts.add(ServicePolicy.modeLabel())
        if (ServicePolicy.ytmEnabled()) parts.add("YTM: ${if (Prefs.loggedIn) Prefs.ytName else "ゲスト"}")
        if (ServicePolicy.scEnabled()) parts.add("SoundCloud: ${if (Prefs.scLoggedIn) Prefs.scName.ifEmpty { "連携済み" } else "未連携"}")
        parts.add("Discord: ${if (Prefs.discordToken.isNotEmpty()) Prefs.discordName else "未連携"}")
        val bottom = vbox(Gravity.CENTER_HORIZONTAL) {
            gravity = Gravity.CENTER
            if (updateMode) {
                val (prevBadge, nextBadge) = UpdateNotice.splitBadges(fromVersion, toVersion)
                val pill = object : LinearLayout(context) {
                    private val prevTv: TextView
                    private val prevChip: TextView?
                    private val arrowTv: TextView
                    private val nextTv: TextView
                    private val nextChip: TextView?

                    init {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        bgd = shape(s.surfaceContainerHigh, Shape.FULL)
                        setPadding(dp(16), dp(9), dp(16), dp(9))
                        prevTv = text(prevBadge.base, Type.LabelLarge, s.onSurfaceVariant, 1)
                        addView(prevTv)
                        prevChip = prevBadge.chip?.let { ch ->
                            app.soniva.ui.versionChannelChip(context, ch, prevBadge.channel, compact = true, muted = true).also {
                                addView(it, lp(WRAP, WRAP, l = dp(5)))
                            }
                        }
                        arrowTv = text("→", Type.LabelLarge, s.outline, 1)
                        addView(arrowTv, lp(WRAP, WRAP, l = dp(8), r = dp(8)))
                        nextTv = text(nextBadge.base, Type.LabelLarge, s.primary, 1) {
                            typeface = app.soniva.ui.Fonts.weight(700)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                        }
                        addView(nextTv)
                        nextChip = nextBadge.chip?.let { ch ->
                            app.soniva.ui.versionChannelChip(context, ch, nextBadge.channel, compact = true).also {
                                addView(it, lp(WRAP, WRAP, l = dp(5)))
                            }
                        }
                    }

                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val mode = MeasureSpec.getMode(widthMeasureSpec)
                        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                        val baseSp = 14f
                        val chipSp = 10f
                        prevTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp)
                        arrowTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp)
                        nextTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp)
                        prevChip?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, chipSp)
                        nextChip?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, chipSp)
                        if (mode != MeasureSpec.UNSPECIFIED && maxW > 0) {
                            val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                            super.onMeasure(uSpec, heightMeasureSpec)
                            val need = measuredWidth - paddingLeft - paddingRight
                            if (need > maxW && need > 1) {
                                val scale = (maxW.toFloat() / need.toFloat() * 0.97f).coerceIn(0.72f, 1f)
                                prevTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp * scale)
                                arrowTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp * scale)
                                nextTv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, baseSp * scale)
                                prevChip?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, (chipSp * scale).coerceAtLeast(8.5f))
                                nextChip?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, (chipSp * scale).coerceAtLeast(8.5f))
                            }
                        }
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }
                addView(pill, lp(WRAP, WRAP, l = dp(16), r = dp(16), b = dp(if (land) 18 else 24)))
            } else {
                addView(text("さあ、音楽を楽しみましょう", Type.HeadlineSmallE, s.onSurface) { gravity = Gravity.CENTER }, lp(b = dp(if (land) 18 else 24)))
            }
            val go = M3Button(context, "音楽を聴く", BtnStyle.FILLED, BtnSize.L, Ic.PLAY)
            go.setOnClickListener {
                Prefs.setupDone = true
                Prefs.lastSetupStamp = App.installStamp(this@SetupActivity)
                Prefs.lastAppVersion = App.versionName(this@SetupActivity)
                startActivity(Intent(this@SetupActivity, MainActivity::class.java))
                finish()
                @Suppress("DEPRECATION") overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
            addView(go, lp(WRAP, dp(if (land) 72 else 88)))
            addView(text(parts.joinToString(" • "), Type.LabelMedium, s.outline) { gravity = Gravity.CENTER }, lp(l = dp(20), r = dp(20), t = dp(if (land) 14 else 20)))
        }
        if (land) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(36), dp(24), dp(12))
            }
            row.addView(hero, LinearLayout.LayoutParams(0, MATCH, 0.48f))
            row.addView(bottom, LinearLayout.LayoutParams(0, WRAP, 0.52f))
            f.addView(row, lp(MATCH, 0, 1f))
        } else {
            f.addView(hero, lp(MATCH, 0, 1f, l = dp(16), r = dp(16), t = dp(48)))
            f.addView(bottom, lp(MATCH, WRAP, t = dp(12), b = dp(28)))
        }
        Insets.applyPadding(f, left = true, top = true, right = true, bottom = true)
        blob.scaleX = 0.5f; blob.scaleY = 0.5f; blob.alpha = 0f
        blob.springs.scale.snapTo(0.5f)
        blob.springs.scale.animateTo(1f, Motion.spatialSlow)
        blob.springs.alpha.animateTo(1f, Motion.effectsSlow)
        bottom.alpha = 0f; bottom.springs.ty.snapTo(dpf(if (land) 24f else 44f))
        bottom.postDelayed({ bottom.springs.ty.animateTo(0f, Motion.spatialDefault); bottom.springs.alpha.animateTo(1f, Motion.effectsSlow) }, 200)
        return f
    }
}
