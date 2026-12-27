package app.soniva.auth

import android.annotation.TargetApi
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.soniva.App
import app.soniva.net.TvAuth
import app.soniva.net.YtmChannel
import app.soniva.ui.ArtView
import app.soniva.ui.BtnSize
import app.soniva.ui.BtnStyle
import app.soniva.ui.ColorMath
import app.soniva.ui.Fonts
import app.soniva.ui.Ic
import app.soniva.ui.IconDrawable
import app.soniva.ui.LoadingIndicator
import app.soniva.ui.M3Button
import app.soniva.ui.M3Dialog
import app.soniva.ui.MATCH
import app.soniva.ui.Press
import app.soniva.ui.QrCodeView
import app.soniva.ui.Shape
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.bgd
import app.soniva.ui.dp
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.text
import app.soniva.ui.vbox

/** Shared sign-in flows used by both the setup wizard and settings. */
object AccountUi {
    const val REQ_GOOGLE = 701
    const val REQ_DISCORD = 702
    const val REQ_SOUNDCLOUD = 703
    private var onGoogle: ((Result<String>) -> Unit)? = null
    private var onDiscord: ((Result<String>) -> Unit)? = null
    private var onSoundCloud: ((Result<String>) -> Unit)? = null

    fun googleLogin(act: Activity, done: (Result<String>) -> Unit) {
        onGoogle = done
        act.startActivityForResult(Intent(act, LoginActivity::class.java).putExtra("mode", "google"), REQ_GOOGLE)
    }

    fun addGoogleAccount(act: Activity, done: (Result<String>) -> Unit) {
        onGoogle = done
        act.startActivityForResult(Intent(act, LoginActivity::class.java).putExtra("mode", "google_add"), REQ_GOOGLE)
    }

    fun discordLogin(act: Activity, done: (Result<String>) -> Unit) {
        onDiscord = done
        act.startActivityForResult(Intent(act, LoginActivity::class.java).putExtra("mode", "discord"), REQ_DISCORD)
    }

    fun soundCloudLogin(act: Activity, done: (Result<String>) -> Unit) {
        onSoundCloud = done
        act.startActivityForResult(Intent(act, LoginActivity::class.java).putExtra("mode", "soundcloud"), REQ_SOUNDCLOUD)
    }

    fun handleResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        handleResult(null, requestCode, resultCode, data)

    fun handleResult(act: Activity?, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        when (requestCode) {
            REQ_GOOGLE -> {
                if (resultCode == Activity.RESULT_OK && data?.getBooleanExtra("switch_external", false) == true && act != null) {
                    val cb = onGoogle; onGoogle = null
                    if (cb != null) externalBrowserLogin(act, cb)
                    return true
                }
                val c = data?.getStringExtra("cookie")
                val cb = onGoogle; onGoogle = null
                if (resultCode == Activity.RESULT_OK && c != null) completeCookieLogin(act, c) { cb?.invoke(it) }
                else cb?.invoke(Result.failure(CancelledException()))
                return true
            }
            REQ_DISCORD -> {
                val t = data?.getStringExtra("token")
                val cb = onDiscord; onDiscord = null
                if (resultCode == Activity.RESULT_OK && t != null) Accounts.applyDiscordToken(t) { cb?.invoke(it) }
                else cb?.invoke(Result.failure(CancelledException()))
                return true
            }
            REQ_SOUNDCLOUD -> {
                val t = data?.getStringExtra("token")
                val cb = onSoundCloud; onSoundCloud = null
                if (resultCode == Activity.RESULT_OK && t != null) Accounts.applySoundCloudToken(t) { cb?.invoke(it) }
                else cb?.invoke(Result.failure(CancelledException()))
                return true
            }
        }
        return false
    }

    class CancelledException : RuntimeException("キャンセルされました")

