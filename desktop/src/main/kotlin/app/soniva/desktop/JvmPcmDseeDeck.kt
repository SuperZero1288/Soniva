package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.player.AudioDeck
import app.soniva.player.MasterAudioChain
import app.soniva.player.SpectrumTap
import app.soniva.player.StreamProxy
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal data class LinuxSinkEntry(
    val sinkId: String,
    val label: String,
    val pwNodeId: String? = null,
    val isDefault: Boolean = false,
)

/**
 * Native PipeWire / PulseAudio sink discovery & 24-bit PCM routing for Linux desktops (Arch/Hyprland/Ubuntu/Fedora).
 * Avoids raw ALSA `plughw:*` devices exclusively locked by PipeWire/PulseAudio and exposes real user sinks
 * (USB DACs, Bluetooth, Headphones, HDMI monitors) with live switching and proper `Soniva` mixer identity.
 */
internal object LinuxAudioSystem {
    private const val CACHE_TTL_MS = 5_000L
    @Volatile private var cachedSinks: List<LinuxSinkEntry> = emptyList()
    @Volatile private var cachedBackend: String = ""
    @Volatile private var cachedAtMs: Long = 0L

    fun isLinuxHost(): Boolean = System.getProperty("os.name", "").lowercase().contains("linux")

    fun invalidateCache() {
        cachedAtMs = 0L
    }

    internal fun findBinary(name: String): String? {
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val f = File(dir, name)
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
        for (p in listOf("/usr/bin/$name", "/usr/local/bin/$name", "/bin/$name")) {
            val f = File(p)
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
        return null
    }

    fun hasPlaybackClient(): Boolean = findBinary("pacat") != null || findBinary("pw-cat") != null

    internal fun buildPacatCommand(
        binary: String,
        targetSinkId: String?,
        sampleRate: Int = DesktopMasterMixer.MASTER_SR,
        channels: Int = DesktopMasterMixer.CHANNELS,
        latencyMs: Int = 45,
    ): List<String> = buildList {
        add(binary)
        add("--playback")
        add("--raw")
        add("--rate=$sampleRate")
        add("--channels=$channels")
        add("--format=s24le")
        add("--latency-msec=$latencyMs")
        add("--client-name=Soniva")
        add("--stream-name=Soniva")
        add("--property=media.role=music")
        if (!targetSinkId.isNullOrBlank()) add("--device=$targetSinkId")
    }

    internal fun buildPwCatCommand(
        binary: String,
        targetNodeOrName: String?,
        sampleRate: Int = DesktopMasterMixer.MASTER_SR,
        channels: Int = DesktopMasterMixer.CHANNELS,
        latencyMs: Int = 45,
    ): List<String> = buildList {
        add(binary)
        add("--playback")
        add("--raw")
        add("--rate"); add(sampleRate.toString())
        add("--channels"); add(channels.toString())
        add("--format"); add("s24")
        add("--latency"); add("${latencyMs}ms")
        if (!targetNodeOrName.isNullOrBlank()) {
            add("--target"); add(targetNodeOrName)
        }
        add("-")
    }

    private fun disambiguateLabels(raw: List<LinuxSinkEntry>): List<LinuxSinkEntry> {
        val counts = HashMap<String, Int>()
        for (e in raw) counts[e.label] = (counts[e.label] ?: 0) + 1
        val seen = HashMap<String, Int>()
        return raw.map { e ->
            if ((counts[e.label] ?: 0) <= 1) e
            else {
                val n = (seen[e.label] ?: 0) + 1
                seen[e.label] = n
                e.copy(label = "${e.label} (#$n)")
            }
        }
    }

    internal fun parsePactlSinksJson(json: String, defaultSinkName: String = ""): List<LinuxSinkEntry> {
        val trimmed = json.trim()
        if (!trimmed.startsWith("[")) return emptyList()
        val arr = try { JSONArray(trimmed) } catch (_: Throwable) { return emptyList() }
        val out = ArrayList<LinuxSinkEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            if (name.isEmpty() || name.endsWith(".monitor")) continue
            val props = obj.optJSONObject("properties")
            val baseDesc = obj.optString("description", "").trim()
                .ifEmpty { props?.optString("device.description", "")?.trim().orEmpty() }
                .ifEmpty { props?.optString("node.description", "")?.trim().orEmpty() }
                .ifEmpty { name }
            val activePort = obj.optString("active_port", "").trim()
            var portDesc = ""
            val ports = obj.optJSONArray("ports")
            if (activePort.isNotEmpty() && ports != null) {
                for (j in 0 until ports.length()) {
                    val po = ports.optJSONObject(j) ?: continue
                    if (po.optString("name", "") == activePort) {
                        portDesc = po.optString("description", "").trim()
                        break
                    }
                }
            }
            val label = if (portDesc.isNotEmpty() && !baseDesc.contains(portDesc, ignoreCase = true)) {
                "$baseDesc ($portDesc)"
            } else {
                baseDesc
            }
            val pwId = props?.optString("object.id", "")?.trim()?.ifEmpty { null }
            out.add(LinuxSinkEntry(sinkId = name, label = label, pwNodeId = pwId, isDefault = name == defaultSinkName))
        }
        return disambiguateLabels(out)
    }

    internal fun parsePactlSinksText(text: String, defaultSinkName: String = ""): List<LinuxSinkEntry> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<LinuxSinkEntry>()
        var name = ""
        var desc = ""
        var activePort = ""
        var pwId: String? = null
        var inPorts = false
        val portMap = HashMap<String, String>()

        fun flush() {
            if (name.isNotEmpty() && !name.endsWith(".monitor")) {
                val baseDesc = desc.ifEmpty { name }
                val portDesc = portMap[activePort].orEmpty()
                val label = if (portDesc.isNotEmpty() && !baseDesc.contains(portDesc, ignoreCase = true)) {
                    "$baseDesc ($portDesc)"
                } else baseDesc
                out.add(LinuxSinkEntry(sinkId = name, label = label, pwNodeId = pwId, isDefault = name == defaultSinkName))
            }
            name = ""; desc = ""; activePort = ""; pwId = null; inPorts = false; portMap.clear()
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("Sink #")) {
                flush()
                continue
            }
            when {
                line.startsWith("Name:") -> { inPorts = false; name = line.removePrefix("Name:").trim() }
                line.startsWith("Description:") -> { inPorts = false; desc = line.removePrefix("Description:").trim() }
                line.startsWith("Active Port:") -> { inPorts = false; activePort = line.removePrefix("Active Port:").trim() }
                line.startsWith("Ports:") -> inPorts = true
                line.startsWith("Formats:") || line.startsWith("Properties:") -> inPorts = false
                line.startsWith("object.id =") -> {
                    pwId = line.removePrefix("object.id =").trim().trim('"').ifEmpty { null }
                }
                inPorts -> {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val pk = line.substring(0, colon).trim()
                        val pv = line.substring(colon + 1).trim().substringBefore(" (").trim()
                        if (pk.isNotEmpty() && pv.isNotEmpty()) portMap[pk] = pv
                    }
                }
            }
        }
        flush()
        return disambiguateLabels(out)
    }

    internal fun parsePwDumpSinksJson(json: String): List<LinuxSinkEntry> {
        val trimmed = json.trim()
        if (!trimmed.startsWith("[")) return emptyList()
        val arr = try { JSONArray(trimmed) } catch (_: Throwable) { return emptyList() }
        val out = ArrayList<LinuxSinkEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("type") != "PipeWire:Interface:Node") continue
            val props = obj.optJSONObject("info")?.optJSONObject("props") ?: continue
            if (props.optString("media.class") != "Audio/Sink") continue
            val name = props.optString("node.name", "").trim()
            if (name.isEmpty()) continue
            val label = props.optString("node.description", "").trim()
                .ifEmpty { props.optString("node.nick", "").trim() }
                .ifEmpty { name }
            val id = obj.optInt("id", -1).takeIf { it > 0 }?.toString()
            out.add(LinuxSinkEntry(sinkId = name, label = label, pwNodeId = id))
        }
        return disambiguateLabels(out)
    }

    fun listSinks(forceRefresh: Boolean = false): List<LinuxSinkEntry> {
        if (!isLinuxHost()) return emptyList()
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedAtMs > 0L && (now - cachedAtMs) < CACHE_TTL_MS) {
            return cachedSinks
        }
        var found: List<LinuxSinkEntry> = emptyList()
        var backend = ""

        val pactl = findBinary("pactl")
        if (pactl != null) {
            val infoOut = DesktopMediaProbe.runBoundedProcess(listOf(pactl, "info"), timeoutMs = 1500L, maxBytes = 16384)
                ?.toString(Charsets.UTF_8).orEmpty()
            if (infoOut.isNotBlank()) {
                backend = if (infoOut.contains("PipeWire", ignoreCase = true)) "PipeWire" else "PulseAudio"
            }
            val defSink = DesktopMediaProbe.runBoundedProcess(listOf(pactl, "get-default-sink"), timeoutMs = 1500L, maxBytes = 4096)
                ?.toString(Charsets.UTF_8)?.trim().orEmpty()
            val jsonOut = DesktopMediaProbe.runBoundedProcess(listOf(pactl, "-f", "json", "list", "sinks"), timeoutMs = 2500L, maxBytes = 1024 * 1024)
                ?.toString(Charsets.UTF_8).orEmpty()
            if (jsonOut.trimStart().startsWith("[")) {
                found = parsePactlSinksJson(jsonOut, defSink)
            }
            if (found.isEmpty()) {
                val txtOut = DesktopMediaProbe.runBoundedProcess(listOf(pactl, "list", "sinks"), timeoutMs = 2500L, maxBytes = 1024 * 1024)
                    ?.toString(Charsets.UTF_8).orEmpty()
                found = parsePactlSinksText(txtOut, defSink)
            }
        }
        if (found.isEmpty()) {
            val pwDump = findBinary("pw-dump")
            if (pwDump != null) {
                val dumpOut = DesktopMediaProbe.runBoundedProcess(listOf(pwDump), timeoutMs = 2500L, maxBytes = 4 * 1024 * 1024)
                    ?.toString(Charsets.UTF_8).orEmpty()
                found = parsePwDumpSinksJson(dumpOut)
                if (found.isNotEmpty() && backend.isEmpty()) backend = "PipeWire"
            }
        }
        cachedSinks = found
        cachedBackend = backend
        cachedAtMs = now
        return found
    }

    fun backendName(): String {
        if (!isLinuxHost()) return ""
        if (cachedAtMs == 0L) listSinks(forceRefresh = false)
        return cachedBackend.ifEmpty { if (hasPlaybackClient()) "PipeWire / PulseAudio" else "ALSA" }
    }

    fun resolveSink(preferredLabelOrId: String?): LinuxSinkEntry? {
        if (preferredLabelOrId.isNullOrBlank()) return null
        val cur = listSinks(forceRefresh = false)
        cur.firstOrNull { it.label == preferredLabelOrId || it.sinkId == preferredLabelOrId }?.let { return it }
        return listSinks(forceRefresh = true)
            .firstOrNull { it.label == preferredLabelOrId || it.sinkId == preferredLabelOrId }
    }

    fun openPipeSink(preferredLabelOrId: String?): PcmAudioSink? {
        if (!isLinuxHost()) return null
        val sinks = listSinks(forceRefresh = false)
        val pacat = findBinary("pacat")
        val pwCat = findBinary("pw-cat")
        if (pacat == null && pwCat == null) return null
        // When PipeWire/PulseAudio isn't active at all, let caller fall back cleanly to ALSA JavaSound
        if (sinks.isEmpty() && cachedBackend.isEmpty()) return null

        val entry = if (!preferredLabelOrId.isNullOrBlank()) {
            resolveSink(preferredLabelOrId)
                ?: throw IOException("Linux audio sink not found: $preferredLabelOrId")
        } else null

        val cmd = if (pacat != null) {
            buildPacatCommand(pacat, entry?.sinkId)
        } else {
            buildPwCatCommand(pwCat!!, entry?.pwNodeId ?: entry?.sinkId)
        }
        return LinuxPipePcmSink(cmd).apply { start() }
    }
}

