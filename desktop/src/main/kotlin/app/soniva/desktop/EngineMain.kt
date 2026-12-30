package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.player.Player
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import kotlin.system.exitProcess

/**
 * Pure headless JVM entry point for the native GPU Flutter Desktop UI:
 *  - Zero Compose / Skiko / AWT / Swing classes loaded (runs cleanly with `-Djava.awt.headless=true` on
 *    Windows, macOS, and Arch Linux + Hyprland + NVIDIA).
 *  - Emits `SONIVA_ENGINE_READY {"port":<P>,"token":"<T>"}` to stdout immediately once the loopback HTTP/SSE
 *    IPC server is live while services & playback queue restore asynchronously off the critical path.
 */
fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")

    var requestedPort = 0
    var token = DesktopEngineServer.generateToken()
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--port" -> if (i + 1 < args.size) { requestedPort = args[++i].toIntOrNull() ?: 0 }
            "--token" -> if (i + 1 < args.size) { token = args[++i] }
            "--check" -> {
                DesktopBootstrap.init(headless = true)
                println("Soniva Headless Engine OK (${DesktopEngineServer.ENGINE_VERSION})")
                return
            }
        }
        i++
    }

    // Bind HTTP server ASAP (init heavy stores asynchronously off the cold-start critical path!)
    DesktopBootstrap.init(headless = true, asyncServices = true)
    val done = CountDownLatch(1)
    val server = DesktopEngineServer(requestedPort = requestedPort, token = token)
    server.start(onShutdownRequested = {
        done.countDown()
    })

    // Signal readiness to parent Flutter UI process immediately (single-line JSON handshake on stdout)
    val ready = JSONObject()
        .put("port", server.port)
        .put("token", server.token)
        .put("version", DesktopEngineServer.ENGINE_VERSION)
    println("SONIVA_ENGINE_READY $ready")
    System.out.flush()

    // Warm up remaining stores, visitorData, last queue & likes safely off the startup path
    SonivaRuntime.io.execute {
        DesktopBootstrap.awaitServicesReady(5000L)
        try { app.soniva.net.YTM.warmup() } catch (_: Throwable) { }
        try { DesktopLocalLibrary.hydratePathIndexAsync() } catch (_: Throwable) { }
        SonivaRuntime.ui {
            try {
                Player.restore()
                if (Prefs.loggedIn || Prefs.scLoggedIn) Player.syncLikedIds()
            } catch (_: Throwable) { }
        }
    }

    // Monitor parent stdin EOF so headless engine exits automatically if the UI process closes or crashes
    val stdinWatcher = Thread({
        try {
            while (System.`in`.read() != -1) { /* wait for EOF */ }
        } catch (_: Throwable) { }
        done.countDown()
    }, "soniva-parent-watch").apply { isDaemon = true }
    stdinWatcher.start()

    done.await()
    server.stop()
    DesktopBootstrap.shutdownOnce()
    // Terminate immediately so non-daemon OkHttp / IO pool threads never keep java.exe alive after UI exit
    exitProcess(0)
}