    /**
     * Multi-channel picker shown when a Google login owns 2+ YouTube channels (Brand Accounts),
     * or when the user chooses "チャンネルを分ける・追加" from Account Settings.
     */
    fun showChannelPicker(
        ctx: Context,
        channels: List<YtmChannel>,
        preselectedIds: Set<String> = emptySet(),
        onCancel: (() -> Unit)? = null,
        onConfirm: (selected: List<YtmChannel>, active: YtmChannel) -> Unit,
    ) {
        if (channels.isEmpty()) return
        if (ctx is Activity && !isActivityAlive(ctx)) return
        val s = Theme.scheme
        val ev = app.soniva.AppTheme.isEverything()
        val rowRad = Shape.L * Theme.materialAppP + 14f * Theme.appThemeP + 12f * Theme.graphiteAppP + 12f * Theme.everythingAppP

        val checked = BooleanArray(channels.size) { i ->
            val ch = channels[i]
            val cid = Accounts.channelAccountId(ch.pageId, ch.handle, ch.name, ch.email)
            if (preselectedIds.isNotEmpty()) cid in preselectedIds else ch.selected
        }
        if (checked.none { it }) {
            val defIdx = channels.indexOfFirst { it.selected }.coerceAtLeast(0)
            checked[defIdx] = true
        }
        var primaryIdx = channels.indexOfFirst { it.selected }.takeIf { it >= 0 && checked[it] }
            ?: checked.indexOfFirst { it }.coerceAtLeast(0)

        val rowViews = ArrayList<View>(channels.size)
        val badgeViews = ArrayList<FrameLayout>(channels.size)
        val checkIcons = ArrayList<View>(channels.size)

        fun refreshRowVisuals() {
            for (i in channels.indices) {
                val on = checked[i]
                val fill = if (on) {
                    if (ev) s.surfaceContainerHighest
                    else ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, if (s.dark) 0.44f else 0.50f)
                } else {
                    s.surfaceContainerHigh
                }
                rowViews[i].bgd = shape(fill, rowRad)
                val bBg = if (on) (if (ev) s.inverseSurface else s.primary) else ColorMath.withAlpha(s.onSurface, if (s.dark) 0.14f else 0.10f)
                val bFg = if (ev) s.inverseOnSurface else s.onPrimary
                badgeViews[i].bgd = shape(bBg, Shape.FULL)
                checkIcons[i].bgd = IconDrawable(Ic.CHECK, bFg)
                checkIcons[i].visibility = if (on) View.VISIBLE else View.INVISIBLE
            }
        }

        val listCol = ctx.vbox {
            addView(
                ctx.text(
                    "利用する YouTube チャンネルを選択してください。複数選ぶとアカウント一覧でチャンネルごとに切り替えられます。",
                    Type.BodySmall,
                    s.onSurfaceVariant,
                ),
                lp(b = dp(12)),
            )
            channels.forEachIndexed { idx, ch ->
                val sub = when {
                    ch.handle.isNotEmpty() && ch.email.isNotEmpty() -> "${ch.handle} • ${ch.email}"
                    ch.handle.isNotEmpty() -> ch.handle
                    ch.email.isNotEmpty() && ch.pageId.isNotEmpty() -> "ブランドチャンネル • ${ch.email}"
                    ch.email.isNotEmpty() -> ch.email
                    ch.pageId.isNotEmpty() -> "ブランドチャンネル"
                    else -> "メインチャンネル"
                }
                val ic = View(ctx)
                val badge = FrameLayout(ctx).apply {
                    addView(ic, flp(dp(16), dp(16), Gravity.CENTER))
                }
                badgeViews.add(badge)
                checkIcons.add(ic)
                val row = ctx.hbox(Gravity.CENTER_VERTICAL) {
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    val av = ArtView(ctx).apply { circle = true; placeholderIcon = Ic.ACCOUNT }
                    if (ch.photo.isNotEmpty()) av.load(ch.photo, dp(80))
                    addView(av, lp(dp(40), dp(40), r = dp(12)))
                    addView(ctx.vbox {
                        addView(ctx.text(ch.name, Type.TitleSmall, s.onSurface, 1) {
                            typeface = Fonts.weight(600)
                            if (App.sdk < 21) paint.isFakeBoldText = true
                        })
                        addView(ctx.text(sub, Type.BodySmall, s.onSurfaceVariant, 1), lp(t = dp(2)))
                    }, lp(0, WRAP, 1f, r = dp(10)))
                    addView(badge, lp(dp(26), dp(26)))
                    setOnClickListener {
                        if (checked[idx]) {
                            if (checked.count { it } > 1) {
                                checked[idx] = false
                                if (primaryIdx == idx) primaryIdx = checked.indexOfFirst { it }.coerceAtLeast(0)
                            }
                        } else {
                            checked[idx] = true
                            primaryIdx = idx
                        }
                        refreshRowVisuals()
                    }
                    Press.attach(this, 0.98f)
                }
                rowViews.add(row)
                addView(row, lp(MATCH, WRAP, b = if (idx < channels.lastIndex) dp(8) else 0))
            }
            addView(
                ctx.hbox(Gravity.END) {
                    addView(M3Button(ctx, "すべて選択", BtnStyle.TONAL, BtnSize.S).apply {
                        setOnClickListener {
                            for (i in checked.indices) checked[i] = true
                            refreshRowVisuals()
                        }
                    })
                },
                lp(MATCH, WRAP, t = dp(10)),
            )
        }
        refreshRowVisuals()

