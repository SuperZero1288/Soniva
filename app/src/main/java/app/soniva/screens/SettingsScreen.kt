package app.soniva.screens

import app.soniva.ui.addCollapsible
import app.soniva.ui.bgd
import app.soniva.ui.springs

import android.animation.ValueAnimator
import android.annotation.TargetApi
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.soniva.App
import app.soniva.AppIconStyle
import app.soniva.AppTheme
import app.soniva.MainActivity
import app.soniva.Prefs
import app.soniva.ScreenWakePolicy
import app.soniva.ServicePolicy
import app.soniva.SetupActivity
import app.soniva.SpectrumParams
import app.soniva.auth.AccountService
import app.soniva.auth.AccountUi
import app.soniva.auth.Accounts
import app.soniva.auth.UnifiedAccountEntry
import app.soniva.discord.DiscordRpc
import app.soniva.model.Ref
import app.soniva.model.Song
import app.soniva.net.SoundCloud
import app.soniva.player.CustomEqStore
import app.soniva.player.EqPresets
import app.soniva.player.Player
import app.soniva.player.PlayerListener
import app.soniva.ui.ArtView
import app.soniva.ui.BtnSize
import app.soniva.ui.BtnStyle
import app.soniva.ui.Collapsible
import app.soniva.ui.M3Button
import app.soniva.ui.ColorMath
import app.soniva.ui.ConnectedGroup
import app.soniva.ui.EdgeFadeFrame
import app.soniva.ui.Fonts
import app.soniva.ui.GlassLayout
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.ImageLoader
import app.soniva.ui.Insets
import app.soniva.ui.StepCounter
import app.soniva.ui.M3Dialog
import app.soniva.ui.M3Slider
import app.soniva.ui.M3Switch
import app.soniva.ui.MATCH
import app.soniva.ui.Motion
import app.soniva.ui.PathParser
import app.soniva.ui.PlayerThemePreviewView
import app.soniva.ui.Press
import app.soniva.ui.PreviewFocus
import app.soniva.ui.Shape
import app.soniva.ui.Spring
import app.soniva.ui.Swatch
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lerp
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.text
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.HomeLayoutStore
import app.soniva.ui.SeasonStyle
import app.soniva.ui.themeBind
import app.soniva.ui.vbox
import java.io.File
import java.util.Locale
import android.appwidget.AppWidgetManager
import app.soniva.ui.WidgetPreviewView
import app.soniva.widget.JacketWidget
import app.soniva.widget.JacketWidgetMath
import app.soniva.widget.WidgetConfig
import app.soniva.widget.WidgetConfigActivity
import app.soniva.widget.WidgetKind

enum class SettingsCat(val label: String) {
    ACCOUNTS("アカウント"),
    DISCORD("Discord 連携"),
    APPEARANCE("外観とテーマ"),
    HOME_LAYOUT("ホームのレイアウト"),
    PLAYBACK("再生と動作"),
    EQUALIZER("イコライザー"),
    WIDGETS("ウィジェットの設定"),
    OTHER("Soniva について"),
}

class SettingsScreen(main: MainActivity, private val category: SettingsCat? = null) : ScrollScreen(main) {
    private lateinit var body: LinearLayout
    private val groupHeaders = ArrayList<TextView>()
    private val groupCards = ArrayList<View>()
    private val primaryTexts = ArrayList<TextView>()
    private val secondaryTexts = ArrayList<TextView>()
    private val badgePairs = ArrayList<Triple<View, View, String>>()
    private var heroCard: View? = null
    private val appIcons = ArrayList<View>()
    private var builtOnce = false
    private var discordPinnedWrap: LinearLayout? = null
    private var discordPinnedDivider: View? = null
    private var appearanceSplit: LinearLayout? = null
    private var appearancePreviewWrap: FrameLayout? = null
    private var appearanceScrollWrap: FrameLayout? = null
    private var appearancePreview: PlayerThemePreviewView? = null
    private var widgetPreview: WidgetPreviewView? = null
    private var builtForLand: Boolean? = null
    private var builtForCover: Boolean? = null
    private var lastCardSurfaceColor = 0
    private var lastCardThemeP = -1f
    private var lastCardGrP = -1f
    private var lastCardEvP = -1f
    private val solidInteractiveRows = HashSet<View>()
    private val solidRowDividers = ArrayList<View>()
    private val solidDisclosures = ArrayList<View>()
    private var discordRefreshFn: (() -> Unit)? = null
    private var discordProgressTickFn: (() -> Unit)? = null
    private var launcherStatusRefresh: (() -> Unit)? = null
    private var eqSummaryRefresh: (() -> Unit)? = null
    private var homeLayoutSummaryRefresh: (() -> Unit)? = null
    private var placedWidgetsRefresh: (() -> Unit)? = null
    private var cancelSupernovaHold: (() -> Unit)? = null
    private var widgetKind = WidgetKind.PLAYER
    private var discordTickRunning = false
    private val discordTickRunnable = object : Runnable {
        override fun run() {
            if (!discordTickRunning) return
            discordProgressTickFn?.invoke()
            App.main.postDelayed(this, 500L)
        }
    }
    private val discordPlayerListener = object : PlayerListener {
        override fun onPlayerState() {
            discordRefreshFn?.invoke()
            appearancePreview?.refreshTrack()
            widgetPreview?.refreshTheme()
        }
        override fun onQueueChanged() { discordRefreshFn?.invoke() }
    }
    private val statusListener: () -> Unit = { if (::body.isInitialized && (category == null || category == SettingsCat.DISCORD)) rebuild() }

    override fun build(): View {
        val f = scaffold(category?.label ?: "設定", true)
        barThreshold = dp(80)
        body = ctx.vbox()
        column.addView(body)
        rebuild()
        builtOnce = true
        DiscordRpc.statusListeners.add(statusListener)
        if (category == SettingsCat.DISCORD || category == SettingsCat.APPEARANCE || category == SettingsCat.WIDGETS) {
            Player.addListener(discordPlayerListener)
        }
        if (category == SettingsCat.DISCORD) {
            discordTickRunning = true
            App.main.postDelayed(discordTickRunnable, 500L)
        }
        return f
    }

    override fun onShown() {
        if (builtOnce && (category == null || category == SettingsCat.ACCOUNTS) && ::body.isInitialized) rebuild()
        if (category == SettingsCat.WIDGETS) {
            placedWidgetsRefresh?.invoke()
            widgetPreview?.refreshTheme(animate = false)
        }
        if (category == SettingsCat.PLAYBACK) {
            launcherStatusRefresh?.invoke()
            eqSummaryRefresh?.invoke()
        }
        if (category == SettingsCat.APPEARANCE) {
            homeLayoutSummaryRefresh?.invoke()
            appearancePreview?.refreshTrack()
            appearancePreview?.syncState(animate = false)
        }
        if (category == SettingsCat.DISCORD) {
            discordRefreshFn?.invoke()
            if (!discordTickRunning) {
                discordTickRunning = true
                App.main.postDelayed(discordTickRunnable, 500L)
            }
        }
    }

    override fun onOrientationChanged(landscape: Boolean) {
        super.onOrientationChanged(landscape)
        if (::body.isInitialized) {
            rebuild(landscape)
            animateOrientationSettle(appearanceSplit ?: body)
        }
    }

    fun onPostRotationLayout() {
        if (!::body.isInitialized) return
        val (nowLand, _) = resolveEffectiveLayout()
        val nowCover = !nowLand && main.isCoverCompact
        if ((builtForLand != null && builtForLand != nowLand) || (builtForCover != null && builtForCover != nowCover)) {
            rebuild(nowLand)
        } else {
            onInsetsChanged()
        }
    }

