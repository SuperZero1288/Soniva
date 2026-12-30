package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.auth.Accounts
import app.soniva.net.Http
import app.soniva.net.TvAuth
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-headless cross-platform Desktop sign-in flows reusing :core [TvAuth] and [Accounts]
 * (zero AWT/Swing/CEF bloat; works under `-Djava.awt.headless=true` on Windows / macOS / Linux).
 */
object DesktopLogin {
    private const val SOUNDCLOUD_SIGNIN_URL = "https://soundcloud.com/signin"

    /** Distinguishes normal user-initiated window close / cancel from genuine login errors. */
    class LoginCancelledException : RuntimeException("ログインをキャンセルしました")

    private val poller = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "soniva-auth-poll").apply { isDaemon = true }
    }

    internal fun buildOpenBrowserCommand(
        url: String,
        osName: String = System.getProperty("os.name", ""),
    ): List<String>? {
        val safe = url.trim()
        if (!safe.startsWith("https://", ignoreCase = true) && !safe.startsWith("http://", ignoreCase = true)) {
            return null
        }
        val os = osName.lowercase()
        return when {
            "mac" in os -> listOf("open", safe)
            // Use Win32 url.dll,FileProtocolHandler instead of explorer.exe: explorer.exe misparses
            // query strings like `?user_code=...` and opens File Explorer instead of the default browser!
            "win" in os -> {
                val sysRoot = System.getenv("SystemRoot")?.takeIf { it.isNotBlank() } ?: "C:\\Windows"
                val rundll = File(sysRoot, "System32\\rundll32.exe").takeIf { it.isFile }?.absolutePath ?: "rundll32.exe"
                listOf(rundll, "url.dll,FileProtocolHandler", safe)
            }
            else -> listOf("xdg-open", safe)
        }
    }

    fun openBrowser(url: String): Boolean {
        val cmd = buildOpenBrowserCommand(url) ?: return false
        return try {
            ProcessBuilder(cmd)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            true
        } catch (_: Throwable) {
            // Linux fallbacks when xdg-open is absent (e.g. minimal Arch / Hyprland setups)
            val os = System.getProperty("os.name", "").lowercase()
            if ("linux" in os) {
                val envBrowser = System.getenv("BROWSER")?.trim()?.takeIf { it.isNotEmpty() }
                val fallbacks = buildList {
                    add(listOf("gio", "open", url.trim()))
                    if (envBrowser != null) add(listOf(envBrowser, url.trim()))
                }
                for (fb in fallbacks) {
                    try {
                        ProcessBuilder(fb)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start()
                        return true
                    } catch (_: Throwable) { }
                }
            }
            false
        }
    }

    fun copyClipboard(text: String) {
        val os = System.getProperty("os.name", "").lowercase()
        val candidates: List<List<String>> = when {
            "win" in os -> listOf(listOf("clip.exe"))
            "mac" in os -> listOf(listOf("pbcopy"))
            else -> listOf(
                listOf("wl-copy"),
                listOf("xclip", "-selection", "clipboard"),
                listOf("xsel", "--clipboard", "--input"),
            )
        }
        for (cmd in candidates) {
            try {
                val p = ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                p.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                val done = p.waitFor(2, TimeUnit.SECONDS)
                if (done && p.exitValue() == 0) return
                // On Wayland/Hyprland, wl-copy may stay alive as the clipboard selection owner; never kill it!
                if (!done && cmd.firstOrNull() == "wl-copy") return
                if (!done) p.destroyForcibly()
            } catch (_: Throwable) { }
        }
    }

    internal fun findChromiumBrowser(osName: String = System.getProperty("os.name", "")): String? {
        val os = osName.lowercase()
        if ("win" in os) {
            val pf = System.getenv("ProgramFiles").orEmpty()
            val pf86 = System.getenv("ProgramFiles(x86)").orEmpty()
            val local = System.getenv("LOCALAPPDATA").orEmpty()
            val candidates = listOf(
                "$pf86\\Microsoft\\Edge\\Application\\msedge.exe",
                "$pf\\Microsoft\\Edge\\Application\\msedge.exe",
                "$pf\\Google\\Chrome\\Application\\chrome.exe",
                "$pf86\\Google\\Chrome\\Application\\chrome.exe",
                "$local\\Google\\Chrome\\Application\\chrome.exe",
                "$pf\\BraveSoftware\\Brave-Browser\\Application\\brave.exe",
                "$local\\BraveSoftware\\Brave-Browser\\Application\\brave.exe",
                "$local\\Vivaldi\\Application\\vivaldi.exe",
            )
            for (p in candidates) {
                if (p.isNotBlank() && File(p).isFile) return p
            }
            for (exe in listOf("msedge.exe", "chrome.exe", "brave.exe")) {
                findOnPath(exe)?.let { return it }
            }
            return null
        }
        if ("mac" in os) {
            val home = System.getProperty("user.home", "")
            val appRel = listOf(
                "Google Chrome.app/Contents/MacOS/Google Chrome",
                "Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
                "Brave Browser.app/Contents/MacOS/Brave Browser",
                "Chromium.app/Contents/MacOS/Chromium",
                "Vivaldi.app/Contents/MacOS/Vivaldi",
                "Arc.app/Contents/MacOS/Arc",
                "Opera.app/Contents/MacOS/Opera",
            )
            for (base in listOf("/Applications", "$home/Applications")) {
                for (rel in appRel) {
                    val f = File("$base/$rel")
                    if (f.isFile && f.canExecute()) return f.absolutePath
                }
            }
            return null
        }
        val home = System.getProperty("user.home", "")
        for (bin in listOf(
            "chromium",
            "chromium-browser",
            "google-chrome",
            "google-chrome-stable",
            "brave",
            "brave-browser",
            "microsoft-edge",
            "microsoft-edge-stable",
            "vivaldi",
            "vivaldi-stable",
            "ungoogled-chromium",
            "thorium-browser",
        )) {
            findOnPath(bin)?.let { return it }
            for (dir in listOf("/usr/bin", "/usr/local/bin", "/snap/bin")) {
                val f = File("$dir/$bin")
                if (f.isFile && f.canExecute()) return f.absolutePath
            }
        }
        for (flatpakId in listOf(
            "org.chromium.Chromium",
            "com.google.Chrome",
            "com.brave.Browser",
            "com.microsoft.Edge",
            "com.vivaldi.Vivaldi",
        )) {
            for (dir in listOf("/var/lib/flatpak/exports/bin", "$home/.local/share/flatpak/exports/bin")) {
                val f = File("$dir/$flatpakId")
                if (f.isFile && f.canExecute()) return f.absolutePath
            }
        }
        return null
    }

    private fun findOnPath(exe: String): String? {
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val f = File(dir, exe)
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
        return null
    }

    internal fun buildChromiumLoginCommand(
        browserPath: String,
        url: String,
        userDataDir: File,
        debugPort: Int,
        osName: String = System.getProperty("os.name", ""),
        waylandDisplay: String? = System.getenv("WAYLAND_DISPLAY"),
    ): List<String> = buildList {
        val os = osName.lowercase()
        add(browserPath)
        add("--app=$url")
        add("--window-size=480,720")
        add("--user-data-dir=${userDataDir.absolutePath}")
        add("--remote-debugging-address=127.0.0.1")
        add("--remote-debugging-port=$debugPort")
        add("--remote-allow-origins=*")
        add("--no-first-run")
        add("--no-default-browser-check")
        add("--disable-extensions")
        add("--disable-sync")
        when {
            "mac" in os -> add("--use-mock-keychain")
            "linux" in os -> {
                add("--password-store=basic")
                if (!waylandDisplay.isNullOrBlank()) add("--ozone-platform-hint=auto")
            }
        }
    }

    internal fun extractSoundCloudOAuthTokenFromCdpJson(rawJson: String): String? {
        val root = try { JSONObject(rawJson) } catch (_: Throwable) { return null }
        val cookies = root.optJSONObject("result")?.optJSONArray("cookies") ?: return null
        for (i in 0 until cookies.length()) {
            val c = cookies.optJSONObject(i) ?: continue
            val name = c.optString("name", "")
            val domain = c.optString("domain", "").lowercase()
            val value = c.optString("value", "").trim().trim('"')
            if (name == "oauth_token" && "soundcloud.com" in domain && value.length >= 16) {
                return value
            }
        }
        return null
    }

    private fun probeCdpSoundCloudToken(port: Int): String? {
        val wsUrl = fetchCdpWebSocketUrl(port) ?: return null
        val latch = CountDownLatch(1)
        val tokenRef = AtomicReference<String?>(null)
        val req = Request.Builder().url(wsUrl).build()
        val ws = Http.client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val isBrowser = wsUrl.contains("/devtools/browser/")
                    val payload = if (isBrowser) {
                        """{"id":1,"method":"Storage.getCookies"}"""
                    } else {
                        """{"id":1,"method":"Network.getCookies","params":{"urls":["https://soundcloud.com","https://secure.soundcloud.com"]}}"""
                    }
                    webSocket.send(payload)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val tok = extractSoundCloudOAuthTokenFromCdpJson(text)
                    if (tok != null) tokenRef.set(tok)
                    latch.countDown()
                    try { webSocket.close(1000, "done") } catch (_: Throwable) { }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    latch.countDown()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    latch.countDown()
                }
            },
        )
        try {
            latch.await(2, TimeUnit.SECONDS)
        } finally {
            try { ws.cancel() } catch (_: Throwable) { }
        }
        return tokenRef.get()
    }

    private fun fetchCdpWebSocketUrl(port: Int): String? {
        try {
            val req = Request.Builder().url("http://127.0.0.1:$port/json").build()
            Http.client.newCall(req).execute().use { r ->
                if (r.isSuccessful) {
                    val body = r.body()?.string().orEmpty().trim()
                    if (body.startsWith("[")) {
                        val arr = JSONArray(body)
                        var fallbackPage: String? = null
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            if (obj.optString("type") != "page") continue
                            val ws = obj.optString("webSocketDebuggerUrl", "").trim()
                            if (ws.isEmpty()) continue
                            val pageUrl = obj.optString("url", "").lowercase()
                            if ("soundcloud.com" in pageUrl) return ws
                            if (fallbackPage == null) fallbackPage = ws
                        }
                        if (fallbackPage != null) return fallbackPage
                    }
                }
            }
        } catch (_: Throwable) { }
        return try {
            val req = Request.Builder().url("http://127.0.0.1:$port/json/version").build()
            Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null
                else JSONObject(r.body()?.string().orEmpty()).optString("webSocketDebuggerUrl", "").ifBlank { null }
            }
        } catch (_: Throwable) { null }
    }

    interface CancelHandle {
        fun cancel()
    }

    /** Starts YouTube TV OAuth 2.0 device flow: opens system browser, copies activation code, and commits account on approval. */
    fun startGoogleBrowserLogin(
        onCodeReady: (userCode: String, activationUrl: String) -> Unit,
        onComplete: (Result<String>) -> Unit,
    ): CancelHandle {
        val cancelled = AtomicBoolean(false)
        val task = AtomicReference<ScheduledFuture<*>?>()

        val handle = object : CancelHandle {
            override fun cancel() {
                cancelled.set(true)
                task.getAndSet(null)?.cancel(false)
            }
        }

        SonivaRuntime.bg({ TvAuth.requestDeviceCode() }) { r ->
            if (cancelled.get()) return@bg
            r.onFailure { onComplete(Result.failure(it)) }
            r.onSuccess { dc ->
                val url = TvAuth.buildActivationUrl(dc.verificationUrl, dc.userCode)
                copyClipboard(dc.userCode)
                openBrowser(url)
                onCodeReady(dc.userCode, url)

                var intervalSec = dc.intervalSec.coerceIn(3, 30)
                val deadlineMs = SonivaRuntime.uptimeMs() + (dc.expiresInSec.coerceIn(60, 1800) * 1000L)
                fun scheduleNext() {
                    if (cancelled.get()) return
                    if (SonivaRuntime.uptimeMs() >= deadlineMs) {
                        cancelled.set(true)
                        SonivaRuntime.ui { onComplete(Result.failure(RuntimeException("ログインの有効期限が切れました"))) }
                        return
                    }
                    task.set(poller.schedule({
                        if (cancelled.get()) return@schedule
                        val res = try { TvAuth.pollToken(dc.deviceCode) } catch (_: Throwable) { TvAuth.PollResult.Pending }
                        if (cancelled.get()) return@schedule
                        when (res) {
                            is TvAuth.PollResult.Pending -> scheduleNext()
                            is TvAuth.PollResult.SlowDown -> { intervalSec += 3; scheduleNext() }
                            is TvAuth.PollResult.Success -> {
                                cancelled.set(true)
                                Accounts.applyOAuth(res.accessToken, res.refreshToken, res.expiresInSec) { acc ->
                                    onComplete(acc)
                                }
                            }
                            is TvAuth.PollResult.Failed -> {
                                cancelled.set(true)
                                SonivaRuntime.ui { onComplete(Result.failure(RuntimeException(res.reason))) }
                            }
                        }
                    }, intervalSec.toLong(), TimeUnit.SECONDS))
                }
                scheduleNext()
            }
        }
        return handle
    }

    /**
     * Interactive SoundCloud login window (no token copy-paste!):
     * Launches an isolated standalone `--app=https://soundcloud.com/signin` Chromium window (Edge/Chrome/Brave/Chromium),
     * reads the user's `oauth_token` cookie over loopback CDP the instant sign-in completes, validates via `:core`,
     * and cleans up the window & temporary profile automatically.
     */
    fun startSoundCloudBrowserLogin(
        onStatus: (String) -> Unit,
        onComplete: (Result<String>) -> Unit,
    ): CancelHandle {
        val cancelled = AtomicBoolean(false)
        val verifying = AtomicBoolean(false)
        val task = AtomicReference<ScheduledFuture<*>?>()
        val procRef = AtomicReference<Process?>(null)
        val profileDir = File(SonivaRuntime.cacheDir, "sc-login-${UUID.randomUUID().toString().take(8)}")

        fun cleanup() {
            task.getAndSet(null)?.cancel(false)
            procRef.getAndSet(null)?.let { p ->
                try { p.destroy() } catch (_: Throwable) { }
                try {
                    if (!p.waitFor(400, TimeUnit.MILLISECONDS)) p.destroyForcibly()
                } catch (_: Throwable) {
                    try { p.destroyForcibly() } catch (_: Throwable) { }
                }
            }
            SonivaRuntime.io.execute {
                try { Thread.sleep(300L) } catch (_: Throwable) { }
                try { profileDir.deleteRecursively() } catch (_: Throwable) { }
            }
        }

        val handle = object : CancelHandle {
            override fun cancel() {
                if (cancelled.compareAndSet(false, true)) cleanup()
            }
        }

        SonivaRuntime.io.execute {
            if (cancelled.get()) return@execute
            val browser = findChromiumBrowser()
            if (browser == null) {
                cancelled.set(true)
                SonivaRuntime.ui {
                    onComplete(Result.failure(RuntimeException("SoundCloud ログイン用のブラウザ（Edge / Chrome / Chromium / Brave）が見つかりませんでした")))
                }
                return@execute
            }

            val port = try {
                ServerSocket(0).use { it.localPort }
            } catch (t: Throwable) {
                cancelled.set(true)
                SonivaRuntime.ui { onComplete(Result.failure(RuntimeException("ログイン用ポートを確保できませんでした: ${t.message}"))) }
                return@execute
            }

            try {
                profileDir.mkdirs()
                val cmd = buildChromiumLoginCommand(browser, SOUNDCLOUD_SIGNIN_URL, profileDir, port)
                val proc = ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                procRef.set(proc)
                SonivaRuntime.ui { onStatus("開いたログインウィンドウで SoundCloud にサインインしてください…") }

                val startedMs = SonivaRuntime.uptimeMs()
                val deadlineMs = startedMs + 10L * 60L * 1000L
                val triedTokens = HashSet<String>()
                var sawCdp = false

                fun schedulePoll() {
                    if (cancelled.get()) return
                    if (SonivaRuntime.uptimeMs() >= deadlineMs) {
                        if (cancelled.compareAndSet(false, true)) {
                            cleanup()
                            SonivaRuntime.ui { onComplete(Result.failure(RuntimeException("ログインがタイムアウトしました"))) }
                        }
                        return
                    }
                    task.set(poller.schedule({
                        if (cancelled.get()) return@schedule
                        val p = procRef.get()
                        val cdpAlive = fetchCdpWebSocketUrl(port) != null
                        if (cdpAlive) sawCdp = true
                        val elapsed = SonivaRuntime.uptimeMs() - startedMs
                        // Handle Linux wrapper scripts that fork Chromium and exit early: only treat as closed
                        // when BOTH the launcher exited AND CDP is unreachable (after 2.5s startup grace or prior CDP).
                        if ((p == null || !p.isAlive) && !cdpAlive && (sawCdp || elapsed >= 2500L)) {
                            if (cancelled.compareAndSet(false, true)) {
                                cleanup()
                                SonivaRuntime.ui { onComplete(Result.failure(LoginCancelledException())) }
                            }
                            return@schedule
                        }
                        if (verifying.get()) {
                            schedulePoll()
                            return@schedule
                        }
                        val tok = if (cdpAlive) try { probeCdpSoundCloudToken(port) } catch (_: Throwable) { null } else null
                        if (tok != null && triedTokens.add(tok)) {
                            verifying.set(true)
                            SonivaRuntime.ui { onStatus("SoundCloud アカウントを確認しています…") }
                            Accounts.applySoundCloudToken(tok) { r ->
                                verifying.set(false)
                                if (cancelled.get()) return@applySoundCloudToken
                                r.onSuccess { name ->
                                    if (cancelled.compareAndSet(false, true)) {
                                        cleanup()
                                        onComplete(Result.success(name))
                                    }
                                }
                                r.onFailure {
                                    // Keep polling in case SoundCloud hadn't finalized the session token yet
                                    SonivaRuntime.ui { onStatus("サインイン完了を待機しています…") }
                                    schedulePoll()
                                }
                            }
                        } else {
                            schedulePoll()
                        }
                    }, 850L, TimeUnit.MILLISECONDS))
                }
                schedulePoll()
            } catch (t: Throwable) {
                if (cancelled.compareAndSet(false, true)) {
                    cleanup()
                    SonivaRuntime.ui { onComplete(Result.failure(RuntimeException("ログインウィンドウを起動できませんでした: ${t.message}"))) }
                }
            }
        }
        return handle
    }
}