        var confirmed = false
        M3Dialog(ctx).icon(Ic.ACCOUNT).title("YouTube チャンネルを選択").view(listCol)
            .button("キャンセル") { it.dismiss() }
            .button("追加して使用", true) { d ->
                confirmed = true
                d.dismiss()
                val sel = channels.filterIndexed { i, _ -> checked[i] }.ifEmpty { listOf(channels.first()) }
                val activeCh = channels.getOrNull(primaryIdx)?.takeIf { it in sel } ?: sel.first()
                onConfirm(sel, activeCh)
            }
            .onDismiss {
                if (!confirmed) onCancel?.invoke()
            }
            .show()
    }

    private fun completeCookieLogin(ctx: Context?, cookie: String, done: (Result<String>) -> Unit) {
        Accounts.probeCookieChannels(cookie) { r ->
            r.onSuccess { list ->
                if (list.size > 1 && ctx != null && (ctx !is Activity || isActivityAlive(ctx))) {
                    showChannelPicker(
                        ctx = ctx,
                        channels = list,
                        onCancel = { done(Result.failure(CancelledException())) },
                    ) { sel, activeCh ->
                        val name = Accounts.commitCookieChannels(cookie, sel, activeCh)
                        done(Result.success(if (sel.size > 1) "$name（${sel.size} チャンネル）" else name))
                    }
                } else {
                    val active = list.firstOrNull { it.selected } ?: list.first()
                    done(Result.success(Accounts.commitCookieChannels(cookie, listOf(active), active)))
                }
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    private fun completeOAuthLogin(ctx: Context?, access: String, refresh: String, expiresInSec: Int, done: (Result<String>) -> Unit) {
        Accounts.probeOAuthChannels(access, refresh, expiresInSec) { r ->
            r.onSuccess { list ->
                if (list.size > 1 && ctx != null && (ctx !is Activity || isActivityAlive(ctx))) {
                    showChannelPicker(
                        ctx = ctx,
                        channels = list,
                        onCancel = { done(Result.failure(CancelledException())) },
                    ) { sel, activeCh ->
                        val name = Accounts.commitOAuthChannels(access, refresh, expiresInSec, sel, activeCh)
                        done(Result.success(if (sel.size > 1) "$name（${sel.size} チャンネル）" else name))
                    }
                } else {
                    val active = list.firstOrNull { it.selected } ?: list.first()
                    done(Result.success(Accounts.commitOAuthChannels(access, refresh, expiresInSec, listOf(active), active)))
                }
            }
            r.onFailure { done(Result.failure(it)) }
        }
    }

    /**
     * Unified Google / YouTube Music login picker:
     * - Top row: 2 equal 1:1 square cards side-by-side (`Google でログイン` | `外部ブラウザでログイン`)
     * - Bottom section: vertical list of remaining login methods (`QR・コードでログイン`, `PC から設定`, `Cookie を貼り付け`)
     */
    fun buildGoogleLoginChoices(
        act: Activity,
        isAddAccount: Boolean,
        onDismiss: (() -> Unit)? = null,
        onDiscord: ((String) -> Unit)? = null,
        done: (Result<String>) -> Unit,
    ): View {
        val s = Theme.scheme
        val matP = Theme.materialAppP
        val solP = Theme.appThemeP.coerceIn(0f, 1f)
        val grP = Theme.graphiteAppP.coerceIn(0f, 1f)
        val evP = Theme.everythingAppP.coerceIn(0f, 1f)
        val cardRad = Shape.XL * matP + 18f * solP + 15f * grP + 14f * evP
        val rowRad = Shape.L * matP + 14f * solP + 12f * grP + 12f * evP

        val neutralBadgeBg = ColorMath.blend(s.surfaceContainerHighest, s.onSurface, if (s.dark) 0.10f else 0.06f)

        fun squareCard(
            icon: String,
            title: String,
            sub: String,
            accent: Boolean,
            onClick: () -> Unit,
        ): View {
            val fill = if (accent && evP <= 0.5f) {
                ColorMath.blend(s.surfaceContainerHigh, s.primaryContainer, if (s.dark) 0.42f else 0.48f)
            } else {
                s.surfaceContainerHigh
            }
            val badgeBg = when {
                evP > 0.5f -> if (accent) s.inverseSurface else neutralBadgeBg
                accent -> s.primary
                else -> neutralBadgeBg
            }
            val badgeFg = when {
                evP > 0.5f -> if (accent) s.inverseOnSurface else s.onSurface
                accent -> s.onPrimary
                else -> s.onSurface
            }
            return act.vbox(Gravity.CENTER) {
                bgd = shape(fill, cardRad)
                setPadding(dp(10), dp(12), dp(10), dp(12))
                val badge = FrameLayout(act).apply {
                    bgd = shape(badgeBg, Shape.FULL)
                    addView(View(act).apply { bgd = IconDrawable(icon, badgeFg) }, flp(dp(20), dp(20), Gravity.CENTER))
                }
                addView(badge, lp(dp(40), dp(40), b = dp(8)))
                addView(act.text(title, Type.TitleSmall, s.onSurface, 2) {
                    gravity = Gravity.CENTER
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Fonts.weight(700)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                })
                addView(act.text(sub, Type.BodySmall, s.onSurfaceVariant, 1) {
                    gravity = Gravity.CENTER
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11.5f)
                }, lp(t = dp(3)))
                setOnClickListener { onClick() }
                Press.attach(this, 0.96f)
            }
        }

        fun listRow(icon: String, title: String, sub: String, onClick: () -> Unit): View {
            return act.hbox(Gravity.CENTER_VERTICAL) {
                bgd = shape(s.surfaceContainerHigh, rowRad)
                setPadding(dp(14), dp(12), dp(12), dp(12))
                val ib = FrameLayout(act).apply {
                    bgd = shape(neutralBadgeBg, Shape.FULL)
                    val icCol = if (evP > 0.5f) s.onSurface else s.onSecondaryContainer
                    addView(View(act).apply { bgd = IconDrawable(icon, icCol) }, flp(dp(19), dp(19), Gravity.CENTER))
                }
                addView(ib, lp(dp(38), dp(38), r = dp(12)))
                addView(act.vbox {
                    addView(act.text(title, Type.TitleSmall, s.onSurface, 1) {
                        typeface = Fonts.weight(600)
                        if (App.sdk < 21) paint.isFakeBoldText = true
                    })
                    addView(act.text(sub, Type.BodySmall, s.onSurfaceVariant, 1), lp(t = dp(1)))
                }, lp(0, WRAP, 1f, r = dp(6)))
                addView(View(act).apply { bgd = IconDrawable(Ic.CHEVRON_RIGHT, s.onSurfaceVariant) }, lp(dp(20), dp(20)))
                setOnClickListener { onClick() }
                Press.attach(this, 0.97f)
            }
        }

        // Two-column row forcing both top cards to share an exact 1:1 square size (or taller equally if large font requires)
        val topSquares = object : LinearLayout(act) {
            private val gapPx = dp(10)
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val totalW = MeasureSpec.getSize(widthMeasureSpec)
                if (childCount == 2 && totalW > gapPx + dp(80)) {
                    val cardW = (totalW - gapPx) / 2
                    val wSpec = MeasureSpec.makeMeasureSpec(cardW, MeasureSpec.EXACTLY)
                    val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    val c0 = getChildAt(0); val c1 = getChildAt(1)
                    c0.measure(wSpec, unspec)
                    c1.measure(wSpec, unspec)
                    val side = maxOf(cardW, maxOf(c0.measuredHeight, c1.measuredHeight))
                    val hSpec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                    c0.measure(wSpec, hSpec)
                    c1.measure(wSpec, hSpec)
                    setMeasuredDimension(totalW, side)
                } else {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                if (childCount == 2) {
                    val c0 = getChildAt(0); val c1 = getChildAt(1)
                    val h = b - t
                    c0.layout(0, 0, c0.measuredWidth, h)
                    c1.layout(c0.measuredWidth + gapPx, 0, c0.measuredWidth + gapPx + c1.measuredWidth, h)
                } else {
                    super.onLayout(changed, l, t, r, b)
                }
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                squareCard(
                    icon = Ic.GOOGLE_G,
                    title = "Google で\nログイン",
                    sub = if (isAddAccount) "別アカウント追加" else "アプリ内ブラウザ",
                    accent = false,
                ) {
                    onDismiss?.invoke()
                    if (isAddAccount) addGoogleAccount(act, done) else googleLogin(act, done)
                },
                lp(0, WRAP, 1f, r = dp(10)),
            )
            addView(
                squareCard(
                    icon = Ic.OPEN_IN_NEW,
                    title = "外部ブラウザで\nログイン",
                    sub = "端末のアカウント",
                    accent = true,
                ) {
                    onDismiss?.invoke()
                    externalBrowserLogin(act, done)
                },
                lp(0, WRAP, 1f),
            )
        }

        return act.vbox {
            addView(topSquares, lp(MATCH, WRAP, b = dp(12)))
            addView(listRow(Ic.QR_CODE, "QR・コードでログイン", "別端末のカメラ・コード入力") {
                onDismiss?.invoke()
                tvLogin(act, done)
            }, lp(MATCH, WRAP, b = dp(8)))
            addView(listRow(Ic.WIFI, "PC から設定", "同じ Wi-Fi の PC から送信") {
                onDismiss?.invoke()
                pcSetup(act) { g, d ->
                    g?.let(done)
                    d?.onSuccess { onDiscord?.invoke(it) }
                }
            }, lp(MATCH, WRAP, b = dp(8)))
            addView(listRow(Ic.PASTE, "Cookie を貼り付け", "クリップボードから読み込み") {
                onDismiss?.invoke()
                pasteCookie(act, done)
            }, lp(MATCH, WRAP))
        }
    }

    private fun clipboard(ctx: Context): String {
        @Suppress("DEPRECATION")
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return try { cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: "" } catch (_: Throwable) { "" }
    }

    private fun copyToClipboard(ctx: Context, label: String, value: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, value))
        } catch (_: Throwable) { }
    }

    private fun openExternalBrowser(ctx: Context, url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= 18) {
                val extras = Bundle()
                Api18CustomTabs.attachSession(extras)
                extras.putInt("android.support.customtabs.extra.TOOLBAR_COLOR", Theme.scheme.surface)
                extras.putInt("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
                intent.putExtras(extras)
            }
            val pm = ctx.packageManager
            val defPkg = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName.orEmpty()
            val hasSpecificDefault = defPkg.isNotEmpty() &&
                defPkg != "android" &&
                defPkg != "com.android.browser" &&
                !defPkg.contains("resolver", ignoreCase = true)
            if (!hasSpecificDefault) {
                val chromeCheck = Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.chrome")
                if (pm.resolveActivity(chromeCheck, 0) != null) {
                    intent.setPackage("com.android.chrome")
                }
            }
            ctx.startActivity(intent)
            true
        } catch (_: Throwable) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun isActivityAlive(act: Activity): Boolean {
        if (act.isFinishing) return false
        if (Build.VERSION.SDK_INT >= 17 && Api17Activity.isDestroyed(act)) return false
        return true
    }

    private fun bringActivityToFront(act: Activity) {
        if (!isActivityAlive(act)) return
        try {
            val bring = Intent(act, act::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            act.startActivity(bring)
        } catch (_: Throwable) { }
    }

    /**
     * External browser / Chrome Custom Tab login using the device's already-signed-in GMS Google Account.
     * Auto-copies the activation code, opens Google's device page in the external browser, and finishes
     * automatically in the background as soon as the user approves.
     */
    fun externalBrowserLogin(act: Activity, done: (Result<String>) -> Unit) {
        val s = Theme.scheme
        var cancelled = false
        var activeCode: TvAuth.DeviceCode? = null
        var intervalSec = 5
        var dlg: M3Dialog? = null

        val codeTv = act.text("コード発行中…", Type.TitleLargeE, s.onPrimaryContainer, 1) {
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setPadding(dp(16), dp(12), dp(16), dp(12))
            bgd = shape(s.primaryContainer, Shape.L)
        }
        val statusTv = act.text("ブラウザを開く準備をしています…", Type.BodySmall, s.onSurfaceVariant) {
            gravity = Gravity.CENTER
        }
        val openBtn = M3Button(act, "ブラウザを開く", BtnStyle.FILLED, BtnSize.S, Ic.OPEN_IN_NEW).apply { isEnabled = false }
        val copyBtn = M3Button(act, "コピー", BtnStyle.TONAL, BtnSize.S).apply { isEnabled = false }

        openBtn.setOnClickListener {
            val dc = activeCode ?: return@setOnClickListener
            copyToClipboard(act, "Soniva Code", dc.userCode)
            openExternalBrowser(act, TvAuth.buildActivationUrl(dc.verificationUrl, dc.userCode))
        }
        copyBtn.setOnClickListener {
            val uc = activeCode?.userCode ?: return@setOnClickListener
            copyToClipboard(act, "Soniva Code", uc)
            statusTv.text = "コードをコピーしました — ブラウザで貼り付けて許可してください"
        }

        val body = act.vbox(Gravity.CENTER_HORIZONTAL) {
            addView(act.text("外部ブラウザで端末の Google アカウントを選択して許可すると、自動的にログインが完了します。コード入力を求められた場合はそのまま貼り付けできます。", Type.BodySmall, s.onSurfaceVariant))
            addView(codeTv, lp(t = dp(12), b = dp(10)))
            addView(act.hbox(Gravity.CENTER) {
                addView(openBtn, lp(WRAP, WRAP, r = dp(8)))
                addView(copyBtn, lp(WRAP, WRAP))
            }, lp(b = dp(12)))
            addView(LoadingIndicator(act, 30), lp(dp(30), dp(30), gravity = Gravity.CENTER_HORIZONTAL))
            addView(statusTv, lp(t = dp(6)))
        }

        val pollTask = object : Runnable {
            override fun run() {
                val dc = activeCode ?: return
                if (cancelled || !isActivityAlive(act)) return
                App.bg({ TvAuth.pollToken(dc.deviceCode) }) { r ->
                    if (cancelled || !isActivityAlive(act)) return@bg
                    r.onSuccess { res ->
                        when (res) {
                            is TvAuth.PollResult.Pending -> App.main.postDelayed(this, intervalSec * 1000L)
                            is TvAuth.PollResult.SlowDown -> { intervalSec += 3; App.main.postDelayed(this, intervalSec * 1000L) }
                            is TvAuth.PollResult.Success -> {
                                cancelled = true
                                statusTv.text = "アカウント情報を取得中…"
                                try { dlg?.dismiss() } catch (_: Throwable) { }
                                bringActivityToFront(act)
                                completeOAuthLogin(act, res.accessToken, res.refreshToken, res.expiresInSec) { acc ->
                                    if (!isActivityAlive(act)) return@completeOAuthLogin
                                    done(acc)
                                }
                            }
                            is TvAuth.PollResult.Failed -> {
                                cancelled = true
                                try { dlg?.dismiss() } catch (_: Throwable) { }
                                bringActivityToFront(act)
                                done(Result.failure(RuntimeException(res.reason)))
                            }
                        }
                    }
                    r.onFailure {
                        App.main.postDelayed(this, intervalSec * 1000L)
                    }
                }
            }
        }

        dlg = M3Dialog(act).icon(Ic.OPEN_IN_NEW).title("外部ブラウザでログイン").view(body)
            .button("キャンセル") {
                cancelled = true
                App.main.removeCallbacks(pollTask)
                it.dismiss()
                done(Result.failure(CancelledException()))
            }
            .onDismiss {
                cancelled = true
                App.main.removeCallbacks(pollTask)
            }
            .show()

        App.bg({ TvAuth.requestDeviceCode() }) { r ->
            if (cancelled || !isActivityAlive(act)) return@bg
            r.onSuccess { dc ->
                activeCode = dc
                intervalSec = dc.intervalSec
                codeTv.text = dc.userCode
                openBtn.isEnabled = true
                copyBtn.isEnabled = true
                copyToClipboard(act, "Soniva Code", dc.userCode)
                val actUrl = TvAuth.buildActivationUrl(dc.verificationUrl, dc.userCode)
                val launched = openExternalBrowser(act, actUrl)
                statusTv.text = if (launched) {
                    "コードをコピーしました — ブラウザでの承認を待っています…"
                } else {
                    "外部ブラウザを開けませんでした。別端末で google.com/device を開きコードを入力してください。"
                }
                App.main.postDelayed(pollTask, intervalSec * 1000L)
            }
            r.onFailure { e ->
                codeTv.text = "取得エラー"
                statusTv.text = e.message ?: "コードを取得できませんでした"
            }
        }
    }

    fun pasteCookie(ctx: Context, done: (Result<String>) -> Unit) {
        val input = M3Dialog.input(ctx, "SAPISID=…; __Secure-3PSID=…; …")
        val clip = clipboard(ctx)
        if (clip.contains("SAPISID")) input.setText(clip)
        M3Dialog(ctx).icon(Ic.PASTE).title("Cookie を貼り付け")
            .message("PC のブラウザで music.youtube.com にログインし、開発者ツールのネットワークタブからリクエストヘッダーの cookie の値をコピーして貼り付けてください。")
            .view(input)
            .button("キャンセル") { it.dismiss() }
            .button("適用", true) { d -> d.dismiss(); completeCookieLogin(ctx, input.text.toString(), done) }
            .show()
    }

    fun pasteToken(ctx: Context, done: (Result<String>) -> Unit) {
        val input = M3Dialog.input(ctx, "Discord トークン", false)
        val clip = clipboard(ctx).trim()
        if (clip.length in 50..120 && !clip.contains(" ")) input.setText(clip)
        M3Dialog(ctx).icon(Ic.DISCORD).title("トークンを貼り付け")
            .message("トークンはパスワードと同等の情報です。信頼できる端末でのみ入力してください。")
            .view(input)
            .button("キャンセル") { it.dismiss() }
            .button("適用", true) { d -> d.dismiss(); Accounts.applyDiscordToken(input.text.toString(), done) }
            .show()
    }

    fun pasteSoundCloudToken(ctx: Context, done: (Result<String>) -> Unit) {
        val input = M3Dialog.input(ctx, "2-xxxxxx-xxxxxxxx-xxxxxxxxxxxxxx", false)
        val clip = clipboard(ctx).trim()
        if (clip.length in 20..120 && !clip.contains(" ")) input.setText(clip)
        M3Dialog(ctx).icon(Ic.PASTE).title("SoundCloud トークンを貼り付け")
            .message("PC ブラウザで soundcloud.com にログインし、Cookie の oauth_token の値を貼り付けてください。")
            .view(input)
            .button("キャンセル") { it.dismiss() }
            .button("適用", true) { d -> d.dismiss(); Accounts.applySoundCloudToken(input.text.toString(), done) }
            .show()
    }

    /** In-app QR + YouTube TV OAuth 2.0 Device Code flow (no browser/WebView required on this device). */
    fun tvLogin(ctx: Context, done: (Result<String>) -> Unit) {
        val s = Theme.scheme
        var cancelled = false
        var activeCode: TvAuth.DeviceCode? = null
        var intervalSec = 5
        var dlg: M3Dialog? = null

        val qrView = QrCodeView(ctx, 160).apply { visibility = View.GONE }
        val codeTv = ctx.text("取得中…", Type.TitleLargeE, s.onPrimaryContainer, 1) {
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setPadding(dp(14), dp(10), dp(14), dp(10))
            bgd = shape(s.primaryContainer, Shape.L)
        }
        val urlTv = ctx.text("https://www.google.com/device", Type.LabelLarge, s.primary, 1) { gravity = Gravity.CENTER }
        val statusTv = ctx.text("コードを取得しています…", Type.BodySmall, s.onSurfaceVariant) { gravity = Gravity.CENTER }
        val copyBtn = M3Button(ctx, "コピー", BtnStyle.TONAL, BtnSize.S).apply { isEnabled = false }
        val openBtn = M3Button(ctx, "URL を開く", BtnStyle.TONAL, BtnSize.S).apply { isEnabled = false }

        copyBtn.setOnClickListener {
            val uc = activeCode?.userCode ?: return@setOnClickListener
            copyToClipboard(ctx, "Soniva Code", uc)
            statusTv.text = "コードをコピーしました — 承認を待っています…"
        }
        openBtn.setOnClickListener {
            val dc = activeCode
            val u = if (dc != null) TvAuth.buildActivationUrl(dc.verificationUrl, dc.userCode) else "https://www.google.com/device"
            openExternalBrowser(ctx, u)
        }

        val body = ctx.vbox(Gravity.CENTER_HORIZONTAL) {
            addView(ctx.text("スマホのカメラで QR を読み取るか、下の URL でコードを入力してください。", Type.BodySmall, s.onSurfaceVariant))
            addView(qrView, lp(dp(160), dp(160), t = dp(10), b = dp(6), gravity = Gravity.CENTER_HORIZONTAL))
            addView(urlTv, lp(t = dp(4), b = dp(6)))
            addView(codeTv, lp(t = dp(2), b = dp(10)))
            addView(ctx.hbox(Gravity.CENTER) {
                addView(copyBtn, lp(WRAP, WRAP, r = dp(8)))
                addView(openBtn, lp(WRAP, WRAP))
            }, lp(b = dp(10)))
            addView(LoadingIndicator(ctx, 28), lp(dp(28), dp(28), gravity = Gravity.CENTER_HORIZONTAL))
            addView(statusTv, lp(t = dp(6)))
        }

        val pollTask = object : Runnable {
            override fun run() {
                val dc = activeCode ?: return
                if (cancelled) return
                App.bg({ TvAuth.pollToken(dc.deviceCode) }) { r ->
                    if (cancelled) return@bg
                    r.onSuccess { res ->
                        when (res) {
                            is TvAuth.PollResult.Pending -> App.main.postDelayed(this, intervalSec * 1000L)
                            is TvAuth.PollResult.SlowDown -> { intervalSec += 3; App.main.postDelayed(this, intervalSec * 1000L) }
                            is TvAuth.PollResult.Success -> {
                                cancelled = true
                                statusTv.text = "アカウント情報を取得中…"
                                try { dlg?.dismiss() } catch (_: Throwable) { }
                                completeOAuthLogin(ctx, res.accessToken, res.refreshToken, res.expiresInSec, done)
                            }
                            is TvAuth.PollResult.Failed -> {
                                cancelled = true
                                try { dlg?.dismiss() } catch (_: Throwable) { }
                                done(Result.failure(RuntimeException(res.reason)))
                            }
                        }
                    }
                    r.onFailure {
                        App.main.postDelayed(this, intervalSec * 1000L)
                    }
                }
            }
        }

        dlg = M3Dialog(ctx).icon(Ic.QR_CODE).title("QR・コードでログイン").view(body)
            .button("閉じる") { cancelled = true; App.main.removeCallbacks(pollTask); it.dismiss() }
            .onDismiss { cancelled = true; App.main.removeCallbacks(pollTask) }
            .show()

        App.bg({ TvAuth.requestDeviceCode() }) { r ->
            if (cancelled) return@bg
            r.onSuccess { dc ->
                activeCode = dc
                intervalSec = dc.intervalSec
                urlTv.text = dc.verificationUrl
                codeTv.text = dc.userCode
                qrView.setContent(TvAuth.buildActivationUrl(dc.verificationUrl, dc.userCode))
                qrView.visibility = View.VISIBLE
                copyBtn.isEnabled = true
                openBtn.isEnabled = true
                statusTv.text = "Google での承認を待っています…"
                App.main.postDelayed(pollTask, intervalSec * 1000L)
            }
            r.onFailure { e ->
                codeTv.text = "取得エラー"
                statusTv.text = e.message ?: "コードを取得できませんでした"
            }
        }
    }

    /** Opens the LAN pairing page and waits for the user to submit from a PC. */
    fun pcSetup(ctx: Context, done: (google: Result<String>?, discord: Result<String>?) -> Unit) {
        val s = Theme.scheme
        var dlg: M3Dialog? = null
        var srv: PairServer? = null
        val server = PairServer { cookie, token ->
            srv?.stop()
            dlg?.dismiss()
            var g: Result<String>? = null; var d: Result<String>? = null
            var pending = (if (cookie != null) 1 else 0) + (if (token != null) 1 else 0)
            if (pending == 0) { done(null, null); return@PairServer }
            fun check() { if (--pending == 0) done(g, d) }
            if (cookie != null) completeCookieLogin(ctx, cookie) { g = it; check() }
            if (token != null) Accounts.applyDiscordToken(token) { d = it; check() }
        }
        srv = server
        val url = server.start()
        val body = ctx.vbox(Gravity.CENTER_HORIZONTAL) {
            addView(ctx.text("同じ Wi-Fi に接続した PC のブラウザで次のアドレスを開いてください。", Type.BodyMedium, s.onSurfaceVariant))
            addView(ctx.text(url ?: "ネットワークに接続されていません", Type.TitleLarge, s.onPrimaryContainer) {
                gravity = Gravity.CENTER; setPadding(dp(16), dp(16), dp(16), dp(16))
                bgd = shape(s.primaryContainer, Shape.L)
            }, lp(t = dp(16), b = dp(16)))
            addView(LoadingIndicator(ctx, 40), lp(dp(40), dp(40), gravity = Gravity.CENTER_HORIZONTAL))
            addView(ctx.text("送信を待っています…", Type.LabelLarge, s.onSurfaceVariant) { gravity = Gravity.CENTER }, lp(t = dp(8)))
            if (Build.FINGERPRINT.contains("generic")) addView(ctx.text("エミュレータの場合: adb forward tcp:${server.port} tcp:${server.port} を実行し、PC で http://localhost:${server.port}/ を開いてください。", Type.BodySmall, s.onSurfaceVariant), lp(t = dp(12)))
        }
        dlg = M3Dialog(ctx).icon(Ic.WIFI).title("PC から設定").view(body)
            .button("閉じる") { server.stop(); it.dismiss() }
            .onDismiss { server.stop() }
            .show()
    }
}

@TargetApi(17)
private object Api17Activity {
    fun isDestroyed(act: Activity): Boolean = act.isDestroyed
}

@TargetApi(18)
private object Api18CustomTabs {
    fun attachSession(b: Bundle) {
        b.putBinder("android.support.customtabs.extra.SESSION", null)
    }
}
