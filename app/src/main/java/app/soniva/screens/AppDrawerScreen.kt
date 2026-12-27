package app.soniva.screens

import app.soniva.ui.bgd

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.soniva.App
import app.soniva.LauncherMode
import app.soniva.MainActivity
import app.soniva.ui.ColorMath
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.Insets
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.Press
import app.soniva.ui.Rows
import app.soniva.ui.Shape
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.dp
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.springs
import app.soniva.ui.text
import app.soniva.ui.type
import app.soniva.ui.vbox
import java.text.Collator
import java.util.Locale

/** Launcher App Drawer shown when Soniva is set as the device's default HOME app. */
class AppDrawerScreen(main: MainActivity) : ScrollScreen(main) {
    data class AppEntry(
        val label: String,
        val pkg: String,
        val activity: String,
        val icon: Drawable?,
    )

    private lateinit var gridBox: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchWrap: LinearLayout
    private var allApps: List<AppEntry> = emptyList()
    private var loaded = false

    override fun build(): View {
        val s = Theme.scheme
        val sysSettings = IconBtn(ctx, Ic.SETTINGS, IconStyle.STANDARD, 44, 21).apply {
            tint = s.onSurface
            setOnClickListener {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Throwable) {
                    main.snack("端末の設定を開けませんでした")
                }
            }
        }
        val f = scaffold("アプリ", showBack = true, actions = listOf(sysSettings))
        barThreshold = dp(56)

        column.addView(headerSpace())
        column.addView(ctx.text("アプリ一覧", Type.HeadlineMediumE, s.onSurface), lp(l = dp(20), t = dp(8), r = dp(20), b = dp(10)))

