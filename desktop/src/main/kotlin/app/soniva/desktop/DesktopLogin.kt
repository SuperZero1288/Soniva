package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.auth.Accounts
import app.soniva.net.TvAuth
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Cross-platform Desktop sign-in flows reusing :core [TvAuth] and [Accounts] (zero embedded WebView needed).
 * Opens the OS default browser on Windows / macOS / Linux and polls device activation cleanly.
 */
object DesktopLogin {
    private val poller = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "soniva-auth-poll").apply { isDaemon = true }
    }

    fun openBrowser(url: String): Boolean {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                return true
            }
        } catch (_: Throwable) { }
        val os = System.getProperty("os.name", "").lowercase()
        val cmd = when {
            "mac" in os -> listOf("open", url)
            "win" in os -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
            else -> listOf("xdg-open", url)
        }
        return try {
            ProcessBuilder(cmd).start()
            true
        } catch (_: Throwable) { false }
    }

    fun copyClipboard(text: String) {
        try {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        } catch (_: Throwable) { }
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
                fun scheduleNext() {
                    if (cancelled.get()) return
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