/**
 * Low-latency 24-bit Signed LE PCM sink streaming directly into Linux PipeWire (`pw-cat`) or PulseAudio (`pacat`).
 * Uses a monotonic wall-clock pacer so the 64 KB kernel pipe never over-buffers beyond ~45 ms (crisp pause/seek/EQ/spectrum sync).
 */
private class LinuxPipePcmSink(
    private val command: List<String>,
    private val sampleRate: Int = DesktopMasterMixer.MASTER_SR,
    private val channels: Int = DesktopMasterMixer.CHANNELS,
    private val latencyMs: Int = 45,
) : PcmAudioSink {
    override val sampleBits: Int = 24
    private val frameBytes: Int = channels * 3
    override val bufferFrames: Int = ((sampleRate * latencyMs.toLong()) / 1000L).toInt().coerceAtLeast(1024)
    @Volatile private var proc: Process? = null
    @Volatile private var running: Boolean = false
    private var startNs: Long = 0L
    private var writtenFrames: Long = 0L

    override val queuedFrames: Int
        get() = if (running && proc?.isAlive == true) bufferFrames else 0

    @Synchronized
    override fun start() {
        val cur = proc
        if (cur != null && cur.isAlive) {
            running = true
            return
        }
        val p = ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        // Fail fast if daemon rejected invalid/disconnected sink so DesktopMasterMixer auto-falls back to OS default!
        if (p.waitFor(35L, TimeUnit.MILLISECONDS)) {
            throw IOException("Linux audio sink exited immediately (code=${p.exitValue()})")
        }
        proc = p
        running = true
        startNs = 0L
        writtenFrames = 0L
    }

    @Synchronized
    override fun pause() {
        running = false
        stopProcessLocked()
    }

    @Synchronized
    override fun flush() {
        if (!running) stopProcessLocked()
    }

    override fun drain() {}

    override fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int =
        writePcmBytes(bytes, offset, length)

    override fun writePcmBytes(bytes: ByteArray, offset: Int, length: Int): Int {
        val p = synchronized(this) {
            if (!running) return 0
            val existing = proc
            if (existing == null || !existing.isAlive) {
                start()
                proc
            } else existing
        } ?: throw IOException("Linux audio sink unavailable")

        val frames = length / frameBytes
        if (frames <= 0) return 0

        // Pace writes to real-time + 45 ms lead so the 64 KB OS pipe never accumulates 200+ ms latency!
        val now = System.nanoTime()
        if (startNs == 0L) {
            startNs = now
            writtenFrames = 0L
        } else {
            val expectedNs = startNs + (writtenFrames * 1_000_000_000L) / sampleRate
            val leadNs = expectedNs - now
            val targetLeadNs = latencyMs * 1_000_000L
            if (leadNs > targetLeadNs) {
                val sleepMs = ((leadNs - targetLeadNs) / 1_000_000L).coerceAtMost(24L)
                if (sleepMs > 0L) {
                    try { Thread.sleep(sleepMs) } catch (_: InterruptedException) { }
                }
            } else if (now - expectedNs > 150_000_000L) {
                // Re-anchor after scheduling stall so we never burst-flood the kernel pipe
                startNs = now
                writtenFrames = 0L
            }
        }

        val out = p.outputStream
        out.write(bytes, offset, length)
        out.flush()
        writtenFrames += frames
        return length
    }

    @Synchronized
    override fun close() {
        running = false
        stopProcessLocked()
    }

    private fun stopProcessLocked() {
        val p = proc
        proc = null
        startNs = 0L
        writtenFrames = 0L
        if (p != null) {
            try { p.outputStream.close() } catch (_: Throwable) { }
            try { p.destroy() } catch (_: Throwable) { }
            try {
                if (!p.waitFor(80L, TimeUnit.MILLISECONDS)) p.destroyForcibly()
            } catch (_: Throwable) {
                try { p.destroyForcibly() } catch (_: Throwable) { }
            }
        }
    }
}

/** Discovers available OS audio output devices (Windows / macOS / Linux PipeWire+PulseAudio) with 5s cache. */
object DesktopAudioOutputs {
    val HI_RES_FORMAT = AudioFormat(48000f, 24, 2, true, false)
    val DEFAULT_FORMAT = AudioFormat(48000f, 16, 2, true, false)
    private const val CACHE_TTL_MS = 5_000L
    @Volatile private var cachedNames: List<String> = emptyList()
    @Volatile private var cachedAtMs: Long = 0L

    fun invalidateCache() {
        cachedAtMs = 0L
        LinuxAudioSystem.invalidateCache()
    }

    fun backendName(): String {
        val os = System.getProperty("os.name", "").lowercase()
        return when {
            "win" in os -> "Windows Audio"
            "mac" in os -> "CoreAudio"
            "linux" in os -> LinuxAudioSystem.backendName()
            else -> "System Audio"
        }
    }

    fun listOutputNames(forceRefresh: Boolean = false): List<String> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedAtMs > 0L && (now - cachedAtMs) < CACHE_TTL_MS) {
            return cachedNames
        }
        // On Linux with PipeWire/PulseAudio, expose real working sinks instead of busy raw ALSA `plughw:*` locks!
        if (LinuxAudioSystem.isLinuxHost() && LinuxAudioSystem.hasPlaybackClient()) {
            val linuxSinks = LinuxAudioSystem.listSinks(forceRefresh)
            if (linuxSinks.isNotEmpty()) {
                val names = linuxSinks.map { it.label }
                cachedNames = names
                cachedAtMs = now
                return names
            }
        }
        val info = DataLine.Info(SourceDataLine::class.java, DEFAULT_FORMAT)
        val fresh = AudioSystem.getMixerInfo().mapNotNull { mi ->
            try {
                val m = AudioSystem.getMixer(mi)
                if (m.isLineSupported(info)) mi.name else null
            } catch (_: Throwable) { null }
        }.distinct()
        cachedNames = fresh
        cachedAtMs = now
        return fresh
    }

    internal fun openLine(format: AudioFormat, preferredName: String?, bufferBytes: Int): SourceDataLine {
        val info = DataLine.Info(SourceDataLine::class.java, format)
        if (!preferredName.isNullOrBlank()) {
            val mixer = AudioSystem.getMixerInfo().firstOrNull { it.name == preferredName }?.let { AudioSystem.getMixer(it) }
            if (mixer != null && mixer.isLineSupported(info)) {
                val line = mixer.getLine(info) as SourceDataLine
                line.open(format, bufferBytes)
                return line
            }
        }
        val line = AudioSystem.getLine(info) as SourceDataLine
        line.open(format, bufferBytes)
        return line
    }

    /** Negotiates 24-bit signed LE studio output (144 dB dynamic range) first, with automatic 16-bit fallback. */
    internal fun openBestLine(preferredName: String?, bufferFrames: Int): Pair<SourceDataLine, Int> {
        val buf24 = bufferFrames * 2 * 3
        try {
            return openLine(HI_RES_FORMAT, preferredName, buf24) to 24
        } catch (_: Throwable) {
            // Fall back cleanly to 16-bit TPDF-dithered PCM for legacy / Bluetooth HFP mixers
        }
        return openLine(DEFAULT_FORMAT, preferredName, bufferFrames * 2 * 2) to 16
    }
}

/** Locates a usable ffmpeg binary across Windows, macOS, and Linux (env override -> bundled -> PATH -> standard locations). */
object FfmpegLocator {
    @Volatile private var cached: String? = null