        searchInput = EditText(ctx).apply {
            type(Type.BodyLarge, s.onSurface)
            hint = "アプリを検索"
            setHintTextColor(s.onSurfaceVariant)
            background = null
            setSingleLine()
            setPadding(0, dp(10), 0, dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(cs: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(cs: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    if (loaded) renderGrid(e?.toString().orEmpty(), animate = false)
                }
            })
        }
        val clearBtn = IconBtn(ctx, Ic.CLOSE, IconStyle.STANDARD, 36, 18).apply {
            tint = s.onSurfaceVariant
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(cs: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(cs: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(e: Editable?) {
                clearBtn.visibility = if (e.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        })
        searchWrap = ctx.hbox(Gravity.CENTER_VERTICAL) {
            bgd = shape(s.surfaceContainerHigh, Shape.FULL)
            setPadding(dp(14), dp(2), dp(8), dp(2))
            addView(View(ctx).apply { bgd = IconDrawable(Ic.SEARCH, s.onSurfaceVariant, dp(20)) }, lp(dp(20), dp(20), r = dp(10)))
            addView(searchInput, lp(0, WRAP, 1f))
            addView(clearBtn, lp(dp(36), dp(36)))
        }
        column.addView(searchWrap, lp(MATCH, WRAP, l = dp(16), r = dp(16), b = dp(14)))

        gridBox = ctx.vbox()
        column.addView(gridBox, lp(MATCH, WRAP))
        loadApps()
        return f
    }

    private fun loadApps() {
        gridBox.removeAllViews()
        gridBox.addView(Rows.loading(ctx))
        App.bg({
            val pm = ctx.packageManager
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val resolved = if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
            } else {
                pm.queryIntentActivities(query, 0)
            }
            val ownPkg = ctx.packageName
            val seen = HashSet<String>()
            val collator = Collator.getInstance(Locale.getDefault())
            resolved.mapNotNull { ri ->
                val ai = ri.activityInfo ?: return@mapNotNull null
                if (ai.packageName == ownPkg) return@mapNotNull null
                val key = "${ai.packageName}/${ai.name}"
                if (!seen.add(key)) return@mapNotNull null
                val label = try { ri.loadLabel(pm)?.toString()?.trim().orEmpty() } catch (_: Throwable) { "" }
                    .ifEmpty { ai.packageName }
                val icon = try { ri.loadIcon(pm) } catch (_: Throwable) { null }
                AppEntry(label, ai.packageName, ai.name, icon)
            }.sortedWith { a, b -> collator.compare(a.label, b.label) }
        }) { r ->
            loaded = true
            allApps = r.getOrNull().orEmpty()
            renderGrid(searchInput.text?.toString().orEmpty(), animate = true)
        }
    }

    private fun renderGrid(query: String, animate: Boolean) {
        val s = Theme.scheme
        gridBox.removeAllViews()
        val q = query.trim().lowercase(Locale.ROOT)
        val filtered = if (q.isEmpty()) allApps else allApps.filter {
            it.label.lowercase(Locale.ROOT).contains(q) || it.pkg.lowercase(Locale.ROOT).contains(q)
        }
        if (filtered.isEmpty()) {
            val msg = if (q.isEmpty()) "起動できるアプリが見つかりませんでした" else "「$query」に一致するアプリはありません"
            gridBox.addView(Rows.empty(ctx, Ic.APPS_4, msg, ""))
            return
        }
        val cols = if (main.isLandscape) 6 else 4
        val availW = main.resources.displayMetrics.widthPixels - Insets.left - Insets.right
        val side = if (main.isLandscape) ((availW - dp(760)) / 2).coerceAtLeast(dp(12)) else dp(12)
        gridBox.setPadding(side, 0, side, dp(16))

        var row: LinearLayout? = null
        filtered.forEachIndexed { idx, app ->
            if (idx % cols == 0) {
                row = ctx.hbox(Gravity.TOP)
                gridBox.addView(row, lp(MATCH, WRAP, b = dp(14)))
            }
            val tile = ctx.vbox(Gravity.CENTER_HORIZONTAL) {
                setPadding(dp(4), dp(8), dp(4), dp(6))
                bgd = shape(ColorMath.withAlpha(s.surfaceContainerHigh, 0.0f), Shape.L)
                val iconHolder = FrameLayout(ctx).apply {
                    bgd = shape(s.surfaceContainerHigh, Shape.L)
                    if (app.icon != null) {
                        addView(ImageView(ctx).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setImageDrawable(app.icon)
                        }, flp(dp(44), dp(44), Gravity.CENTER))
                    } else {
                        addView(View(ctx).apply { bgd = IconDrawable(Ic.APPS_4, s.primary, dp(24)) }, flp(dp(24), dp(24), Gravity.CENTER))
                    }
                }
                addView(iconHolder, lp(dp(54), dp(54), b = dp(6)))
                addView(ctx.text(app.label, Type.LabelSmall, s.onSurface, 2) {
                    gravity = Gravity.CENTER_HORIZONTAL
                    ellipsize = TextUtils.TruncateAt.END
                }, lp(MATCH, WRAP))
                setOnClickListener { launchApp(app) }
                setOnLongClickListener { openAppInfo(app); true }
            }
            Press.attach(tile, 0.92f)
            row!!.addView(tile, lp(0, WRAP, 1f))
        }
        val rem = filtered.size % cols
        if (rem != 0 && row != null) {
            for (k in 0 until (cols - rem)) row!!.addView(View(ctx), lp(0, 1, 1f))
        }

        // Quick shortcut at bottom to switch home launcher anytime
        if (q.isEmpty()) {
            val switchBtn = ctx.hbox(Gravity.CENTER) {
                bgd = shape(s.surfaceContainerHigh, Shape.FULL)
                setPadding(dp(16), dp(11), dp(16), dp(11))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.HOME, s.primary, dp(18)) }, lp(dp(18), dp(18), r = dp(8)))
                addView(ctx.text("ホームアプリを変更", Type.LabelLarge, s.onSurface, 1))
                setOnClickListener { LauncherMode.openHomeChooser(ctx) }
            }
            Press.attach(switchBtn, 0.96f)
            gridBox.addView(switchBtn, lp(WRAP, WRAP, gravity = Gravity.CENTER_HORIZONTAL, t = dp(12), b = dp(12)))
        }

        if (animate) {
            gridBox.alpha = 0f
            gridBox.springs.alpha.snapTo(0f)
            gridBox.springs.alpha.animateTo(1f, Motion.effectsDefault)
            gridBox.springs.ty.snapTo(dp(20).toFloat())
            gridBox.springs.ty.animateTo(0f, Motion.spatialDefault)
        }
    }

    private fun launchApp(app: AppEntry) {
        val launched = try {
            val explicit = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(app.pkg, app.activity)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            ctx.startActivity(explicit)
            true
        } catch (_: Throwable) {
            try {
                val fallback = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(fallback)
                    true
                } else false
            } catch (_: Throwable) { false }
        }
        if (!launched) main.snack("「${app.label}」を起動できませんでした")
    }

    private fun openAppInfo(app: AppEntry) {
        try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.pkg, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (_: Throwable) { }
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        if (loaded) renderGrid(searchInput.text?.toString().orEmpty(), animate = false)
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        val s = Theme.scheme
        if (::searchWrap.isInitialized) searchWrap.bgd = shape(s.surfaceContainerHigh, Shape.FULL)
        if (::searchInput.isInitialized) {
            searchInput.setTextColor(s.onSurface)
            searchInput.setHintTextColor(s.onSurfaceVariant)
        }
        if (loaded) renderGrid(searchInput.text?.toString().orEmpty(), animate = false)
    }
}
