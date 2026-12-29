package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.desktop.ui.DesktopMaterialThemeState
import app.soniva.desktop.ui.SONIVA_DESKTOP_VERSION
import app.soniva.desktop.ui.SonivaBrandIcon
import app.soniva.desktop.ui.SonivaFonts
import app.soniva.desktop.ui.SonivaIconCache
import app.soniva.desktop.ui.launchSonivaDesktopApp
import app.soniva.ui.Ic
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main(args: Array<String>) {
    if ("--dump-cds" in args) {
        // Warm core + Compose + Skia vector/font classes for AppCDS archive generation during packaging
        DesktopBootstrap.init(headless = true)
        DesktopMaterialThemeState.syncFromPrefs()
        DesktopMaterialThemeState.currentCoreScheme()
        SonivaBrandIcon.vector
        SonivaFonts.typography
        listOf(Ic.PLAY, Ic.PAUSE, Ic.HOME, Ic.SEARCH, Ic.LIBRARY, Ic.SETTINGS).forEach { SonivaIconCache.vectorFor(it) }
        return
    }
    if ("--check" in args) {
        DesktopBootstrap.init(headless = true)
        println("Soniva Desktop OK ($SONIVA_DESKTOP_VERSION)")
        println("  OS      : ${SonivaRuntime.platform.deviceInfo}")
        println("  Files   : ${SonivaRuntime.filesDir.absolutePath}")
        println("  Cache   : ${SonivaRuntime.cacheDir.absolutePath}")
        val ff = FfmpegLocator.find()
        val wmf = if (ff == null) WinMediaFoundationLocator.find() else null
        println("  Decoder : ${ff ?: if (wmf != null) "Windows Media Foundation ($wmf)" else "WAV/AIFF built-in only"}")
        println("  Outputs : ${DesktopAudioOutputs.listOutputNames().size} mixer(s)")
        return
    }
    val playIdx = args.indexOf("--play")
    if (playIdx >= 0 && playIdx + 1 < args.size) {
        DesktopBootstrap.init(headless = true)
        val file = File(args[playIdx + 1])
        require(file.isFile) { "Audio file not found: ${file.absolutePath}" }
        val done = CountDownLatch(1)
        val deck = JvmPcmDseeDeck()
        deck.setOnPreparedListener { it.start() }
        deck.setOnCompletionListener { done.countDown() }
        deck.setOnErrorListener { _, w, e -> System.err.println("Playback error $w/$e"); done.countDown(); true }
        deck.setDataSourceFile(file)
        deck.prepareAsync()
        done.await(10, TimeUnit.MINUTES)
        deck.release()
        return
    }

    // Unlock native high-refresh-rate (100/120/144/165/240 Hz) Skiko hardware presentation with zero artificial 60fps cap
    if (System.getProperty("skiko.vsync.enabled") == null) System.setProperty("skiko.vsync.enabled", "true")
    if (System.getProperty("skiko.vsync.logging.enabled") == null) System.setProperty("skiko.vsync.logging.enabled", "false")

    // Fast non-blocking startup: open Compose window immediately while TLS/stores warm up in background!
    DesktopBootstrap.init(
        headless = false,
        asyncServices = true,
        onMonochromeChanged = { active -> DesktopMaterialThemeState.monochromeAdaptive = active },
    )
    launchSonivaDesktopApp()
}
