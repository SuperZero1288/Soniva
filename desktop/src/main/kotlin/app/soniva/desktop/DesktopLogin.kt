package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.auth.Accounts
import app.soniva.net.TvAuth
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-headless cross-platform Desktop sign-in flows reusing :core [TvAuth] and [Accounts]
 * (zero AWT/Swing/WebView dependencies; works under `-Djava.awt.headless=true` on Win / macOS / Linux).
 */
object DesktopLogin {
    private val poller = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "soniva-auth-poll").apply { isDaemon = true }
    }

    fun openBrowser(url: String): Boolean {
        val os = System.getProperty("os.name", "").lowercase()
        val cmd = when {
            "mac" in os -> listOf("open", url)
            "win" in os -> listOf("explorer.exe", url)
            else -> listOf("xdg-open", url)
        }
        return try {
            ProcessBuilder(cmd)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            true
        } catch (_: Throwable) { false }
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
                if (p.waitFor(2, TimeUnit.SECONDS) && p.exitValue() == 0) return
                p.destroyForcibly()
            } catch (_: Throwable) { }
        }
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
}