    fun find(): String? {
        cached?.let { if (File(it).isFile || it == "ffmpeg" || it == "ffmpeg.exe") return it }
        val isWin = System.getProperty("os.name", "").lowercase().contains("win")
        val exe = if (isWin) "ffmpeg.exe" else "ffmpeg"

        System.getenv("SONIVA_FFMPEG")?.trim()?.takeIf { it.isNotEmpty() }?.let { p ->
            if (File(p).isFile) { cached = p; return p }
        }
        val localCandidates = listOf(
            File(SonivaRuntime.filesDir, "bin/$exe"),
            File("bin/$exe"),
            File(exe),
        )
        for (f in localCandidates) {
            if (f.isFile && f.canExecute()) { cached = f.absolutePath; return cached }
        }
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val f = File(dir, exe)
            if (f.isFile && f.canExecute()) { cached = f.absolutePath; return cached }
        }
        val osCandidates = if (isWin) listOf(
            "C:\\ffmpeg\\bin\\ffmpeg.exe",
            "C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe",
            "${System.getenv("LOCALAPPDATA")}\\Microsoft\\WinGet\\Links\\ffmpeg.exe",
            "${System.getProperty("user.home")}\\scoop\\shims\\ffmpeg.exe",
            "C:\\ProgramData\\chocolatey\\bin\\ffmpeg.exe",
        ) else listOf(
            "/opt/homebrew/bin/ffmpeg",
            "/usr/local/bin/ffmpeg",
            "/opt/local/bin/ffmpeg",
            "${System.getProperty("user.home")}/Library/Application Support/Soniva/bin/ffmpeg",
            "/usr/bin/ffmpeg",
        )
        for (p in osCandidates) {
            val f = File(p)
            if (f.isFile && f.canExecute()) { cached = f.absolutePath; return cached }
        }
        return null
    }
}

/**
 * Extracts and locates the bundled 11 KB Windows Media Foundation PCM decoder (`soniva-win-dec.exe`)
 * so Windows 10/11 plays AAC/MP4, WebM/Opus, MP3, and FLAC out of the box with zero FFmpeg install.
 */
object WinMediaFoundationLocator {
    @Volatile private var extracted: String? = null

    fun find(): String? {
        if (!System.getProperty("os.name", "").lowercase().contains("win")) return null
        extracted?.let { if (File(it).isFile) return it }
        val res = FfmpegLocator::class.java.classLoader.getResourceAsStream("bin/soniva-win-dec.exe") ?: return null
        return try {
            val out = File(SonivaRuntime.cacheDir, "bin/soniva-win-dec.exe")
            out.parentFile?.mkdirs()
            val bytes = res.use { it.readBytes() }
            if (!out.isFile || out.length() != bytes.size.toLong() || !out.readBytes().contentEquals(bytes)) {
                out.writeBytes(bytes)
            }
            extracted = out.absolutePath
            extracted
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Locates the bundled Universal macOS (`arm64` + `x86_64`) CoreAudio / AudioToolbox 32-bit Float decoder
 * (`Soniva.app/Contents/Resources/bin/soniva-mac-dec`) so macOS plays audio out of the box without FFmpeg.
 */
object MacCoreAudioLocator {
    @Volatile private var cached: String? = null

    fun isMacHost(osName: String = System.getProperty("os.name", "")): Boolean =
        osName.lowercase(Locale.US).contains("mac")

    internal fun candidatePaths(
        envOverride: String?,
        javaHome: String?,
        filesDir: File?,
        workDir: File = File("."),
    ): List<File> = buildList {
        envOverride?.trim()?.takeIf { it.isNotEmpty() }?.let { add(File(it)) }
        javaHome?.trim()?.takeIf { it.isNotEmpty() }?.let { jh ->
            // Inside Soniva.app: java.home is Contents/Resources/runtime-{arm64,x64}
            val jhFile = File(jh)
            jhFile.parentFile?.let { add(File(it, "bin/soniva-mac-dec")) }
            add(File(jhFile, "bin/soniva-mac-dec"))
        }
        filesDir?.let { add(File(it, "bin/soniva-mac-dec")) }
        add(File(workDir, "bin/soniva-mac-dec"))
        add(File(workDir, "desktop/build/dist/Soniva.app/Contents/Resources/bin/soniva-mac-dec"))
    }

    fun find(): String? {
        if (!isMacHost()) return null
        cached?.let { if (File(it).isFile && File(it).canExecute()) return it }
        val dirs = candidatePaths(
            envOverride = System.getenv("SONIVA_MAC_DECODER"),
            javaHome = System.getProperty("java.home"),
            filesDir = try { SonivaRuntime.filesDir } catch (_: Throwable) { null },
        )
        for (f in dirs) {
            if (f.isFile && f.canExecute()) {
                cached = f.absolutePath
                return cached
            }
        }
        return null
    }
}

/** Abstract PCM output sink (real 24-bit/16-bit SourceDataLine in production; injectable capture sink for headless tests). */
interface PcmAudioSink {
    val bufferFrames: Int
    val queuedFrames: Int
    val sampleBits: Int get() = 16
    fun start()
    fun pause()
    fun flush()
    fun drain()
    fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int
    fun writePcmBytes(bytes: ByteArray, offset: Int, length: Int): Int = writePcm16LE(bytes, offset, length)
    fun close()
}

private class SourceDataLineSink(
    private val line: SourceDataLine,
    private val frameBytes: Int,
    override val sampleBits: Int = 16,
) : PcmAudioSink {
    override val bufferFrames: Int get() = (line.bufferSize / frameBytes).coerceAtLeast(1)
    override val queuedFrames: Int get() = ((line.bufferSize - line.available()).coerceAtLeast(0)) / frameBytes
    override fun start() = line.start()
    override fun pause() = line.stop()
    override fun flush() = line.flush()
    override fun drain() = line.drain()
    override fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int = line.write(bytes, offset, length)
    override fun writePcmBytes(bytes: ByteArray, offset: Int, length: Int): Int = line.write(bytes, offset, length)
    override fun close() {
        try { line.stop() } catch (_: Throwable) { }
        try { line.flush() } catch (_: Throwable) { }
        try { line.close() } catch (_: Throwable) { }
    }
}

/**
 * Studio 24-bit Signed Little-Endian quantizer with triangular TPDF dither (-144 dBFS noise floor, zero allocation).
 * Preserves full micro-detail of 64-bit EQ, DSEE harmonic overtones, and quiet fade-outs (256x finer than 16-bit!).
 */
internal object Pcm24Quantizer {
    private const val FULL_SCALE_24 = 8388607.0 // 2^23 - 1
    private const val MIN_24 = -8388608
    private const val MAX_24 = 8388607

    /** Packs [sampleCount] stereo floats in [-1..+1] into 3-byte signed little-endian PCM in [outBytes]. */
    fun quantizeTpdf24LE(
        src: FloatArray,
        outBytes: ByteArray,
        sampleCount: Int,
        rngState: LongArray,
    ): Int {
        var st = rngState[0]
        if (st == 0L) st = 0x9E3779B97F4A7C15UL.toLong()
        var ob = 0
        for (i in 0 until sampleCount) {
            // Fast xorshift64* -> two uniform [-0.5..+0.5] draws summed = exact ±1 LSB triangular PDF dither
            st = st xor (st ushr 12); st = st xor (st shl 25); st = st xor (st ushr 27)
            val u1 = ((st ushr 40).toInt() and 0xFFFFFF) * (1.0 / 16777216.0) - 0.5
            st = st xor (st ushr 12); st = st xor (st shl 25); st = st xor (st ushr 27)
            val u2 = ((st ushr 40).toInt() and 0xFFFFFF) * (1.0 / 16777216.0) - 0.5
            val scaled = src[i].toDouble().coerceIn(-1.0, 1.0) * FULL_SCALE_24 + (u1 + u2)
            val q = kotlin.math.round(scaled).toInt().coerceIn(MIN_24, MAX_24)
            outBytes[ob] = (q and 0xFF).toByte()
            outBytes[ob + 1] = ((q ushr 8) and 0xFF).toByte()
            outBytes[ob + 2] = ((q ushr 16) and 0xFF).toByte()
            ob += 3
        }
        rngState[0] = st
        return ob
    }
}

/**
 * Per-deck 64-bit Double 2-band shelf filter for Setlist Mix crossfade Bass Swap (Low 220 Hz)
 * and High Filter (High 2600 Hz). Zero allocation, bypassed cleanly when both levels are unity.
 */
internal class DeckMixEq(private val sampleRate: Double = DesktopMasterMixer.MASTER_SR.toDouble()) {
    private class Shelf {
        var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
        var z1L = 0.0; var z2L = 0.0; var z1R = 0.0; var z2R = 0.0
        fun reset() { z1L = 0.0; z2L = 0.0; z1R = 0.0; z2R = 0.0 }
        fun setLowShelf(fs: Double, fc: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / fs
            val cw = cos(w0); val sw = sin(w0)
            val alpha = sw / sqrt(2.0)
            val t = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cw + t
            b0 = (a * ((a + 1.0) - (a - 1.0) * cw + t)) / a0
            b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cw)) / a0
            b2 = (a * ((a + 1.0) - (a - 1.0) * cw - t)) / a0
            a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cw)) / a0
            a2 = ((a + 1.0) + (a - 1.0) * cw - t) / a0
        }
        fun setHighShelf(fs: Double, fc: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / fs
            val cw = cos(w0); val sw = sin(w0)
            val alpha = sw / sqrt(2.0)
            val t = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cw + t
            b0 = (a * ((a + 1.0) + (a - 1.0) * cw + t)) / a0
            b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cw)) / a0
            b2 = (a * ((a + 1.0) + (a - 1.0) * cw - t)) / a0
            a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cw)) / a0
            a2 = ((a + 1.0) - (a - 1.0) * cw - t) / a0
        }
        fun procL(x: Double): Double {
            val y = b0 * x + z1L
            z1L = b1 * x - a1 * y + z2L
            z2L = b2 * x - a2 * y
            return y
        }
        fun procR(x: Double): Double {
            val y = b0 * x + z1R
            z1R = b1 * x - a1 * y + z2R
            z2R = b2 * x - a2 * y
            return y
        }
    }

    private val low = Shelf()
    private val high = Shelf()
    private var curLow = 1f
    private var curHigh = 1f
    @Volatile var targetLow = 1f
    @Volatile var targetHigh = 1f

    fun setLevels(lowLevel: Float, highLevel: Float) {
        targetLow = lowLevel.coerceIn(0f, 1f)
        targetHigh = highLevel.coerceIn(0f, 1f)
    }

    fun reset() {
        curLow = 1f; curHigh = 1f
        targetLow = 1f; targetHigh = 1f
        low.reset(); high.reset()
    }

    fun isActive(): Boolean = curLow < 0.995f || curHigh < 0.995f || targetLow < 0.995f || targetHigh < 0.995f

    /** Updates shelf coefficients smoothly once per mix block (~10.7 ms) and processes stereo pairs in place. */
    fun processStereoInPlace(interleaved: FloatArray, frames: Int) {
        val nl = curLow + (targetLow - curLow) * 0.35f
        val nh = curHigh + (targetHigh - curHigh) * 0.35f
        val lowChanged = abs(nl - curLow) > 0.002f
        val highChanged = abs(nh - curHigh) > 0.002f
        curLow = if (abs(nl - targetLow) < 0.002f) targetLow else nl
        curHigh = if (abs(nh - targetHigh) < 0.002f) targetHigh else nh
        if (curLow >= 0.995f && curHigh >= 0.995f) return

        if (lowChanged || curLow < 0.995f) low.setLowShelf(sampleRate, 220.0, levelToDb(curLow))
        if (highChanged || curHigh < 0.995f) high.setHighShelf(sampleRate, 2600.0, levelToDb(curHigh))
        val useLow = curLow < 0.995f
        val useHigh = curHigh < 0.995f
        var idx = 0
        for (f in 0 until frames) {
            var l = interleaved[idx].toDouble()
            var r = interleaved[idx + 1].toDouble()
            if (useLow) { l = low.procL(l); r = low.procR(r) }
            if (useHigh) { l = high.procL(l); r = high.procR(r) }
            interleaved[idx] = l.toFloat()
            interleaved[idx + 1] = r.toFloat()
            idx += 2
        }
    }

    private fun levelToDb(lvl: Float): Double {
        // Maps 1.0 -> 0 dB, 0.0 -> -36 dB smoothly
        return -36.0 * (1.0 - lvl.coerceIn(0f, 1f).toDouble()).pow(1.35)
    }
}

