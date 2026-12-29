package app.soniva.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.ui.BtnSize
import app.soniva.ui.BtnStyle
import app.soniva.ui.Collapsible
import app.soniva.ui.ConnectedGroup
import app.soniva.ui.EdgeFadeFrame
import app.soniva.ui.HigLayout
import app.soniva.ui.Ic
import app.soniva.ui.IconBtn
import app.soniva.ui.IconDrawable
import app.soniva.ui.IconStyle
import app.soniva.ui.Insets
import app.soniva.ui.M3Button
import app.soniva.ui.M3Switch
import app.soniva.ui.MATCH
import app.soniva.ui.Shape
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.WidgetPreviewView
import app.soniva.ui.bgd
import app.soniva.ui.dp
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.text
import app.soniva.ui.themeBind
import app.soniva.ui.vbox

/**
 * Widget reconfiguration Activity launched from the Home screen or Settings -> Placed Widgets.
 * Shares the exact same pinned live preview + dual EdgeFadeFrame + inset-grouped Appearance layout
 * and spring-animated [WidgetPreviewView] as "外観とテーマ" & "ウィジェットの設定".
 */
class WidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var kind = WidgetKind.PLAYER
    private var cfg = WidgetConfig()
    private var preview: WidgetPreviewView? = null
    private lateinit var resultIntent: Intent

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        resultIntent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(RESULT_CANCELED, resultIntent)
        kind = JacketWidget.placed(this).firstOrNull { it.first == widgetId }?.second ?: return finish()
        Theme.init(this)
        Insets.setup(this)
        cfg = WidgetConfig.decode(savedInstanceState?.getString("cfg")) ?: JacketWidget.config(widgetId, kind)
        buildContent()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Theme.init(this)
        Insets.setup(this)
        buildContent()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("cfg", cfg.encode())
    }

    private fun buildContent() {
        val s = Theme.scheme
        val sol = AppTheme.isSolid()
        val ev = AppTheme.isEverything()
        val land = HigLayout.isWideLandscape(resources.configuration, resources.displayMetrics)
        val mDp = if (sol) HigLayout.traitsOf(this).marginDp else 16
        val cardRad = Shape.XL * Theme.materialAppP + 16f * Theme.appThemeP + 14f * Theme.graphiteAppP + 12f * Theme.everythingAppP

        val pv = WidgetPreviewView(this, kind, cfg)
        preview = pv

        fun update(next: WidgetConfig) {
            cfg = next
            pv.syncState(kind, next, animate = true)
        }

        fun LinearLayout.addGroup(title: String, block: LinearLayout.() -> Unit) {
            addView(
                text(title, if (ev || sol) Type.LabelMedium else Type.TitleSmall, if (ev || sol) s.onSurfaceVariant else s.primary),
                lp(l = dp(mDp + 12), t = dp(if (sol) 18 else 12), b = dp(if (sol) 7 else 8)),
            )
            val card = vbox {
                bgd = shape(s.surfaceContainer, cardRad)
                setPadding(0, dp(if (sol) 4 else 8), 0, dp(if (sol) 4 else 8))
                block()
            }
            addView(card, lp(l = dp(mDp), r = dp(mDp), b = dp(if (sol) 6 else 4)))
        }

        fun LinearLayout.addSwitch(icon: String, title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit) {
            addView(hbox {
                minimumHeight = dp(HigLayout.MIN_HIT_TARGET_DP)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                addView(View(context).themeBind { sch -> bgd = IconDrawable(icon, sch.onSurfaceVariant) }, lp(dp(24), dp(24), r = dp(16)))
                addView(vbox {
                    addView(text(title, Type.BodyLarge, s.onSurface))
                    addView(text(sub, Type.BodyMedium, s.onSurfaceVariant, 2))
                }, lp(0, WRAP, 1f, r = dp(12)))
                val sw = M3Switch(context).apply { setInitial(value); this.onChange = onChange }
                addView(sw)
                setOnClickListener { sw.performClick() }
            })
        }

        val body = vbox {
            addView(View(context), lp(h = dp(14)))

            addGroup("背景とスタイル") {
                val bgOptsBox = vbox {
                    addView(text("背景の形", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(2), b = dp(8)))
                    addView(
                        ConnectedGroup(context, listOf("カード" to null, "チップ" to null), if (cfg.chip) 1 else 0) { idx ->
                            update(cfg.copy(chip = idx == 1))
                        },
                        lp(l = dp(16), r = dp(16), b = dp(10)),
                    )
                    if (kind != WidgetKind.JACKET) {
                        val initBgIdx = JacketWidgetMath.BG_THEMES.indexOf(JacketWidgetMath.effectiveBgTheme(kind, cfg.bgTheme, Prefs.playerArtTheme)).coerceAtLeast(0)
                        addView(text("背景のテーマ", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(2), b = dp(8)))
                        addView(
                            ConnectedGroup(
                                context,
                                listOf("Material" to Ic.PALETTE, "Solid" to Ic.FULLSCREEN, "Everything" to Ic.DOT_GRID),
                                initBgIdx,
                            ) { idx ->
                                update(cfg.copy(bgTheme = JacketWidgetMath.BG_THEMES[idx]))
                            },
                            lp(l = dp(16), r = dp(16), b = dp(12)),
                        )
                    }
                    if (kind == WidgetKind.RECORD) {
                        addSwitch(Ic.EXPLORE, "針を表示", "レコード盤の上にターンテーブルの針を表示", cfg.needle) { on ->
                            update(cfg.copy(needle = on))
                        }
                    }
                }
                val bgOptsWrap = Collapsible(context, bgOptsBox, initiallyExpanded = cfg.bg)
                addSwitch(Ic.PALETTE, "背景", "カード・チップの背景を表示", cfg.bg) { on ->
                    bgOptsWrap.setExpanded(on, animate = true)
                    update(cfg.copy(bg = on))
                }
                addView(bgOptsWrap, lp(MATCH, if (cfg.bg) WRAP else 0))
            }

            if (kind == WidgetKind.JACKET || kind == WidgetKind.PLAYER) {
                val allowedArt = JacketWidgetMath.allowedArtThemes(kind)
                val artItems = allowedArt.map { theme ->
                    when (theme) {
                        app.soniva.PlayerTheme.SOLID -> "Solid" to Ic.FULLSCREEN
                        app.soniva.PlayerTheme.LEAN -> "Lean" to Ic.SQUARE
                        else -> "Material" to Ic.ALBUM
                    }
                }
                val initArtIdx = allowedArt.indexOf(JacketWidgetMath.effectiveArtTheme(kind, cfg.art, Prefs.playerArtTheme)).coerceAtLeast(0)
                addGroup("ジャケットのテーマ") {
                    addSwitch(Ic.ALBUM, "ジャケットのスクロール", "再生していないとき、スピードダイヤルのジャケットを順に表示", cfg.slides) { on ->
                        update(cfg.copy(slides = on))
                    }
                    addView(text("ジャケット表示", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(4), b = dp(8)))
                    addView(
                        ConnectedGroup(context, artItems, initArtIdx) { idx ->
                            update(cfg.copy(art = allowedArt[idx]))
                        },
                        lp(l = dp(16), r = dp(16), b = dp(12)),
                    )
                }
            }

            if (kind == WidgetKind.PLAYER || kind == WidgetKind.CONTROLS) {
                addGroup("コントロールのテーマ") {
                    addView(text("コントロール", Type.LabelLarge, s.onSurfaceVariant), lp(l = dp(16), t = dp(12), b = dp(8)))
                    addView(
                        ConnectedGroup(
                            context,
                            listOf("Material" to Ic.NOTE, "Solid" to Ic.PLAY, "Lean" to Ic.CIRCLE_PLAY, "Everything" to Ic.DOT_GRID),
                            if (cfg.ctrl >= 0) cfg.ctrl else Prefs.playerCtrlTheme,
                        ) { idx ->
                            update(cfg.copy(ctrl = idx))
                        },
                        lp(l = dp(16), r = dp(16), b = dp(12)),
                    )
                }
            }

            addView(
                text("テーマは、選ぶまではアプリの再生画面と同じになります", Type.BodySmall, s.onSurfaceVariant),
                lp(l = dp(24), t = dp(6), r = dp(24), b = dp(16)),
            )
        }

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(body, flp(MATCH, WRAP))
        }

        val pWrap = EdgeFadeFrame(
            this,
            topDp = if (land) 0f else 18f,
            bottomDp = if (land) 0f else 22f,
            rightDp = if (land) 18f else 0f,
        ).apply {
            if (land) setPadding(0, dp(4), 0, dp(4)) else setPadding(0, dp(2), 0, dp(6))
            addView(pv, flp(MATCH, MATCH, Gravity.CENTER))
        }

        val sWrap = EdgeFadeFrame(
            this,
            topDp = if (land) 20f else 28f,
            bottomDp = 22f,
            leftDp = if (land) 16f else 0f,
        ).apply {
            addView(scroll, flp(MATCH, MATCH))
        }

        val split = LinearLayout(this).apply {
            orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (land) {
                addView(pWrap, LinearLayout.LayoutParams(0, MATCH, 0.34f))
                addView(sWrap, LinearLayout.LayoutParams(0, MATCH, 0.66f))
            } else {
                addView(pWrap, LinearLayout.LayoutParams(MATCH, 0, 0.36f))
                addView(sWrap, LinearLayout.LayoutParams(MATCH, 0, 0.64f))
            }
        }

        val topBar = hbox(Gravity.CENTER_VERTICAL) {
            setPadding(dp(8), dp(6), dp(16), dp(6))
            addView(IconBtn(context, Ic.BACK, IconStyle.STANDARD, 44).apply { setOnClickListener { finish() } }, lp(r = dp(4)))
            addView(text("${kind.label}の設定", Type.TitleLarge, s.onSurface, 1), lp(0, WRAP, 1f))
        }

        val root = vbox {
            setBackgroundColor(s.surface)
            addView(topBar, lp(MATCH, WRAP))
            addView(split, lp(MATCH, 0, 1f))
            addView(
                M3Button(context, "完了", BtnStyle.FILLED, BtnSize.M).apply {
                    setOnClickListener {
                        JacketWidget.setConfig(widgetId, cfg)
                        JacketWidget.refresh(context)
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    }
                },
                lp(MATCH, WRAP, l = dp(mDp), t = dp(8), r = dp(mDp), b = dp(12)),
            )
            Insets.applyPadding(this, top = true, bottom = true)
        }
        setContentView(root)
    }
}