    override fun onInsetsChanged() {
        if (!::body.isInitialized) return
        val (nowLand, availW) = resolveEffectiveLayout()
        val nowCover = !nowLand && main.isCoverCompact
        if ((builtForLand != null && builtForLand != nowLand) || (builtForCover != null && builtForCover != nowCover)) {
            rebuild(nowLand)
            return
        }
        appearanceSplit?.let { split ->
            val coverLeft = nowCover && appearancePreview != null
            val topOff = Insets.top + dp(if (nowLand) 52 else if (coverLeft) 46 else 64)
            if (coverLeft) {
                split.setPadding(Insets.left, 0, Insets.right, 0)
                appearancePreviewWrap?.setPadding(dp(4), topOff, 0, main.bottomPad + dp(4))
                appearanceScrollWrap?.setPadding(0, topOff, 0, 0)
            } else if (nowLand) {
                val symV = maxOf(topOff - dp(6), Insets.bottom + dp(46))
                split.setPadding(Insets.left, 0, Insets.right, 0)
                appearancePreviewWrap?.setPadding(0, symV, 0, symV)
                appearanceScrollWrap?.setPadding(0, topOff, 0, 0)
            } else {
                split.setPadding(Insets.left, topOff, Insets.right, 0)
                appearancePreviewWrap?.setPadding(0, dp(2), 0, dp(6))
                appearanceScrollWrap?.setPadding(0, 0, 0, 0)
            }
            column.setPadding(0, 0, 0, main.bottomPad + dp(16))
        }
        discordPinnedWrap?.let { pinned ->
            val sol = AppTheme.isSolid()
            val sidePad = when {
                sol -> app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP)
                nowLand -> ((availW - dp(680)) / 2).coerceAtLeast(0)
                else -> 0
            }
            body.setPadding(sidePad, 0, sidePad, 0)
            val topOff = Insets.top + dp(if (nowLand) 52 else 64)
            pinned.setPadding(Insets.left + sidePad + dp(16), topOff + dp(6), Insets.right + sidePad + dp(16), 0)
        }
    }

    private fun resolveEffectiveLayout(landHint: Boolean = main.isLandscape): Pair<Boolean, Int> {
        val sol = AppTheme.isSolid()
        val (vpW, _) = main.viewportSize(landHint)
        val traits = app.soniva.ui.HigLayout.traitsOf(ctx, main.root, landHint)
        val land = if (sol) {
            ((!traits.isRegularHeight && traits.availWidthDp >= app.soniva.ui.HigLayout.MIN_LANDSCAPE_WIDTH_DP) || traits.isRegularWidth)
        } else landHint
        val availW = (vpW - Insets.left - Insets.right).coerceAtLeast(dp(240))
        return land to availW
    }

    override fun onDestroy() {
        cancelSupernovaHold?.invoke()
        cancelSupernovaHold = null
        discordTickRunning = false
        App.main.removeCallbacks(discordTickRunnable)
        Player.removeListener(discordPlayerListener)
        DiscordRpc.statusListeners.remove(statusListener)
        super.onDestroy()
    }

    private fun cardBg(s: app.soniva.ui.Scheme): GradientDrawable {
        val matP = Theme.materialAppP
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val rad = Shape.XL * matP + 16f * solP + 14f * grP + 12f * evP
        return shape(s.surfaceContainer, rad)
    }

    override fun onThemeChanged() {
        super.onThemeChanged()
        val s = Theme.scheme
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val hdrCol = ColorMath.blend(s.primary, s.onSurfaceVariant, (solP + grP + evP).coerceIn(0f, 1f))
        groupHeaders.forEach { hdr ->
            hdr.setTextColor(hdrCol)
            when {
                evP > 0.5f -> hdr.typeface = Fonts.geistMono(ctx)
                grP > 0.5f -> hdr.typeface = Fonts.geist(ctx, semiBold = true)
            }
        }
        if (s.surfaceContainer != lastCardSurfaceColor ||
            kotlin.math.abs(solP - lastCardThemeP) > 0.01f ||
            kotlin.math.abs(grP - lastCardGrP) > 0.01f ||
            kotlin.math.abs(evP - lastCardEvP) > 0.01f
        ) {
            lastCardSurfaceColor = s.surfaceContainer
            lastCardThemeP = solP
            lastCardGrP = grP
            lastCardEvP = evP
            groupCards.forEach { it.bgd = cardBg(s) }
        }
        val showSolAccessories = solP > 0.5f
        val divCol = ColorMath.withAlpha(s.outlineVariant, 0.42f)
        solidRowDividers.forEach { d ->
            d.setBackgroundColor(divCol)
            d.visibility = if (showSolAccessories) View.VISIBLE else View.GONE
        }
        val chevCol = ColorMath.withAlpha(s.onSurfaceVariant, 0.52f)
        solidDisclosures.forEach { c ->
            c.bgd = IconDrawable(Ic.CHEVRON_RIGHT, chevCol)
            c.visibility = if (showSolAccessories) View.VISIBLE else View.GONE
        }
        primaryTexts.forEach { it.setTextColor(s.onSurface) }
        secondaryTexts.forEach { it.setTextColor(s.onSurfaceVariant) }
        val badgeRad = Shape.M * Theme.materialAppP + 11f * solP + 10f * grP + 22f * evP
        badgePairs.forEachIndexed { idx, (box, iv, icon) ->
            val bg = when {
                evP > 0.5f || grP > 0.5f -> s.surfaceContainerHigh
                else -> when (idx % 3) { 0 -> s.primaryContainer; 1 -> s.tertiaryContainer; else -> s.secondaryContainer }
            }
            val fg = when {
                evP > 0.5f -> s.onSurface
                grP > 0.5f -> s.primary
                else -> when (idx % 3) { 0 -> s.onPrimaryContainer; 1 -> s.onTertiaryContainer; else -> s.onSecondaryContainer }
            }
            box.bgd = shape(bg, badgeRad)
            iv.bgd = IconDrawable(icon, fg)
        }
        appIcons.forEach { it.invalidate() }
        heroCard?.bgd = heroGradient(s)
        discordPinnedWrap?.setBackgroundColor(s.surface)
        discordPinnedDivider?.setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.45f))
        appearancePreview?.refreshTheme()
        widgetPreview?.refreshTheme()
        appearancePreviewWrap?.invalidate()
        appearanceScrollWrap?.invalidate()
    }

    private fun heroGradient(s: app.soniva.ui.Scheme): GradientDrawable {
        val matP = Theme.materialAppP
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val grTop = ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, 0.24f)
        val c1 = ColorMath.blend(ColorMath.blend(ColorMath.blend(s.primaryContainer, s.surfaceContainerHigh, if (s.dark) 0.25f else 0.10f), grTop, grP), s.surfaceContainer, evP)
        val c2 = ColorMath.blend(ColorMath.blend(ColorMath.blend(s.tertiaryContainer, s.surfaceContainer, if (s.dark) 0.35f else 0.20f), s.surfaceContainer, grP), s.surfaceContainer, evP)
        val c3 = ColorMath.blend(ColorMath.blend(s.surfaceContainerHigh, s.surfaceContainer, grP), s.surfaceContainer, evP)
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(c1, c2, c3)).apply {
            cornerRadius = dpf(Shape.XXL * matP + 14f * solP + 16f * grP + 12f * evP)
        }
    }

    private fun rebuild(landHint: Boolean = main.isLandscape) {
        val s = Theme.scheme
        body.removeAllViews()
        discordPinnedWrap?.let { scaffoldRoot.removeView(it) }
        discordPinnedWrap = null; discordPinnedDivider = null
        appearanceSplit?.let { split ->
            appearanceScrollWrap?.removeView(scroll)
            split.removeView(scroll)
            scaffoldRoot.removeView(split)
            if (scroll.parent == null) scaffoldRoot.addView(scroll, 0, flp(MATCH, MATCH))
        }
        appearanceSplit = null; appearancePreviewWrap = null; appearanceScrollWrap = null; appearancePreview = null; widgetPreview = null
        discordRefreshFn = null; discordProgressTickFn = null; launcherStatusRefresh = null; eqSummaryRefresh = null; homeLayoutSummaryRefresh = null
        extraScrollListener = null
        groupHeaders.clear(); groupCards.clear()
        primaryTexts.clear(); secondaryTexts.clear(); badgePairs.clear(); appIcons.clear()
        solidInteractiveRows.clear(); solidRowDividers.clear(); solidDisclosures.clear()
        heroCard = null

        val sol = AppTheme.isSolid()
        val (land, availW) = resolveEffectiveLayout(landHint)
        builtForLand = land
        builtForCover = !land && main.isCoverCompact
        column.setPadding(Insets.left, 0, Insets.right, main.bottomPad + dp(16))
        val sidePad = when {
            sol && category != SettingsCat.OTHER -> app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.READABLE_MAX_WIDTH_DP)
            sol -> app.soniva.ui.HigLayout.centeredGuideInsetPx(availW, Theme.density, app.soniva.ui.HigLayout.WIDE_MAX_WIDTH_DP)
            land && category != null && category != SettingsCat.OTHER -> ((availW - dp(680)) / 2).coerceAtLeast(0)
            else -> 0
        }
        body.setPadding(sidePad, 0, sidePad, 0)

        if (category == SettingsCat.DISCORD) {
            detachMorphTitle()
            pinTopBarVisible()
            topTitle.alpha = 1f
            buildDiscord(sidePad, land)
            body.addView(View(ctx), lp(h = dp(24)))
            return
        }

        if (category == SettingsCat.APPEARANCE) {
            detachMorphTitle()
            pinTopBarVisible()
            topTitle.alpha = 1f
            body.setPadding(0, 0, 0, 0)
            buildAppearancePinned(land)
            body.addView(View(ctx), lp(h = dp(24)))
            return
        }

        if (category == SettingsCat.WIDGETS) {
            detachMorphTitle()
            pinTopBarVisible()
            topTitle.alpha = 1f
            body.setPadding(0, 0, 0, 0)
            buildWidgetsPinned(land)
            body.addView(View(ctx), lp(h = dp(24)))
            return
        }

        body.addView(headerSpace())
        body.addView(View(ctx), lp(h = dp(if (land) 44 else 52)))
        if (category != SettingsCat.OTHER) {
            val pageTitle = ctx.text(category?.label ?: "設定", Type.DisplaySmallE, s.onSurface).also { primaryTexts.add(it) }
            body.addView(pageTitle, lp(l = dp(20), b = dp(14)))
            attachMorphTitle(pageTitle, Type.DisplaySmallE)
        } else {
            detachMorphTitle()
        }

        when (category) {
            null -> buildHub(land)
            SettingsCat.ACCOUNTS -> buildAccounts()
            SettingsCat.DISCORD -> Unit
            SettingsCat.APPEARANCE -> buildAppearance()
            SettingsCat.HOME_LAYOUT -> buildHomeLayout()
            SettingsCat.PLAYBACK -> buildPlayback()
            SettingsCat.EQUALIZER -> buildEqualizer(land)
            SettingsCat.WIDGETS -> buildWidgets()
            SettingsCat.OTHER -> buildSonivaDetail(land)
        }
        body.addView(View(ctx), lp(h = dp(24)))
    }

    // ------------------------------------------------------------------ Category Hub (Unified Account Switcher + 2x2 Grid)

    private fun buildHub(land: Boolean) {
        val accountWidget = unifiedAccountCard(initiallyExpanded = false, fromHub = true)

        val tiles = listOf(
            Triple(0, SettingsCat.DISCORD, Ic.DISCORD as String?),
            Triple(1, SettingsCat.APPEARANCE, Ic.PALETTE as String?),
            Triple(2, SettingsCat.PLAYBACK, Ic.NOTE as String?),
            Triple(3, SettingsCat.WIDGETS, Ic.GRID as String?),
            Triple(4, SettingsCat.OTHER, null as String?),
        )
        val tileH = dp(if (land) 104 else 124)
        val grid = ctx.vbox {
            val row1 = ctx.hbox {
                addView(categoryTile(tiles[0].first, tiles[0].third, tiles[0].second.label) { main.push(SettingsScreen(main, tiles[0].second)) }, lp(0, tileH, 1f, r = dp(6)))
                addView(categoryTile(tiles[1].first, tiles[1].third, tiles[1].second.label) { main.push(SettingsScreen(main, tiles[1].second)) }, lp(0, tileH, 1f, l = dp(6)))
            }
            val row2 = ctx.hbox {
                addView(categoryTile(tiles[2].first, tiles[2].third, tiles[2].second.label) { main.push(SettingsScreen(main, tiles[2].second)) }, lp(0, tileH, 1f, r = dp(6)))
                addView(categoryTile(tiles[3].first, tiles[3].third, tiles[3].second.label) { main.push(SettingsScreen(main, tiles[3].second)) }, lp(0, tileH, 1f, l = dp(6)))
            }
            addView(row1, lp(b = dp(12)))
            addView(row2, lp(b = dp(12)))
            addView(categoryTile(tiles[4].first, tiles[4].third, tiles[4].second.label) { main.push(SettingsScreen(main, tiles[4].second)) }, lp(MATCH, tileH))
        }

        if (land) {
            val cols = ctx.hbox(Gravity.TOP) {
                addView(accountWidget, lp(0, WRAP, 0.46f, r = dp(8)))
                addView(grid, lp(0, WRAP, 0.54f, l = dp(8)))
            }
            body.addView(cols, lp(l = dp(16), r = dp(16)))
        } else {
            body.addView(accountWidget, lp(l = dp(16), r = dp(16), b = dp(14)))
            body.addView(grid, lp(l = dp(16), r = dp(16), b = dp(12)))
        }
    }

    private fun categoryTile(idx: Int, icon: String?, title: String, onClick: () -> Unit): View {
        val s = Theme.scheme
        val bg = when (idx % 3) { 0 -> s.primaryContainer; 1 -> s.tertiaryContainer; else -> s.secondaryContainer }
        val fg = when (idx % 3) { 0 -> s.onPrimaryContainer; 1 -> s.onTertiaryContainer; else -> s.onSecondaryContainer }
        return ctx.vbox {
            bgd = cardBg(s)
            setPadding(dp(16), dp(16), dp(14), dp(16))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                if (icon == null) {
                    val appIc = SonivaAppIconView(ctx, circleBg = true).also { appIcons.add(it) }
                    addView(appIc, lp(dp(44), dp(44)))
                } else {
                    val ev = AppTheme.isEverything()
                    val gr = AppTheme.isGraphite()
                    val badge = FrameLayout(ctx).apply {
                        bgd = shape(if (ev || gr) s.surfaceContainerHigh else bg, when { ev -> Shape.FULL; gr -> 10f; else -> Shape.M })
                    }
                    val iv = View(ctx).apply { bgd = IconDrawable(icon, when { ev -> s.onSurface; gr -> s.primary; else -> fg }) }
                    badge.addView(iv, flp(dp(22), dp(22), Gravity.CENTER))
                    badgePairs.add(Triple(badge, iv, icon))
                    addView(badge, lp(dp(44), dp(44)))
                }
                addView(View(ctx), lp(0, 1, 1f))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, ColorMath.withAlpha(s.onSurfaceVariant, 0.7f)) }, lp(dp(20), dp(20)))
            })
            addView(View(ctx), lp(1, 0, 1f))
            addView(ctx.text(title, Type.TitleMedium, s.onSurface, 1) {
                typeface = Fonts.weight(600)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }.also { primaryTexts.add(it) }, lp(MATCH, WRAP))
            setOnClickListener { onClick() }
            Press.attach(this, 0.96f)
        }.also { groupCards.add(it) }
    }

    // ------------------------------------------------------------------ Unified YT + SC Account Management & Independent Category

    private fun googleLoginDone(): (Result<String>) -> Unit = { r ->
        r.onSuccess {
            main.reloadAccountTabs()
            main.snack("YouTube Music: $it としてログインしました")
            rebuild()
        }
        r.onFailure { if (it !is AccountUi.CancelledException) main.snack(it.message ?: "失敗しました") }
    }

    private fun soundCloudLoginDone(): (Result<String>) -> Unit = { r ->
        r.onSuccess {
            main.reloadAccountTabs()
            main.snack("SoundCloud: $it としてログインしました")
            rebuild()
        }
        r.onFailure { if (it !is AccountUi.CancelledException) main.snack(it.message ?: "失敗しました") }
    }

    private fun serviceChipBadge(service: AccountService): TextView {
        return ctx.text(service.chip, Type.LabelSmall, Theme.scheme.onPrimaryContainer, 1) {
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }.themeBind { s ->
            val ev = AppTheme.isEverything()
            val bg = when {
                ev -> s.surfaceContainerHighest
                service == AccountService.YT -> ColorMath.withAlpha(s.primaryContainer, 0.92f)
                else -> ColorMath.withAlpha(s.tertiaryContainer, 0.92f)
            }
            val fg = when {
                ev -> s.onSurface
                service == AccountService.YT -> s.onPrimaryContainer
                else -> s.onTertiaryContainer
            }
            bgd = shape(bg, Shape.FULL)
            setTextColor(fg)
            typeface = if (ev) Fonts.geistMono(ctx) else Fonts.weight(700)
            if (App.sdk < 21) paint.isFakeBoldText = true
        }
    }

    /** Independent Settings Category: "アカウント" (entered from the top card on the Settings hub). */
    private fun buildAccounts() {
        val s = Theme.scheme
        val hdr = ctx.text("Sonivaに登録済みのアカウント", Type.TitleSmall, s.primary).also { groupHeaders.add(it) }
        body.addView(hdr, lp(l = dp(28), t = dp(4), b = dp(8)))
        body.addView(unifiedAccountCard(initiallyExpanded = true, fromHub = false), lp(l = dp(16), r = dp(16), b = dp(12)))
    }

    private fun unifiedAccountCard(initiallyExpanded: Boolean, fromHub: Boolean): View {
        val s = Theme.scheme
        val entries = Accounts.unifiedAccounts()
        val ytEntries = entries.filter { it.service == AccountService.YT }
        val scEntries = entries.filter { it.service == AccountService.SC }
        val activeYt = ytEntries.firstOrNull { it.active }
        val activeSc = scEntries.firstOrNull { it.active }
        val primaryEntry = activeYt ?: activeSc

        var expanded = initiallyExpanded
        lateinit var drawerWrap: Collapsible
        lateinit var chevIcon: View
        val chevRot = Spring(if (expanded) 180f else 0f, Motion.spatialFast) { deg -> chevIcon.rotation = deg }

        fun divider(): View = View(ctx).apply { setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.36f)) }

        fun sectionHeader(service: AccountService): View = ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(18), dp(10), dp(16), dp(4))
            addView(serviceChipBadge(service), lp(WRAP, WRAP, r = dp(8)))
            addView(ctx.text(service.label, Type.LabelMedium, s.onSurfaceVariant, 1) {
                typeface = Fonts.weight(600)
            }.also { secondaryTexts.add(it) })
        }

        val card = ctx.vbox {
            bgd = cardBg(s)
            if (fromHub) {
                // Hub top header: compact summary of active YT / SC session(s) with smooth expandable switcher
                val header = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(16), dp(14), dp(14), dp(14))
                    val avWrap = FrameLayout(ctx)
                    val avMain = ArtView(ctx).apply {
                        circle = true
                        placeholderIcon = if (primaryEntry?.service == AccountService.SC) Ic.CLOUD else Ic.ACCOUNT
                    }
                    if (!primaryEntry?.photo.isNullOrEmpty()) avMain.load(primaryEntry!!.photo, dp(104))
                    avWrap.addView(avMain, flp(dp(48), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
                    if (activeYt != null && activeSc != null) {
                        val avSub = ArtView(ctx).apply { circle = true; placeholderIcon = Ic.CLOUD }
                        if (activeSc.photo.isNotEmpty()) avSub.load(activeSc.photo, dp(64))
                        val badgeWrap = FrameLayout(ctx).apply {
                            bgd = shape(s.surfaceContainer, Shape.FULL)
                            setPadding(dp(2), dp(2), dp(2), dp(2))
                            addView(avSub, flp(dp(22), dp(22), Gravity.CENTER))
                        }
                        avWrap.addView(badgeWrap, flp(dp(26), dp(26), Gravity.END or Gravity.BOTTOM))
                    }
                    addView(avWrap, lp(dp(if (activeYt != null && activeSc != null) 56 else 48), dp(50), r = dp(12)))

                    val nameStr = when {
                        activeYt != null && activeSc != null -> "${activeYt.name} / ${activeSc.name}"
                        primaryEntry != null -> primaryEntry.name
                        else -> "アカウント"
                    }
                    val subStr = when {
                        activeYt != null && activeSc != null -> "YouTube Music・SoundCloud 連携中"
                        primaryEntry != null -> primaryEntry.subtitle
                        else -> "未ログイン • タップしてログイン"
                    }
                    addView(ctx.vbox {
                        addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                            addView(ctx.text(nameStr, Type.TitleMedium, s.onSurface, 1) {
                                typeface = Fonts.weight(700)
                                if (App.sdk < 21) paint.isFakeBoldText = true
                            }.also { primaryTexts.add(it) }, lp(0, WRAP, 1f, r = dp(6)))
                            if (activeYt != null) addView(serviceChipBadge(AccountService.YT), lp(WRAP, WRAP, r = if (activeSc != null) dp(4) else 0))
                            if (activeSc != null) addView(serviceChipBadge(AccountService.SC), lp(WRAP, WRAP))
                        })
                        addView(ctx.text(subStr, Type.BodyMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }, lp(t = dp(2)))
                    }, lp(0, WRAP, 1f, r = dp(8)))
                    val chevPill = FrameLayout(ctx).themeBind { sch ->
                        bgd = shape(sch.surfaceContainerHighest, Shape.FULL)
                    }.apply {
                        chevIcon = View(ctx).themeBind { sch ->
                            bgd = IconDrawable(Ic.DOWN, sch.onSurface)
                        }.apply {
                            rotation = if (expanded) 180f else 0f
                        }
                        addView(chevIcon, flp(dp(20), dp(20), Gravity.CENTER))
                    }
                    addView(chevPill, lp(dp(34), dp(34)))
                    setOnClickListener {
                        expanded = !expanded
                        drawerWrap.setExpanded(expanded, animate = true)
                        chevRot.animateTo(if (expanded) 180f else 0f, Motion.spatialFast)
                    }
                    Press.attach(this, 0.98f)
                }
                addView(header)
            }

            // Unified service-grouped account list (YT group first, then SC group) + Add Account (+ Manage on Hub)
            val drawerBody = ctx.vbox {
                if (fromHub) addView(divider(), lp(MATCH, 1))
                if (entries.isEmpty()) {
                    addView(
                        ctx.text(
                            "登録済みのアカウントはまだありません。「アカウントを追加」から YouTube Music または SoundCloud にログインできます。",
                            Type.BodySmall,
                            s.onSurfaceVariant,
                        ).also { secondaryTexts.add(it) },
                        lp(l = dp(18), r = dp(18), t = dp(14), b = dp(14)),
                    )
                    addView(divider(), lp(MATCH, 1))
                } else {
                    if (ytEntries.isNotEmpty()) {
                        addView(sectionHeader(AccountService.YT))
                        ytEntries.forEach { e -> addView(unifiedAccountRow(e, allowDelete = !fromHub)) }
                    }
                    if (ytEntries.isNotEmpty() && scEntries.isNotEmpty()) {
                        addView(divider(), lp(MATCH, 1, l = dp(18), r = dp(18), t = dp(4)))
                    }
                    if (scEntries.isNotEmpty()) {
                        addView(sectionHeader(AccountService.SC))
                        scEntries.forEach { e -> addView(unifiedAccountRow(e, allowDelete = !fromHub)) }
                    }
                    addView(divider(), lp(MATCH, 1, t = dp(4)))
                }

                if (!fromHub && Prefs.loggedIn) {
                    addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                        setPadding(dp(18), dp(13), dp(16), dp(13))
                        val chCircle = FrameLayout(ctx).themeBind { sch ->
                            bgd = shape(sch.surfaceContainerHighest, Shape.FULL)
                        }.apply {
                            addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.ACCOUNT, sch.onSurface) }, flp(dp(20), dp(20), Gravity.CENTER))
                        }
                        addView(chCircle, lp(dp(36), dp(36), r = dp(14)))
                        addView(ctx.vbox {
                            addView(ctx.text("YouTube チャンネルを分ける・追加", Type.TitleSmall, s.onSurface, 1) {
                                typeface = Fonts.weight(500)
                            }.also { primaryTexts.add(it) })
                            addView(ctx.text("同じ Google アカウント内の別チャンネルを取得", Type.BodySmall, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) })
                        }, lp(0, WRAP, 1f))
                        setOnClickListener {
                            main.snack("YouTube チャンネルを確認中…")
                            Accounts.probeActiveChannels { r ->
                                r.onSuccess { list ->
                                    if (list.size <= 1) {
                                        val isOAuthOnly = !Prefs.ytCookie.contains("SAPISID") && Prefs.ytOAuthRefresh.isNotEmpty()
                                        main.snack(
                                            if (isOAuthOnly) "外部ブラウザ/QR連携では1チャンネルのみ取得されます。別チャンネルは「アカウントを追加」から直接選択して追加できます"
                                            else "この Google アカウントには他の YouTube チャンネルがありません",
                                        )
                                    } else {
                                        val existingIds = Accounts.savedAccounts().map { it.id }.toSet()
                                        AccountUi.showChannelPicker(ctx, list, preselectedIds = existingIds) { sel, activeCh ->
                                            val name = Accounts.commitChannelsForActive(sel, activeCh)
                                            main.reloadAccountTabs()
                                            main.snack(if (sel.size > 1) "$name に切り替えました（${sel.size} チャンネル登録）" else "$name に切り替えました")
                                            rebuild()
                                        }
                                    }
                                }
                                r.onFailure { main.snack(it.message ?: "チャンネル一覧を取得できませんでした") }
                            }
                        }
                        Press.attach(this, 0.98f)
                    })
                    addView(divider(), lp(MATCH, 1))
                }

                // Add Account -> opens service type chooser (YTM / SC)
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(18), dp(13), dp(16), dp(13))
                    val plusCircle = FrameLayout(ctx).themeBind { sch ->
                        bgd = shape(sch.surfaceContainerHighest, Shape.FULL)
                    }.apply {
                        addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.ADD, sch.onSurface) }, flp(dp(20), dp(20), Gravity.CENTER))
                    }
                    addView(plusCircle, lp(dp(36), dp(36), r = dp(14)))
                    addView(ctx.text("アカウントを追加", Type.TitleSmall, s.onSurface, 1) {
                        typeface = Fonts.weight(500)
                    }.also { primaryTexts.add(it) }, lp(0, WRAP, 1f))
                    setOnClickListener { showAddAccountTypeDialog() }
                    Press.attach(this, 0.98f)
                })

                if (fromHub) {
                    addView(divider(), lp(MATCH, 1))
                    addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                        setPadding(dp(20), dp(14), dp(16), dp(14))
                        addView(View(ctx).apply { bgd = IconDrawable(Ic.SETTINGS, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(18)))
                        addView(ctx.text("Sonivaに登録済みのアカウントを管理", Type.TitleSmall, s.onSurface, 1) {
                            typeface = Fonts.weight(500)
                        }.also { primaryTexts.add(it) }, lp(0, WRAP, 1f))
                        setOnClickListener { main.push(SettingsScreen(main, SettingsCat.ACCOUNTS)) }
                        Press.attach(this, 0.98f)
                    })
                }
            }

            if (fromHub) {
                drawerWrap = Collapsible(ctx, drawerBody, initiallyExpanded = expanded)
                addView(drawerWrap, lp(MATCH, if (expanded) WRAP else 0))
            } else {
                addView(drawerBody, lp(MATCH, WRAP))
            }
        }
        groupCards.add(card)
        return card
    }

    private fun unifiedAccountRow(entry: UnifiedAccountEntry, allowDelete: Boolean): View {
        val s = Theme.scheme
        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(18), dp(10), dp(12), dp(10))
            val av = ArtView(ctx).apply {
                circle = true
                placeholderIcon = if (entry.service == AccountService.SC) Ic.CLOUD else Ic.ACCOUNT
            }
            if (entry.photo.isNotEmpty()) av.load(entry.photo, dp(80))
            addView(av, lp(dp(38), dp(38), r = dp(12)))
            addView(ctx.vbox {
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(ctx.text(entry.name, Type.TitleSmall, s.onSurface, 1) {
                        typeface = Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }.also { primaryTexts.add(it) }, lp(WRAP, WRAP, r = dp(6)))
                    addView(serviceChipBadge(entry.service))
                })
                val subText = if (entry.active) "${entry.subtitle} • 使用中" else entry.subtitle
                addView(ctx.text(subText, Type.BodySmall, if (entry.active) s.primary else s.onSurfaceVariant, 1).themeBind { sch ->
                    setTextColor(if (entry.active) sch.primary else sch.onSurfaceVariant)
                })
            }, lp(0, WRAP, 1f, r = dp(4)))

            if (allowDelete) {
                addView(IconBtn(ctx, Ic.DELETE, IconStyle.STANDARD, 38, 20).apply {
                    setOnClickListener {
                        M3Dialog(ctx).icon(Ic.DELETE).title("アカウントを削除")
                            .message("「${entry.name}」（${entry.service.label}）のログイン情報を Soniva から削除しますか？")
                            .button("キャンセル") { it.dismiss() }
                            .button("削除", true) {
                                it.dismiss()
                                when (entry.service) {
                                    AccountService.YT -> Accounts.removeSaved(entry.id)
                                    AccountService.SC -> Accounts.removeSavedSc(entry.id)
                                }
                                main.reloadAccountTabs()
                                main.snack("${entry.name} を削除しました")
                                rebuild()
                            }.show()
                    }
                })
            } else if (entry.active) {
                addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.CHECK, sch.primary) }, lp(dp(18), dp(18), r = dp(6)))
            }

            if (!entry.active) {
                setOnClickListener {
                    when (entry.service) {
                        AccountService.YT -> entry.yt?.let { Accounts.switchTo(it) }
                        AccountService.SC -> entry.sc?.let { Accounts.switchToSc(it) }
                    }
                    main.reloadAccountTabs()
                    main.snack("${entry.name}（${entry.service.chip}）に切り替えました")
                    rebuild()
                }
                Press.attach(this, 0.98f)
            }
        }
    }

    private fun showAddAccountTypeDialog() {
        var dlg: M3Dialog? = null
        val ytDone = googleLoginDone()
        val scDone = soundCloudLoginDone()
        val col = ctx.vbox {
            addView(row(Ic.GOOGLE_G, "YouTube Music（YTM）", "Google / YouTube アカウントを追加") {
                dlg?.dismiss()
                showAddGoogleDialog(ytDone)
            })
            addView(row(Ic.CLOUD, "SoundCloud（SC）", "SoundCloud アカウントを追加") {
                dlg?.dismiss()
                showAddSoundCloudDialog(scDone)
            })
        }
        dlg = M3Dialog(ctx).icon(Ic.ADD).title("アカウントの種類を選択").view(col)
            .button("キャンセル") { it.dismiss() }.show()
    }

    private fun showAddGoogleDialog(done: (Result<String>) -> Unit) {
        var dlg: M3Dialog? = null
        val picker = AccountUi.buildGoogleLoginChoices(
            act = main,
            isAddAccount = Prefs.loggedIn,
            onDismiss = { dlg?.dismiss() },
            onDiscord = { main.snack("Discord: $it"); rebuild() },
            done = done,
        )
        dlg = M3Dialog(ctx).icon(Ic.GOOGLE_G).title("YouTube Music / Google").view(picker)
            .button("閉じる") { it.dismiss() }.show()
    }

    private fun showAddSoundCloudDialog(done: (Result<String>) -> Unit) {
        var dlg: M3Dialog? = null
        val col = ctx.vbox {
            addView(row(Ic.CLOUD, "SoundCloud でログイン", if (Build.VERSION.SDK_INT >= 21) "アプリ内ブラウザでログインして同期" else "Android 5.0 以上推奨") {
                dlg?.dismiss()
                AccountUi.soundCloudLogin(main, done)
            })
            addView(row(Ic.PASTE, "OAuth トークンを貼り付け", "PC ブラウザの oauth_token Cookie で連携") {
                dlg?.dismiss()
                AccountUi.pasteSoundCloudToken(main, done)
            })
        }
        dlg = M3Dialog(ctx).icon(Ic.CLOUD).title("SoundCloud にログイン").view(col)
            .button("閉じる") { it.dismiss() }.show()
    }

    // ------------------------------------------------------------------ Discord

    private fun buildDiscord(sidePad: Int, land: Boolean) {
        val s = Theme.scheme
        var previewIsSc = Player.current?.let { SoundCloud.isTrack(it.videoId) } ?: false
        var userOverrodeService = false
        var lastPreviewArtUrl: String? = null
        var lastPreviewSongId: String? = null
        var isCompactPreview = false

        lateinit var pvSwitcher: ConnectedGroup
        lateinit var pvSwitcherWrap: Collapsible
        lateinit var pvHeader: TextView
        lateinit var pvArtWrap: FrameLayout
        lateinit var pvArtImg: ArtView
        lateinit var pvArtFallback: FrameLayout
        lateinit var pvTitle: TextView
        lateinit var pvArtist: TextView
        lateinit var pvAlbum: TextView
        lateinit var pvAlbumWrap: Collapsible
        lateinit var pvTsRow: LinearLayout
        lateinit var pvPos: TextView
        lateinit var pvDur: TextView
        lateinit var pvBarTrack: FrameLayout
        lateinit var pvBarFill: View
        lateinit var pvBtns: LinearLayout
        lateinit var pvBtnsWrap: Collapsible
        lateinit var pvCard: LinearLayout

        val artSizeSpring = Spring(dpf(72f), Motion.spatialDefault) { px ->
            val sz = px.toInt().coerceIn(dp(40), dp(72))
            val lpArt = pvArtWrap.layoutParams as? LinearLayout.LayoutParams
            if (lpArt != null && (lpArt.width != sz || lpArt.height != sz)) {
                lpArt.width = sz; lpArt.height = sz
                pvArtWrap.requestLayout()
            }
        }

        fun sampleSong(): Song {
            val cur = Player.current
            if (cur != null && !userOverrodeService) {
                val curIsSc = SoundCloud.isTrack(cur.videoId)
                if (curIsSc != previewIsSc) {
                    previewIsSc = curIsSc
                    pvSwitcher.select(if (curIsSc) 1 else 0, notify = false)
                }
                return cur
            }
            if (cur != null && SoundCloud.isTrack(cur.videoId) == previewIsSc) return cur
            return if (previewIsSc) {
                Song("sc:123456", "Midnight Breeze", listOf(Ref("Soniva Sound", null)), Ref("SoundCloud", null), 226, null, extra = "https://soundcloud.com")
            } else {
                Song("sample_ytm", "Midnight Breeze", listOf(Ref("Soniva Sound", null)), Ref("Morning Lights", null), 226, null)
            }
        }

        fun updateProgressBar(sg: Song) {
            if (!Prefs.discordShowTimestamps) return
            val isLive = Player.current?.videoId == sg.videoId
            val totalMs = if (isLive && Player.duration > 0L) Player.duration else (sg.durationSec.takeIf { it > 0 } ?: 226) * 1000L
            val curMs = if (isLive && Player.duration > 0L) Player.position.coerceIn(0L, totalMs) else (totalMs * 0.72f).toLong()
            val totalSec = (totalMs / 1000L).toInt().coerceAtLeast(1)
            val curSec = (curMs / 1000L).toInt().coerceIn(0, totalSec)
            pvPos.text = String.format(Locale.US, "%02d:%02d", curSec / 60, curSec % 60)
            pvDur.text = String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
            val frac = (curMs.toFloat() / totalMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            val trackW = pvBarTrack.width
            if (trackW > 0) {
                val fillW = (trackW * frac).toInt().coerceIn(dp(2), trackW)
                val fl = pvBarFill.layoutParams
                if (fl.width != fillW) { fl.width = fillW; pvBarFill.layoutParams = fl }
            } else {
                pvBarTrack.post {
                    val tw = pvBarTrack.width
                    if (tw > 0) {
                        val fl = pvBarFill.layoutParams
                        fl.width = (tw * frac).toInt().coerceIn(dp(2), tw)
                        pvBarFill.layoutParams = fl
                    }
                }
            }
        }

        fun refreshPreview() {
            val sg = sampleSong()
            if (lastPreviewSongId != null && lastPreviewSongId != sg.videoId) userOverrodeService = false
            lastPreviewSongId = sg.videoId
            val actName = DiscordRpc.resolveActivityName(sg).trim()
            pvHeader.text = "${actName}を再生中"

            pvArtWrap.visibility = if (Prefs.discordShowArt) View.VISIBLE else View.GONE
            if (Prefs.discordShowArt) {
                val th = sg.thumb
                if (!th.isNullOrEmpty()) {
                    pvArtImg.visibility = View.VISIBLE
                    pvArtFallback.visibility = View.GONE
                    if (th != lastPreviewArtUrl) {
                        lastPreviewArtUrl = th
                        pvArtImg.load(th, dp(148))
                    }
                } else {
                    lastPreviewArtUrl = null
                    pvArtImg.visibility = View.GONE
                    pvArtFallback.visibility = View.VISIBLE
                }
            }

            pvTitle.visibility = if (Prefs.discordShowTitle) View.VISIBLE else View.GONE
            pvTitle.text = sg.title

            pvArtist.visibility = if (Prefs.discordShowArtist) View.VISIBLE else View.GONE
            pvArtist.text = sg.artistText.ifEmpty { "Soniva" }

            pvAlbum.text = sg.album?.name ?: sg.title
            pvAlbumWrap.setExpanded(Prefs.discordShowAlbum && !isCompactPreview, animate = false)

            pvTsRow.visibility = if (Prefs.discordShowTimestamps) View.VISIBLE else View.GONE
            updateProgressBar(sg)

            pvBtns.removeAllViews()
            val btns = DiscordRpc.resolveButtons(sg, forPreview = true)
            btns.forEachIndexed { idx, (label, url) ->
                val display = if (url.isEmpty()) "$label（URL未設定）" else label
                val b = ctx.text(display, Type.LabelLarge, 0xFFF2F3F5.toInt(), 1) {
                    gravity = Gravity.CENTER
                    typeface = Fonts.weight(600)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                    bgd = shape(0xFF313338.toInt(), Shape.S, 0xFF3F4147.toInt(), 1f)
                }
                pvBtns.addView(b, lp(MATCH, dp(36), t = if (idx == 0) dp(10) else dp(6)))
            }
            pvBtnsWrap.setExpanded(btns.isNotEmpty() && !isCompactPreview, animate = false)
        }

        fun setCompact(compact: Boolean) {
            if (compact == isCompactPreview) return
            isCompactPreview = compact
            pvSwitcherWrap.setExpanded(!compact, animate = true)
            pvAlbumWrap.setExpanded(Prefs.discordShowAlbum && !compact, animate = true)
            pvBtnsWrap.setExpanded(pvBtns.childCount > 0 && !compact, animate = true)
            artSizeSpring.animateTo(dpf(if (compact) 42f else 72f), Motion.spatialDefault)
            pvCard.setPadding(dp(14), dp(if (compact) 8 else 12), dp(14), dp(if (compact) 10 else 14))
        }

        fun onRpcSettingChanged() {
            refreshPreview()
            DiscordRpc.onPlayback(forceRefresh = true)
        }

        // 1) Pinned Live Preview Header (sits directly behind topBar so scrolled rows never peek above the card)
        val topOffset = Insets.top + dp(if (land) 52 else 64)
        val pinned = ctx.vbox {
            setBackgroundColor(s.surface)
            setPadding(Insets.left + sidePad + dp(16), topOffset + dp(6), Insets.right + sidePad + dp(16), 0)
            pvSwitcher = ConnectedGroup(ctx, listOf("YouTube Music" to Ic.PLAY, "SoundCloud" to Ic.CLOUD), if (previewIsSc) 1 else 0) { i ->
                userOverrodeService = true
                previewIsSc = i == 1
                refreshPreview()
            }
            val swHolder = ctx.vbox { addView(pvSwitcher, lp(b = dp(10))) }
            pvSwitcherWrap = Collapsible(ctx, swHolder, initiallyExpanded = true)
            addView(pvSwitcherWrap, lp(MATCH, WRAP))

            pvCard = ctx.vbox {
                bgd = shape(0xFF1E1F22.toInt(), Shape.L, 0xFF2E3035.toInt(), 1f)
                setPadding(dp(14), dp(12), dp(14), dp(14))
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    pvHeader = ctx.text("", Type.LabelMedium, 0xFFDBDEE1.toInt(), 1) {
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }
                    addView(pvHeader, lp(0, WRAP, 1f))
                    addView(ctx.text("•••", Type.LabelMedium, 0xFF949BA4.toInt(), 1))
                }, lp(b = dp(8)))

                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    pvArtWrap = FrameLayout(ctx).apply {
                        pvArtImg = ArtView(ctx).apply { radiusDp = Shape.M; placeholderIcon = Ic.NOTE }
                        pvArtFallback = FrameLayout(ctx).apply {
                            bgd = shape(0xFF5865F2.toInt(), Shape.M)
                            addView(View(ctx).apply { bgd = IconDrawable(Ic.NOTE, 0xFFFFFFFF.toInt()) }, flp(dp(24), dp(24), Gravity.CENTER))
                        }
                        addView(pvArtImg, flp(MATCH, MATCH))
                        addView(pvArtFallback, flp(MATCH, MATCH))
                    }
                    addView(pvArtWrap, lp(dp(72), dp(72), r = dp(12)))

                    addView(ctx.vbox {
                        pvTitle = ctx.text("", Type.TitleSmall, 0xFFF2F3F5.toInt(), 1) {
                            typeface = Fonts.weight(700)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                        }
                        pvArtist = ctx.text("", Type.BodySmall, 0xFFDBDEE1.toInt(), 1)
                        pvAlbum = ctx.text("", Type.BodySmall, 0xFFB5BAC1.toInt(), 1)
                        pvAlbumWrap = Collapsible(ctx, pvAlbum, initiallyExpanded = Prefs.discordShowAlbum)
                        addView(pvTitle)
                        addView(pvArtist, lp(t = dp(1)))
                        addView(pvAlbumWrap, lp(MATCH, if (Prefs.discordShowAlbum) WRAP else 0, t = dp(1)))
                        pvTsRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
                            pvPos = ctx.text("00:00", Type.LabelSmall, 0xFFB5BAC1.toInt(), 1)
                            pvDur = ctx.text("03:46", Type.LabelSmall, 0xFFB5BAC1.toInt(), 1)
                            pvBarFill = View(ctx).apply { bgd = shape(0xFFF2F3F5.toInt(), 2f) }
                            pvBarTrack = FrameLayout(ctx).apply {
                                bgd = shape(0xFF4E5058.toInt(), 2f)
                                addView(pvBarFill, flp(dp(40), dp(4), Gravity.START or Gravity.CENTER_VERTICAL))
                            }
                            addView(pvPos)
                            addView(pvBarTrack, lp(0, dp(4), 1f, l = dp(8), r = dp(8)))
                            addView(pvDur)
                        }
                        addView(pvTsRow, lp(t = dp(5)))
                    }, lp(0, WRAP, 1f))
                })

                pvBtns = ctx.vbox()
                pvBtnsWrap = Collapsible(ctx, pvBtns, initiallyExpanded = true)
                addView(pvBtnsWrap, lp(MATCH, WRAP))
            }
            addView(pvCard, lp(MATCH, WRAP, b = dp(10)))
            val div = View(ctx).apply { setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.45f)) }
            discordPinnedDivider = div
            addView(div, lp(MATCH, 1))
        }
        discordPinnedWrap = pinned
        val barIdx = scaffoldRoot.indexOfChild(topBar).coerceAtLeast(0)
        scaffoldRoot.addView(pinned, barIdx, flp(MATCH, WRAP, Gravity.TOP))

        // Reserve space at top of scroll content equal to expanded pinned preview height (includes topOffset)
        val topSpacer = View(ctx)
        body.addView(topSpacer, lp(MATCH, topOffset + dp(250)))
        pinned.post {
            if (!isCompactPreview && pinned.height > 0) {
                val want = pinned.height
                if (topSpacer.layoutParams.height != want) {
                    topSpacer.layoutParams = lp(MATCH, want)
                    topSpacer.requestLayout()
                }
            }
        }
        extraScrollListener = { y -> setCompact(y > dp(36)) }
        discordRefreshFn = { refreshPreview() }
        discordProgressTickFn = { updateProgressBar(sampleSong()) }
        refreshPreview()

        // 2) Account & Connection
        group("Discord アカウント") {
            if (Prefs.discordToken.isNotEmpty()) {
                addView(account(Ic.DISCORD, Prefs.discordName.ifEmpty { "Discord" }, "状態: ${DiscordRpc.status}", Prefs.discordAvatar))
                addView(switch(Ic.GAME, "リッチプレゼンスを表示", "再生中の曲を「リスニング中」として表示", Prefs.discordRpc) {
                    Prefs.discordRpc = it; if (it) DiscordRpc.onPlayback(forceRefresh = true) else DiscordRpc.disconnect()
                })
                addView(switch(Ic.SPARKLE, "Soniva を常に優先表示", "他のリッチプレゼンスが表示中でも強制上書きして優先します", Prefs.discordForcePriority) {
                    Prefs.discordForcePriority = it
                    DiscordRpc.onPlayback(forceRefresh = true)
                })
                addView(row(Ic.LOGOUT, "Discord の連携を解除", null) { DiscordRpc.logout(); rebuild() })
            } else {
                val done: (Result<String>) -> Unit = { r ->
                    r.onSuccess { main.snack("Discord: $it と連携しました"); rebuild() }
                    r.onFailure { if (it !is AccountUi.CancelledException) main.snack(it.message ?: "失敗しました") }
                }
                addView(row(Ic.DISCORD, "Discord でログイン", if (Build.VERSION.SDK_INT >= 21) "アプリ内で直接ログイン" else "Android 5.0 以上推奨") { AccountUi.discordLogin(main, done) })
                addView(row(Ic.WIFI, "PC から設定", "同じ Wi-Fi の PC からトークンを送信") {
                    AccountUi.pcSetup(main) { g, d -> d?.let(done); g?.onSuccess { main.snack("Google: $it"); rebuild() } }
                })
                addView(row(Ic.PASTE, "トークンを貼り付け", "自分のアカウントのトークンを入力") { AccountUi.pasteToken(main, done) })
                addView(ctx.text("⚠ ユーザートークンでのステータス更新は Discord の利用規約に抵触する可能性があります。自己責任でご利用ください。", Type.BodySmall, s.error), lp(l = dp(16), r = dp(16), t = dp(4), b = dp(8)))
            }
        }

        // 3) Activity Name Mode
        group("アクティビティ名") {
            lateinit var customWrap: Collapsible
            lateinit var customSubTv: TextView
            addView(ConnectedGroup(
                ctx,
                listOf("Soniva・YTM/SC" to null, "作曲者・曲名" to null, "カスタム" to null),
                Prefs.discordActivityMode
            ) { i ->
                Prefs.discordActivityMode = i
                customWrap.setExpanded(i == DiscordRpc.ACT_MODE_CUSTOM, animate = true)
                onRpcSettingChanged()
            }, lp(l = dp(16), t = dp(8), r = dp(16), b = dp(8)))

            val customRow = ctx.hbox {
                setPadding(dp(16), dp(14), dp(16), dp(14))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.SPARKLE, s.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
                addView(ctx.vbox {
                    addView(ctx.text("カスタムアクティビティ名", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                    customSubTv = ctx.text(Prefs.discordActivityName.ifEmpty { "Soniva" }, Type.BodyMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }
                    addView(customSubTv)
                }, lp(0, WRAP, 1f))
                setOnClickListener {
                    val input = M3Dialog.input(ctx, "Soniva", false).apply { setText(Prefs.discordActivityName) }
                    M3Dialog(ctx).title("カスタムアクティビティ名").view(input).button("キャンセル") { it.dismiss() }
                        .button("保存", true) {
                            it.dismiss()
                            Prefs.discordActivityName = input.text.toString().trim()
                            customSubTv.text = Prefs.discordActivityName.ifEmpty { "Soniva" }
                            onRpcSettingChanged()
                        }.show()
                }
                Press.attach(this, 0.98f)
            }
            customWrap = Collapsible(ctx, customRow, initiallyExpanded = Prefs.discordActivityMode == DiscordRpc.ACT_MODE_CUSTOM)
            addView(customWrap, lp(MATCH, if (Prefs.discordActivityMode == DiscordRpc.ACT_MODE_CUSTOM) WRAP else 0))
        }

        // 4) Element Visibility Toggles
        group("表示項目のカスタマイズ") {
            addView(switch(Ic.ALBUM, "ジャケット画像", "曲のアートワークを表示", Prefs.discordShowArt) { Prefs.discordShowArt = it; onRpcSettingChanged() })
            addView(switch(Ic.NOTE, "曲名", "1行目に曲タイトルを表示", Prefs.discordShowTitle) { Prefs.discordShowTitle = it; onRpcSettingChanged() })
            addView(switch(Ic.ARTIST, "アーティスト名", "2行目にアーティストを表示", Prefs.discordShowArtist) { Prefs.discordShowArtist = it; onRpcSettingChanged() })
            addView(switch(Ic.LIBRARY, "アルバム名", "3行目にアルバム名を表示", Prefs.discordShowAlbum) { Prefs.discordShowAlbum = it; onRpcSettingChanged() })
            addView(switch(Ic.HISTORY, "再生バー・経過時間", "曲の進行バーと残り時間を表示", Prefs.discordShowTimestamps) { Prefs.discordShowTimestamps = it; onRpcSettingChanged() })
        }

        // 5) Button Customization (YTM / SC / future Soniva button)
        group("ボタン設定") {
            addView(switch(Ic.PLAY, "「YouTube Musicで聴く」ボタン", "YouTube Music の曲再生時に表示", Prefs.discordBtnYtm) {
                Prefs.discordBtnYtm = it; onRpcSettingChanged()
            })
            addView(switch(Ic.CLOUD, "「SoundCloudで聴く」ボタン", "SoundCloud の曲再生時に表示", Prefs.discordBtnSc) {
                Prefs.discordBtnSc = it; onRpcSettingChanged()
            })

            lateinit var sonivaBtnWrap: Collapsible
            lateinit var sonivaUrlSub: TextView
            addView(switch(Ic.SPARKLE, "Soniva ボタン（将来用）", "2つ目のボタンとして Soniva の案内リンクを表示", Prefs.discordBtnSoniva) {
                Prefs.discordBtnSoniva = it
                sonivaBtnWrap.setExpanded(it, animate = true)
                onRpcSettingChanged()
            })
            val sonivaBox = ctx.vbox {
                addView(ConnectedGroup(ctx, listOf("Sonivaで聴く" to null, "Sonivaをインストール" to null), Prefs.discordBtnSonivaMode) { i ->
                    Prefs.discordBtnSonivaMode = i
                    onRpcSettingChanged()
                }, lp(l = dp(16), t = dp(4), r = dp(16), b = dp(6)))
                val urlRow = ctx.hbox {
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    addView(View(ctx).apply { bgd = IconDrawable(Ic.SHARE, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(16)))
                    addView(ctx.vbox {
                        addView(ctx.text("Soniva ボタンのリンク URL", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                        sonivaUrlSub = ctx.text(Prefs.discordSonivaUrl.ifEmpty { "未設定（https://〜 を設定すると Discord に表示）" }, Type.BodySmall, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }
                        addView(sonivaUrlSub)
                    }, lp(0, WRAP, 1f))
                    setOnClickListener {
                        val input = M3Dialog.input(ctx, "https://...", false).apply { setText(Prefs.discordSonivaUrl) }
                        M3Dialog(ctx).title("Soniva ボタンのリンク URL").message("公開ページや配布 URL を設定すると Discord のボタンに反映されます。")
                            .view(input).button("キャンセル") { it.dismiss() }
                            .button("保存", true) {
                                it.dismiss()
                                Prefs.discordSonivaUrl = input.text.toString().trim()
                                sonivaUrlSub.text = Prefs.discordSonivaUrl.ifEmpty { "未設定（https://〜 を設定すると Discord に表示）" }
                                onRpcSettingChanged()
                            }.show()
                    }
                    Press.attach(this, 0.98f)
                }
                addView(urlRow)
            }
            sonivaBtnWrap = Collapsible(ctx, sonivaBox, initiallyExpanded = Prefs.discordBtnSoniva)
            addView(sonivaBtnWrap, lp(MATCH, if (Prefs.discordBtnSoniva) WRAP else 0))
        }

        // 6) Advanced
        group("詳細設定") {
            addView(row(Ic.ALBUM, "Application ID（カスタム設定）", Prefs.discordAppId.ifEmpty { "自動（ジャケット表示対応済み）" }) {
                val input = M3Dialog.input(ctx, "空欄で自動設定", false).apply { setText(Prefs.discordAppId) }
                M3Dialog(ctx).title("Application ID").message("空欄のままでも再生中ジャケットが表示されます。独自の Discord Application ID を使いたい場合のみ入力してください。")
                    .view(input).button("キャンセル") { it.dismiss() }
                    .button("保存", true) { it.dismiss(); Prefs.discordAppId = input.text.toString().trim(); DiscordRpc.onPlayback(forceRefresh = true); rebuild() }.show()
            })
        }
    }

    // ------------------------------------------------------------------ Appearance (Compact Pinned Live Preview + Dual Edge Fade Masks)

    private fun buildPinnedPreviewSplit(land: Boolean, previewView: View) {
        val compactCover = !land && main.isCoverCompact
        val coverLeftPreview = compactCover && previewView is PlayerThemePreviewView
        (previewView as? PlayerThemePreviewView)?.setCoverPreviewMode(coverLeftPreview)
        val topOffset = Insets.top + dp(if (coverLeftPreview) 46 else if (land || compactCover) 50 else 64)
        val symV = if (land) maxOf(topOffset - dp(6), Insets.bottom + dp(46)) else 0

        val pWrap = EdgeFadeFrame(
            ctx,
            topDp = if (coverLeftPreview) 6f else if (land) 0f else if (compactCover) 10f else 18f,
            bottomDp = if (coverLeftPreview) 6f else if (land) 0f else if (compactCover) 12f else 22f,
            rightDp = if (coverLeftPreview) 6f else if (land) 18f else 0f,
        ).apply {
            when {
                coverLeftPreview -> setPadding(dp(4), topOffset, 0, main.bottomPad + dp(4))
                land -> setPadding(0, symV, 0, symV)
                else -> setPadding(0, dp(2), 0, dp(if (compactCover) 2 else 6))
            }
            addView(previewView, flp(MATCH, MATCH, Gravity.CENTER))
        }
        appearancePreviewWrap = pWrap

        val sWrap = EdgeFadeFrame(
            ctx,
            topDp = if (coverLeftPreview) 12f else if (land) 20f else if (compactCover) 14f else 28f,
            bottomDp = if (compactCover) 12f else 22f,
            leftDp = if (coverLeftPreview) 6f else if (land) 16f else 0f,
        ).apply {
            if (land || coverLeftPreview) setPadding(0, topOffset, 0, 0)
        }
        appearanceScrollWrap = sWrap

        val split = LinearLayout(ctx).apply {
            orientation = if (land || coverLeftPreview) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(Insets.left, if (land || coverLeftPreview) 0 else topOffset, Insets.right, 0)
        }
        column.setPadding(0, 0, 0, main.bottomPad + dp(16))
        if (scroll.parent === scaffoldRoot) scaffoldRoot.removeView(scroll)
        sWrap.addView(scroll, flp(MATCH, MATCH))
        when {
            coverLeftPreview -> {
                // Cover display Appearance: tight vertical Cover Player (top) + Cover Home (bottom) on LEFT (33%), spacious settings on RIGHT (67%)
                split.addView(pWrap, LinearLayout.LayoutParams(0, MATCH, 0.33f))
                split.addView(sWrap, LinearLayout.LayoutParams(0, MATCH, 0.67f))
            }
            land -> {
                split.addView(pWrap, LinearLayout.LayoutParams(0, MATCH, 0.43f))
                split.addView(sWrap, LinearLayout.LayoutParams(0, MATCH, 0.57f))
            }
            else -> {
                val previewW = if (compactCover) 0.28f else 0.36f
                split.addView(pWrap, LinearLayout.LayoutParams(MATCH, 0, previewW))
                split.addView(sWrap, LinearLayout.LayoutParams(MATCH, 0, 1f - previewW))
            }
        }
        appearanceSplit = split
        scaffoldRoot.addView(split, 0, flp(MATCH, MATCH))
        body.addView(View(ctx), lp(h = dp(14)))
    }

    private fun buildAppearancePinned(land: Boolean) {
        val preview = PlayerThemePreviewView(ctx)
        appearancePreview = preview
        buildPinnedPreviewSplit(land, preview)
        buildAppearance()
    }

    private fun buildAppearance() {
        val s = Theme.scheme
        lateinit var accentAreaWrap: Collapsible
        lateinit var accentLockedWrap: Collapsible

        group("アプリ全体のテーマ") {
            addView(ctx.text("デザインスタイル", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(
                ConnectedGroup(
                    ctx,
                    listOf("Material" to Ic.PALETTE, "Solid" to Ic.FULLSCREEN, "Graphite" to Ic.SQUARE, "Everything" to Ic.DOT_GRID),
                    AppTheme.pickerIndex(Prefs.appTheme),
                ) { i ->
                    Prefs.appTheme = AppTheme.fromPickerIndex(i)
                    val accentOff = Theme.isAccentDisabled()
                    accentAreaWrap.setExpanded(!accentOff, animate = true)
                    accentLockedWrap.setExpanded(accentOff, animate = true)
                    appearancePreview?.syncState(animate = true, focus = PreviewFocus.FULL)
                    main.refreshAppTheme()
                },
                lp(l = dp(16), r = dp(16), b = dp(12)),
            )

            addView(ctx.text("タブのデザイン", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(2), b = dp(8)))
            addView(ConnectedGroup(ctx, listOf("デフォルト" to null, "フローティング" to null), Prefs.tabBarStyle) { i ->
                Prefs.tabBarStyle = i
                appearancePreview?.syncState(animate = true, focus = PreviewFocus.TAB_BAR)
                main.refreshTabBarStyle()
            }, lp(l = dp(16), r = dp(16), b = dp(12)))
        }

        group("再生画面のテーマ") {
            addView(ctx.text("ジャケット表示", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(ConnectedGroup(ctx, listOf("Material" to Ic.ALBUM, "Solid" to Ic.FULLSCREEN, "Lean" to Ic.SQUARE, "Everything" to Ic.DOT_GRID), Prefs.playerArtTheme) { i ->
                Prefs.playerArtTheme = i
                appearancePreview?.syncState(animate = true, focus = PreviewFocus.ARTWORK)
                main.refreshPlayerTheme()
            }, lp(l = dp(16), r = dp(16), b = dp(12)))

            addView(ctx.text("コントロール", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(2), b = dp(8)))
            addView(ConnectedGroup(ctx, listOf("Material" to Ic.NOTE, "Solid" to Ic.PLAY, "Lean" to Ic.CIRCLE_PLAY, "Everything" to Ic.DOT_GRID), Prefs.playerCtrlTheme) { i ->
                Prefs.playerCtrlTheme = i
                appearancePreview?.syncState(animate = true, focus = PreviewFocus.CONTROLS)
                main.refreshPlayerTheme()
            }, lp(l = dp(16), r = dp(16), b = dp(8)))

            val wavePosBox = ctx.vbox {
                addView(ctx.text("波形の表示位置", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(2), b = dp(8)))
                addView(ConnectedGroup(ctx, listOf("上側のみ" to null, "下側のみ" to null, "両方" to null), Prefs.seekWaveformPos) { i ->
                    Prefs.seekWaveformPos = i
                    appearancePreview?.syncState(animate = true, focus = PreviewFocus.CONTROLS)
                    main.refreshPlayerTheme()
                }, lp(l = dp(16), r = dp(16), b = dp(12)))
            }
            val wavePosWrap = Collapsible(ctx, wavePosBox, initiallyExpanded = Prefs.seekWaveform)
            addView(switch(Ic.WAVEFORM, "シークバーに音量波形を表示", "どのテーマでも曲の音量に合わせた波形を表示", Prefs.seekWaveform) { on ->
                Prefs.seekWaveform = on
                wavePosWrap.setExpanded(on, animate = true)
                appearancePreview?.syncState(animate = true, focus = PreviewFocus.CONTROLS)
                main.refreshPlayerTheme()
            })
            addView(wavePosWrap, lp(MATCH, if (Prefs.seekWaveform) WRAP else 0))

            addView(
                buildSpectrumSettingsSection(
                    ctx = ctx,
                    horizontalInsetDp = 16,
                    primaryTexts = primaryTexts,
                    secondaryTexts = secondaryTexts,
                    onChanged = {
                        appearancePreview?.syncState(animate = true, focus = PreviewFocus.SPECTRUM)
                        main.refreshPlayerTheme()
                    },
                    onResetDone = {
                        main.snack("スペクトラム設定をリセットしました")
                    },
                ),
                lp(MATCH, WRAP),
            )
        }

        group("ホーム画面") {
            addView(ctx.text("カテゴリの背景", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(
                ConnectedGroup(
                    ctx,
                    listOf("なし" to null, "アクセント" to null, "グレー" to null),
                    Prefs.homeCategoryBg.coerceIn(0, 2),
                ) { idx ->
                    Prefs.homeCategoryBg = idx
                    appearancePreview?.syncState(animate = true, focus = PreviewFocus.SPEED_DIAL)
                    main.refreshHomeLayout()
                },
                lp(l = dp(16), r = dp(16), b = dp(8)),
            )
            fun homeLayoutSub(): String {
                val list = HomeLayoutStore.list()
                if (list.isEmpty()) return "カテゴリの並び替えと非表示を設定"
                val hidden = list.count { it.hidden }
                return if (hidden > 0) "${list.size}カテゴリ • ${hidden}件非表示" else "${list.size}カテゴリ • タップして並び替え"
            }
            var layoutSubTv: TextView? = null
            val layoutRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(12), dp(14), dp(12))
                addView(
                    View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.GRID, if (AppTheme.isEverything()) sch.onSurface else sch.primary) },
                    lp(dp(22), dp(22), r = dp(14)),
                )
                addView(ctx.vbox {
                    addView(ctx.text("ホームの並び替え・非表示", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                    layoutSubTv = ctx.text(homeLayoutSub(), Type.BodySmall, s.onSurfaceVariant).also { secondaryTexts.add(it) }
                    addView(layoutSubTv, lp(t = dp(2)))
                }, lp(0, WRAP, 1f))
                addView(
                    View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.CHEVRON_RIGHT, sch.onSurfaceVariant) },
                    lp(dp(20), dp(20)),
                )
                setOnClickListener { main.push(SettingsScreen(main, SettingsCat.HOME_LAYOUT)) }
                Press.attach(this, 0.98f)
            }
            homeLayoutSummaryRefresh = { layoutSubTv?.text = homeLayoutSub() }
            addView(layoutRow)
        }

        group("スピードダイヤル") {
            addView(ctx.text("縦の列数", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(
                ConnectedGroup(
                    ctx,
                    listOf("1列" to null, "2列" to null, "3列" to null, "4列" to null),
                    (Prefs.speedDialRows - 1).coerceIn(0, 3),
                ) { idx ->
                    Prefs.speedDialRows = idx + 1
                    appearancePreview?.syncState(animate = true, focus = PreviewFocus.SPEED_DIAL)
                    main.refreshSpeedDialLayout()
                },
                lp(l = dp(16), r = dp(16), b = dp(8)),
            )
            val squareRow = switch(
                Ic.SQUARE,
                "縦横同じ数にする",
                "ページ内の横の列数を縦と同じ数（例: 2×2 / 3×3）にします",
                Prefs.speedDialSquarePage,
            ) { on ->
                Prefs.speedDialSquarePage = on
                appearancePreview?.syncState(animate = true, focus = PreviewFocus.SPEED_DIAL)
                main.refreshSpeedDialLayout()
            }
            val squareWrap = Collapsible(ctx, squareRow, initiallyExpanded = Prefs.speedDialPaged)
            addView(
                switch(
                    Ic.DOT_GRID,
                    "ページ方式にする",
                    "オフ時は横スクロールで一覧表示し、サイコロを一番最後に配置します",
                    Prefs.speedDialPaged,
                ) { on ->
                    Prefs.speedDialPaged = on
                    squareWrap.setExpanded(on, animate = true)
                    appearancePreview?.syncState(animate = true, focus = PreviewFocus.SPEED_DIAL)
                    main.refreshSpeedDialLayout()
                }
            )
            addView(squareWrap, lp(MATCH, if (Prefs.speedDialPaged) WRAP else 0))
        }

        group("カラーとテーマ") {
            addView(ctx.text("テーマモード", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            val mode = when (Prefs.themeMode) { 1 -> 0; 2 -> 1; else -> 2 }
            addView(ConnectedGroup(ctx, listOf("ライト" to Ic.LIGHT, "ダーク" to Ic.DARK, "自動" to Ic.AUTO), mode) { i ->
                Prefs.themeMode = when (i) { 0 -> 1; 1 -> 2; else -> 0 }
                appearancePreview?.setFocus(PreviewFocus.FULL, animate = true)
                Theme.transitionTo(main)
                Insets.setup(main)
            }, lp(l = dp(16), r = dp(16), b = dp(12)))

            val accentLockedNote = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(4), dp(16), dp(10))
                val alert = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    bgd = shape(ColorMath.withAlpha(app.soniva.ui.Scheme.NOTHING_RED, 0.09f), 6f)
                    addView(View(ctx).apply { bgd = shape(app.soniva.ui.Scheme.NOTHING_RED, 2f) }, lp(dp(3), dp(28), r = dp(10)))
                    addView(ctx.text("Everything テーマではアクセントカラーは無効です（モノクロ基準・最小限のシグナルレッド）", Type.BodySmall, s.onSurfaceVariant, 2).also { secondaryTexts.add(it) }, lp(0, WRAP, 1f, t = dp(8), b = dp(8), r = dp(10)))
                }
                addView(alert, lp(MATCH, WRAP))
            }
            accentLockedWrap = Collapsible(ctx, accentLockedNote, initiallyExpanded = Theme.isAccentDisabled())
            addView(accentLockedWrap, lp(MATCH, if (Theme.isAccentDisabled()) WRAP else 0))

            val accentBox = ctx.vbox {
                val swatchBox = ctx.vbox {
                    addView(ctx.text("アクセントカラー", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(4), b = dp(8)))
                    val sw = android.widget.HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
                    val row = ctx.hbox().apply { setPadding(dp(16), 0, dp(16), dp(8)) }
                    val swatches = ArrayList<Swatch>()
                    Theme.seeds.forEach { seed ->
                        val v = Swatch(ctx, seed); v.checked = seed == Prefs.seedColor
                        swatches.add(v)
                        v.setOnClickListener {
                            Prefs.seedColor = seed
                            swatches.forEach { other -> other.checked = other.seed == seed }
                            appearancePreview?.setFocus(PreviewFocus.FULL, animate = true)
                            Theme.transitionTo(main)
                        }
                        row.addView(v, lp(WRAP, WRAP, r = dp(12)))
                    }
                    sw.addView(row); addView(sw)
                }
                val swatchWrap = Collapsible(ctx, swatchBox, initiallyExpanded = !Prefs.dynamicPlayer)
                addView(switch(Ic.SPARKLE, "アートワークの色を使う", "ジャケットの色でアプリ全体を自動配色", Prefs.dynamicPlayer) {
                    Prefs.dynamicPlayer = it
                    swatchWrap.setExpanded(!it, animate = true)
                    appearancePreview?.setFocus(PreviewFocus.FULL, animate = true)
                    Theme.transitionTo(main)
                })
                addView(swatchWrap, lp(MATCH, if (Prefs.dynamicPlayer) 0 else WRAP))
            }
            accentAreaWrap = Collapsible(ctx, accentBox, initiallyExpanded = !Theme.isAccentDisabled())
            addView(accentAreaWrap, lp(MATCH, if (Theme.isAccentDisabled()) 0 else WRAP))
        }

        group("アプリアイコン") {
            val ev = AppTheme.isEverything()
            addView(
                ctx.text("ホーム画面に表示する Soniva アイコンのカラーを選択できます", Type.BodySmall, s.onSurfaceVariant).also { secondaryTexts.add(it) },
                lp(l = dp(16), r = dp(16), t = dp(8), b = dp(10))
            )
            val cells = ArrayList<Pair<Int, LinearLayout>>()
            val nameLabels = ArrayList<Pair<Int, TextView>>()
            val checkBadges = ArrayList<Pair<Int, View>>()

            fun refreshIconSelection() {
                val curS = Theme.scheme
                val curEv = AppTheme.isEverything()
                val cur = Prefs.appIconStyle
                cells.forEachIndexed { idx, (id, box) ->
                    val sel = id == cur
                    val bg = when {
                        sel && curEv -> if (curS.dark) 0xFF232328.toInt() else 0xFFE5E5EA.toInt()
                        sel -> ColorMath.withAlpha(curS.primaryContainer, 0.55f)
                        else -> curS.surfaceContainerHigh
                    }
                    box.bgd = shape(bg, if (curEv) 10f else 14f)
                    nameLabels[idx].second.setTextColor(if (sel) (if (curEv) curS.onSurface else curS.primary) else curS.onSurface)
                    checkBadges[idx].second.visibility = if (sel) View.VISIBLE else View.INVISIBLE
                }
            }

            val gridWrap = ctx.vbox { setPadding(dp(12), 0, dp(12), dp(6)) }
            val cols = 3
            var idx = 0
            while (idx < AppIconStyle.ALL.size) {
                val row = ctx.hbox(Gravity.CENTER_VERTICAL)
                for (c in 0 until cols) {
                    val v = AppIconStyle.ALL.getOrNull(idx + c)
                    if (v != null) {
                        val chk = View(ctx).themeBind { sch ->
                            bgd = shape(sch.primary, Shape.FULL)
                        }
                        val chkFrame = FrameLayout(ctx).apply {
                            addView(chk, flp(dp(18), dp(18)))
                            addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.CHECK, sch.onPrimary, dp(13)) }, flp(dp(13), dp(13), Gravity.CENTER))
                        }
                        val iconPreview = FrameLayout(ctx).apply {
                            val icView = SonivaAppIconView(ctx, circleBg = true, customVariant = v)
                            addView(icView, flp(dp(48), dp(48), Gravity.CENTER))
                            addView(chkFrame, flp(dp(18), dp(18), Gravity.BOTTOM or Gravity.END))
                        }
                        val lbl = ctx.text(v.label, Type.LabelMedium, s.onSurface, 1) {
                            gravity = Gravity.CENTER
                            typeface = Fonts.weight(600)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                        }
                        val cell = ctx.vbox(Gravity.CENTER_HORIZONTAL) {
                            setPadding(dp(6), dp(10), dp(6), dp(9))
                            addView(iconPreview, lp(dp(52), dp(52), b = dp(6)))
                            addView(lbl, lp(MATCH, WRAP))
                            setOnClickListener {
                                if (Prefs.appIconStyle != v.id) {
                                    AppIconStyle.setStyle(ctx, v.id)
                                    refreshIconSelection()
                                    main.snack("アプリアイコンを「${v.label}」に変更しました")
                                }
                            }
                            Press.attach(this, 0.94f)
                        }
                        cells.add(v.id to cell)
                        nameLabels.add(v.id to lbl)
                        checkBadges.add(v.id to chkFrame)
                        row.addView(cell, lp(0, WRAP, 1f, l = if (c == 0) 0 else dp(4), r = if (c == cols - 1) 0 else dp(4)))
                    } else {
                        row.addView(View(ctx), lp(0, dp(1), 1f, l = dp(4)))
                    }
                }
                gridWrap.addView(row, lp(MATCH, WRAP, b = if (idx + cols < AppIconStyle.ALL.size) dp(8) else 0))
                idx += cols
            }
            gridWrap.themeBind { refreshIconSelection() }
            addView(gridWrap)
            addView(
                ctx.text("※ ホーム画面への反映に数秒かかる場合があります", Type.LabelSmall, s.onSurfaceVariant).also { secondaryTexts.add(it) },
                lp(l = dp(16), r = dp(16), b = dp(6))
            )
        }

        group("エフェクト") {
            addView(switch(Ic.BLUR, "マテリアルブラー", "古い端末ではオフにするとさらに軽くなります", Prefs.blur) {
                Prefs.blur = it
                main.onBlurSettingChanged(it)
                appearancePreview?.setFocus(PreviewFocus.FULL, animate = true)
                appearancePreview?.refreshTheme()
            })
        }

        group("画面と向き") {
            val sbRow = switch(Ic.FULLSCREEN, "横画面でステータスバーを非表示", "横向き時にステータスバーを隠して広く表示", Prefs.hideStatusBarLandscape) {
                Prefs.hideStatusBarLandscape = it
                main.applyOrientationPolicy()
            }
            val sbWrap = Collapsible(ctx, sbRow, initiallyExpanded = Prefs.landscapeEnabled)
            addView(switch(Ic.ROTATE, "横画面対応", "横向き時の専用レイアウトと回転を有効にする", Prefs.landscapeEnabled) {
                Prefs.landscapeEnabled = it
                sbWrap.setExpanded(it, animate = true)
                main.applyOrientationPolicy()
            })
            addView(sbWrap, lp(MATCH, if (Prefs.landscapeEnabled) WRAP else 0))

            addView(ctx.text("画面を消えないようにする", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            lateinit var wakeOptsWrap: Collapsible
            addView(ConnectedGroup(ctx, listOf("オフ" to null, "充電中のみ" to null, "常に" to null), Prefs.keepScreenOnMode) { i ->
                Prefs.keepScreenOnMode = i
                wakeOptsWrap.setExpanded(i != ScreenWakePolicy.OFF, animate = true)
                main.updateKeepScreenOn()
            }, lp(l = dp(16), r = dp(16), b = dp(8)))

            val wakeBox = ctx.vbox {
                addView(switch(Ic.PLAY, "再生中のみ画面を維持", "曲を再生している間だけ画面の自動消灯を防ぎます", Prefs.keepScreenOnOnlyPlaying) {
                    Prefs.keepScreenOnOnlyPlaying = it
                    main.updateKeepScreenOn()
                })
                addView(
                    ctx.text(
                        "⚠ 長時間同じ画面を表示し続けると、有機ELディスプレイ等で画面の焼き付きが発生する可能性があります。据え置き・車載用途向けの設定です。",
                        Type.BodySmall,
                        s.error
                    ),
                    lp(l = dp(16), r = dp(16), t = dp(2), b = dp(10))
                )
            }
            wakeOptsWrap = Collapsible(ctx, wakeBox, initiallyExpanded = Prefs.keepScreenOnMode != ScreenWakePolicy.OFF)
            addView(wakeOptsWrap, lp(MATCH, if (Prefs.keepScreenOnMode != ScreenWakePolicy.OFF) WRAP else 0))
        }
    }

    // ------------------------------------------------------------------ Home Layout Reorder & Visibility

    private fun buildHomeLayout() {
        val s = Theme.scheme
        body.addView(
            ctx.text(
                "上下ボタンでホームの順番を入れ替え、目のアイコンで非表示にできます。背景チップをタップするとカテゴリごとの背景も個別に設定できます。",
                Type.BodySmall,
                s.onSurfaceVariant,
            ).also { secondaryTexts.add(it) },
            lp(l = dp(20), r = dp(20), b = dp(12)),
        )

        val listHolder = ctx.vbox()

        fun populateEntries() {
            listHolder.removeAllViews()
            val curS = Theme.scheme
            val entries = HomeLayoutStore.list()
            if (entries.isEmpty()) {
                listHolder.addView(
                    ctx.text(
                        "ホームタブを一度開くと、表示されているカテゴリがここに一覧表示されます。",
                        Type.BodyMedium,
                        curS.onSurfaceVariant,
                    ).also { secondaryTexts.add(it) },
                    lp(l = dp(16), r = dp(16), t = dp(16), b = dp(16)),
                )
                return
            }

            entries.forEachIndexed { idx, entry ->
                val season = SeasonStyle.detectSeason(entry.title)
                val rowAlpha = if (entry.hidden) 0.48f else 1f
                val bgLabel = if (season != null && entry.bgOverride == HomeCategoryBg.INHERIT) "季節装飾" else HomeCategoryBg.label(entry.bgOverride)
                val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(14), dp(10), dp(8), dp(10))
                    val infoCol = ctx.vbox {
                        alpha = rowAlpha
                        val titleRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
                            addView(
                                ctx.text(entry.title, Type.TitleSmall, curS.onSurface, 1) {
                                    typeface = Fonts.weight(600)
                                    if (App.sdk < 21) paint.isFakeBoldText = true
                                }.themeBind { sch -> setTextColor(sch.onSurface) },
                                lp(0, WRAP, 1f, r = dp(6)),
                            )
                        }
                        addView(titleRow, lp(MATCH, WRAP))

                        val metaRow = ctx.hbox(Gravity.CENTER_VERTICAL) {
                            if (entry.source.isNotEmpty() || season != null) {
                                val tagText = season?.jaLabel ?: entry.source
                                val tag = ctx.text(tagText, Type.LabelSmall, curS.onSurfaceVariant, 1) {
                                    setPadding(dp(7), dp(2), dp(7), dp(2))
                                    typeface = Fonts.weight(700)
                                    if (App.sdk < 21) paint.isFakeBoldText = true
                                }.themeBind { sch ->
                                    if (season != null) {
                                        val pal = SeasonStyle.palette(season, sch.dark)
                                        setTextColor(pal.chipFg)
                                        bgd = shape(pal.chipBg, Shape.FULL)
                                    } else {
                                        setTextColor(sch.onSurfaceVariant)
                                        bgd = shape(sch.surfaceContainerHigh, Shape.FULL)
                                    }
                                }
                                addView(tag, lp(WRAP, WRAP, r = dp(6)))
                            }
                            val bgChip = ctx.text("背景: $bgLabel", Type.LabelSmall, curS.primary, 1) {
                                setPadding(dp(8), dp(2), dp(8), dp(2))
                                isClickable = true
                                setOnClickListener {
                                    HomeLayoutStore.cycleBgOverride(entry.id)
                                    main.refreshHomeLayout()
                                    populateEntries()
                                }
                                Press.attach(this, 0.94f)
                            }.themeBind { sch ->
                                when {
                                    season != null && entry.bgOverride == HomeCategoryBg.INHERIT -> {
                                        val pal = SeasonStyle.palette(season, sch.dark)
                                        setTextColor(pal.accent)
                                        bgd = shape(pal.chipBg, Shape.FULL)
                                    }
                                    entry.bgOverride == HomeCategoryBg.ACCENT -> {
                                        setTextColor(if (AppTheme.isEverything()) sch.onSurface else sch.onPrimaryContainer)
                                        bgd = shape(if (AppTheme.isEverything()) sch.surfaceContainerHighest else sch.primaryContainer, Shape.FULL)
                                    }
                                    entry.bgOverride == HomeCategoryBg.GRAY -> {
                                        setTextColor(sch.onSurface)
                                        bgd = shape(sch.surfaceContainerHighest, Shape.FULL)
                                    }
                                    else -> {
                                        setTextColor(sch.onSurfaceVariant)
                                        bgd = shape(sch.surfaceContainerHigh, Shape.FULL)
                                    }
                                }
                            }
                            addView(bgChip, lp(WRAP, WRAP))
                        }
                        addView(metaRow, lp(WRAP, WRAP, t = dp(4)))
                    }
                    addView(infoCol, lp(0, WRAP, 1f, r = dp(4)))

                    val upBtn = IconBtn(ctx, Ic.UP, IconStyle.STANDARD, 36, 20).apply {
                        isEnabled = idx > 0
                        alpha = if (idx > 0) 1f else 0.28f
                        setOnClickListener {
                            HomeLayoutStore.move(entry.id, -1)
                            main.refreshHomeLayout()
                            populateEntries()
                        }
                    }
                    val downBtn = IconBtn(ctx, Ic.DOWN, IconStyle.STANDARD, 36, 20).apply {
                        isEnabled = idx < entries.lastIndex
                        alpha = if (idx < entries.lastIndex) 1f else 0.28f
                        setOnClickListener {
                            HomeLayoutStore.move(entry.id, +1)
                            main.refreshHomeLayout()
                            populateEntries()
                        }
                    }
                    val visBtn = IconBtn(ctx, if (entry.hidden) Ic.EYE_OFF else Ic.EYE, IconStyle.STANDARD, 38, 20).apply {
                        tint = if (entry.hidden) curS.onSurfaceVariant else curS.primary
                        setOnClickListener {
                            HomeLayoutStore.setHidden(entry.id, !entry.hidden)
                            main.refreshHomeLayout()
                            populateEntries()
                        }
                    }
                    addView(upBtn)
                    addView(downBtn)
                    addView(visBtn)
                }
                listHolder.addView(row, lp(MATCH, WRAP))
                if (idx < entries.lastIndex) {
                    listHolder.addView(
                        View(ctx).themeBind { sch -> setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, 0.25f)) },
                        lp(MATCH, dp(1), l = dp(14), r = dp(14)),
                    )
                }
            }
        }

        group("表示順とカテゴリ設定") {
            addView(listHolder, lp(MATCH, WRAP))
        }
        populateEntries()

        body.addView(
            M3Button(ctx, "デフォルトの順番に戻す", BtnStyle.OUTLINED, BtnSize.M).apply {
                setOnClickListener {
                    HomeLayoutStore.reset()
                    main.refreshHomeLayout()
                    populateEntries()
                    main.snack("ホームのレイアウトを初期状態に戻しました")
                }
            },
            lp(WRAP, WRAP, l = dp(20), t = dp(14), b = dp(8)),
        )
    }

    // ------------------------------------------------------------------ Home screen widgets (Identical Pinned Preview + EdgeFadeFrame Layout as Appearance)

    private fun buildWidgetsPinned(land: Boolean) {
        val initCfg = JacketWidget.defaults(widgetKind)
        val preview = WidgetPreviewView(ctx, widgetKind, initCfg)
        widgetPreview = preview
        buildPinnedPreviewSplit(land, preview)
        buildWidgets()
    }

    private fun buildWidgets() {
        val s = Theme.scheme
        var curCfg = JacketWidget.defaults(widgetKind)
        var syncingControls = false

        lateinit var bgSw: M3Switch
        lateinit var shapeGroup: ConnectedGroup
        lateinit var bgThemeGroup: ConnectedGroup
        lateinit var bgThemeWrap: Collapsible
        lateinit var needleSw: M3Switch
        lateinit var needleWrap: Collapsible
        lateinit var bgOptsWrap: Collapsible
        lateinit var slidesSw: M3Switch
        lateinit var artGroupJacket: ConnectedGroup
        lateinit var artGroupPlayer: ConnectedGroup
        lateinit var artJacketWrap: Collapsible
        lateinit var artPlayerWrap: Collapsible
        lateinit var ctrlGroup: ConnectedGroup
        lateinit var artSectionWrap: Collapsible
        lateinit var ctrlSectionWrap: Collapsible

        fun bgThemeIdx(k: WidgetKind, c: WidgetConfig): Int =
            JacketWidgetMath.BG_THEMES.indexOf(JacketWidgetMath.effectiveBgTheme(k, c.bgTheme, Prefs.playerArtTheme)).coerceAtLeast(0)

        fun artIdx(k: WidgetKind, c: WidgetConfig): Int =
            JacketWidgetMath.allowedArtThemes(k).indexOf(JacketWidgetMath.effectiveArtTheme(k, c.art, Prefs.playerArtTheme)).coerceAtLeast(0)

        fun applyCfg(next: WidgetConfig, animate: Boolean = true) {
            curCfg = next
            JacketWidget.setDefaults(widgetKind, next)
            widgetPreview?.syncState(widgetKind, next, animate = animate)
        }

        group("ウィジェットの種類") {
            val kindHdr = ctx.text("プレビュー・追加する種類  •  ${widgetKind.size}", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }
            addView(kindHdr, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(
                ConnectedGroup(ctx, WidgetKind.entries.map { it.label to null }, widgetKind.ordinal) { i ->
                    val nextKind = WidgetKind.entries[i]
                    widgetKind = nextKind
                    kindHdr.text = "プレビュー・追加する種類  •  ${nextKind.size}"
                    curCfg = JacketWidget.defaults(nextKind)
                    syncingControls = true
                    bgSw.checked = curCfg.bg
                    shapeGroup.select(if (curCfg.chip) 1 else 0, notify = false)
                    bgThemeGroup.select(bgThemeIdx(nextKind, curCfg), notify = false)
                    bgThemeWrap.setExpanded(nextKind != WidgetKind.JACKET, animate = true)
                    needleSw.checked = curCfg.needle
                    needleWrap.setExpanded(nextKind == WidgetKind.RECORD, animate = true)
                    bgOptsWrap.setExpanded(curCfg.bg, animate = true)
                    slidesSw.checked = curCfg.slides
                    if (nextKind == WidgetKind.JACKET) artGroupJacket.select(artIdx(nextKind, curCfg), notify = false)
                    if (nextKind == WidgetKind.PLAYER) artGroupPlayer.select(artIdx(nextKind, curCfg), notify = false)
                    artJacketWrap.setExpanded(nextKind == WidgetKind.JACKET, animate = true)
                    artPlayerWrap.setExpanded(nextKind == WidgetKind.PLAYER, animate = true)
                    ctrlGroup.select(if (curCfg.ctrl >= 0) curCfg.ctrl else Prefs.playerCtrlTheme, notify = false)
                    artSectionWrap.setExpanded(nextKind == WidgetKind.JACKET || nextKind == WidgetKind.PLAYER, animate = true)
                    ctrlSectionWrap.setExpanded(nextKind == WidgetKind.PLAYER || nextKind == WidgetKind.CONTROLS, animate = true)
                    syncingControls = false
                    widgetPreview?.syncState(nextKind, curCfg, animate = true)
                },
                lp(l = dp(16), r = dp(16), b = dp(12)),
            )
        }

        group("背景とスタイル") {
            val bgOptsBox = ctx.vbox {
                addView(ctx.text("背景の形", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(2), b = dp(8)))
                shapeGroup = ConnectedGroup(ctx, listOf("カード" to null, "チップ" to null), if (curCfg.chip) 1 else 0) { idx ->
                    if (!syncingControls) applyCfg(curCfg.copy(chip = idx == 1))
                }
                addView(shapeGroup, lp(l = dp(16), r = dp(16), b = dp(10)))

                val bgThemeBox = ctx.vbox {
                    addView(ctx.text("背景のテーマ", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(2), b = dp(8)))
                    bgThemeGroup = ConnectedGroup(
                        ctx,
                        listOf("Material" to Ic.PALETTE, "Solid" to Ic.FULLSCREEN, "Everything" to Ic.DOT_GRID),
                        bgThemeIdx(widgetKind, curCfg),
                    ) { idx ->
                        if (!syncingControls) applyCfg(curCfg.copy(bgTheme = JacketWidgetMath.BG_THEMES[idx]))
                    }
                    addView(bgThemeGroup, lp(l = dp(16), r = dp(16), b = dp(12)))
                }
                val showBgTheme = widgetKind != WidgetKind.JACKET
                bgThemeWrap = Collapsible(ctx, bgThemeBox, initiallyExpanded = showBgTheme)
                addView(bgThemeWrap, lp(MATCH, if (showBgTheme) WRAP else 0))

                val needleBox = ctx.vbox {
                    addView(switch(Ic.EXPLORE, "針を表示", "レコード盤の上にターンテーブルの針を表示", curCfg.needle, onSwitchRef = { needleSw = it }) { on ->
                        if (!syncingControls) applyCfg(curCfg.copy(needle = on))
                    })
                }
                val showNeedleOpt = widgetKind == WidgetKind.RECORD
                needleWrap = Collapsible(ctx, needleBox, initiallyExpanded = showNeedleOpt)
                addView(needleWrap, lp(MATCH, if (showNeedleOpt) WRAP else 0))
            }
            bgOptsWrap = Collapsible(ctx, bgOptsBox, initiallyExpanded = curCfg.bg)
            addView(switch(Ic.PALETTE, "背景", "カード・チップの背景を表示", curCfg.bg, onSwitchRef = { bgSw = it }) { on ->
                if (syncingControls) return@switch
                bgOptsWrap.setExpanded(on, animate = true)
                applyCfg(curCfg.copy(bg = on))
            })
            addView(bgOptsWrap, lp(MATCH, if (curCfg.bg) WRAP else 0))
        }

        val artSectionBox = ctx.vbox {
            groupInto(this, "ジャケットのテーマ") {
                addView(switch(Ic.ALBUM, "ジャケットのスクロール", "再生していないとき、スピードダイヤルのジャケットを順に表示", curCfg.slides, onSwitchRef = { slidesSw = it }) { on ->
                    if (!syncingControls) applyCfg(curCfg.copy(slides = on))
                })
                addView(ctx.text("ジャケット表示", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(4), b = dp(8)))

                val jacketAllowed = JacketWidgetMath.allowedArtThemes(WidgetKind.JACKET)
                artGroupJacket = ConnectedGroup(
                    ctx,
                    listOf("Material" to Ic.ALBUM, "Lean" to Ic.SQUARE),
                    artIdx(WidgetKind.JACKET, curCfg),
                ) { idx ->
                    if (!syncingControls) applyCfg(curCfg.copy(art = jacketAllowed[idx]))
                }
                val jBox = ctx.vbox { addView(artGroupJacket, lp(l = dp(16), r = dp(16), b = dp(12))) }
                val isJ = widgetKind == WidgetKind.JACKET
                artJacketWrap = Collapsible(ctx, jBox, initiallyExpanded = isJ)
                addView(artJacketWrap, lp(MATCH, if (isJ) WRAP else 0))

                val playerAllowed = JacketWidgetMath.allowedArtThemes(WidgetKind.PLAYER)
                artGroupPlayer = ConnectedGroup(
                    ctx,
                    listOf("Material" to Ic.ALBUM, "Solid" to Ic.FULLSCREEN, "Lean" to Ic.SQUARE),
                    artIdx(WidgetKind.PLAYER, curCfg),
                ) { idx ->
                    if (!syncingControls) applyCfg(curCfg.copy(art = playerAllowed[idx]))
                }
                val pBox = ctx.vbox { addView(artGroupPlayer, lp(l = dp(16), r = dp(16), b = dp(12))) }
                val isP = widgetKind == WidgetKind.PLAYER
                artPlayerWrap = Collapsible(ctx, pBox, initiallyExpanded = isP)
                addView(artPlayerWrap, lp(MATCH, if (isP) WRAP else 0))
            }
        }
        val showArt = widgetKind == WidgetKind.JACKET || widgetKind == WidgetKind.PLAYER
        artSectionWrap = Collapsible(ctx, artSectionBox, initiallyExpanded = showArt)
        body.addView(artSectionWrap, lp(MATCH, if (showArt) WRAP else 0))

        val ctrlSectionBox = ctx.vbox {
            groupInto(this, "コントロールのテーマ") {
                addView(ctx.text("コントロール", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
                ctrlGroup = ConnectedGroup(
                    ctx,
                    listOf("Material" to Ic.NOTE, "Solid" to Ic.PLAY, "Lean" to Ic.CIRCLE_PLAY, "Everything" to Ic.DOT_GRID),
                    if (curCfg.ctrl >= 0) curCfg.ctrl else Prefs.playerCtrlTheme,
                ) { idx ->
                    if (!syncingControls) applyCfg(curCfg.copy(ctrl = idx))
                }
                addView(ctrlGroup, lp(l = dp(16), r = dp(16), b = dp(12)))
            }
        }
        val showCtrl = widgetKind == WidgetKind.PLAYER || widgetKind == WidgetKind.CONTROLS
        ctrlSectionWrap = Collapsible(ctx, ctrlSectionBox, initiallyExpanded = showCtrl)
        body.addView(ctrlSectionWrap, lp(MATCH, if (showCtrl) WRAP else 0))

        body.addView(
            ctx.text("テーマは、選ぶまではアプリの再生画面と同じになります", Type.BodySmall, s.onSurfaceVariant).also { secondaryTexts.add(it) },
            lp(l = dp(24), t = dp(6), r = dp(24), b = dp(8)),
        )

        body.addView(
            M3Button(ctx, "ホームに追加", BtnStyle.FILLED, BtnSize.M).apply {
                setOnClickListener {
                    if (!JacketWidget.pin(ctx, widgetKind)) main.snack("このホームアプリでは、ウィジェットの一覧から追加してください")
                }
            },
            lp(MATCH, WRAP, l = dp(16), t = dp(6), r = dp(16), b = dp(8)),
        )

        val placed = ctx.vbox()
        body.addView(placed)
        placedWidgetsRefresh = {
            placed.removeAllViews()
            val widgets = JacketWidget.placed(ctx)
            if (widgets.isNotEmpty()) groupInto(placed, "ホームにあるウィジェット") {
                widgets.forEach { (id, kind) ->
                    addView(row(Ic.GRID, kind.label, JacketWidget.config(id, kind).summary(kind)) {
                        main.startActivity(Intent(main, WidgetConfigActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                    })
                }
            }
        }
        placedWidgetsRefresh?.invoke()
    }

    // ------------------------------------------------------------------ Playback & Music Service

    private fun buildPlayback() {
        val s = Theme.scheme

        lateinit var singleWrap: Collapsible
        lateinit var chipWrap: Collapsible

        fun onPolicyUpdated() {
            val single = Prefs.serviceMode == ServicePolicy.MODE_SINGLE
            singleWrap.setExpanded(single, animate = true)
            chipWrap.setExpanded(!single, animate = true)
            main.onServiceModeChanged()
        }

        group("音楽サービス") {
            addView(ctx.text("表示モード", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(10), b = dp(8)))
            addView(ConnectedGroup(ctx, listOf("モード切替" to null, "すべて混ぜる" to null, "絞る" to null), Prefs.serviceMode) { i ->
                Prefs.serviceMode = i
                onPolicyUpdated()
            }, lp(l = dp(16), r = dp(16), b = dp(8)))

            val singleBox = ctx.vbox {
                addView(ctx.text("使用するサービス（ソース表記は自動で非表示）", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(4), b = dp(8)))
                addView(ConnectedGroup(ctx, listOf("YouTube Music" to Ic.PLAY, "SoundCloud" to Ic.CLOUD), Prefs.singleService) { i ->
                    Prefs.singleService = i
                    onPolicyUpdated()
                }, lp(l = dp(16), r = dp(16), b = dp(8)))
            }
            singleWrap = Collapsible(ctx, singleBox, initiallyExpanded = Prefs.serviceMode == ServicePolicy.MODE_SINGLE)
            addView(singleWrap, lp(MATCH, if (Prefs.serviceMode == ServicePolicy.MODE_SINGLE) WRAP else 0))

            val chipRow = switch(Ic.SPARKLE, "サービスのチップを表示", "再生画面や曲リストに YTM / SoundCloud を表示", Prefs.showSourceChip) {
                Prefs.showSourceChip = it
                main.onServiceModeChanged()
            }
            chipWrap = Collapsible(ctx, chipRow, initiallyExpanded = Prefs.serviceMode != ServicePolicy.MODE_SINGLE)
            addView(chipWrap, lp(MATCH, if (Prefs.serviceMode != ServicePolicy.MODE_SINGLE) WRAP else 0))

            addView(switch(Ic.FOLDER, "ローカルメディアを使用", "オフにするとアプリ全体からローカル曲を非表示にします", Prefs.localMediaEnabled) { on ->
                Prefs.localMediaEnabled = on
                if (!on && Prefs.activeService == ServicePolicy.SVC_LOCAL) {
                    Prefs.activeService = ServicePolicy.SVC_YTM
                }
                main.onServiceModeChanged()
            })
        }

        group("オーディオと再生") {
            val dseeModeBox = ctx.vbox {
                addView(ctx.text("高音質補完モード", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(2), b = dp(8)))
                addView(ConnectedGroup(ctx, listOf("ナチュラル" to null, "クリア" to null, "ダイナミック" to null), Prefs.dseeMode) { i ->
                    Prefs.dseeMode = i
                    main.snackEffectApply("DSEE", Player.refreshAudioEffectsAndEstimateDelayMs())
                }, lp(l = dp(16), r = dp(16), b = dp(10)))
            }
            val dseeModeWrap = Collapsible(ctx, dseeModeBox, initiallyExpanded = Prefs.dseeEnabled)
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.SPARKLE, s.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
                addView(ctx.vbox {
                    addView(ctx.text("DSEE 高音質補完", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                    addView(ctx.text("圧縮音源で削られた高域の余韻と空気感をリアルタイム復元", Type.BodyMedium, s.onSurfaceVariant, 2).also { secondaryTexts.add(it) })
                }, lp(0, WRAP, 1f, r = dp(12)))
                val sw = M3Switch(ctx).apply {
                    setInitial(Prefs.dseeEnabled)
                    onChange = { on ->
                        Prefs.dseeEnabled = on
                        dseeModeWrap.setExpanded(on, animate = true)
                        main.snackEffectApply("DSEE", Player.refreshAudioEffectsAndEstimateDelayMs())
                    }
                }
                addView(sw)
                setOnClickListener { sw.performClick() }
            })
            addView(dseeModeWrap, lp(MATCH, if (Prefs.dseeEnabled) WRAP else 0))

            var eqSubTv: TextView? = null
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(14), dp(16), dp(14))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.EQUALIZER, s.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
                addView(ctx.vbox {
                    addView(ctx.text("イコライザー", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                    val sub = ctx.text(EqPresets.statusSummary(Prefs.eqEnabled, Prefs.eqPreset), Type.BodyMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }
                    eqSubTv = sub
                    addView(sub)
                }, lp(0, WRAP, 1f, r = dp(8)))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(20), dp(20)))
                setOnClickListener { main.push(SettingsScreen(main, SettingsCat.EQUALIZER)) }
                Press.attach(this, 0.98f)
            })
            eqSummaryRefresh = {
                eqSubTv?.text = EqPresets.statusSummary(Prefs.eqEnabled, Prefs.eqPreset)
            }

            addView(switch(Ic.WAVEFORM, "音量の平均化", "曲ごとの音量差を自動で均一化", Prefs.normalizeAudio) {
                Prefs.normalizeAudio = it
                Player.refreshAudioEffects()
            })
            addView(switch(Ic.FAST_FORWARD, "アウトロ後の空白をスキップ", "曲末の長い無音を自動検出して次の曲へ進みます", Prefs.skipOutroSilence) {
                Prefs.skipOutroSilence = it
                Player.refreshAudioEffects()
            })
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.HISTORY, s.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
                addView(ctx.vbox {
                    addView(ctx.text("ダブルタップのスキップ秒数", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                    addView(ctx.text("ジャケット端の送り・戻し幅（長押しで ±5秒）", Type.BodyMedium, s.onSurfaceVariant, 2).also { secondaryTexts.add(it) })
                }, lp(0, WRAP, 1f, r = dp(12)))
                addView(StepCounter(ctx, Prefs.seekStepSec, ArtSeekEdge.MIN_STEP_SEC, ArtSeekEdge.MAX_STEP_SEC, "秒") {
                    Prefs.seekStepSec = it
                }, lp(WRAP, WRAP))
            }, lp(MATCH, WRAP))
            addView(switch(Ic.CLOSE, "タスクキルで再生を停止", "アプリを履歴から終了すると再生も停止します", Prefs.stopOnTaskKill) { Prefs.stopOnTaskKill = it })
        }
        group("歌詞") {
            addView(switch(Ic.LYRICS, "歌詞を中央揃えにする", "通常画面の歌詞を中央寄せで表示します", Prefs.lyricsCenterAlign) {
                Prefs.lyricsCenterAlign = it
                main.refreshLyricsLayout()
            })
            addView(switch(Ic.LYRICS, "サブディスプレイの歌詞を中央揃え", "カバー画面では通常画面と別設定で中央寄せ表示します", Prefs.coverLyricsCenterAlign) {
                Prefs.coverLyricsCenterAlign = it
                main.refreshLyricsLayout()
            })
            addView(ctx.text("歌詞の文字サイズ（通常画面）", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(6), b = dp(8)))
            addView(
                ConnectedGroup(
                    ctx,
                    listOf("小" to null, "標準" to null, "大" to null, "特大" to null),
                    Prefs.lyricsFontSize,
                ) { idx ->
                    Prefs.lyricsFontSize = idx
                    main.refreshLyricsLayout()
                },
                lp(l = dp(16), r = dp(16), b = dp(10)),
            )
            val cur = Player.current
            val lrcCount = app.soniva.net.LocalLyricsStore.count()
            val hasCurLrc = cur != null && app.soniva.net.LocalLyricsStore.has(cur.videoId)
            val sub = when {
                cur != null && hasCurLrc -> "「${cur.title}」に適用中 • 保存済み ${lrcCount} 件"
                cur != null -> "再生中の「${cur.title}」に .lrc / .txt を紐づけ（保存済み ${lrcCount} 件）"
                else -> "曲を再生してから .lrc / .txt を読み込み（保存済み ${lrcCount} 件）"
            }
            addView(row(Ic.LYRICS, "ローカル歌詞 (.lrc) を読み込む", sub) {
                val active = Player.current
                if (active == null) {
                    main.snack("まず曲を再生してから読み込んでください")
                } else {
                    main.pickLocalLrcFor(active) { rebuild() }
                }
            })
            if (cur != null && hasCurLrc) {
                addView(row(Ic.DELETE, "現在の曲のローカル歌詞を削除", "オンライン歌詞の自動取得に戻します") {
                    main.clearLocalLrcFor(cur) { rebuild() }
                })
            }
            if (lrcCount > 0) {
                addView(row(Ic.DELETE, "保存済みのローカル歌詞をすべて削除", "${lrcCount} 件の .lrc ファイルを削除") {
                    M3Dialog(ctx).icon(Ic.DELETE).title("ローカル歌詞をすべて削除")
                        .message("保存済みのローカル歌詞（${lrcCount} 件）をすべて削除しますか？")
                        .button("キャンセル") { it.dismiss() }
                        .button("削除", true) { d ->
                            d.dismiss()
                            app.soniva.net.LocalLyricsStore.clearAll()
                            app.soniva.net.LyricsProvider.clearCache()
                            Player.reloadCurrentLyrics()
                            main.snack("ローカル歌詞をすべて削除しました")
                            rebuild()
                        }.show()
                })
            }
        }
        group("ストリームと地域") {
            addView(ctx.text("コンテンツの地域・言語", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(ConnectedGroup(ctx, listOf("日本 (JP)" to null, "米国 (US)" to null, "端末設定" to null), Prefs.contentRegion) { Prefs.contentRegion = it }, lp(l = dp(16), r = dp(16), b = dp(8)))
            addView(switch(Ic.QUALITY, "データセーバー", "低ビットレートで再生", Prefs.lowQuality) {
                Prefs.lowQuality = it
                Player.clearStreamCache()
            })
            val modes = listOf("自動", "高音質", "AAC")
            addView(ctx.text("ストリーム方式", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), t = dp(12), b = dp(8)))
            addView(ConnectedGroup(ctx, modes.map { it to null }, Prefs.streamMode) {
                Prefs.streamMode = it
                Player.clearStreamCache()
            }, lp(l = dp(16), r = dp(16), b = dp(8)))
            addView(ctx.text("自動: Android 5.0 以上は高音質 Opus/MP4 先読み、4.x は AAC (ADTS) 変換で再生します。", Type.BodySmall, s.onSurfaceVariant).also { secondaryTexts.add(it) }, lp(l = dp(16), r = dp(16), b = dp(8)))
        }
        group("専用端末モード（ホームランチャー）") {
            val isDefHome = app.soniva.LauncherMode.isDefaultHome(ctx)
            lateinit var launcherSubWrap: Collapsible
            lateinit var drawerRowWrap: Collapsible
            lateinit var subDescTv: TextView
            val subBox = ctx.vbox {
                val homeRow = ctx.hbox {
                    setPadding(dp(16), dp(14), dp(16), dp(14))
                    addView(View(ctx).apply { bgd = IconDrawable(Ic.HOME, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(16)))
                    addView(ctx.vbox {
                        addView(ctx.text("デフォルトのホームアプリに設定", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                        subDescTv = ctx.text("", Type.BodySmall, s.onSurfaceVariant).also { secondaryTexts.add(it) }
                        addView(subDescTv)
                    }, lp(0, WRAP, 1f))
                    addView(View(ctx).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(20), dp(20)))
                    setOnClickListener { app.soniva.LauncherMode.openHomeChooser(ctx) }
                    Press.attach(this, 0.98f)
                }
                addView(homeRow)
                drawerRowWrap = addCollapsible(
                    row(Ic.APPS_4, "アプリ一覧ドロワーを開く", "端末内の他アプリを起動") {
                        main.push(AppDrawerScreen(main))
                    },
                    initiallyExpanded = isDefHome
                )
            }
            fun syncLauncherUi(animate: Boolean) {
                val def = app.soniva.LauncherMode.isDefaultHome(ctx)
                subDescTv.text = if (def) "現在 Soniva がデフォルトのホームアプリです（ライブラリ左上にアプリ一覧を表示中）"
                else "デフォルトのホームアプリに設定すると、ライブラリ左上に他アプリを起動できるドロワーアイコンが出ます"
                drawerRowWrap.setExpanded(def, animate = animate)
            }
            syncLauncherUi(animate = false)
            launcherStatusRefresh = { syncLauncherUi(animate = true) }

            addView(switch(
                Ic.HOME,
                "Soniva をホームランチャーにする",
                "OFF の間はホーム操作時にランチャー選択は出ません。古い端末を専用機にする場合のみ ON にしてください。",
                Prefs.launcherMode
            ) { on ->
                app.soniva.LauncherMode.setEnabled(ctx, on)
                launcherSubWrap.setExpanded(on, animate = true)
                syncLauncherUi(animate = true)
                main.notifyLauncherStateChanged(refreshSettings = false)
                main.updateBack()
                if (!on) main.snack("ランチャー属性を無効にしました")
            })
            launcherSubWrap = addCollapsible(subBox, initiallyExpanded = Prefs.launcherMode)
        }
    }

    // ------------------------------------------------------------------ Equalizer (Visual Cards + Unlimited Custom Presets + 10-Band Editor)

    private fun buildEqualizer(land: Boolean) {
        val s = Theme.scheme
        var masterSw: M3Switch? = null
        var syncOnToggle: ((Boolean) -> Unit)? = null

        group("イコライザー") {
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(View(ctx).apply { bgd = IconDrawable(Ic.EQUALIZER, s.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
                addView(ctx.vbox {
                    addView(ctx.text("イコライザーを使用", Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                    addView(ctx.text("プリセットカードや保存したカスタムで10バンド音質を調整", Type.BodyMedium, s.onSurfaceVariant, 2).also { secondaryTexts.add(it) })
                }, lp(0, WRAP, 1f, r = dp(12)))
                val sw = M3Switch(ctx).apply {
                    setInitial(Prefs.eqEnabled)
                    onChange = { on ->
                        Prefs.eqEnabled = on
                        syncOnToggle?.invoke(on)
                        eqSummaryRefresh?.invoke()
                        main.snackEffectApply("イコライザ", Player.refreshAudioEffectsAndEstimateDelayMs())
                    }
                }
                masterSw = sw
                addView(sw)
                setOnClickListener { sw.performClick() }
            })
        }

        val (cardsAndEditor, toggleHook) = buildEqualizerCardsSection(
            ctx = ctx,
            main = main,
            land = land,
            compact = false,
            onEnsureMasterOn = {
                if (!Prefs.eqEnabled) {
                    Prefs.eqEnabled = true
                    masterSw?.checked = true
                }
            },
            onPresetOrStateChanged = { eqSummaryRefresh?.invoke() },
        )
        syncOnToggle = toggleHook
        body.addView(cardsAndEditor, lp(MATCH, WRAP))
    }

    /**
     * Rich visual wave-artwork banner rendered at the top of every Equalizer card (built-in presets, "新しいカスタム", and saved custom cards).
     */
    internal class EqCardArtworkView(
        ctx: android.content.Context,
        initialBands: FloatArray,
        initialAccent: Int,
        private val isNewCard: Boolean = false,
    ) : View(ctx) {
        private val bands = initialBands.copyOf(EqPresets.BAND_COUNT)
        var accentColor: Int = initialAccent
            set(v) { if (field != v) { field = v; cachedGradH = -1; invalidate() } }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val curvePath = Path()
        private val fillPath = Path()
        private val clipPath = Path()
        private val rect = RectF()
        private val xs = FloatArray(EqPresets.BAND_COUNT)
        private val ys = FloatArray(EqPresets.BAND_COUNT)
        private var cachedGradH = -1
        private var cachedGradCol = 0

        fun update(newBands: FloatArray, newAccent: Int) {
            for (i in 0 until EqPresets.BAND_COUNT) bands[i] = newBands.getOrElse(i) { 0f }
            accentColor = newAccent
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = Theme.scheme
            val ev = AppTheme.isEverything()
            val effCol = if (ev) s.onSurface else accentColor
            val rad = dpf(if (ev) 8f else 11f)
            rect.set(0f, 0f, w, h)

            c.save()
            clipPath.reset()
            clipPath.addRoundRect(rect, floatArrayOf(rad, rad, rad, rad, dpf(4f), dpf(4f), dpf(4f), dpf(4f)), Path.Direction.CW)
            c.clipPath(clipPath)

            // Soft tinted studio backdrop
            bgPaint.color = if (ev) {
                if (s.dark) 0xFF17171A.toInt() else 0xFFEAEAEF.toInt()
            } else {
                ColorMath.blend(s.surfaceContainerHighest, effCol, if (s.dark) 0.22f else 0.16f)
            }
            c.drawRect(rect, bgPaint)

            // Subtle 0dB horizon + vertical harmonic guides
            val midY = h * 0.54f
            gridPaint.strokeWidth = dpf(0.75f)
            gridPaint.color = ColorMath.withAlpha(effCol, if (ev) 0.18f else 0.22f)
            c.drawLine(0f, midY, w, midY, gridPaint)

            if (isNewCard) {
                // Decorative gentle sine wave + crisp centered '+' emblem for "新しいカスタム"
                curvePath.reset()
                val steps = 24
                for (k in 0..steps) {
                    val fx = (w * k) / steps
                    val fy = midY + kotlin.math.sin(k * 0.42f) * (h * 0.16f)
                    if (k == 0) curvePath.moveTo(fx, fy) else curvePath.lineTo(fx, fy)
                }
                linePaint.strokeWidth = dpf(1.6f)
                linePaint.color = ColorMath.withAlpha(effCol, 0.35f)
                c.drawPath(curvePath, linePaint)

                val cx = w * 0.5f; val cy = h * 0.5f
                val br = minOf(w, h) * 0.28f
                dotPaint.color = ColorMath.withAlpha(effCol, if (s.dark) 0.24f else 0.18f)
                c.drawCircle(cx, cy, br, dotPaint)
                linePaint.strokeWidth = dpf(2.1f)
                linePaint.color = effCol
                val arm = br * 0.48f
                c.drawLine(cx - arm, cy, cx + arm, cy, linePaint)
                c.drawLine(cx, cy - arm, cx, cy + arm, linePaint)
                c.restore()
                return
            }

            val padX = dpf(6f)
            val usableW = (w - padX * 2f).coerceAtLeast(1f)
            val maxAmp = h * 0.36f
            for (i in 0 until EqPresets.BAND_COUNT) {
                xs[i] = padX + (usableW * i) / (EqPresets.BAND_COUNT - 1).toFloat()
                val norm = (bands[i] / EqPresets.MAX_DB).coerceIn(-1f, 1f)
                ys[i] = (midY - norm * maxAmp).coerceIn(dpf(5f), h - dpf(5f))
            }

            curvePath.reset()
            fillPath.reset()
            curvePath.moveTo(0f, ys[0])
            curvePath.lineTo(xs[0], ys[0])
            fillPath.moveTo(0f, h)
            fillPath.lineTo(0f, ys[0])
            fillPath.lineTo(xs[0], ys[0])
            for (i in 0 until EqPresets.BAND_COUNT - 1) {
                val mx = (xs[i] + xs[i + 1]) * 0.5f
                curvePath.cubicTo(mx, ys[i], mx, ys[i + 1], xs[i + 1], ys[i + 1])
                fillPath.cubicTo(mx, ys[i], mx, ys[i + 1], xs[i + 1], ys[i + 1])
            }
            curvePath.lineTo(w, ys[EqPresets.BAND_COUNT - 1])
            fillPath.lineTo(w, ys[EqPresets.BAND_COUNT - 1])
            fillPath.lineTo(w, h)
            fillPath.close()

            if (height != cachedGradH || effCol != cachedGradCol) {
                cachedGradH = height
                cachedGradCol = effCol
                fillPaint.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    ColorMath.withAlpha(effCol, if (s.dark) 0.46f else 0.36f),
                    ColorMath.withAlpha(effCol, 0.03f),
                    Shader.TileMode.CLAMP,
                )
            }
            c.drawPath(fillPath, fillPaint)

            linePaint.strokeWidth = dpf(2.1f)
            linePaint.color = effCol
            c.drawPath(curvePath, linePaint)

            // Peak highlight dots on prominent bands
            dotPaint.color = effCol
            for (i in 0 until EqPresets.BAND_COUNT step 3) {
                c.drawCircle(xs[i], ys[i], dpf(1.9f), dotPaint)
            }
            c.restore()
        }
    }

    /** Interactive 10-band graphic equalizer with smooth cubic frequency curve, gradient fill, dB grid, and live dragging pill. */
    internal class GraphicEqView(
        ctx: android.content.Context,
        initialBands: FloatArray,
        initialEnabled: Boolean,
        private val onBandDrag: (bands: FloatArray, finished: Boolean) -> Unit,
    ) : View(ctx) {
        var curveDrawMode: Boolean = Prefs.eqCurveMode
        private val targetBands = initialBands.copyOf(EqPresets.BAND_COUNT)
        private val drawBands = initialBands.copyOf(EqPresets.BAND_COUNT)
        private val animStartBands = FloatArray(EqPresets.BAND_COUNT)
        private var activeEnabled = initialEnabled
        private var draggingBand = -1
        private var morphAnim: ValueAnimator? = null

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val activeBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
            textAlign = Paint.Align.CENTER
        }
        private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
            textAlign = Paint.Align.CENTER
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        private val dbAxisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
            textAlign = Paint.Align.RIGHT
        }
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(dpf(4f), dpf(3f)), 0f)
        }
        private val colHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
            textAlign = Paint.Align.CENTER
            typeface = Fonts.weight(700)
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        private val curvePath = Path()
        private val fillPath = Path()
        private val badgeRect = RectF()
        private val colRect = RectF()
        private val xs = FloatArray(EqPresets.BAND_COUNT)
        private val ys = FloatArray(EqPresets.BAND_COUNT)
        private var cachedShaderH = -1
        private var cachedShaderCol = 0

        fun setActiveEnabled(on: Boolean) {
            activeEnabled = on
            invalidate()
        }

        fun setBands(newBands: FloatArray, animate: Boolean) {
            morphAnim?.cancel()
            for (i in 0 until EqPresets.BAND_COUNT) {
                targetBands[i] = newBands.getOrElse(i) { 0f }.coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB)
                animStartBands[i] = drawBands[i]
            }
            if (!animate) {
                for (i in 0 until EqPresets.BAND_COUNT) drawBands[i] = targetBands[i]
                invalidate()
                return
            }
            morphAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 230L
                interpolator = android.view.animation.DecelerateInterpolator(2.2f)
                addUpdateListener { va ->
                    val f = va.animatedValue as Float
                    for (i in 0 until EqPresets.BAND_COUNT) {
                        drawBands[i] = animStartBands[i] + (targetBands[i] - animStartBands[i]) * f
                    }
                    invalidate()
                }
                start()
            }
        }

        private fun chartLeft(): Float = dpf(32f)
        private fun chartRight(): Float = (width - dp(8)).toFloat().coerceAtLeast(chartLeft() + 10f)
        private fun chartTop(): Float = dpf(28f)
        private fun chartBottom(): Float = (height - dp(40)).toFloat().coerceAtLeast(chartTop() + 20f)

        private fun bandX(i: Int): Float {
            val l = chartLeft(); val r = chartRight()
            val span = (r - l).coerceAtLeast(1f)
            val step = span / EqPresets.BAND_COUNT.toFloat()
            return l + step * (i + 0.5f)
        }

        private fun dbToY(db: Float): Float {
            val t = chartTop(); val b = chartBottom()
            val norm = ((EqPresets.MAX_DB - db.coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB)) / (EqPresets.MAX_DB - EqPresets.MIN_DB)).coerceIn(0f, 1f)
            return t + (b - t) * norm
        }

        private fun yToDb(y: Float): Float {
            val t = chartTop(); val b = chartBottom()
            val norm = ((y - t) / (b - t).coerceAtLeast(1f)).coerceIn(0f, 1f)
            val raw = EqPresets.MAX_DB - norm * (EqPresets.MAX_DB - EqPresets.MIN_DB)
            // Magnetic center detent near 0 dB + crisp 0.5 dB quantization
            if (kotlin.math.abs(raw) < 0.36f) return 0f
            return ((raw * 2f).let { kotlin.math.round(it) } / 2f).coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB)
        }

        override fun onDraw(c: Canvas) {
            val w = width; val h = height
            if (w <= 0 || h <= 0) return
            val s = Theme.scheme
            val ev = AppTheme.isEverything()
            val accent = if (activeEnabled) s.primary else s.onSurfaceVariant
            val cLeft = chartLeft(); val cRight = chartRight()
            val cTop = chartTop(); val cBot = chartBottom()
            val zeroY = dbToY(0f)

            // 1) Horizontal dB gridlines (+12, +6, 0, -6, -12)
            dbAxisPaint.color = ColorMath.withAlpha(s.onSurfaceVariant, 0.72f)
            dbAxisPaint.textSize = dpf(9.5f)
            if (ev) dbAxisPaint.typeface = Fonts.geistMono(context)
            val gridDbs = intArrayOf(12, 6, 0, -6, -12)
            for (db in gridDbs) {
                val gy = dbToY(db.toFloat())
                gridPaint.strokeWidth = dpf(if (db == 0) 1.1f else 0.7f)
                gridPaint.color = ColorMath.withAlpha(s.outlineVariant, if (db == 0) 0.70f else 0.32f)
                c.drawLine(cLeft, gy, cRight, gy, gridPaint)
                val lbl = when {
                    db > 0 -> "+$db"
                    else -> db.toString()
                }
                c.drawText(lbl, cLeft - dpf(5f), gy + dpf(3.3f), dbAxisPaint)
            }

            // Compute coordinates for all 10 bands
            for (i in 0 until EqPresets.BAND_COUNT) {
                xs[i] = bandX(i)
                ys[i] = dbToY(drawBands[i])
            }

            // 2) Smooth cubic Bezier frequency response curve + translucent area fill
            curvePath.reset()
            fillPath.reset()
            curvePath.moveTo(xs[0], ys[0])
            fillPath.moveTo(xs[0], zeroY)
            fillPath.lineTo(xs[0], ys[0])
            for (i in 0 until EqPresets.BAND_COUNT - 1) {
                val midX = (xs[i] + xs[i + 1]) * 0.5f
                curvePath.cubicTo(midX, ys[i], midX, ys[i + 1], xs[i + 1], ys[i + 1])
                fillPath.cubicTo(midX, ys[i], midX, ys[i + 1], xs[i + 1], ys[i + 1])
            }
            fillPath.lineTo(xs[EqPresets.BAND_COUNT - 1], zeroY)
            fillPath.close()

            if (h != cachedShaderH || accent != cachedShaderCol) {
                cachedShaderH = h
                cachedShaderCol = accent
                fillPaint.shader = LinearGradient(
                    0f, cTop, 0f, cBot,
                    intArrayOf(
                        ColorMath.withAlpha(accent, if (activeEnabled) 0.26f else 0.10f),
                        ColorMath.withAlpha(accent, 0.03f),
                        ColorMath.withAlpha(accent, if (activeEnabled) 0.22f else 0.08f),
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            c.drawPath(fillPath, fillPaint)
            curvePaint.color = ColorMath.withAlpha(accent, if (activeEnabled) 0.88f else 0.42f)
            curvePaint.strokeWidth = dpf(2.0f)
            c.drawPath(curvePath, curvePaint)

            // 3) Vertical fader tracks, active stems, thumbs, frequency labels, and always-visible per-band dB values
            val step = ((cRight - cLeft).coerceAtLeast(1f)) / EqPresets.BAND_COUNT.toFloat()
            if (draggingBand in 0 until EqPresets.BAND_COUNT) {
                val bx = xs[draggingBand]
                val by = ys[draggingBand]
                val halfCol = step * 0.38f
                colRect.set(bx - halfCol, cTop - dpf(4f), bx + halfCol, cBot + dpf(4f))
                colHighlightPaint.color = ColorMath.withAlpha(accent, if (s.dark) 0.14f else 0.10f)
                c.drawRoundRect(colRect, dpf(8f), dpf(8f), colHighlightPaint)

                // Horizontal dashed alignment guide across all 10 bands at the dragged level
                guidePaint.color = ColorMath.withAlpha(accent, 0.74f)
                guidePaint.strokeWidth = dpf(1.1f)
                c.drawLine(cLeft, by, cRight, by, guidePaint)
            }

            trackPaint.color = ColorMath.withAlpha(s.outlineVariant, 0.45f)
            trackPaint.strokeWidth = dpf(2.5f)
            activeBarPaint.color = ColorMath.withAlpha(accent, if (activeEnabled) 0.92f else 0.45f)
            activeBarPaint.strokeWidth = dpf(3.2f)
            labelPaint.textSize = minOf(dpf(9.8f), step * 0.36f)
            valPaint.textSize = minOf(dpf(9.6f), step * 0.34f)
            if (ev) {
                val mono = Fonts.geistMono(context)
                labelPaint.typeface = mono
                valPaint.typeface = mono
            } else {
                labelPaint.typeface = Fonts.weight(500)
            }

            val freqY = h - dpf(22f)
            val valY = h - dpf(7f)

            for (i in 0 until EqPresets.BAND_COUNT) {
                val bx = xs[i]
                val by = ys[i]
                val isDrag = i == draggingBand
                val bandDb = drawBands[i]
                val nonZero = kotlin.math.abs(bandDb) >= 0.25f

                c.drawLine(bx, cTop, bx, cBot, trackPaint)
                c.drawLine(bx, zeroY, bx, by, activeBarPaint)

                if (isDrag) {
                    haloPaint.color = ColorMath.withAlpha(accent, 0.24f)
                    c.drawCircle(bx, by, dpf(14f), haloPaint)
                }
                thumbPaint.color = if (activeEnabled) (if (ev && !isDrag) s.onSurface else accent) else s.onSurfaceVariant
                c.drawCircle(bx, by, dpf(if (isDrag) 7.5f else 5.8f), thumbPaint)
                thumbPaint.color = s.surfaceContainer
                c.drawCircle(bx, by, dpf(if (isDrag) 3.0f else 2.2f), thumbPaint)

                labelPaint.color = if (isDrag) accent else ColorMath.withAlpha(s.onSurfaceVariant, 0.82f)
                labelPaint.isFakeBoldText = isDrag
                c.drawText(EqPresets.LABELS[i], bx, freqY, labelPaint)

                val dbTxt = formatBandDb(bandDb)
                if (!ev) valPaint.typeface = Fonts.weight(if (isDrag) 700 else if (nonZero && activeEnabled) 600 else 500)
                valPaint.isFakeBoldText = isDrag || (ev && nonZero && activeEnabled)
                valPaint.color = when {
                    isDrag -> accent
                    nonZero && activeEnabled -> s.onSurface
                    else -> ColorMath.withAlpha(s.onSurfaceVariant, 0.64f)
                }
                c.drawText(dbTxt, bx, valY, valPaint)
            }

            // 4) Floating live dB readout pill while dragging
            if (draggingBand in 0 until EqPresets.BAND_COUNT) {
                val bx = xs[draggingBand]
                val v = targetBands[draggingBand]
                val txt = "${EqPresets.LABELS[draggingBand]}Hz  ${formatBandDb(v)} dB"
                badgeTextPaint.textSize = dpf(10.5f)
                val tw = badgeTextPaint.measureText(txt) + dpf(16f)
                val bh = dpf(20f)
                val left = (bx - tw * 0.5f).coerceIn(cLeft, cRight - tw)
                badgeRect.set(left, dpf(2f), left + tw, dpf(2f) + bh)
                badgePaint.color = if (ev) s.onSurface else s.primary
                c.drawRoundRect(badgeRect, bh * 0.5f, bh * 0.5f, badgePaint)
                badgeTextPaint.color = if (ev) s.surface else s.onPrimary
                val fm = badgeTextPaint.fontMetrics
                c.drawText(txt, badgeRect.centerX(), badgeRect.centerY() - (fm.ascent + fm.descent) * 0.5f, badgeTextPaint)
            }
        }

        private fun nearestBand(x: Float): Int {
            var best = 0
            var bestDist = Float.MAX_VALUE
            for (i in 0 until EqPresets.BAND_COUNT) {
                val d = kotlin.math.abs(x - bandX(i))
                if (d < bestDist) { bestDist = d; best = i }
            }
            return best
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    morphAnim?.cancel()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    draggingBand = nearestBand(ev.x)
                    applyTouchY(draggingBand, ev.y, finished = false)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (draggingBand >= 0) {
                        val b = resolveDragBand(draggingBand, nearestBand(ev.x), curveDrawMode)
                        if (curveDrawMode && kotlin.math.abs(b - draggingBand) > 1) {
                            val startB = draggingBand
                            val startDb = targetBands[startB]
                            val endDb = yToDb(ev.y)
                            val step = if (b > startB) 1 else -1
                            val total = kotlin.math.abs(b - startB).toFloat()
                            var k = startB + step
                            while (k != b) {
                                val frac = kotlin.math.abs(k - startB) / total
                                val interp = ((startDb + (endDb - startDb) * frac) * 2f).let { kotlin.math.round(it) } / 2f
                                drawBands[k] = interp
                                targetBands[k] = interp
                                k += step
                            }
                        }
                        draggingBand = b
                        applyTouchY(b, ev.y, finished = false)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggingBand >= 0) {
                        draggingBand = -1
                        onBandDrag(targetBands, true)
                        invalidate()
                    }
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        private fun applyTouchY(band: Int, y: Float, finished: Boolean) {
            if (band !in 0 until EqPresets.BAND_COUNT) return
            val prev = targetBands[band]
            val next = yToDb(y)
            drawBands[band] = next
            if (kotlin.math.abs(next - prev) >= 0.05f) {
                if ((prev != 0f && next == 0f) || (prev * next < 0f)) {
                    try { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } catch (_: Throwable) { }
                }
                targetBands[band] = next
                onBandDrag(targetBands, finished)
            }
        }

        companion object {
            /** Pure JVM-testable drag-band selector: locks to initial slider when [curveMode] is false, follows finger X when true. */
            internal fun resolveDragBand(lockedBand: Int, nearestBand: Int, curveMode: Boolean): Int =
                if (curveMode || lockedBand < 0) nearestBand else lockedBand

            /** Compact per-band dB formatter quantized to 0.5 dB: `"0"`, `"+4"`, `"-2"`, `"+3.5"`, `"-1.5"`. */
            internal fun formatBandDb(db: Float): String {
                if (!db.isFinite()) return "0"
                val q = kotlin.math.round(db.coerceIn(EqPresets.MIN_DB, EqPresets.MAX_DB) * 2f) / 2f
                if (kotlin.math.abs(q) < 0.05f) return "0"
                val whole = kotlin.math.round(q)
                return if (kotlin.math.abs(q - whole) < 0.05f) {
                    val iv = whole.toInt()
                    if (iv > 0) "+$iv" else "$iv"
                } else {
                    String.format(Locale.US, "%s%.1f", if (q > 0f) "+" else "", q)
                }
            }
        }
    }

    // ------------------------------------------------------------------ Redesigned Soniva Detail Screen (HyperOS / OriginOS style)

    private fun buildSonivaDetail(land: Boolean) {
        val s = Theme.scheme
        val verRaw = versionName() ?: "FORM 00.01.000-beta.1"
        val verDisplay = app.soniva.net.GitHubUpdater.formatDisplay(verRaw)
        val verBadge = app.soniva.net.GitHubUpdater.splitDisplay(verRaw, compact = false)
        val verCompactBadge = app.soniva.net.GitHubUpdater.splitDisplay(verRaw, compact = true)

        // 1) Brand Hero Card with circular Soniva Logo + 3-stat quick ribbon
        val hero = ctx.vbox(Gravity.CENTER_HORIZONTAL) {
            bgd = heroGradient(s)
            setPadding(dp(20), dp(26), dp(20), dp(20))
            val logoView = SonivaAppIconView(ctx, circleBg = true).also {
                appIcons.add(it)
                attachSupernovaEasterEgg(it)
            }
            addView(logoView, lp(dp(86), dp(86), b = dp(14)))
            addView(ctx.text("Soniva", Type.DisplaySmallE, s.onSurface) {
                gravity = Gravity.CENTER
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }.also { primaryTexts.add(it) }, lp(WRAP, WRAP))
            val heroBadgePill = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(12), dp(5), dp(12), dp(5))
                addView(ctx.text(verBadge.base, Type.LabelMedium, s.onPrimaryContainer, 1) {
                    typeface = Fonts.weight(600)
                }.themeBind { sch -> setTextColor(sch.onPrimaryContainer) })
                verBadge.chip?.let { chip ->
                    addView(
                        app.soniva.ui.versionChannelChip(ctx, chip, verBadge.channel, compact = true, onContainer = true),
                        lp(WRAP, WRAP, l = dp(6)),
                    )
                }
            }.themeBind { sch ->
                bgd = shape(ColorMath.withAlpha(sch.primaryContainer, 0.88f), Shape.FULL)
            }
            addView(heroBadgePill, lp(WRAP, WRAP, t = dp(8), b = dp(18)))

            // 3-stat quick ribbon inside Hero
            val ribbon = ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(8), dp(12), dp(8), dp(12))
                fun stat(k: String, v: String): View = ctx.vbox(Gravity.CENTER_HORIZONTAL) {
                    addView(ctx.text(v, Type.TitleSmall, s.onSurface, 1) {
                        gravity = Gravity.CENTER
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }.also { primaryTexts.add(it) })
                    addView(ctx.text(k, Type.LabelSmall, s.onSurfaceVariant, 1) { gravity = Gravity.CENTER }.also { secondaryTexts.add(it) }, lp(WRAP, WRAP, t = dp(2)))
                }
                fun div(): View = View(ctx).themeBind { sch -> setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, 0.45f)) }
                addView(stat("Android", Build.VERSION.RELEASE), lp(0, WRAP, 1f))
                addView(div(), lp(1, dp(26)))
                addView(stat("再生方式", if (Player.useAdts) "ADTS" else "MP4"), lp(0, WRAP, 1f))
                addView(div(), lp(1, dp(26)))
                addView(stat("カラー", if (Prefs.dynamicPlayer) "ジャケット連動" else if (s.dark) "ダーク" else "ライト"), lp(0, WRAP, 1f))
            }.themeBind { sch -> bgd = shape(ColorMath.withAlpha(sch.surfaceContainerLowest, if (sch.dark) 0.42f else 0.65f), Shape.L) }
            addView(ribbon, lp(MATCH, WRAP))
        }
        heroCard = hero

        // 2) Interactive Bento Cards: Check for Updates (GitHub ready) + Cache Capacity
        val cacheValueTv = ctx.text("計算中…", Type.TitleLarge, s.onSurface, 1) {
            typeface = Fonts.weight(700)
            if (App.sdk < 21) paint.isFakeBoldText = true
        }.also { primaryTexts.add(it) }

        App.bg({ computeCacheBytes() }) { r ->
            val mb = (r.getOrNull() ?: 0L) / (1024.0 * 1024.0)
            cacheValueTv.text = String.format(Locale.US, "%.1f MB", mb)
        }

        fun defaultUpdateStatusText(): String = app.soniva.net.UpdateUi.latestAvailable?.let {
            "${app.soniva.net.GitHubUpdater.formatCompact(it.version)} が利用可能"
        } ?: "GitHub の最新を確認"
        val updateStatusTv = ctx.text(defaultUpdateStatusText(), Type.BodySmall, s.primary, 1).themeBind { sch ->
            setTextColor(sch.primary)
        }
        var checkingUpdate = false
        lateinit var runUpdateCheck: () -> Unit
        val updateCard = ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(dp(16), dp(15), dp(16), dp(15))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.REFRESH, sch.primary) }, lp(dp(18), dp(18), r = dp(6)))
                addView(ctx.text("更新を確認", Type.LabelMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) })
            }, lp(b = dp(8)))
            addView(
                app.soniva.ui.VersionBadgeRow(
                    ctx = ctx,
                    baseText = verCompactBadge.base,
                    chipLabel = verCompactBadge.chip,
                    channel = verCompactBadge.channel,
                    maxSp = if (verCompactBadge.chip != null) 20f else 22f,
                    minSp = 12f,
                    bold = true,
                    compactChip = true,
                ).also { primaryTexts.add(it.baseTv) },
                lp(MATCH, WRAP),
            )
            addView(updateStatusTv, lp(t = dp(3)))
            setOnClickListener { runUpdateCheck() }
            Press.attach(this, 0.96f)
        }
        groupCards.add(updateCard)

        fun openUrlExternal(url: String) = app.soniva.net.UpdateUi.openUrlExternal(main, url)

        runUpdateCheck = {
            if (!checkingUpdate) {
                checkingUpdate = true
                updateStatusTv.text = "確認中…"
                App.bg({ app.soniva.net.GitHubUpdater.checkForUpdate(verRaw) }) { res ->
                    checkingUpdate = false
                    val u = res.getOrNull() ?: app.soniva.net.GitHubUpdater.UpdateResult.Failed("確認に失敗しました")
                    if (app.soniva.net.GitHubUpdater.shouldRecordCheckTimestamp(u)) {
                        Prefs.lastAutoUpdateCheckMs = System.currentTimeMillis()
                    }
                    when (u) {
                        is app.soniva.net.GitHubUpdater.UpdateResult.Available -> app.soniva.net.UpdateUi.latestAvailable = u
                        is app.soniva.net.GitHubUpdater.UpdateResult.UpToDate -> app.soniva.net.UpdateUi.latestAvailable = null
                        else -> {}
                    }
                    updateStatusTv.text = defaultUpdateStatusText()
                    if (main.isFinishing) return@bg
                    when (u) {
                        is app.soniva.net.GitHubUpdater.UpdateResult.Available -> {
                            app.soniva.net.UpdateUi.showAvailableDialog(main, u, verDisplay, allowSkip = false)
                        }
                        is app.soniva.net.GitHubUpdater.UpdateResult.UpToDate -> {
                            val latestDisp = app.soniva.net.GitHubUpdater.formatDisplay(u.latestVersion)
                            M3Dialog(ctx)
                                .icon(Ic.CHECK)
                                .title("最新バージョンです")
                                .message("現在インストールされている $verDisplay は最新です（GitHub 最新: $latestDisp）。")
                                .button("GitHub を開く") { d ->
                                    d.dismiss()
                                    openUrlExternal(app.soniva.net.GitHubUpdater.RELEASES_PAGE_URL)
                                }
                                .button("OK", primary = true) { it.dismiss() }
                                .show()
                        }
                        is app.soniva.net.GitHubUpdater.UpdateResult.NoReleases -> {
                            M3Dialog(ctx)
                                .icon(Ic.INFO)
                                .title("リリースがありません")
                                .message("GitHub（${app.soniva.net.GitHubUpdater.REPOSITORY}）に公開済みのリリースがまだありません。")
                                .button("GitHub を開く") { d ->
                                    d.dismiss()
                                    openUrlExternal(app.soniva.net.GitHubUpdater.RELEASES_PAGE_URL)
                                }
                                .button("OK", primary = true) { it.dismiss() }
                                .show()
                        }
                        is app.soniva.net.GitHubUpdater.UpdateResult.RateLimited -> {
                            M3Dialog(ctx)
                                .icon(Ic.INFO)
                                .title("一時的に確認できません")
                                .message("GitHub API の回数制限に達しました。時間をおいて再度お試しください。")
                                .button("GitHub を開く") { d ->
                                    d.dismiss()
                                    openUrlExternal(app.soniva.net.GitHubUpdater.RELEASES_PAGE_URL)
                                }
                                .button("OK", primary = true) { it.dismiss() }
                                .show()
                        }
                        is app.soniva.net.GitHubUpdater.UpdateResult.Failed -> {
                            M3Dialog(ctx)
                                .icon(Ic.INFO)
                                .title("更新の確認に失敗しました")
                                .message("GitHub のリリース情報を取得できませんでした（${u.reason}）。")
                                .button("閉じる") { it.dismiss() }
                                .button("再試行", primary = true) { d ->
                                    d.dismiss()
                                    runUpdateCheck()
                                }
                                .show()
                        }
                    }
                }
            }
        }

        val cacheTile = ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(dp(16), dp(15), dp(16), dp(15))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.DELETE, sch.primary) }, lp(dp(18), dp(18), r = dp(6)))
                addView(ctx.text("キャッシュ容量", Type.LabelMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) })
            }, lp(b = dp(8)))
            addView(cacheValueTv)
            addView(ctx.text("タップで削除", Type.BodySmall, s.primary, 1).themeBind { sch -> setTextColor(sch.primary) }, lp(t = dp(3)))
            setOnClickListener {
                App.io.execute {
                    ImageLoader.clear()
                    File(main.cacheDir, "stream").listFiles()?.forEach { it.delete() }
                    File(main.cacheDir, "adts").listFiles()?.forEach { it.delete() }
                    File(main.cacheDir, "http").listFiles()?.forEach { it.delete() }
                }
                cacheValueTv.text = "0.0 MB"
                main.snack("キャッシュを削除しました")
            }
            Press.attach(this, 0.96f)
        }
        groupCards.add(cacheTile)

        val bentoRow = ctx.hbox {
            addView(updateCard, lp(0, MATCH, 1f, r = dp(6)))
            addView(cacheTile, lp(0, MATCH, 1f, l = dp(6)))
        }

        val autoUpdateCard = ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(0, dp(4), 0, dp(4))
            addView(switch(Ic.REFRESH, "更新を自動確認", "起動時に GitHub の新しいリリースを自動で確認", Prefs.autoUpdateCheck) { on ->
                Prefs.autoUpdateCheck = on
            })
        }
        groupCards.add(autoUpdateCard)

        // 3) Environment & Specs card (Version, Device, Connected Playback Device)
        val deviceSummary = AudioRoute.connectedSummary(
            ctx = ctx,
            preferredId = Player.preferredDeviceId,
            actualRoutedId = Player.actualRoutedDeviceId,
            blockedIds = Player.blockedRoutesSnapshot(),
        )
        val specCard = ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(0, dp(6), 0, dp(6))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(18), dp(11), dp(18), dp(11))
                addView(ctx.text("バージョン", Type.BodyMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }, lp(WRAP, WRAP, r = dp(12)))
                addView(
                    app.soniva.ui.VersionBadgeRow(
                        ctx = ctx,
                        baseText = verBadge.base,
                        chipLabel = verBadge.chip,
                        channel = verBadge.channel,
                        maxSp = 14f,
                        minSp = 11f,
                        bold = false,
                        compactChip = true,
                        alignEnd = true,
                    ).also { primaryTexts.add(it.baseTv) },
                    lp(0, WRAP, 1f),
                )
            })
            val entries = listOf(
                "端末" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "再生デバイス" to deviceSummary,
            )
            entries.forEach { (k, v) ->
                addView(View(ctx).apply { setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.30f)) }, lp(MATCH, 1, l = dp(18), r = dp(18)))
                addView(specRow(k, v))
            }
        }
        groupCards.add(specCard)

        // 4) Inline Lyrics Sources & BPM Sources lists directly under Environment & Specs
        val ev = AppTheme.isEverything()
        fun sourceListRow(name: String, tag: String, desc: String, highlightTag: Boolean): View {
            return ctx.vbox {
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    addView(ctx.text(name, Type.TitleSmall, s.onSurface, 1) {
                        typeface = Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }.also { primaryTexts.add(it) }, lp(0, WRAP, 1f, r = dp(8)))
                    addView(ctx.text(tag, Type.LabelSmall, s.onSurfaceVariant, 1) {
                        setPadding(dp(9), dp(2), dp(9), dp(2))
                        typeface = Fonts.weight(600)
                    }.themeBind { sch ->
                        val isEv = AppTheme.isEverything()
                        val chipBg = when {
                            isEv && highlightTag -> sch.inverseSurface
                            isEv -> ColorMath.withAlpha(sch.onSurfaceVariant, 0.16f)
                            highlightTag -> ColorMath.withAlpha(sch.primary, if (sch.dark) 0.22f else 0.16f)
                            else -> ColorMath.withAlpha(sch.onSurfaceVariant, 0.14f)
                        }
                        val chipFg = when {
                            isEv && highlightTag -> sch.inverseOnSurface
                            isEv -> sch.onSurfaceVariant
                            highlightTag -> sch.primary
                            else -> sch.onSurfaceVariant
                        }
                        bgd = shape(chipBg, Shape.FULL)
                        setTextColor(chipFg)
                    })
                })
                addView(ctx.text(desc, Type.BodySmall, s.onSurfaceVariant, 2).also { secondaryTexts.add(it) }, lp(t = dp(2)))
            }
        }

        fun thinDiv(): View = View(ctx).apply { setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.28f)) }
        fun strongDiv(): View = View(ctx).apply { setBackgroundColor(ColorMath.withAlpha(s.onSurfaceVariant, 0.34f)) }

        val lyricsEntries = listOf(
            Triple("YouTube Music", "同期・非同期", "YouTube Music の公式歌詞"),
            Triple("LRCLIB", "同期・非同期", "オープンな歌詞データベース"),
            Triple("LyricsPlus", "同期", "複数サービスの統合歌詞ソース"),
            Triple("KuGou", "同期", "同期歌詞データベース"),
            Triple("NetEase Cloud Music", "同期", "同期歌詞データベース"),
            Triple("全て歌詞の所為です。", "非同期", "界隈曲の歌詞データベース"),
            Triple("VocaDB", "非同期", "ボカロ・合成音声楽曲の歌詞データベース"),
            Triple("UtaiteDB", "非同期", "歌い手・カバー楽曲の歌詞データベース"),
            Triple("TouhouDB", "非同期", "東方アレンジ楽曲の歌詞データベース"),
            Triple("SoundCloud / YouTube 概要欄", "非同期", "楽曲の概要欄に記載された歌詞"),
        )
        val lyricsSourcesCard = ctx.vbox {
            bgd = cardBg(s)
            setPadding(0, dp(6), 0, dp(6))
            addView(sourceListRow("ローカル歌詞 (.lrc / .txt)", "同期・非同期", "端末内の歌詞ファイルを適用", highlightTag = true))
            addView(strongDiv(), lp(MATCH, maxOf(2, dp(1.5f)), l = dp(16), r = dp(16), t = dp(4), b = dp(4)))
            lyricsEntries.forEachIndexed { idx, (name, tag, desc) ->
                if (idx > 0) addView(thinDiv(), lp(MATCH, 1, l = dp(16), r = dp(16)))
                val synced = tag.contains("同期") && tag != "非同期"
                addView(sourceListRow(name, tag, desc, highlightTag = synced))
            }
        }
        groupCards.add(lyricsSourcesCard)

        val bpmOnlineEntries = listOf(
            Triple("SoundCloud", "メタデータ", "SoundCloud 楽曲の公式 BPM 情報"),
            Triple("osu!", "変動対応", "譜面のタイミング情報によるリアルタイム BPM 変動に対応"),
            Triple("音ゲー DB", "データベース", "maimai / CHUNITHM / SDVX / オンゲキ / 太鼓の達人"),
            Triple("AcousticBrainz", "データベース", "MusicBrainz 連携の音楽解析データベース（CC0）"),
        )
        val bpmSourcesCard = ctx.vbox {
            bgd = cardBg(s)
            setPadding(0, dp(6), 0, dp(6))
            bpmOnlineEntries.forEachIndexed { idx, (name, tag, desc) ->
                if (idx > 0) addView(thinDiv(), lp(MATCH, 1, l = dp(16), r = dp(16)))
                addView(sourceListRow(name, tag, desc, highlightTag = (tag == "変動対応" || tag == "メタデータ")))
            }
            addView(strongDiv(), lp(MATCH, maxOf(2, dp(1.5f)), l = dp(16), r = dp(16), t = dp(4), b = dp(4)))
            addView(sourceListRow("端末内解析", "ローカル", "外部ソース未一致時のフォールバック解析", highlightTag = false))
        }
        groupCards.add(bpmSourcesCard)

        val setupCard = ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(0, dp(4), 0, dp(4))
            addView(row(Ic.REFRESH, "初期設定をやり直す", "完了画面へのスキップも利用できます") {
                main.startActivity(Intent(main, SetupActivity::class.java).putExtra("skippable", true))
                main.finish()
            })
        }
        groupCards.add(setupCard)

        val linksCard = ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(0, dp(4), 0, dp(4))
            addView(row(Ic.LANGUAGE, "作者のウェブサイト", "zerrrrro.vercel.app/g/") {
                openUrlExternal("https://zerrrrro.vercel.app/g/")
            })
            addView(thinDiv(), lp(MATCH, 1, l = dp(56), r = dp(16)))
            addView(row(Ic.OPEN_IN_NEW, "作者のGithub", "github.com/SuperZero1288") {
                openUrlExternal("https://github.com/SuperZero1288")
            })
        }
        groupCards.add(linksCard)

        val specHdr = ctx.text("環境と仕様", Type.TitleSmall, s.primary).also { groupHeaders.add(it) }
        val lyricsHdr = ctx.text("歌詞ソース", Type.TitleSmall, s.primary).also { groupHeaders.add(it) }
        val bpmHdr = ctx.text("BPM ソース", Type.TitleSmall, s.primary).also { groupHeaders.add(it) }
        val legal = ctx.text(
            "YouTube Music は Google LLC の商標です。Soniva は独立した非公式クライアントです。",
            Type.BodySmall, ColorMath.withAlpha(s.onSurfaceVariant, 0.72f)
        ) { gravity = Gravity.CENTER }

        if (land) {
            val cols = ctx.hbox(Gravity.TOP) {
                val leftCol = ctx.vbox {
                    addView(hero, lp(b = dp(12)))
                    addView(linksCard, lp(b = dp(12)))
                    addView(setupCard, lp(b = dp(12)))
                    addView(legal, lp(l = dp(8), r = dp(8), t = dp(4)))
                }
                val rightCol = ctx.vbox {
                    addView(bentoRow, lp(b = dp(12)))
                    addView(autoUpdateCard, lp(b = dp(14)))
                    addView(specHdr, lp(l = dp(12), b = dp(8)))
                    addView(specCard, lp(b = dp(14)))
                    addView(lyricsHdr, lp(l = dp(12), b = dp(8)))
                    addView(lyricsSourcesCard, lp(b = dp(14)))
                    addView(bpmHdr, lp(l = dp(12), b = dp(8)))
                    addView(bpmSourcesCard)
                }
                addView(leftCol, lp(0, WRAP, 0.44f, r = dp(8)))
                addView(rightCol, lp(0, WRAP, 0.56f, l = dp(8)))
            }
            body.addView(cols, lp(l = dp(16), r = dp(16)))
        } else {
            body.addView(hero, lp(l = dp(16), r = dp(16), b = dp(12)))
            body.addView(bentoRow, lp(l = dp(16), r = dp(16), b = dp(12)))
            body.addView(autoUpdateCard, lp(l = dp(16), r = dp(16), b = dp(14)))
            body.addView(specHdr, lp(l = dp(28), b = dp(8)))
            body.addView(specCard, lp(l = dp(16), r = dp(16), b = dp(14)))
            body.addView(lyricsHdr, lp(l = dp(28), b = dp(8)))
            body.addView(lyricsSourcesCard, lp(l = dp(16), r = dp(16), b = dp(14)))
            body.addView(bpmHdr, lp(l = dp(28), b = dp(8)))
            body.addView(bpmSourcesCard, lp(l = dp(16), r = dp(16), b = dp(14)))
            body.addView(linksCard, lp(l = dp(16), r = dp(16), b = dp(12)))
            body.addView(setupCard, lp(l = dp(16), r = dp(16), b = dp(6)))
            body.addView(legal, lp(l = dp(24), r = dp(24), t = dp(12), b = dp(8)))
        }
    }

    private fun bentoCard(icon: String, label: String, value: String, sub: String, idx: Int, onClick: (() -> Unit)? = null): View {
        val s = Theme.scheme
        return ctx.vbox {
            bgd = shape(s.surfaceContainer, Shape.XL)
            setPadding(dp(16), dp(15), dp(16), dp(15))
            addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                addView(View(ctx).themeBind { sch ->
                    val accent = when (idx % 3) { 0 -> sch.primary; 1 -> sch.tertiary; else -> sch.secondary }
                    bgd = IconDrawable(icon, accent)
                }, lp(dp(18), dp(18), r = dp(6)))
                addView(ctx.text(label, Type.LabelMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) })
            }, lp(b = dp(8)))
            addView(ctx.text(value, Type.TitleLarge, s.onSurface, 1) {
                typeface = Fonts.weight(700)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }.also { primaryTexts.add(it) })
            addView(ctx.text(sub, Type.BodySmall, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }, lp(t = dp(3)))
            if (onClick != null) {
                setOnClickListener { onClick() }
                Press.attach(this, 0.96f)
            }
        }.also { groupCards.add(it) }
    }

    private fun specRow(label: String, value: String): View {
        val s = Theme.scheme
        return ctx.hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(18), dp(11), dp(18), dp(11))
            addView(ctx.text(label, Type.BodyMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) }, lp(WRAP, WRAP, r = dp(12)))
            addView(ctx.text(value, Type.BodyMedium, s.onSurface, 2) {
                gravity = Gravity.END
                typeface = Fonts.weight(600)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }.also { primaryTexts.add(it) }, lp(0, WRAP, 1f))
        }
    }

    private fun computeCacheBytes(): Long {
        fun dirSize(f: File?): Long {
            if (f == null || !f.exists()) return 0L
            if (f.isFile) return f.length()
            return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
        }
        return dirSize(main.cacheDir)
    }

    @Suppress("DEPRECATION")
    private fun primaryAbi(): String =
        if (Build.VERSION.SDK_INT >= 21) Api21Abi.primary() else Build.CPU_ABI

    private fun versionName() = try { main.packageManager.getPackageInfo(main.packageName, 0).versionName } catch (_: Throwable) { "1.0.0" }

    /** Attaches F Launcher's SUPERNOVA long-press Easter Egg directly to the "Soniva について" brand logo. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attachSupernovaEasterEgg(logoView: SonivaAppIconView) {
        val touchSlop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        var heldPointer = MotionEvent.INVALID_POINTER_ID
        var downX = 0f
        var downY = 0f
        var tracking = false
        var holdLaunched = false
        val myLoc = IntArray(2)
        val overlayLoc = IntArray(2)
        var holdTrigger: Runnable? = null

        fun cancelLocalHold() {
            holdTrigger?.let { logoView.removeCallbacks(it) }
            tracking = false
            heldPointer = MotionEvent.INVALID_POINTER_ID
            logoView.parent?.requestDisallowInterceptTouchEvent(false)
        }

        holdTrigger = Runnable {
            if (!tracking || !logoView.isAttachedToWindow || holdLaunched || main.supernovaOverlay != null) return@Runnable
            holdLaunched = true
            logoView.parent?.requestDisallowInterceptTouchEvent(true)
            val launched = app.soniva.ui.SupernovaStageOverlay.launch(
                main = main,
                sourceLogo = logoView,
                fingerInLogoX = downX,
                fingerInLogoY = downY,
                onLogoVisibility = { hidden ->
                    logoView.hiddenForEasterEgg = hidden
                    logoView.invalidate()
                },
                onDismissed = {
                    holdLaunched = false
                    cancelLocalHold()
                    logoView.hiddenForEasterEgg = false
                    logoView.invalidate()
                },
            )
            if (launched == null) {
                holdLaunched = false
                cancelLocalHold()
            }
        }

        cancelSupernovaHold = {
            cancelLocalHold()
            main.supernovaOverlay?.takeUnless { it.transferringHome }?.dismiss()
        }

        logoView.isClickable = true
        logoView.setOnTouchListener { _, event ->
            if (holdLaunched) {
                val overlay = main.supernovaOverlay
                if (overlay != null) {
                    val idx = event.findPointerIndex(heldPointer)
                    val lost = event.actionMasked == MotionEvent.ACTION_POINTER_UP && idx == event.actionIndex
                    if (idx < 0 || lost || event.actionMasked == MotionEvent.ACTION_UP ||
                        event.actionMasked == MotionEvent.ACTION_CANCEL
                    ) {
                        overlay.releaseHold()
                        cancelLocalHold()
                    } else if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        logoView.getLocationInWindow(myLoc)
                        overlay.getLocationInWindow(overlayLoc)
                        overlay.updatePointer(
                            event.getX(idx) + myLoc[0] - overlayLoc[0],
                            event.getY(idx) + myLoc[1] - overlayLoc[1],
                        )
                    }
                }
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    heldPointer = event.getPointerId(0)
                    downX = event.x
                    downY = event.y
                    tracking = true
                    holdTrigger?.let { logoView.postDelayed(it, app.soniva.ui.SupernovaStageOverlay.HOLD_START_DELAY_MS) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (tracking && (kotlin.math.abs(event.x - downX) > touchSlop || kotlin.math.abs(event.y - downY) > touchSlop)) {
                        cancelLocalHold()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    cancelLocalHold()
                    true
                }
                else -> false
            }
        }
    }

    /** Soniva brand logo mark (scalloped flower + play glyph) centered on an optional pure circular backdrop. */
    private class SonivaAppIconView(
        ctx: android.content.Context,
        private val circleBg: Boolean,
        private val customVariant: AppIconStyle.Variant? = null,
    ) : View(ctx) {
        var hiddenForEasterEgg: Boolean = false
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val scallopSrc = PathParser.parse(app.soniva.ui.SonivaLogoPaths.SCALLOP_PATH)
        private val playSrc = PathParser.parse(app.soniva.ui.SonivaLogoPaths.PLAY_PATH)
        private val drawScallop = Path()
        private val drawPlay = Path()
        private val m = android.graphics.Matrix()

        override fun onDraw(c: Canvas) {
            if (hiddenForEasterEgg) return
            val s = Theme.scheme
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val v = customVariant
            val bgColor = v?.bgColor ?: s.primaryContainer
            val flowerColor = v?.flowerColor ?: s.primary
            val playColor = v?.playColor ?: s.onPrimary

            if (circleBg) {
                circlePaint.color = bgColor
                c.drawCircle(w * 0.5f, h * 0.5f, minOf(w, h) * 0.5f, circlePaint)
            }

            // Transform ic_launcher_fg.xml (center 54.5, 53.75; span ~48 inside 108x108) into view center
            val scale = minOf(w, h) * (if (circleBg) 0.72f else 0.90f) / 48f
            m.reset()
            m.postTranslate(-54.5f, -53.75f)
            m.postScale(scale, scale)
            m.postTranslate(w / 2f, h / 2f)

            scallopSrc.transform(m, drawScallop)
            playSrc.transform(m, drawPlay)
            bgPaint.color = flowerColor
            fgPaint.color = playColor
            c.drawPath(drawScallop, bgPaint)
            c.drawPath(drawPlay, fgPaint)
        }
    }

    // ------------------------------------------------------------------ Shared builders

    private fun group(title: String, block: LinearLayout.() -> Unit) = groupInto(body, title, block)

    private fun groupInto(parent: LinearLayout, title: String, block: LinearLayout.() -> Unit) {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val ev = AppTheme.isEverything()
        val mDp = when {
            category == SettingsCat.APPEARANCE && builtForCover == true -> 8
            sol -> app.soniva.ui.HigLayout.traitsOf(ctx, main.root, builtForLand ?: main.isLandscape).marginDp
            else -> 16
        }
        val hdr = ctx.text(title, if (ev || sol) Type.LabelMedium else Type.TitleSmall, if (ev || sol) s.onSurfaceVariant else s.primary)
        groupHeaders.add(hdr)
        parent.addView(hdr, lp(l = dp(mDp + 12), t = dp(if (sol) 18 else 12), b = dp(if (sol) 7 else 8)))
        val card = ctx.vbox { bgd = cardBg(s); setPadding(0, dp(if (sol) 4 else 8), 0, dp(if (sol) 4 else 8)) }
        groupCards.add(card)
        card.block()
        // HIG Layout ("Align elements to make them easier to scan, and use indentation to convey hierarchy"):
        // Insert 56dp-indented subordinate hairline separators between consecutive setting rows inside inset-grouped cards
        for (k in card.childCount - 1 downTo 1) {
            val prev = card.getChildAt(k - 1)
            val cur = card.getChildAt(k)
            if (prev in solidInteractiveRows && cur in solidInteractiveRows) {
                val div = View(ctx).apply {
                    setBackgroundColor(ColorMath.withAlpha(s.outlineVariant, 0.42f))
                    visibility = if (sol) View.VISIBLE else View.GONE
                }
                solidRowDividers.add(div)
                card.addView(div, k, lp(MATCH, maxOf(1, dp(0.55f)), l = dp(56), r = dp(16)))
            }
        }
        parent.addView(card, lp(l = dp(mDp), r = dp(mDp), b = dp(if (sol) 6 else 4)))
    }

    private fun account(icon: String, name: String, sub: String, photo: String): View {
        val s = Theme.scheme
        return ctx.hbox {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            val av = ArtView(ctx).apply { circle = true; placeholderIcon = icon }
            if (photo.isNotEmpty()) av.load(photo, dp(96))
            addView(av, lp(dp(48), dp(48), r = dp(16)))
            addView(ctx.vbox {
                addView(ctx.text(name, Type.TitleMedium, s.onSurface, 1).also { primaryTexts.add(it) })
                addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, 1).also { secondaryTexts.add(it) })
            }, lp(0, WRAP, 1f))
        }.also { solidInteractiveRows.add(it) }
    }

    private fun row(icon: String, title: String, sub: String?, onClick: () -> Unit): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val subLines = if (sol && app.soniva.ui.HigLayout.traitsOf(ctx).isLargeDynamicType) 4 else 2
        return ctx.hbox {
            minimumHeight = dp(app.soniva.ui.HigLayout.MIN_HIT_TARGET_DP)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            addView(View(ctx).themeBind { sch -> bgd = IconDrawable(icon, sch.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
            addView(ctx.vbox {
                addView(ctx.text(title, Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                if (sub != null) addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, subLines).also { secondaryTexts.add(it) })
            }, lp(0, WRAP, 1f, r = dp(8)))
            // HIG Layout ("Use progressive disclosure to make layouts cleaner and easier to interact with")
            val chev = View(ctx).apply {
                bgd = IconDrawable(Ic.CHEVRON_RIGHT, ColorMath.withAlpha(s.onSurfaceVariant, 0.52f))
                visibility = if (sol) View.VISIBLE else View.GONE
            }
            solidDisclosures.add(chev)
            addView(chev, lp(dp(18), dp(18)))
            setOnClickListener { onClick() }
            Press.attach(this, 0.98f)
        }.also { solidInteractiveRows.add(it) }
    }

    private fun switch(icon: String, title: String, sub: String, value: Boolean, onSwitchRef: ((M3Switch) -> Unit)? = null, onChange: (Boolean) -> Unit): View {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val subLines = if (sol && app.soniva.ui.HigLayout.traitsOf(ctx).isLargeDynamicType) 4 else 2
        return ctx.hbox {
            minimumHeight = dp(app.soniva.ui.HigLayout.MIN_HIT_TARGET_DP)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(View(ctx).themeBind { sch -> bgd = IconDrawable(icon, sch.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
            addView(ctx.vbox {
                addView(ctx.text(title, Type.BodyLarge, s.onSurface).also { primaryTexts.add(it) })
                addView(ctx.text(sub, Type.BodyMedium, s.onSurfaceVariant, subLines).also { secondaryTexts.add(it) })
            }, lp(0, WRAP, 1f, r = dp(12)))
            val sw = M3Switch(ctx).apply { setInitial(value); this.onChange = onChange }
            onSwitchRef?.invoke(sw)
            addView(sw)
            setOnClickListener { sw.performClick() }
        }.also { solidInteractiveRows.add(it) }
    }

    companion object {
        /**
         * Shared Audio Spectrum customization section used by BOTH Settings ("外観とテーマ") and Initial Setup ("再生画面のテーマ").
         * Includes master switch, layout, motion blur, animated "高度なカスタム" (preset buttons <-> 5 live sliders), and Reset.
         */
        internal fun buildSpectrumSettingsSection(
            ctx: android.content.Context,
            horizontalInsetDp: Int = 16,
            primaryTexts: MutableList<TextView>? = null,
            secondaryTexts: MutableList<TextView>? = null,
            onChanged: () -> Unit,
            onResetDone: (() -> Unit)? = null,
        ): LinearLayout {
            val s = Theme.scheme
            val padH = dp(horizontalInsetDp)
            val sliderPadH = dp((horizontalInsetDp - 4).coerceAtLeast(0))

            fun toggleRow(
                icon: String,
                title: String,
                sub: String,
                initial: Boolean,
                onToggle: (Boolean) -> Unit,
            ): Pair<LinearLayout, M3Switch> {
                lateinit var sw: M3Switch
                val rowView = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    minimumHeight = dp(app.soniva.ui.HigLayout.MIN_HIT_TARGET_DP)
                    setPadding(padH, dp(10), padH, dp(10))
                    addView(View(ctx).apply { bgd = IconDrawable(icon, s.onSurfaceVariant) }, lp(dp(22), dp(22), r = dp(12)))
                    addView(ctx.vbox {
                        addView(ctx.text(title, if (horizontalInsetDp > 0) Type.BodyLarge else Type.TitleSmall, s.onSurface).also { primaryTexts?.add(it) })
                        addView(ctx.text(sub, if (horizontalInsetDp > 0) Type.BodyMedium else Type.BodySmall, s.onSurfaceVariant, 2).also { secondaryTexts?.add(it) })
                    }, lp(0, WRAP, 1f, r = dp(10)))
                    sw = M3Switch(ctx).apply { setInitial(initial); onChange = onToggle }
                    addView(sw)
                    setOnClickListener { sw.performClick() }
                }
                return rowView to sw
            }

            lateinit var layoutGroup: ConnectedGroup
            lateinit var motionBlurSw: M3Switch
            lateinit var densityGroup: ConnectedGroup
            lateinit var gapGroup: ConnectedGroup
            lateinit var heightGroup: ConnectedGroup
            lateinit var opacityGroup: ConnectedGroup
            lateinit var smoothGroup: ConnectedGroup
            val sliderSyncers = ArrayList<() -> Unit>()

            fun syncButtonsFromPrefs() {
                densityGroup.select(SpectrumParams.nearestPresetIndex(Prefs.spectrumDensity, SpectrumParams.DENSITY_PRESETS), notify = false)
                gapGroup.select(SpectrumParams.nearestPresetIndex(Prefs.spectrumGap, SpectrumParams.GAP_PRESETS), notify = false)
                heightGroup.select(SpectrumParams.nearestPresetIndex(Prefs.spectrumHeight, SpectrumParams.HEIGHT_PRESETS), notify = false)
                opacityGroup.select(SpectrumParams.nearestPresetIndex(Prefs.spectrumOpacity, SpectrumParams.OPACITY_PRESETS), notify = false)
                smoothGroup.select(SpectrumParams.nearestPresetIndex(Prefs.spectrumSmoothPct, SpectrumParams.SMOOTH_PRESETS), notify = false)
            }

            val specBox = ctx.vbox {
                addView(ctx.text("周波数の並び", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts?.add(it) }, lp(l = padH, t = dp(4), b = dp(8)))
                layoutGroup = ConnectedGroup(ctx, listOf("低音→高音" to null, "中央音圧" to null, "左右対称" to null), Prefs.spectrumLayout) { i ->
                    Prefs.spectrumLayout = i
                    onChanged()
                }
                addView(layoutGroup, lp(l = padH, r = padH, b = dp(4)))

                val (mbRow, mbSw) = toggleRow(Ic.BLUR, "モーションブラー", "バーの動きになめらかな残像を加える", Prefs.spectrumMotionBlur) { on ->
                    Prefs.spectrumMotionBlur = on
                    onChanged()
                }
                motionBlurSw = mbSw
                addView(mbRow, lp(MATCH, WRAP))

                // 1) Button preset mode (when "高度なカスタム" is OFF)
                val basicBox = ctx.vbox {
                    addView(ctx.text("バーの密度", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts?.add(it) }, lp(l = padH, t = dp(4), b = dp(8)))
                    densityGroup = ConnectedGroup(
                        ctx,
                        listOf("少なめ" to null, "標準" to null, "多め" to null),
                        SpectrumParams.nearestPresetIndex(Prefs.spectrumDensity, SpectrumParams.DENSITY_PRESETS),
                    ) { i ->
                        Prefs.spectrumDensity = SpectrumParams.DENSITY_PRESETS[i]
                        onChanged()
                    }
                    addView(densityGroup, lp(l = padH, r = padH, b = dp(10)))

                    addView(ctx.text("バー同士の間隔", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts?.add(it) }, lp(l = padH, t = dp(2), b = dp(8)))
                    gapGroup = ConnectedGroup(
                        ctx,
                        listOf("狭い" to null, "標準" to null, "広い" to null),
                        SpectrumParams.nearestPresetIndex(Prefs.spectrumGap, SpectrumParams.GAP_PRESETS),
                    ) { i ->
                        Prefs.spectrumGap = SpectrumParams.GAP_PRESETS[i]
                        onChanged()
                    }
                    addView(gapGroup, lp(l = padH, r = padH, b = dp(10)))

                    addView(ctx.text("バーの高さ", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts?.add(it) }, lp(l = padH, t = dp(2), b = dp(8)))
                    heightGroup = ConnectedGroup(
                        ctx,
                        listOf("低め" to null, "標準" to null, "高め" to null),
                        SpectrumParams.nearestPresetIndex(Prefs.spectrumHeight, SpectrumParams.HEIGHT_PRESETS),
                    ) { i ->
                        Prefs.spectrumHeight = SpectrumParams.HEIGHT_PRESETS[i]
                        onChanged()
                    }
                    addView(heightGroup, lp(l = padH, r = padH, b = dp(10)))

                    addView(ctx.text("バーの透明度", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts?.add(it) }, lp(l = padH, t = dp(2), b = dp(8)))
                    opacityGroup = ConnectedGroup(
                        ctx,
                        listOf("うすめ" to null, "標準" to null, "濃いめ" to null),
                        SpectrumParams.nearestPresetIndex(Prefs.spectrumOpacity, SpectrumParams.OPACITY_PRESETS),
                    ) { i ->
                        Prefs.spectrumOpacity = SpectrumParams.OPACITY_PRESETS[i]
                        onChanged()
                    }
                    addView(opacityGroup, lp(l = padH, r = padH, b = dp(10)))

                    addView(ctx.text("動きのなめらかさ", Type.LabelLarge, s.onSurfaceVariant).also { secondaryTexts?.add(it) }, lp(l = padH, t = dp(2), b = dp(8)))
                    smoothGroup = ConnectedGroup(
                        ctx,
                        listOf("キビキビ" to null, "標準" to null, "なめらか" to null),
                        SpectrumParams.nearestPresetIndex(Prefs.spectrumSmoothPct, SpectrumParams.SMOOTH_PRESETS),
                    ) { i ->
                        Prefs.spectrumSmoothPct = SpectrumParams.SMOOTH_PRESETS[i]
                        onChanged()
                    }
                    addView(smoothGroup, lp(l = padH, r = padH, b = dp(8)))
                }

                // 2) Precision slider mode (when "高度なカスタム" is ON)
                val advancedBox = ctx.vbox {
                    fun spectrumSlider(
                        title: String,
                        readVal: () -> Int,
                        minVal: Int,
                        maxVal: Int,
                        step: Int,
                        suffix: String,
                        onValue: (Int) -> Unit,
                    ) {
                        val initVal = readVal()
                        val valTv = ctx.text("$initVal$suffix", Type.LabelMedium, s.onSurface, 1) {
                            typeface = Fonts.weight(600)
                        }.also { primaryTexts?.add(it) }
                        addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                            addView(ctx.text(title, Type.LabelLarge, s.onSurfaceVariant, 1).also { secondaryTexts?.add(it) }, lp(0, WRAP, 1f))
                            addView(valTv)
                        }, lp(l = padH, r = padH, t = dp(4), b = dp(2)))
                        val sl = M3Slider(ctx, initVal, minVal, maxVal, step) { v ->
                            valTv.text = "$v$suffix"
                            onValue(v)
                            onChanged()
                        }
                        sliderSyncers.add {
                            val cur = readVal()
                            sl.setValue(cur)
                            valTv.text = "$cur$suffix"
                        }
                        addView(sl, lp(MATCH, WRAP, l = sliderPadH, r = sliderPadH, b = dp(6)))
                    }

                    spectrumSlider("バーの密度", { Prefs.spectrumDensity }, SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS, step = 2, suffix = "本") {
                        Prefs.spectrumDensity = it
                    }
                    spectrumSlider("バー同士の間隔", { Prefs.spectrumGap }, SpectrumParams.MIN_GAP, SpectrumParams.MAX_GAP, step = 5, suffix = "%") {
                        Prefs.spectrumGap = it
                    }
                    spectrumSlider("バーの高さ", { Prefs.spectrumHeight }, SpectrumParams.MIN_HEIGHT, SpectrumParams.MAX_HEIGHT, step = 5, suffix = "%") {
                        Prefs.spectrumHeight = it
                    }
                    spectrumSlider("バーの透明度", { Prefs.spectrumOpacity }, SpectrumParams.MIN_OPACITY, SpectrumParams.MAX_OPACITY, step = 5, suffix = "%") {
                        Prefs.spectrumOpacity = it
                    }
                    spectrumSlider("動きのなめらかさ", { Prefs.spectrumSmoothPct }, SpectrumParams.MIN_SMOOTH, SpectrumParams.MAX_SMOOTH, step = 5, suffix = "%") {
                        Prefs.spectrumSmoothPct = it
                    }
                }

                val basicWrap = Collapsible(ctx, basicBox, initiallyExpanded = !Prefs.spectrumAdvanced)
                val advancedWrap = Collapsible(ctx, advancedBox, initiallyExpanded = Prefs.spectrumAdvanced)

                val (advRow, _) = toggleRow(Ic.CURVE, "高度なカスタム", "スライダーで密度・間隔・高さ・透明度・なめらかさを細かく調整", Prefs.spectrumAdvanced) { on ->
                    Prefs.spectrumAdvanced = on
                    if (on) sliderSyncers.forEach { it() } else syncButtonsFromPrefs()
                    basicWrap.setExpanded(!on, animate = true)
                    advancedWrap.setExpanded(on, animate = true)
                    onChanged()
                }
                addView(advRow, lp(MATCH, WRAP))
                addView(basicWrap, lp(MATCH, if (Prefs.spectrumAdvanced) 0 else WRAP))
                addView(advancedWrap, lp(MATCH, if (Prefs.spectrumAdvanced) WRAP else 0))

                // 3) Reset all Audio Spectrum parameters to clean defaults
                val resetBtn = ctx.hbox(Gravity.CENTER) {
                    setPadding(dp(16), dp(9), dp(18), dp(9))
                    addView(View(ctx).themeBind { sch -> bgd = IconDrawable(Ic.REFRESH, sch.onSurfaceVariant, dp(16)) }, lp(dp(16), dp(16), r = dp(6)))
                    addView(ctx.text("設定をリセット", Type.LabelLarge, s.onSurface, 1) {
                        typeface = Fonts.weight(600)
                    }.also { primaryTexts?.add(it) })
                    setOnClickListener {
                        SpectrumParams.resetDefaults()
                        layoutGroup.select(Prefs.spectrumLayout, notify = false)
                        motionBlurSw.checked = Prefs.spectrumMotionBlur
                        syncButtonsFromPrefs()
                        sliderSyncers.forEach { it() }
                        try { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } catch (_: Throwable) { }
                        onChanged()
                        onResetDone?.invoke()
                    }
                    Press.attach(this, 0.96f)
                }.themeBind { sch ->
                    bgd = shape(if (AppTheme.isEverything()) sch.surfaceContainerHigh else ColorMath.withAlpha(sch.surfaceContainerHighest, 0.85f), Shape.FULL)
                }
                addView(resetBtn, lp(MATCH, WRAP, l = padH, r = padH, t = dp(4), b = dp(10)))
            }

            val specWrap = Collapsible(ctx, specBox, initiallyExpanded = Prefs.spectrumEnabled)
            val (masterRow, _) = toggleRow(Ic.EQUALIZER, "オーディオスペクトラム", "再生画面の背景に音の周波数に合わせて動くバーを表示", Prefs.spectrumEnabled) { on ->
                Prefs.spectrumEnabled = on
                specWrap.setExpanded(on, animate = true)
                onChanged()
            }

            return ctx.vbox {
                addView(masterRow, lp(MATCH, WRAP))
                addView(specWrap, lp(MATCH, if (Prefs.spectrumEnabled) WRAP else 0))
            }
        }

        /** Button-style toggle switching GraphicEqView between 1-slider lock mode ("1本ずつ") and horizontal curve-draw mode ("曲線描き"). */
        internal fun buildEqModeToggleButton(ctx: android.content.Context, onToggle: (Boolean) -> Unit): View {
            val s = Theme.scheme
            val ev = AppTheme.isEverything()
            val ico = View(ctx)
            val lbl = ctx.text("", Type.LabelMedium, s.onSurface, 1) {
                typeface = Fonts.weight(600)
                if (App.sdk < 21) paint.isFakeBoldText = true
            }
            val btn = ctx.hbox(Gravity.CENTER) {
                setPadding(dp(11), dp(5), dp(11), dp(5))
                addView(ico, lp(dp(14), dp(14), r = dp(5)))
                addView(lbl)
            }
            fun syncStyle() {
                val curS = Theme.scheme
                val curEv = AppTheme.isEverything()
                val curve = Prefs.eqCurveMode
                lbl.text = if (curve) "曲線描き" else "1本ずつ"
                val bg: Int
                val fg: Int
                if (curve) {
                    bg = if (curEv) curS.inverseSurface else curS.primaryContainer
                    fg = if (curEv) curS.inverseOnSurface else curS.onPrimaryContainer
                } else {
                    bg = curS.surfaceContainerHigh
                    fg = curS.onSurface
                }
                btn.bgd = shape(bg, Shape.FULL)
                lbl.setTextColor(fg)
                ico.bgd = IconDrawable(if (curve) Ic.CURVE else Ic.QUALITY, fg)
            }
            btn.themeBind { syncStyle() }
            btn.setOnClickListener {
                val next = !Prefs.eqCurveMode
                Prefs.eqCurveMode = next
                try { btn.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } catch (_: Throwable) { }
                syncStyle()
                btn.pivotX = btn.width * 0.5f
                btn.pivotY = btn.height * 0.5f
                btn.springs.scale.snapTo(0.92f)
                btn.springs.scale.animateTo(1f, Motion.spatialFast)
                onToggle(next)
            }
            Press.attach(btn, 0.95f)
            return btn
        }

        /**
         * Shared Equalizer UI builder used by BOTH SettingsScreen and PlayerView's Now Playing FX sheet:
         *  - 2-column visual image-banner preset cards in portrait (3 columns in landscape)
         *  - Horizontal separator followed by "＋ 新しいカスタム" + all saved custom cards in the exact same 2-column card shape
         *  - Tap custom card to edit 10-band curve; tap "名前・色" to rename & recolor; long-press saved custom card for delete confirmation
         */
        internal fun buildEqualizerCardsSection(
            ctx: android.content.Context,
            main: MainActivity,
            land: Boolean,
            compact: Boolean,
            onEnsureMasterOn: () -> Unit,
            onPresetOrStateChanged: () -> Unit,
        ): Pair<LinearLayout, (Boolean) -> Unit> {
            CustomEqStore.initAndSyncActive()
            val s = Theme.scheme
            val ev = AppTheme.isEverything()
            val sol = AppTheme.isSolid()
            val cols = if (land) 3 else 2
            val bannerH = dp(if (compact) 44 else 52)
            val cardRad = if (ev) 10f else if (sol) 12f else 14f
            val sidePad = if (compact) 0 else dp(16)

            class CardHolder(
                val id: Int,
                val box: LinearLayout,
                val art: EqCardArtworkView,
                val nameTv: TextView,
                val checkBadge: View,
            )

            val builtInHolders = ArrayList<CardHolder>()
            val customHolders = ArrayList<CardHolder>()
            val customGridBox = ctx.vbox()
            var eqGraph: GraphicEqView? = null
            var customEditorWrap: Collapsible? = null
            var activeCustomTitleTv: TextView? = null
            var activeCustomDot: View? = null

            fun styleAllCards() {
                val curS = Theme.scheme
                val curEv = AppTheme.isEverything()
                val curId = Prefs.eqPreset
                val activeOn = Prefs.eqEnabled
                fun applyCard(h: CardHolder) {
                    val sel = h.id == curId
                    val accent = EqPresets.cardColorFor(h.id)
                    val bg = when {
                        sel && curEv -> if (curS.dark) 0xFF28282E.toInt() else 0xFFDCDCE2.toInt()
                        sel -> ColorMath.blend(curS.surfaceContainerHigh, accent, if (activeOn) 0.28f else 0.16f)
                        else -> if (compact) curS.surfaceContainerHigh else curS.surfaceContainer
                    }
                    h.box.bgd = shape(bg, cardRad)
                    h.nameTv.text = EqPresets.presetName(h.id)
                    h.nameTv.setTextColor(if (sel && !curEv) accent else curS.onSurface)
                    h.checkBadge.visibility = if (sel) View.VISIBLE else View.GONE
                    h.checkBadge.bgd = IconDrawable(Ic.CHECK, if (curEv) curS.onSurface else accent, dp(16))
                    h.art.update(EqPresets.uiBandsFor(h.id), accent)
                }
                builtInHolders.forEach(::applyCard)
                customHolders.forEach(::applyCard)

                val curCustom = CustomEqStore.get(curId)
                if (curCustom != null) {
                    val col = EqPresets.customColor(curCustom.colorIdx)
                    activeCustomTitleTv?.text = curCustom.name
                    activeCustomDot?.bgd = shape(if (curEv) curS.onSurface else col, Shape.FULL)
                }
                onPresetOrStateChanged()
            }

            fun selectPresetId(id: Int) {
                Prefs.eqPreset = id
                if (id <= CustomEqStore.BASE_ID) {
                    CustomEqStore.get(id)?.let { Prefs.eqCustomBands = it.bandsRaw }
                }
                onEnsureMasterOn()
                eqGraph?.setActiveEnabled(true)
                val showEditor = EqPresets.isCustomCurveVisible(id)
                customEditorWrap?.setExpanded(showEditor, animate = true)
                if (showEditor) {
                    eqGraph?.setBands(EqPresets.uiBandsFor(id), animate = true)
                }
                styleAllCards()
                main.snackEffectApply("イコライザ", Player.refreshAudioEffectsAndEstimateDelayMs())
            }

            lateinit var rebuildCustomGrid: () -> Unit

            fun showCustomMetaDialog(existing: CustomEqStore.Entry?) {
                val isNew = existing == null
                val defaultIdx = existing?.colorIdx ?: (CustomEqStore.list().size % EqPresets.CUSTOM_PALETTE.size)
                var chosenColIdx = defaultIdx
                val defaultName = existing?.name ?: "カスタム ${CustomEqStore.list().size + 1}"
                val nameIn = M3Dialog.input(main, "カスタム名", multiline = false).apply {
                    setText(defaultName)
                    setSelection(text.length)
                }

                val swatchViews = ArrayList<FrameLayout>()
                val colorRow1 = main.hbox(Gravity.CENTER_VERTICAL)
                val colorRow2 = main.hbox(Gravity.CENTER_VERTICAL)

                fun refreshSwatches() {
                    swatchViews.forEachIndexed { idx, cell ->
                        val col = EqPresets.CUSTOM_PALETTE[idx].second
                        val sel = idx == chosenColIdx
                        cell.bgd = shape(col, Shape.FULL, if (sel) s.onSurface else Color.TRANSPARENT, if (sel) 2.2f else 0f)
                        cell.getChildAt(0).visibility = if (sel) View.VISIBLE else View.INVISIBLE
                    }
                }

                EqPresets.CUSTOM_PALETTE.forEachIndexed { idx, (cName, col) ->
                    val sw = FrameLayout(main).apply {
                        contentDescription = cName
                        val chk = View(main).apply {
                            bgd = IconDrawable(Ic.CHECK, Color.WHITE, dp(18))
                        }
                        addView(chk, flp(dp(18), dp(18), Gravity.CENTER))
                        setOnClickListener {
                            chosenColIdx = idx
                            refreshSwatches()
                        }
                        Press.attach(this, 0.90f)
                    }
                    swatchViews.add(sw)
                    val targetRow = if (idx < 4) colorRow1 else colorRow2
                    targetRow.addView(sw, lp(dp(38), dp(38), r = if (idx % 4 < 3) dp(12) else 0))
                }
                refreshSwatches()

                val sheetContent = main.vbox {
                    addView(main.text("名前", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(4), b = dp(6)))
                    addView(nameIn, lp(MATCH, WRAP, b = dp(14)))
                    addView(main.text("カードの色", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(4), b = dp(8)))
                    addView(colorRow1, lp(WRAP, WRAP, b = dp(10)))
                    addView(colorRow2, lp(WRAP, WRAP))
                }

                M3Dialog(main).asBottomSheet()
                    .title(if (isNew) "新しいカスタムを作成" else "名前とカードの色を変更")
                    .view(sheetContent)
                    .button("キャンセル") { it.dismiss() }
                    .button(if (isNew) "作成" else "保存", true) { d ->
                        val entered = nameIn.text.toString().trim().ifEmpty { defaultName }
                        d.dismiss()
                        if (isNew) {
                            val seedBands = EqPresets.serializeBands(EqPresets.uiBandsFor(Prefs.eqPreset))
                            val created = CustomEqStore.create(entered, chosenColIdx, seedBands)
                            rebuildCustomGrid()
                            selectPresetId(created.id)
                        } else {
                            CustomEqStore.updateMeta(existing!!.id, entered, chosenColIdx)
                            rebuildCustomGrid()
                            styleAllCards()
                            main.snack("「$entered」を更新しました")
                        }
                    }
                    .show()
            }

            fun confirmDeleteCustom(entry: CustomEqStore.Entry) {
                M3Dialog(main)
                    .icon(Ic.DELETE)
                    .title("カスタムを削除")
                    .message("カスタムイコライザ「${entry.name}」を削除しますか？")
                    .button("キャンセル") { it.dismiss() }
                    .button("削除", true) { d ->
                        d.dismiss()
                        val wasActive = Prefs.eqPreset == entry.id
                        CustomEqStore.delete(entry.id)
                        rebuildCustomGrid()
                        if (wasActive) {
                            customEditorWrap?.setExpanded(false, animate = true)
                            Player.refreshAudioEffects()
                        }
                        styleAllCards()
                        main.snack("「${entry.name}」を削除しました")
                    }
                    .show()
            }

            fun makePresetCard(
                id: Int,
                label: String,
                bands: FloatArray,
                accent: Int,
                isNewBtn: Boolean = false,
                onTap: () -> Unit,
                onLongTap: (() -> Unit)? = null,
            ): Pair<LinearLayout, CardHolder?> {
                val art = EqCardArtworkView(ctx, bands, accent, isNewCard = isNewBtn)
                val nameTv = ctx.text(label, Type.TitleSmall, s.onSurface, 1) {
                    typeface = Fonts.weight(600)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                }
                val chk = View(ctx).apply { visibility = View.GONE }
                val card = ctx.vbox {
                    setPadding(dp(6), dp(6), dp(6), dp(8))
                    addView(art, lp(MATCH, bannerH))
                    addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                        setPadding(dp(6), dp(7), dp(4), 0)
                        addView(nameTv, lp(0, WRAP, 1f))
                        if (isNewBtn) {
                            addView(View(ctx).apply { bgd = IconDrawable(Ic.ADD, accent, dp(16)) }, lp(dp(16), dp(16), l = dp(4)))
                        } else {
                            addView(chk, lp(dp(16), dp(16), l = dp(4)))
                        }
                    }, lp(MATCH, WRAP))
                    if (isNewBtn) {
                        val bStroke = if (ev) s.outline else ColorMath.withAlpha(accent, 0.55f)
                        val bBg = if (compact) s.surfaceContainerHigh else s.surfaceContainer
                        bgd = shape(bBg, cardRad, bStroke, 1.1f)
                    }
                    setOnClickListener { onTap() }
                    if (onLongTap != null) {
                        setOnLongClickListener {
                            try { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) } catch (_: Throwable) { }
                            onLongTap()
                            true
                        }
                    }
                    Press.attach(this, 0.96f)
                }
                val holder = if (isNewBtn) null else CardHolder(id, card, art, nameTv, chk)
                return card to holder
            }

            // 1) Built-in presets 2-column visual card grid
            val builtInGrid = ctx.vbox()
            var i = 0
            while (i < EqPresets.ALL.size) {
                val row = ctx.hbox(Gravity.CENTER_VERTICAL)
                for (c in 0 until cols) {
                    val idx = i + c
                    if (idx < EqPresets.ALL.size) {
                        val p = EqPresets.ALL[idx]
                        val (card, holder) = makePresetCard(
                            id = p.id,
                            label = p.name,
                            bands = p.bands,
                            accent = p.cardColor,
                            onTap = { selectPresetId(p.id) },
                        )
                        if (holder != null) builtInHolders.add(holder)
                        row.addView(card, lp(0, WRAP, 1f, l = if (c == 0) 0 else dp(4), r = if (c == cols - 1) 0 else dp(4)))
                    } else {
                        row.addView(View(ctx), lp(0, dp(1), 1f, l = dp(4)))
                    }
                }
                builtInGrid.addView(row, lp(MATCH, WRAP, b = if (i + cols < EqPresets.ALL.size) dp(8) else 0))
                i += cols
            }

            // 2) Custom cards grid: Slot 0 = "新しいカスタム", Slot 1..N = saved custom presets right next to it!
            rebuildCustomGrid = {
                customGridBox.removeAllViews()
                customHolders.clear()
                val saved = CustomEqStore.list()
                val totalCards = 1 + saved.size
                var k = 0
                while (k < totalCards) {
                    val row = ctx.hbox(Gravity.CENTER_VERTICAL)
                    for (c in 0 until cols) {
                        val slot = k + c
                        if (slot == 0) {
                            val (newCard, _) = makePresetCard(
                                id = -1,
                                label = "新しいカスタム",
                                bands = FloatArray(EqPresets.BAND_COUNT),
                                accent = if (ev) s.onSurface else s.primary,
                                isNewBtn = true,
                                onTap = { showCustomMetaDialog(null) },
                            )
                            row.addView(newCard, lp(0, WRAP, 1f, l = 0, r = if (cols > 1) dp(4) else 0))
                        } else if (slot - 1 < saved.size) {
                            val entry = saved[slot - 1]
                            val col = EqPresets.customColor(entry.colorIdx)
                            val (card, holder) = makePresetCard(
                                id = entry.id,
                                label = entry.name,
                                bands = EqPresets.parseBands(entry.bandsRaw),
                                accent = col,
                                onTap = { selectPresetId(entry.id) },
                                onLongTap = { confirmDeleteCustom(entry) },
                            )
                            if (holder != null) customHolders.add(holder)
                            row.addView(card, lp(0, WRAP, 1f, l = if (c == 0) 0 else dp(4), r = if (c == cols - 1) 0 else dp(4)))
                        } else {
                            row.addView(View(ctx), lp(0, dp(1), 1f, l = dp(4)))
                        }
                    }
                    customGridBox.addView(row, lp(MATCH, WRAP, b = if (k + cols < totalCards) dp(8) else 0))
                    k += cols
                }
            }
            rebuildCustomGrid()

            // 3) 10-band Custom Curve Editor (shown whenever a saved custom card is active)
            val editorCard = ctx.vbox {
                if (!compact) {
                    bgd = shape(s.surfaceContainer, if (ev) 12f else Shape.L, if (ev) s.outlineVariant else 0, if (ev) 1f else 0f)
                    setPadding(dp(8), dp(10), dp(8), dp(8))
                } else {
                    setPadding(0, dp(8), 0, 0)
                }

                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(8), dp(2), dp(8), dp(4))
                    val dot = View(ctx).apply { bgd = shape(s.primary, Shape.FULL) }
                    activeCustomDot = dot
                    addView(dot, lp(dp(10), dp(10), r = dp(7)))
                    val titleTv = ctx.text(EqPresets.presetName(Prefs.eqPreset), Type.TitleSmall, s.onSurface, 1) {
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }
                    activeCustomTitleTv = titleTv
                    addView(titleTv, lp(0, WRAP, 1f, r = dp(6)))

                    // Rename & Recolor button
                    val editMetaBtn = ctx.hbox(Gravity.CENTER) {
                        bgd = shape(s.surfaceContainerHigh, Shape.FULL, ColorMath.withAlpha(s.outlineVariant, 0.65f), 0.9f)
                        setPadding(dp(10), dp(5), dp(10), dp(5))
                        addView(View(ctx).apply { bgd = IconDrawable(Ic.PALETTE, s.onSurfaceVariant) }, lp(dp(13), dp(13), r = dp(4)))
                        addView(ctx.text("名前・色", Type.LabelMedium, s.onSurface, 1))
                        setOnClickListener {
                            CustomEqStore.get(Prefs.eqPreset)?.let { showCustomMetaDialog(it) }
                        }
                        Press.attach(this, 0.94f)
                    }
                    addView(editMetaBtn, lp(WRAP, WRAP, r = dp(5)))

                    val modeBtn = buildEqModeToggleButton(ctx) { curve -> eqGraph?.curveDrawMode = curve }
                    addView(modeBtn, lp(WRAP, WRAP, r = dp(5)))

                    val resetBtn = ctx.hbox(Gravity.CENTER) {
                        bgd = shape(s.surfaceContainerHigh, Shape.FULL, ColorMath.withAlpha(s.outlineVariant, 0.55f), 0.8f)
                        setPadding(dp(9), dp(5), dp(9), dp(5))
                        addView(View(ctx).apply { bgd = IconDrawable(Ic.REFRESH, s.onSurfaceVariant) }, lp(dp(13), dp(13), r = dp(3)))
                        addView(ctx.text("0dB", Type.LabelMedium, s.onSurfaceVariant, 1))
                        setOnClickListener {
                            val curId = Prefs.eqPreset
                            Prefs.eqCustomBands = CustomEqStore.FLAT_RAW
                            if (curId <= CustomEqStore.BASE_ID) CustomEqStore.updateBands(curId, CustomEqStore.FLAT_RAW)
                            eqGraph?.setBands(EqPresets.ALL[0].bands, animate = true)
                            styleAllCards()
                            main.snackEffectApply("イコライザ", Player.refreshAudioEffectsAndEstimateDelayMs())
                        }
                        Press.attach(this, 0.95f)
                    }
                    addView(resetBtn)
                })

                val graph = GraphicEqView(
                    ctx = ctx,
                    initialBands = EqPresets.uiBandsFor(Prefs.eqPreset),
                    initialEnabled = Prefs.eqEnabled,
                    onBandDrag = { updatedBands, finished ->
                        val raw = EqPresets.serializeBands(updatedBands)
                        Prefs.eqCustomBands = raw
                        val curId = Prefs.eqPreset
                        if (curId <= CustomEqStore.BASE_ID) {
                            CustomEqStore.updateBands(curId, raw)
                        } else {
                            val created = CustomEqStore.create("カスタム 1", 0, raw)
                            Prefs.eqPreset = created.id
                            rebuildCustomGrid()
                        }
                        onEnsureMasterOn()
                        eqGraph?.setActiveEnabled(true)
                        styleAllCards()
                        if (finished) {
                            main.snackEffectApply("イコライザ", Player.refreshAudioEffectsAndEstimateDelayMs())
                        } else {
                            Player.refreshAudioEffects()
                        }
                    },
                )
                eqGraph = graph
                graph.themeBind { invalidate() }
                addView(graph, lp(MATCH, dp(if (compact) (if (land) 184 else 212) else (if (land) 232 else 258)), t = dp(2)))
            }

            val rootCol = ctx.vbox {
                if (!compact) {
                    addView(ctx.text("プリセット", if (ev) Type.LabelMedium else Type.TitleSmall, if (ev) s.onSurfaceVariant else s.primary).themeBind { sch ->
                        setTextColor(if (AppTheme.isEverything()) sch.onSurfaceVariant else sch.primary)
                    }, lp(l = dp(28), t = dp(12), b = dp(8)))
                }
                addView(builtInGrid, lp(MATCH, WRAP, l = sidePad, r = sidePad, t = if (compact) dp(8) else 0))

                // Separator between built-in presets and custom cards
                addView(ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(sidePad + dp(4), dp(14), sidePad + dp(4), dp(10))
                    addView(ctx.text("カスタム", Type.LabelLarge, if (ev) s.onSurface else s.primary, 1) {
                        typeface = Fonts.weight(700)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    }.themeBind { sch -> setTextColor(if (AppTheme.isEverything()) sch.onSurface else sch.primary) }, lp(WRAP, WRAP, r = dp(10)))
                    addView(View(ctx).themeBind { sch ->
                        setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, 0.72f))
                    }, lp(0, dp(1), 1f))
                }, lp(MATCH, WRAP))

                addView(customGridBox, lp(MATCH, WRAP, l = sidePad, r = sidePad, b = dp(6)))

                val showInitialEditor = EqPresets.isCustomCurveVisible(Prefs.eqPreset)
                val editorHolder = ctx.vbox {
                    addView(editorCard, lp(MATCH, WRAP, l = sidePad, r = sidePad, t = dp(4), b = dp(4)))
                }
                customEditorWrap = Collapsible(ctx, editorHolder, initiallyExpanded = showInitialEditor).also {
                    addView(it, lp(MATCH, if (showInitialEditor) WRAP else 0))
                }
            }

            rootCol.themeBind { styleAllCards() }
            val onMasterToggled: (Boolean) -> Unit = { on ->
                eqGraph?.setActiveEnabled(on)
                styleAllCards()
            }
            return rootCol to onMasterToggled
        }
    }
}

@TargetApi(21)
private object Api21Abi {
    fun primary(): String = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
}