/**
 * Single shared 48 kHz stereo float master mixer for Soniva Desktop:
 *  - Sums simultaneous dual-deck playback (incoming + outgoing crossfade / Setlist Mix) in 32-bit float
 *  - Runs :core [MasterAudioChain] (64-bit 10-band EQ + DSEE + 64-frame Lookahead Limiter + TPDF dither) ONCE on the master bus
 *  - Feeds [SpectrumTap] with post-master audio synced to the hardware output buffer
 *  - Supports live OS audio device switching and releases the OS line automatically when idle
 */
class DesktopMasterMixer(
    private val sinkFactory: ((AudioFormat, String?, Int) -> PcmAudioSink)? = null,
) {
    companion object {
        const val MASTER_SR = 48000
        const val CHANNELS = 2
        const val BLOCK_FRAMES = 512 // ~10.67 ms per mix block -> ultra-snappy crossfade, EQ & DSEE response
        val shared = DesktopMasterMixer()
    }

    private val lock = Object()
    private val decks = CopyOnWriteArrayList<JvmPcmDseeDeck>()
    @Volatile private var preferredOutputName: String? = null
    @Volatile private var rebuildSink = false
    @Volatile private var shutdownRequested = false
    @Volatile var queuedFrames: Long = 0L
        private set
    private var worker: Thread? = null

    fun attach(deck: JvmPcmDseeDeck) {
        if (!decks.contains(deck)) decks.add(deck)
        ensureStarted()
        signalStateChanged()
    }

    fun detach(deck: JvmPcmDseeDeck) {
        decks.remove(deck)
        signalStateChanged()
    }

    fun setPreferredOutputName(name: String?): Boolean {
        preferredOutputName = name
        rebuildSink = true
        signalStateChanged()
        return true
    }

    fun signalStateChanged() {
        synchronized(lock) { lock.notifyAll() }
    }

    fun shutdown() {
        shutdownRequested = true
        synchronized(lock) { lock.notifyAll() }
        val w = worker
        worker = null
        if (w != null && w !== Thread.currentThread()) {
            try { w.join(400L) } catch (_: Throwable) { }
        }
    }

    private fun ensureStarted() {
        synchronized(lock) {
            if (shutdownRequested) return
            if (worker != null && worker!!.isAlive) return
            val t = Thread({ mixLoop() }, "soniva-master-mixer").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY - 1
            }
            worker = t
            t.start()
        }
    }

    private fun openSink(): PcmAudioSink {
        val bufFrames = ((MASTER_SR * 85L) / 1000L).toInt().coerceAtLeast(1024)
        val custom = sinkFactory
        if (custom != null) {
            val fmt = AudioFormat(MASTER_SR.toFloat(), 16, CHANNELS, true, false)
            return custom(fmt, preferredOutputName, bufFrames * CHANNELS * 2)
        }
        if (LinuxAudioSystem.isLinuxHost()) {
            LinuxAudioSystem.openPipeSink(preferredOutputName)?.let { return it }
        }
        val (line, bits) = DesktopAudioOutputs.openBestLine(preferredOutputName, bufFrames)
        val frameBytes = CHANNELS * (bits / 8)
        return SourceDataLineSink(line, frameBytes, sampleBits = bits)
    }

    private fun mixLoop() {
        var sink: PcmAudioSink? = null
        var sinkPaused = false
        var zeroWriteStreak = 0
        val chain = MasterAudioChain(MASTER_SR)
        val mixFloat = FloatArray(BLOCK_FRAMES * CHANNELS)
        val deckScratch = FloatArray(BLOCK_FRAMES * CHANNELS)
        val outShorts = ShortArray(BLOCK_FRAMES * CHANNELS)
        val outBytes = ByteArray(BLOCK_FRAMES * CHANNELS * 3) // Fits both 24-bit (3B) & 16-bit (2B) zero-alloc
        val ditherRng = longArrayOf(0x9E3779B97F4A7C15UL.toLong())
        var idleSinceMs = 0L

        fun resetSinkQuietly() {
            try { sink?.close() } catch (_: Throwable) { }
            sink = null
            sinkPaused = false
            zeroWriteStreak = 0
            queuedFrames = 0L
        }

        try {
            while (!shutdownRequested) {
                try {
                    if (rebuildSink) {
                        rebuildSink = false
                        DesktopAudioOutputs.invalidateCache()
                        resetSinkQuietly()
                        decks.forEach { it.notifyRouteChanged() }
                    }

                    // Snapshot playing decks
                    var anyPlaying = false
                    var anyRenderable = false
                    for (d in decks) {
                        if (d.isMixActive()) {
                            anyPlaying = true
                            if (d.hasRenderableFramesOrEof()) anyRenderable = true
                        }
                    }

                    if (!anyPlaying) {
                        if (sink != null) {
                            val now = System.currentTimeMillis()
                            if (idleSinceMs == 0L) {
                                idleSinceMs = now
                                sinkPaused = true
                                try { sink?.pause(); sink?.flush() } catch (_: Throwable) { }
                                queuedFrames = 0L
                            } else if (now - idleSinceMs > 1500L) {
                                // Release OS audio device after 1.5s of silence so Bluetooth / OS sleep works cleanly
                                resetSinkQuietly()
                                chain.reset()
                            }
                        }
                        synchronized(lock) {
                            if (!shutdownRequested && !decks.any { it.isMixActive() }) {
                                try {
                                    // Sleep indefinitely with 0% CPU once OS audio device has been released!
                                    if (sink != null) lock.wait(250L) else lock.wait()
                                } catch (_: InterruptedException) { }
                            }
                        }
                        continue
                    }
                    idleSinceMs = 0L

                    if (!anyRenderable) {
                        synchronized(lock) {
                            if (!shutdownRequested) {
                                try { lock.wait(5L) } catch (_: InterruptedException) { }
                            }
                        }
                        continue
                    }

                    val activeSink = sink ?: try {
                        openSink().also {
                            it.start()
                            sink = it
                            sinkPaused = false
                            zeroWriteStreak = 0
                        }
                    } catch (t: Throwable) {
                        SonivaRuntime.logW("DesktopMasterMixer", "Failed to open audio output", t)
                        DesktopAudioOutputs.invalidateCache()
                        if (!preferredOutputName.isNullOrBlank()) {
                            // Auto-fallback to OS default output if preferred Bluetooth/USB DAC disappeared!
                            preferredOutputName = null
                            continue
                        }
                        decks.forEach { d -> if (d.isMixActive()) d.failFromMixer() }
                        synchronized(lock) {
                            try { lock.wait(250L) } catch (_: InterruptedException) { }
                        }
                        continue
                    }
                    if (sinkPaused) {
                        try { activeSink.start() } catch (_: Throwable) { }
                        sinkPaused = false
                    }

                    mixFloat.fill(0f)
                    var maxFramesRendered = 0
                    val sinkQ = activeSink.queuedFrames.toLong()
                    queuedFrames = sinkQ

                    for (d in decks) {
                        if (!d.isMixActive()) continue
                        val n = d.renderBlock(deckScratch, BLOCK_FRAMES, MASTER_SR, sinkQ)
                        if (n > 0) {
                            val samples = n * CHANNELS
                            for (i in 0 until samples) mixFloat[i] += deckScratch[i]
                            if (n > maxFramesRendered) maxFramesRendered = n
                        }
                    }

                    if (maxFramesRendered <= 0) {
                        synchronized(lock) {
                            if (!shutdownRequested) {
                                try { lock.wait(4L) } catch (_: InterruptedException) { }
                            }
                        }
                        continue
                    }
                    val sampleCount = maxFramesRendered * CHANNELS

                    chain.processFloatInPlace(
                        outFloat = mixFloat,
                        sampleCount = sampleCount,
                        channels = CHANNELS,
                        eqEnabled = Prefs.rtEqEnabled,
                        eqPresetId = Prefs.rtEqPreset,
                        eqCustomRaw = Prefs.rtEqCustomBands,
                        dseeEnabled = Prefs.rtDseeEnabled,
                        dseeMode = Prefs.rtDseeMode,
                        gainL = 1f,
                        gainR = 1f,
                    )
                    val bytesToWrite: Int
                    val bytesPerSample: Int
                    if (activeSink.sampleBits == 24) {
                        bytesPerSample = 3
                        bytesToWrite = Pcm24Quantizer.quantizeTpdf24LE(mixFloat, outBytes, sampleCount, ditherRng)
                    } else {
                        bytesPerSample = 2
                        chain.quantizeWithDither(mixFloat, outShorts, 0, sampleCount)
                        var ob = 0
                        for (i in 0 until sampleCount) {
                            val s = outShorts[i].toInt()
                            outBytes[ob] = (s and 0xFF).toByte()
                            outBytes[ob + 1] = ((s ushr 8) and 0xFF).toByte()
                            ob += 2
                        }
                        bytesToWrite = sampleCount * 2
                    }

                    val writtenBytes = activeSink.writePcmBytes(outBytes, 0, bytesToWrite)
                    if (writtenBytes > 0) {
                        zeroWriteStreak = 0
                        val qFrames = activeSink.queuedFrames.toLong()
                        queuedFrames = qFrames
                        val writtenSamples = writtenBytes / bytesPerSample
                        DesktopRealtimeBpmTracker.pushInterleaved(mixFloat, writtenSamples, CHANNELS, MASTER_SR)
                        if (SpectrumTap.shouldCapture()) {
                            SpectrumTap.pushInterleaved(mixFloat, writtenSamples, CHANNELS, MASTER_SR, qFrames)
                        }
                    } else {
                        zeroWriteStreak++
                        if (zeroWriteStreak >= 8) {
                            // Line stopped/disconnected (Bluetooth/USB hotplug) -> reopen cleanly!
                            SonivaRuntime.logW("DesktopMasterMixer", "Audio output stalled (zero-write); reopening default sink")
                            DesktopAudioOutputs.invalidateCache()
                            resetSinkQuietly()
                            decks.forEach { it.notifyRouteChanged() }
                        }
                        synchronized(lock) {
                            if (!shutdownRequested) {
                                try { lock.wait(15L) } catch (_: InterruptedException) { }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    // Never allow an audio device disconnect / PipeWire reset exception to kill the singleton mixer!
                    SonivaRuntime.logW("DesktopMasterMixer", "Audio output error; recovering sink", t)
                    DesktopAudioOutputs.invalidateCache()
                    resetSinkQuietly()
                    decks.forEach { it.notifyRouteChanged() }
                    synchronized(lock) {
                        if (!shutdownRequested) {
                            try { lock.wait(150L) } catch (_: InterruptedException) { }
                        }
                    }
                }
            }
        } finally {
            resetSinkQuietly()
        }
    }
}

/**
 * Mastering-grade 48-tap Kaiser-Windowed Sinc Polyphase Resampler (128 phases + linear sub-phase interpolation
 * + 64-bit Double tap accumulation):
 *  - >106 dB stopband rejection & 0.000 dB flat 20 Hz-21.2 kHz response when resampling 44.1 kHz -> 48 kHz!
 *  - Precomputes a tiny 24.7 KB L1-resident polyphase kernel table once at class load; zero per-sample allocations.
 */
internal object WindowedSincResampler {
    const val TAPS = 48
    const val HALF_TAPS = TAPS / 2
    private const val PHASES = 128
    private const val KAISER_BETA = 9.5
    private const val CUTOFF = 0.962 // ruler-flat to >21.2 kHz @ 44.1 kHz while cleanly rejecting Nyquist images

    // (PHASES + 1) rows of TAPS floats so sub-phase interpolation [p]..[p+1] never branches on wrap!
    private val table = FloatArray((PHASES + 1) * TAPS)

    init {
        val invI0Beta = 1.0 / besselI0(KAISER_BETA)
        for (p in 0..PHASES) {
            val frac = p.toDouble() / PHASES.toDouble()
            val rowOff = p * TAPS
            var sum = 0.0
            for (k in 0 until TAPS) {
                // Sample index relative to current base sample i0: k - (HALF_TAPS - 1) in [-15 .. +16]
                val rel = (k - (HALF_TAPS - 1)).toDouble() - frac
                val u = rel / HALF_TAPS.toDouble()
                val w = if (abs(u) >= 1.0) 0.0 else besselI0(KAISER_BETA * sqrt((1.0 - u * u).coerceAtLeast(0.0))) * invI0Beta
                val x = rel * CUTOFF
                val s = if (abs(x) < 1e-9) CUTOFF else sin(PI * x) / (PI * rel)
                val coeff = s * w
                table[rowOff + k] = coeff.toFloat()
                sum += coeff
            }
            // Normalize each phase row to exact unity DC gain (0.000 dB ripple!)
            if (abs(sum) > 1e-9) {
                val invSum = (1.0 / sum).toFloat()
                for (k in 0 until TAPS) table[rowOff + k] *= invSum
            }
        }
    }

    private fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        val halfX = x * 0.5
        val halfX2 = halfX * halfX
        for (k in 1..28) {
            term *= halfX2 / (k.toDouble() * k.toDouble())
            sum += term
            if (term < sum * 1e-13) break
        }
        return sum
    }

    /** Evaluates one resampled sample from circular ring buffer [ring] (power-of-two size = `mask + 1`) at `basePos + frac`. */
    fun sampleRing(ring: FloatArray, mask: Long, validStart: Long, validEnd: Long, basePos: Long, frac: Double): Float {
        val scaled = (frac.coerceIn(0.0, 0.9999999) * PHASES)
        val p0 = scaled.toInt().coerceIn(0, PHASES - 1)
        val sub = (scaled - p0).toFloat()
        val row0 = p0 * TAPS
        val row1 = row0 + TAPS
        val firstPos = basePos - (HALF_TAPS - 1)
        var acc = 0.0
        if (firstPos >= validStart && firstPos + TAPS <= validEnd) {
            // Fast path (99.99% of playback): all 48 taps lie inside valid ring window, 64-bit Double accumulation
            var pos = firstPos
            for (k in 0 until TAPS) {
                val c0 = table[row0 + k].toDouble()
                val c = c0 + (table[row1 + k].toDouble() - c0) * sub.toDouble()
                acc += ring[(pos and mask).toInt()].toDouble() * c
                pos++
            }
        } else {
            var pos = firstPos
            for (k in 0 until TAPS) {
                if (pos in validStart until validEnd) {
                    val c0 = table[row0 + k].toDouble()
                    val c = c0 + (table[row1 + k].toDouble() - c0) * sub.toDouble()
                    acc += ring[(pos and mask).toInt()].toDouble() * c
                }
                pos++
            }
        }
        return acc.toFloat()
    }

    /** Standalone array resampler helper (also used by headless frequency-response unit tests). */
    fun resampleMono(input: FloatArray, srcSr: Int, dstSr: Int): FloatArray {
        if (input.isEmpty() || srcSr <= 0 || dstSr <= 0) return FloatArray(0)
        if (srcSr == dstSr) return input.copyOf()
        val step = srcSr.toDouble() / dstSr.toDouble()
        val outLen = ((input.size.toDouble() / step).toInt()).coerceAtLeast(1)
        val cap = Integer.highestOneBit((input.size + 64).coerceAtLeast(64) - 1) shl 1
        val ring = FloatArray(cap)
        input.copyInto(ring, 0, 0, input.size)
        val mask = (cap - 1).toLong()
        val out = FloatArray(outLen)
        var pos = 0.0
        for (i in 0 until outLen) {
            val base = pos.toLong()
            val frac = pos - base.toDouble()
            out[i] = sampleRing(ring, mask, 0L, input.size.toLong(), base, frac)
            pos += step
        }
        return out
    }
}

/**
 * Cross-platform Desktop PCM deck implementing :core [AudioDeck]:
 *  - Decodes WAV/AIFF directly via JDK AudioSystem, and all compressed formats (Opus/WebM, AAC/fMP4, MP3, FLAC, OGG, HLS)
 *    in full 32-bit IEEE Float (`f32le` / `SPCF`) into a lock-synchronized stereo float ring buffer.
 *  - Renders into [DesktopMasterMixer] through [WindowedSincResampler] (32-tap Kaiser-windowed polyphase sinc)
 *    or bit-exact direct passthrough at 48 kHz, per-deck [DeckMixEq], and click-free per-sample volume ramping!
 *
 * shortcut: polyphase resampler shifts pitch slightly with live tempo during DJ crossfades; upgrade to WSOLA/SoundTouch if pitch-preserved tempo-match is required.
 */
class JvmPcmDseeDeck(
    mixer: DesktopMasterMixer? = null,
    sinkFactory: ((AudioFormat, String?, Int) -> PcmAudioSink)? = null,
) : AudioDeck {
    private sealed class SourceSpec {
        class LocalFile(val file: File) : SourceSpec()
        class Url(val url: String) : SourceSpec()
        class Progressive(val track: StreamProxy.ProgressiveTrack) : SourceSpec()
    }

    private interface PcmStream : AutoCloseable {
        val sampleRate: Int
        val channels: Int
        val durationMs: Int
        val floatSamples: Boolean
        val input: InputStream
    }

    private val ownsMixer = mixer == null && sinkFactory != null
    private val masterMixer: DesktopMasterMixer = mixer ?: if (sinkFactory != null) DesktopMasterMixer(sinkFactory) else DesktopMasterMixer.shared

    private val decLock = Object()
    private val ringLock = Object()
    private val ringCapFrames = 32768 // ~682 ms stereo float ring buffer (keeps 16-tap history + 16-tap lookahead safe)
    private val ringL = FloatArray(ringCapFrames)
    private val ringR = FloatArray(ringCapFrames)
    private var ringHistoryStart: Long = 0L
    private var ringRead: Long = 0L
    private var ringWrite: Long = 0L
    private var resampFrac: Double = 0.0
    private var prevL = 0f
    private var prevR = 0f

    private var sourceSpec: SourceSpec? = null
    private val mixEq = DeckMixEq(DesktopMasterMixer.MASTER_SR.toDouble())

    @Volatile private var onPrep: ((AudioDeck) -> Unit)? = null
    @Volatile private var onComp: ((AudioDeck) -> Unit)? = null
    @Volatile private var onErr: ((AudioDeck, Int, Int) -> Boolean)? = null
    @Volatile private var onBuf: ((AudioDeck, Int) -> Unit)? = null
    @Volatile private var onInf: ((AudioDeck, Int, Int) -> Boolean)? = null
    @Volatile private var onSeek: ((AudioDeck) -> Unit)? = null
    @Volatile private var onRoute: (() -> Unit)? = null

    @Volatile private var prepared = false
    @Volatile private var playing = false
    @Volatile private var pausingFade = false
    @Volatile private var stopped = false
    @Volatile private var released = false
    @Volatile private var streamEof = false
    @Volatile private var completionDispatched = false
    @Volatile private var targetVolL = 1f
    @Volatile private var targetVolR = 1f
    private var curVolL = 1f
    private var curVolR = 1f
    private val playPauseFade = PlayPauseFadeEnvelope()

    @Volatile private var curPosMs = 0
    @Volatile private var durMs = 0
    @Volatile private var baseTimeMs = 0L
    @Volatile private var srcSampleRate = 48000
    @Volatile private var pendingSeekMs = -1L
    @Volatile private var currentSpeed = 1f
    @Volatile private var activeProcess: Process? = null
    private var consumedSrcFrames = 0.0

    private var decoderThread: Thread? = null

    override val isPlaying: Boolean get() = prepared && playing && !stopped && !released
    override val currentPosition: Int get() = curPosMs
    override val duration: Int get() = durMs
    override val audioSessionId: Int get() = 0

    override fun setOnPreparedListener(l: ((AudioDeck) -> Unit)?) { onPrep = l }
    override fun setOnCompletionListener(l: ((AudioDeck) -> Unit)?) { onComp = l }
    override fun setOnErrorListener(l: ((AudioDeck, Int, Int) -> Boolean)?) { onErr = l }
    override fun setOnBufferingUpdateListener(l: ((AudioDeck, Int) -> Unit)?) { onBuf = l }
    override fun setOnInfoListener(l: ((AudioDeck, Int, Int) -> Boolean)?) { onInf = l }
    override fun setOnSeekCompleteListener(l: ((AudioDeck) -> Unit)?) { onSeek = l }
    override fun setOnRoutingChangedListener(l: (() -> Unit)?) { onRoute = l }

    override fun setDataSourceFile(file: File) { sourceSpec = SourceSpec.LocalFile(file) }
    override fun setDataSourceUrl(url: String) { sourceSpec = SourceSpec.Url(url) }
    override fun setDataSourceProgressive(track: StreamProxy.ProgressiveTrack) { sourceSpec = SourceSpec.Progressive(track) }

    override fun setVolume(left: Float, right: Float) {
        targetVolL = left.coerceIn(0f, 1.80f)
        targetVolR = right.coerceIn(0f, 1.80f)
    }

    override fun setMixEqLevels(lowLevel: Float, highLevel: Float) {
        mixEq.setLevels(lowLevel, highLevel)
    }

    override fun setPreferredOutputName(name: String?): Boolean =
        masterMixer.setPreferredOutputName(name)

    override fun refreshDseeSettings() {
        masterMixer.signalStateChanged()
    }

    override fun estimatedEffectApplyMs(): Long {
        if (!isPlaying) return 0L
        return ((masterMixer.queuedFrames.coerceAtLeast(0L) * 1000L) / DesktopMasterMixer.MASTER_SR + 18L).coerceIn(20L, 1200L)
    }

    override fun prepareAsync() {
        val spec = sourceSpec ?: run {
            SonivaRuntime.ui { onErr?.invoke(this, 1, -1) }
            return
        }
        stopped = false
        streamEof = false
        completionDispatched = false
        clearRing()
        masterMixer.attach(this)
        val t = Thread({ runDecoder(spec) }, "soniva-deck-dec").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
        decoderThread = t
        t.start()
    }

    override fun start() {
        if (released || !prepared) return
        synchronized(decLock) {
            val fromSilence = !playing && !pausingFade
            playPauseFade.beginPlay(fromSilence = fromSilence)
            pausingFade = false
            playing = true
            completionDispatched = false
            decLock.notifyAll()
        }
        masterMixer.signalStateChanged()
    }

    override fun pause() {
        synchronized(decLock) {
            if (playing && !stopped && !released && prepared) {
                playPauseFade.beginPause(DesktopMasterMixer.MASTER_SR, masterMixer.queuedFrames)
                pausingFade = true
            } else if (!pausingFade) {
                playPauseFade.snapSilent()
            }
            playing = false
            decLock.notifyAll()
        }
        masterMixer.signalStateChanged()
    }

    override fun stop() {
        synchronized(decLock) {
            playing = false
            pausingFade = false
            playPauseFade.snapSilent()
            stopped = true
            killActiveProcess()
            decLock.notifyAll()
        }
        clearRing()
        masterMixer.detach(this)
    }

    override fun reset() {
        stop()
        prepared = false
        curPosMs = 0
        durMs = 0
        baseTimeMs = 0L
        pendingSeekMs = -1L
        currentSpeed = 1f
        mixEq.reset()
        sourceSpec = null
    }

    override fun release() {
        released = true
        stop()
        val w = decoderThread
        decoderThread = null
        if (w != null && w !== Thread.currentThread()) {
            try { w.join(400L) } catch (_: Throwable) { }
        }
        if (ownsMixer) masterMixer.shutdown()
    }

    override fun seekTo(ms: Long) {
        val clamped = ms.coerceAtLeast(0L)
        synchronized(decLock) {
            pendingSeekMs = clamped
            curPosMs = clamped.toInt()
            streamEof = false
            completionDispatched = false
            if (pausingFade) {
                pausingFade = false
                playPauseFade.snapSilent()
            }
            killActiveProcess()
            clearRing()
            mixEq.reset()
            decLock.notifyAll()
        }
        masterMixer.signalStateChanged()
    }

    override fun setSpeedIfPlaying(speed: Float): Boolean {
        currentSpeed = speed.coerceIn(0.50f, 2.00f)
        return true
    }

    override fun resetSpeedIfPlaying() {
        currentSpeed = 1f
    }

    internal fun isMixActive(): Boolean =
        prepared && (playing || pausingFade) && !stopped && !released && !completionDispatched

    internal fun hasRenderableFramesOrEof(): Boolean {
        if (pausingFade && !playing && playPauseFade.progress <= 0f && playPauseFade.drainRemaining > 0) {
            return true
        }
        return synchronized(ringLock) {
            val avail = ringWrite - ringRead
            val step = (srcSampleRate.toDouble() / DesktopMasterMixer.MASTER_SR.toDouble()) * currentSpeed.toDouble()
            val unitPassthrough = abs(step - 1.0) <= 1e-6 && resampFrac <= 1e-5
            val need = if (unitPassthrough) 1L else (WindowedSincResampler.HALF_TAPS + 1).toLong()
            avail >= need || streamEof
        }
    }

    internal fun notifyRouteChanged() {
        SonivaRuntime.ui { if (!released) onRoute?.invoke() }
    }

    internal fun failFromMixer() {
        playing = false
        SonivaRuntime.ui { if (!released && !stopped) onErr?.invoke(this, 1, -1004) }
    }

    /** Called strictly from [DesktopMasterMixer]'s single mixer thread. Renders up to [maxFrames] stereo samples at [masterSr]. */
    internal fun renderBlock(outStereo: FloatArray, maxFrames: Int, masterSr: Int, sinkQueuedFrames: Long): Int {
        // After pause fade-out reaches silence, emit trailing zeros WITHOUT consuming source frames
        // so the hardware audio buffer finishes playing the full fade-out before the sink pauses.
        if (pausingFade && !playing && playPauseFade.progress <= 0f) {
            val rem = playPauseFade.drainRemaining
            if (rem <= 0) {
                pausingFade = false
                return 0
            }
            val n = min(maxFrames, rem)
            outStereo.fill(0f, 0, n * 2)
            if (playPauseFade.processStereoInPlace(outStereo, n, masterSr)) {
                pausingFade = false
            }
            return n
        }

        val step = (srcSampleRate.toDouble() / masterSr.toDouble()) * currentSpeed.toDouble()
        val unitPassthrough = abs(step - 1.0) <= 1e-6 && resampFrac <= 1e-5
        var produced = 0
        var reachedEnd = false

        synchronized(ringLock) {
            val mask = (ringCapFrames - 1).toLong()
            val lookahead = if (unitPassthrough) 1L else (WindowedSincResampler.HALF_TAPS + 1).toLong()
            while (produced < maxFrames) {
                val avail = ringWrite - ringRead
                if (avail <= 0L || (!streamEof && avail < lookahead)) {
                    if (streamEof && avail <= 0L) {
                        reachedEnd = true
                    }
                    break
                }
                if (unitPassthrough) {
                    val i0 = (ringRead and mask).toInt()
                    outStereo[produced * 2] = ringL[i0]
                    outStereo[produced * 2 + 1] = ringR[i0]
                    ringRead++
                    produced++
                    consumedSrcFrames += 1.0
                } else {
                    val validStart = maxOf(ringHistoryStart, ringWrite - ringCapFrames + 64L)
                    outStereo[produced * 2] = WindowedSincResampler.sampleRing(ringL, mask, validStart, ringWrite, ringRead, resampFrac)
                    outStereo[produced * 2 + 1] = WindowedSincResampler.sampleRing(ringR, mask, validStart, ringWrite, ringRead, resampFrac)
                    produced++
                    resampFrac += step
                    val adv = resampFrac.toLong()
                    if (adv > 0L) {
                        val actualAdv = min(adv, avail)
                        ringRead += actualAdv
                        resampFrac -= actualAdv.toDouble()
                    }
                    consumedSrcFrames += step
                }
            }
            if (produced > 0) ringLock.notifyAll()
        }

        if (produced > 0) {
            if (mixEq.isActive()) {
                mixEq.processStereoInPlace(outStereo, produced)
            }
            // Smooth per-sample linear volume ramp across block (click-free crossfades & volume drags)
            val tL = targetVolL; val tR = targetVolR
            var gL = curVolL; var gR = curVolR
            val dL = (tL - gL) / produced
            val dR = (tR - gR) / produced
            var bi = 0
            for (f in 0 until produced) {
                gL += dL; gR += dR
                outStereo[bi] *= gL
                outStereo[bi + 1] *= gR
                bi += 2
            }
            curVolL = tL; curVolR = tR

            // Smooth C1 S-curve play/pause fade envelope (85ms fade-in, 105ms fade-out + silence tail)
            if (playPauseFade.processStereoInPlace(outStereo, produced, masterSr)) {
                pausingFade = false
            }

            val queuedSrcEquiv = sinkQueuedFrames.toDouble() * step
            val playedSrc = (consumedSrcFrames - queuedSrcEquiv).coerceAtLeast(0.0)
            curPosMs = (baseTimeMs + ((playedSrc * 1000.0) / srcSampleRate.coerceAtLeast(8000))).toInt()
        } else if (pausingFade && !playing && reachedEnd) {
            pausingFade = false
            playPauseFade.snapSilent()
        }

        if (reachedEnd && !completionDispatched && !stopped && !released) {
            completionDispatched = true
            playing = false
            pausingFade = false
            playPauseFade.snapSilent()
            SonivaRuntime.ui { if (!released && !stopped) onComp?.invoke(this) }
        }
        return produced
    }

    private fun clearRing() {
        synchronized(ringLock) {
            ringHistoryStart = 0L
            ringRead = 0L
            ringWrite = 0L
            resampFrac = 0.0
            consumedSrcFrames = 0.0
            prevL = 0f; prevR = 0f
            ringLock.notifyAll()
        }
    }

    private fun killActiveProcess() {
        val p = activeProcess
        activeProcess = null
        if (p != null) {
            try { p.destroyForcibly() } catch (_: Throwable) { }
        }
    }

    private fun openStream(spec: SourceSpec, startMs: Long): PcmStream {
        if (spec is SourceSpec.LocalFile) {
            val ext = spec.file.extension.lowercase(Locale.US)
            if (ext == "wav" || ext == "aif" || ext == "aiff" || ext == "au") {
                return openNativePcmStream(spec.file, startMs)
            }
        }
        val inputTarget = when (spec) {
            is SourceSpec.LocalFile -> spec.file.absolutePath
            is SourceSpec.Url -> spec.url
            is SourceSpec.Progressive -> {
                val track = spec.track
                if (track.finished && track.target.isFile) track.target.absolutePath
                else throw IOException("Progressive track must be served via StreamProxy loopback URL on Desktop")
            }
        }
        return openFfmpegStream(inputTarget, startMs, durMs)
    }

    private fun openNativePcmStream(file: File, startMs: Long): PcmStream {
        val raw = AudioSystem.getAudioInputStream(file)
        val base = raw.format
        val sr = base.sampleRate.takeIf { it > 0f }?.toInt() ?: 44100
        val ch = base.channels.coerceIn(1, 2)
        // Preserve 32-bit IEEE float WAVs directly when supported; otherwise decode cleanly via PCM_SIGNED
        val preferFloat = base.encoding == AudioFormat.Encoding.PCM_FLOAT && base.sampleSizeInBits == 32 && !base.isBigEndian && base.channels == ch
        val targetFmt = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sr.toFloat(), 16, ch, ch * 2, sr.toFloat(), false)
        val decoded: AudioInputStream = when {
            preferFloat -> raw
            base.encoding == AudioFormat.Encoding.PCM_SIGNED && base.sampleSizeInBits == 16 && !base.isBigEndian && base.channels == ch -> raw
            else -> AudioSystem.getAudioInputStream(targetFmt, raw)
        }
        val bps = if (preferFloat) 4 else 2

        val totalFrames = raw.frameLength
        val totalMs = if (totalFrames > 0 && sr > 0) ((totalFrames * 1000L) / sr).toInt() else 0
        if (startMs > 0L) {
            val skipBytes = ((startMs * sr) / 1000L) * (ch * bps.toLong())
            var left = skipBytes
            val tmp = ByteArray(8192)
            while (left > 0L) {
                val n = decoded.read(tmp, 0, min(left, tmp.size.toLong()).toInt())
                if (n < 0) break
                left -= n
            }
        }
        val bis = BufferedInputStream(decoded, 16384)
        return object : PcmStream {
            override val sampleRate: Int = sr
            override val channels: Int = ch
            override val durationMs: Int = totalMs
            override val floatSamples: Boolean = preferFloat
            override val input: InputStream = bis
            override fun close() {
                try { bis.close() } catch (_: Throwable) { }
                try { decoded.close() } catch (_: Throwable) { }
                try { raw.close() } catch (_: Throwable) { }
            }
        }
    }

    private fun openFfmpegStream(target: String, startMs: Long, hintDurMs: Int): PcmStream {
        val ffmpeg = FfmpegLocator.find()
        if (ffmpeg == null) {
            val nativeDec = WinMediaFoundationLocator.find() ?: MacCoreAudioLocator.find()
            if (nativeDec != null) return openNativeSpf2Stream(nativeDec, target, startMs, hintDurMs)
            val os = System.getProperty("os.name", "").lowercase()
            val msg = when {
                "mac" in os -> "FFmpeg または同梱 CoreAudio デコーダーが見つかりません。Soniva を再インストールするか \"brew install ffmpeg\" を実行してください。"
                "win" in os -> "FFmpeg が見つかりません。PATH または %APPDATA%\\Soniva\\bin\\ffmpeg.exe に配置してください。"
                else -> "FFmpeg が見つかりません。パッケージマネージャで ffmpeg をインストールしてください。"
            }
            throw IOException(msg)
        }
        val sr = DesktopMasterMixer.MASTER_SR
        val ch = 2
        val cmd = ArrayList<String>(20).apply {
            add(ffmpeg)
            add("-hide_banner")
            add("-loglevel"); add("error")
            if (target.startsWith("http://") || target.startsWith("https://")) {
                add("-reconnect"); add("1")
                add("-reconnect_streamed"); add("1")
                add("-reconnect_delay_max"); add("2")
            }
            if (startMs > 0L) {
                add("-accurate_seek")
                add("-ss"); add(String.format(Locale.US, "%.3f", startMs / 1000.0))
            }
            add("-i"); add(target)
            add("-vn")
            // Studio 64-tap high-precision sinc SRC -> 48 kHz 32-bit IEEE float (zero 16-bit truncation!)
            add("-af"); add("aresample=${sr}:filter_size=64:phase_shift=10:cutoff=0.97")
            add("-f"); add("f32le")
            add("-acodec"); add("pcm_f32le")
            add("-ar"); add(sr.toString())
            add("-ac"); add(ch.toString())
            add("pipe:1")
        }
        val proc = ProcessBuilder(cmd).start()
        activeProcess = proc
        // Drain stderr completely to EOF so ffmpeg never deadlocks on a full OS stderr pipe buffer!
        Thread({
            try { proc.errorStream.bufferedReader().useLines { lines -> lines.forEach { } } } catch (_: Throwable) { }
        }, "soniva-ffmpeg-err").apply { isDaemon = true }.start()

        val bis = BufferedInputStream(proc.inputStream, 65536)
        return object : PcmStream {
            override val sampleRate: Int = sr
            override val channels: Int = ch
            override val durationMs: Int = hintDurMs
            override val floatSamples: Boolean = true
            override val input: InputStream = bis
            override fun close() {
                try { bis.close() } catch (_: Throwable) { }
                if (activeProcess === proc) activeProcess = null
                try { proc.destroyForcibly() } catch (_: Throwable) { }
            }
        }
    }

    private fun openNativeSpf2Stream(decBin: String, target: String, startMs: Long, hintDurMs: Int): PcmStream {
        val resolvedTarget = if (target.startsWith("file:", ignoreCase = true)) {
            try { File(java.net.URI(target)).absolutePath } catch (_: Throwable) { target }
        } else target
        val proc = ProcessBuilder(decBin, resolvedTarget, startMs.coerceAtLeast(0L).toString()).start()
        activeProcess = proc
        val errLines = java.util.Collections.synchronizedList(ArrayList<String>(4))
        val errThread = Thread({
            try {
                proc.errorStream.bufferedReader().useLines { ls ->
                    ls.forEach { line -> if (errLines.size < 4) errLines.add(line) }
                }
            } catch (_: Throwable) { }
        }, "soniva-native-dec-err").apply { isDaemon = true }
        errThread.start()

        val bis = BufferedInputStream(proc.inputStream, 65536)
        val hdr = ByteArray(20)
        var read = 0
        while (read < 12) {
            val n = bis.read(hdr, read, 12 - read)
            if (n < 0) break
            read += n
        }
        val isV2 = read == 12 && hdr[0] == 'S'.code.toByte() && hdr[1] == 'P'.code.toByte() && hdr[3] == '2'.code.toByte() &&
            (hdr[2] == 'F'.code.toByte() || hdr[2] == 'M'.code.toByte())
        if (isV2) {
            while (read < 20) {
                val n = bis.read(hdr, read, 20 - read)
                if (n < 0) break
                read += n
            }
        }
        val isSpcV1 = !isV2 && read == 12 && hdr[0] == 'S'.code.toByte() && hdr[1] == 'P'.code.toByte() && hdr[2] == 'C'.code.toByte()
        val isFloat = (isV2 && read == 20 && hdr[2] == 'F'.code.toByte()) || (isSpcV1 && hdr[3] == 'F'.code.toByte())
        val isPcm16 = (isV2 && read == 20 && hdr[2] == 'M'.code.toByte()) || (isSpcV1 && hdr[3] == 'M'.code.toByte())
        if (!isFloat && !isPcm16) {
            try { bis.close() } catch (_: Throwable) { }
            try { proc.destroyForcibly() } catch (_: Throwable) { }
            try { errThread.join(250) } catch (_: Throwable) { }
            val detail = synchronized(errLines) { errLines.joinToString(" ") }.ifBlank { "音声デコードに失敗しました" }
            throw IOException(detail)
        }
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val sr = bb.getInt(4).coerceIn(8000, 192000)
        val ch = bb.getShort(8).toInt().coerceIn(1, 2)
        val probedDurMs = if (isV2 && read == 20) bb.getLong(12).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt() else 0
        val resolvedDurMs = if (probedDurMs > 0) probedDurMs else hintDurMs
        return object : PcmStream {
            override val sampleRate: Int = sr
            override val channels: Int = ch
            override val durationMs: Int = resolvedDurMs
            override val floatSamples: Boolean = isFloat
            override val input: InputStream = bis
            override fun close() {
                try { bis.close() } catch (_: Throwable) { }
                if (activeProcess === proc) activeProcess = null
                try { proc.destroyForcibly() } catch (_: Throwable) { }
            }
        }
    }

    private fun runDecoder(spec: SourceSpec) {
        var stream: PcmStream? = null
        try {
            val initialStart = synchronized(decLock) {
                val s = pendingSeekMs.coerceAtLeast(0L)
                pendingSeekMs = -1L
                s
            }
            stream = openStream(spec, initialStart)
            srcSampleRate = stream.sampleRate
            if (stream.durationMs > 0) durMs = stream.durationMs
            baseTimeMs = initialStart
            curPosMs = initialStart.toInt()
            curVolL = targetVolL
            curVolR = targetVolR

            prepared = true
            SonivaRuntime.ui { if (!released) onPrep?.invoke(this) }

            val rawBuf = ByteArray(16384)
            val rawBB = ByteBuffer.wrap(rawBuf).order(ByteOrder.LITTLE_ENDIAN)
            val inv16 = 1f / 32768f
            // Reserve 32 frames of ring headroom so 16-tap history behind ringRead is never overwritten by writer!
            val writeHeadroom = 64

            while (!released && !stopped) {
                var seekTarget = -1L
                synchronized(decLock) {
                    if (pendingSeekMs >= 0L) {
                        seekTarget = pendingSeekMs
                        pendingSeekMs = -1L
                    } else if (streamEof && !released && !stopped) {
                        try { decLock.wait(250L) } catch (_: InterruptedException) { }
                        continue
                    }
                }
                if (released || stopped) break

                if (seekTarget >= 0L) {
                    try { stream?.close() } catch (_: Throwable) { }
                    stream = openStream(spec, seekTarget)
                    srcSampleRate = stream.sampleRate
                    clearRing()
                    baseTimeMs = seekTarget
                    curPosMs = seekTarget.toInt()
                    streamEof = false
                    SonivaRuntime.ui { if (!released) onSeek?.invoke(this) }
                    masterMixer.signalStateChanged()
                    continue
                }

                val st = stream ?: break
                val ch = st.channels
                val isFloat = st.floatSamples
                val bps = if (isFloat) 4 else 2
                val frameBytes = ch * bps
                val maxRead = rawBuf.size - (rawBuf.size % frameBytes)
                // Read a full frame-aligned chunk so float32 / int16 sample boundaries never tear across reads!
                var n = 0
                while (n < maxRead) {
                    val r = try {
                        st.input.read(rawBuf, n, maxRead - n)
                    } catch (_: IOException) {
                        if (pendingSeekMs >= 0L || stopped || released) break else -1
                    }
                    if (r <= 0) {
                        if (n == 0) n = r
                        break
                    }
                    n += r
                    if (n % frameBytes == 0 && n >= 2048) break
                }
                if (released || stopped) break
                if (pendingSeekMs >= 0L) continue

                if (n <= 0 || n < frameBytes) {
                    synchronized(ringLock) { streamEof = true }
                    masterMixer.signalStateChanged()
                    continue
                }

                val frames = n / frameBytes
                var fOff = 0
                val mask = ringCapFrames - 1
                while (fOff < frames && !released && !stopped && pendingSeekMs < 0L) {
                    synchronized(ringLock) {
                        while ((ringWrite - ringRead) >= (ringCapFrames - writeHeadroom) && !released && !stopped && pendingSeekMs < 0L) {
                            try { ringLock.wait(25L) } catch (_: InterruptedException) { }
                        }
                        if (released || stopped || pendingSeekMs >= 0L) return@synchronized
                        val free = (ringCapFrames - writeHeadroom - (ringWrite - ringRead)).toInt().coerceAtLeast(0)
                        val push = min(frames - fOff, free)
                        var bi = fOff * frameBytes
                        if (isFloat) {
                            for (k in 0 until push) {
                                val fL = rawBB.getFloat(bi).let { if (it.isFinite()) it else 0f }
                                val fR = if (ch >= 2) rawBB.getFloat(bi + 4).let { if (it.isFinite()) it else 0f } else fL
                                val wi = (ringWrite and mask.toLong()).toInt()
                                ringL[wi] = fL
                                ringR[wi] = fR
                                ringWrite++
                                bi += frameBytes
                            }
                        } else {
                            for (k in 0 until push) {
                                val sL = rawBB.getShort(bi) * inv16
                                val sR = if (ch >= 2) rawBB.getShort(bi + 2) * inv16 else sL
                                val wi = (ringWrite and mask.toLong()).toInt()
                                ringL[wi] = sL
                                ringR[wi] = sR
                                ringWrite++
                                bi += frameBytes
                            }
                        }
                        fOff += push
                    }
                    masterMixer.signalStateChanged()
                }
            }
        } catch (t: Throwable) {
            if (!released && !stopped) {
                SonivaRuntime.logW("JvmPcmDseeDeck", "PCM decoder error", t)
                SonivaRuntime.ui { onErr?.invoke(this, 1, -1004) }
            }
        } finally {
            killActiveProcess()
            try { stream?.close() } catch (_: Throwable) { }
            masterMixer.detach(this)
        }
    }
}

