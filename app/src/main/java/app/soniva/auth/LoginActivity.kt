package app.soniva.auth

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import app.soniva.App
import app.soniva.discord.DiscordRpc
import app.soniva.ui.IconBtn
import app.soniva.ui.IconStyle
import app.soniva.ui.Ic
import app.soniva.ui.Insets
import app.soniva.ui.LoadingIndicator
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.dp
import app.soniva.ui.fadeVisible
import app.soniva.ui.type

/** WebView sign-in for Google (YouTube Music cookies) and Discord (direct login). */
class LoginActivity : Activity() {
    private lateinit var web: WebView
    private var mode = "google"
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.init(this)
        mode = intent.getStringExtra("mode") ?: "google"
        val isDiscord = mode == "discord"
        val isSc = mode == "soundcloud"
        val s = Theme.scheme
        Insets.setup(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(s.surface) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(4), dp(16), dp(4)) }
        val close = IconBtn(this, Ic.CLOSE, IconStyle.STANDARD, 48)
        close.setOnClickListener { finish() }
        bar.addView(close)
        bar.addView(TextView(this).apply {
            text = when { isDiscord -> "Discord でログイン"; isSc -> "SoundCloud でログイン"; else -> "Google でログイン" }
            type(Type.TitleLarge, s.onSurface); setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val loader = LoadingIndicator(this, 36)
        bar.addView(loader)
        root.addView(bar)
        if (!isDiscord && !isSc) {
            val helper = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(s.surfaceContainer)
                setPadding(dp(16), dp(8), dp(12), dp(8))
                addView(TextView(this@LoginActivity).apply {
                    text = "「次へ」から進めない場合"
                    type(Type.BodySmall, s.onSurfaceVariant)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(app.soniva.ui.M3Button(this@LoginActivity, "外部ブラウザへ切替", app.soniva.ui.BtnStyle.TONAL, app.soniva.ui.BtnSize.XS, Ic.OPEN_IN_NEW).apply {
                    setOnClickListener {
                        done = true
                        setResult(RESULT_OK, Intent().putExtra("switch_external", true))
                        finish()
                    }
                })
            }
            root.addView(helper)
        } else if (Build.VERSION.SDK_INT < 21) {
            root.addView(TextView(this).apply {
                text = when {
                    isDiscord -> "古い WebView では Discord のログイン画面が表示できない場合があります。その場合は「PC から設定」または「トークンを貼り付け」をお使いください。"
                    else -> "古い WebView では SoundCloud のログイン画面が表示できない場合があります。その場合は戻って「OAuth トークンを貼り付け」をお使いください。"
                }
                type(Type.BodySmall, s.onTertiaryContainer); setBackgroundColor(s.tertiaryContainer); setPadding(dp(16), dp(10), dp(16), dp(10))
            })
        }
        web = WebView(this)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        Insets.applyPadding(root, top = true, bottom = true)

        val ws = web.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        @Suppress("DEPRECATION")
        ws.databaseEnabled = true
        ws.javaScriptCanOpenWindowsAutomatically = true
        ws.loadWithOverviewMode = true
        ws.useWideViewPort = true
        @Suppress("DEPRECATION")
        ws.saveFormData = false
        ws.userAgentString = ws.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= 21) {
            Api21Web.setupCookies(cm, web, clear = true)
        } else {
            @Suppress("DEPRECATION") cm.removeAllCookie()
        }
        if (isDiscord) {
            try { WebStorage.getInstance().deleteAllData() } catch (_: Throwable) { }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                loader.fadeVisible(newProgress < 100, gone = false)
            }
        }
        web.webViewClient = when {
            Build.VERSION.SDK_INT >= 21 && isDiscord -> Api21Web.discordClient(
                onCandidate = { tok -> verifyAndFinishDiscord(tok) },
                onChannelsReached = { v -> probeDiscordLocalStorage(v) }
            )
            Build.VERSION.SDK_INT >= 21 && isSc -> Api21Web.soundCloudClient(
                onToken = { tok -> finishToken(tok) },
                onCheckCookie = { u -> checkSoundCloud(u) }
            )
            else -> object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) { if (isSc) checkSoundCloud(url) else checkGoogle(url, finished = false) }
                override fun onPageFinished(view: WebView?, url: String?) { if (isSc) checkSoundCloud(url) else checkGoogle(url, finished = true) }
            }
        }
        when {
            isDiscord -> web.loadUrl("https://discord.com/login")
            isSc -> web.loadUrl("https://soundcloud.com/signin")
            else -> {
                val googleBase = if (mode == "google_add") "https://accounts.google.com/AccountChooser?service=youtube" else "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&uilel=3&passive=true"
                web.loadUrl("$googleBase&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26hl%3Dja%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F")
            }
        }
    }

    private fun checkGoogle(url: String?, finished: Boolean) {
        if ((mode != "google" && mode != "google_add") || done || url == null || !url.startsWith("https://music.youtube.com")) return
        val cm = CookieManager.getInstance()
        val musicC = cm.getCookie("https://music.youtube.com").orEmpty()
        val wwwC = cm.getCookie("https://www.youtube.com").orEmpty()
        val merged = app.soniva.net.YTM.mergeCookieStrings(musicC, wwwC)
        val hasCore = merged.contains("SAPISID=") && (merged.contains("__Secure-3PSID=") || merged.contains("SID="))
        // Wait for music.youtube.com page finish so __Secure-1PSIDTS / __Secure-3PSIDTS session cookies are populated
        if (hasCore && (finished || merged.contains("__Secure-3PSIDTS="))) {
            done = true
            setResult(RESULT_OK, Intent().putExtra("cookie", merged))
            finish()
        }
    }

    private val triedTokens = HashSet<String>()

    private fun verifyAndFinishDiscord(raw: String) {
        val tok = raw.trim().trim('"').trim()
        if (done || tok.length < 45 || !tok.contains('.') || tok.startsWith("Bearer ", true) || tok.startsWith("Bot ", true) || tok.startsWith("Basic ", true)) return
        synchronized(triedTokens) { if (!triedTokens.add(tok)) return }
        App.bg({ DiscordRpc.fetchUser(tok) }) { r ->
            if (!done && r.isSuccess) finishDiscord(tok)
        }
    }

    private fun probeDiscordLocalStorage(v: WebView?) {
        if (done || v == null || Build.VERSION.SDK_INT < 19) return
        val js = "(function(){try{var f=document.createElement('iframe');document.body.appendChild(f);var t=f.contentWindow.localStorage.token;f.remove();return t||'';}catch(e){return '';}})()"
        Api19Web.eval(v, js) { res ->
            val cleaned = res?.trim()?.trim('"')?.replace("\\\"", "")?.trim().orEmpty()
            if (cleaned.isNotEmpty()) verifyAndFinishDiscord(cleaned)
        }
    }

    private fun checkSoundCloud(url: String?) {
        if (mode != "soundcloud" || done || url == null || !url.contains("soundcloud.com")) return
        val c = CookieManager.getInstance().getCookie("https://soundcloud.com") ?: return
        val tok = c.split(";").map { it.trim() }.firstOrNull { it.startsWith("oauth_token=") }?.substringAfter("=")?.trim()
        if (!tok.isNullOrEmpty() && tok.length >= 16) finishToken(tok)
    }

    private fun finishToken(token: String) {
        if (done) return
        done = true
        setResult(RESULT_OK, Intent().putExtra("token", token.trim().trim('"')))
        finish()
    }

    private fun finishDiscord(token: String) = finishToken(token)

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }

    override fun onDestroy() {
        done = true
        try { (web.parent as? ViewGroup)?.removeView(web); web.destroy() } catch (_: Throwable) { }
        super.onDestroy()
    }
}

