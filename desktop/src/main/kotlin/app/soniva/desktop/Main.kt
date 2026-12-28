package app.soniva.desktop

import app.soniva.SonivaRuntime
import app.soniva.desktop.ui.DesktopMaterialThemeState
import app.soniva.desktop.ui.SONIVA_DESKTOP_VERSION
import app.soniva.desktop.ui.launchSonivaDesktopApp
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main(args: Array<String>) {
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

    DesktopBootstrap.init(
        headless = false,
        onMonochromeChanged = { active -> DesktopMaterialThemeState.monochromeAdaptive = active },
    )
    launchSonivaDesktopApp()
}