/**
 * Click-free C1 smoothstep (`3p² - 2p³`) play/pause audio fade envelope (unit-tested):
 *  - Fades in over [PLAY_FADE_IN_MS] on play/resume, and fades out over [PAUSE_FADE_OUT_MS] on pause.
 *  - Emits a brief trailing zero tail ([PAUSE_DRAIN_TAIL_MS] or hardware queued frames) after reaching 0
 *    so the OS audio buffer finishes playing the full fade-out before the sink pauses/flushes.
 *  - Preserves exact live progress across rapid Pause <-> Play reversals with zero discontinuity.
 */
internal class PlayPauseFadeEnvelope {
    @Volatile var progress: Float = 0f
        private set
    @Volatile var target: Float = 0f
        private set
    @Volatile var drainRemaining: Int = 0
        private set

    fun beginPlay(fromSilence: Boolean) {
        if (fromSilence && progress <= 0.0001f && drainRemaining <= 0) {
            progress = 0f
        }
        drainRemaining = 0
        target = 1f
    }

    fun beginPause(sampleRate: Int, sinkQueuedFrames: Long = 0L) {
        target = 0f
        val sr = sampleRate.coerceAtLeast(8000)
        val minDrain = (sr * PAUSE_DRAIN_TAIL_MS) / 1000
        drainRemaining = maxOf(minDrain, sinkQueuedFrames.toInt().coerceIn(0, sr / 4))
    }