@TargetApi(19)
private object Api19Web {
    fun eval(web: WebView, js: String, cb: (String?) -> Unit) {
        web.evaluateJavascript(js) { cb(it) }
    }
}

@TargetApi(21)
private object Api21Web {
    fun setupCookies(cm: CookieManager, web: WebView, clear: Boolean) {
        cm.setAcceptThirdPartyCookies(web, true)
        if (clear) cm.removeAllCookies(null)
    }

    fun discordClient(onCandidate: (String) -> Unit, onChannelsReached: (WebView?) -> Unit): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val uri = request?.url ?: return null
            val path = uri.path ?: ""
            if (uri.host?.endsWith("discord.com") == true && path.startsWith("/api/") && !path.contains("/auth/")) {
                val auth = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Authorization", true) }?.value
                if (!auth.isNullOrEmpty() && auth.length >= 45 && auth.contains('.') && !auth.startsWith("Bearer", true) && !auth.startsWith("Bot", true)) {
                    App.main.post { onCandidate(auth) }
                }
            }
            return null
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (url != null && (url.contains("discord.com/channels/") || url.contains("discord.com/app"))) {
                App.main.postDelayed({ onChannelsReached(view) }, 800L)
            }
        }
    }

    fun soundCloudClient(onToken: (String) -> Unit, onCheckCookie: (String?) -> Unit): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val uri = request?.url ?: return null
            if (uri.host?.endsWith("soundcloud.com") == true) {
                val auth = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Authorization", true) }?.value
                if (!auth.isNullOrEmpty() && auth.startsWith("OAuth ", true)) {
                    val tok = auth.substring(6).trim()
                    if (tok.length >= 16) App.main.post { onToken(tok) }
                }
            }
            return null
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            onCheckCookie(url)
        }
    }
}
