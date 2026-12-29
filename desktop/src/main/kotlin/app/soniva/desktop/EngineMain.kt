package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.player.Player
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import kotlin.system.exitProcess

/**
 * Pure headless JVM entry point for the Rust `iced` (`wgpu`) frontend:
 *  - Zero Compose / Skiko / AWT / Swing classes loaded (runs cleanly with `-Djava.awt.headless=true` on
 *    Arch Linux + Hyprland + NVIDIA, Windows, and macOS).
 *  - Emits `SONIVA_ENGINE_READY {"port":<P>,"token":"<T>"}` to stdout as soon as the loopback HTTP/SSE
 *    IPC server is live so the native Rust UI connects within milliseconds while Player restores in background.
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

    DesktopBootstrap.init(headless = true, asyncServices = false)
    val done = CountDownLatch(1)
    val server = DesktopEngineServer(requestedPort = requestedPort, token = token)
    server.start(onShutdownRequested = {
        done.countDown()
    })

    // Signal readiness to parent Rust UI process immediately (single-line JSON handshake on stdout)
    val ready = JSONObject()
        .put("port", server.port)
        .put("token", server.token)
        .put("version", DesktopEngineServer.ENGINE_VERSION)
    println("SONIVA_ENGINE_READY $ready")
    System.out.flush()

    // Restore last queue & sync likes off the startup critical path
    SonivaRuntime.io.execute {
        try {
            Player.restore()
            if (Prefs.loggedIn) Player.syncLikedIds()
        } catch (_: Throwable) { }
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
    if (Prefs.stopOnTaskKill) {
        try { Player.stop() } catch (_: Throwable) { }
    }
    try { DesktopDiscordIpc.disconnect() } catch (_: Throwable) { }
    try { DesktopMasterMixer.shared.shutdown() } catch (_: Throwable) { }
    try { DesktopBootstrap.flushPrefs() } catch (_: Throwable) { }
    // Terminate immediately so non-daemon OkHttp / IO pool threads never keep java.exe alive after UI exit
    exitProcess(0)
}