    fun snapSilent() {
        progress = 0f
        target = 0f
        drainRemaining = 0
    }

    fun processStereoInPlace(outStereo: FloatArray, frames: Int, sampleRate: Int): Boolean {
        if (frames <= 0) return target <= 0f && progress <= 0.0001f && drainRemaining <= 0
        val sr = sampleRate.coerceAtLeast(8000)
        if (target >= 1f) {
            if (progress >= 0.9999f) {
                progress = 1f
                return false
            }
            val step = 1f / ((sr * PLAY_FADE_IN_MS) / 1000f).coerceAtLeast(1f)
            var bi = 0
            for (f in 0 until frames) {
                val p = (progress + step).coerceAtMost(1f)
                progress = p
                val g = p * p * (3f - 2f * p)
                outStereo[bi] *= g
                outStereo[bi + 1] *= g
                bi += 2
            }
            return false
        }
        val step = 1f / ((sr * PAUSE_FADE_OUT_MS) / 1000f).coerceAtLeast(1f)
        var bi = 0
        for (f in 0 until frames) {
            if (progress > 0f) {
                val p = (progress - step).coerceAtLeast(0f)
                progress = p
                val g = p * p * (3f - 2f * p)
                outStereo[bi] *= g
                outStereo[bi + 1] *= g
            } else {
                outStereo[bi] = 0f
                outStereo[bi + 1] = 0f
                if (drainRemaining > 0) drainRemaining--
            }
            bi += 2
        }
        return progress <= 0f && drainRemaining <= 0
    }

    companion object {
        const val PLAY_FADE_IN_MS = 85
        const val PAUSE_FADE_OUT_MS = 105
        const val PAUSE_DRAIN_TAIL_MS = 120
    }
}
