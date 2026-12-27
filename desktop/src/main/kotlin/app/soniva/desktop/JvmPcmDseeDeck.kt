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
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs
import kotlin.math.min

/** Discovers available OS audio output devices (Windows / macOS / Linux) via JDK Sound API. */
object DesktopAudioOutputs {
    val DEFAULT_FORMAT = AudioFormat(48000f, 16, 2, true, false)

    fun listOutputNames(): List<String> {
        val info = DataLine.Info(SourceDataLine::class.java, DEFAULT_FORMAT)
        return AudioSystem.getMixerInfo().mapNotNull { mi ->
            try {
                val m = AudioSystem.getMixer(mi)
                if (m.isLineSupported(info)) mi.name else null
            } catch (_: Throwable) { null }
        }.distinct()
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
}

/** Locates a usable ffmpeg binary across Windows, macOS, and Linux (env override -> bundled -> PATH -> standard locations). */
object FfmpegLocator {
    @Volatile private var cached: String? = null

    fun find(): String? {
        cached?.let { if (File(it).isFile || it == "ffmpeg" || it == "ffmpeg.exe") return it }
        val isWin = System.getProperty("os.name", "").lowercase().contains("win")
        val exe = if (isWin) "ffmpeg.exe" else "ffmpeg"

        // 1) Explicit env override
        System.getenv("SONIVA_FFMPEG")?.trim()?.takeIf { it.isNotEmpty() }?.let { p ->
            if (File(p).isFile) { cached = p; return p }
        }
        // 2) Bundled beside app jar/distribution or in Soniva filesDir/bin
        val localCandidates = listOf(
            File(SonivaRuntime.filesDir, "bin/$exe"),
            File("bin/$exe"),
            File(exe),
        )
        for (f in localCandidates) {
            if (f.isFile && f.canExecute()) { cached = f.absolutePath; return cached }
        }
        // 3) PATH scan
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val f = File(dir, exe)
            if (f.isFile && f.canExecute()) { cached = f.absolutePath; return cached }
        }
        // 4) Common OS install locations
        val osCandidates = if (isWin) listOf(
            "C:\\ffmpeg\\bin\\ffmpeg.exe",
            "C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe",
            "${System.getenv("LOCALAPPDATA")}\\Microsoft\\WinGet\\Links\\ffmpeg.exe",
            "${System.getProperty("user.home")}\\scoop\\shims\\ffmpeg.exe",
            "C:\\ProgramData\\chocolatey\\bin\\ffmpeg.exe",
        ) else listOf(
            "/opt/homebrew/bin/ffmpeg",
            "/usr/local/bin/ffmpeg",
            "/usr/bin/ffmpeg",
        )
        for (p in osCandidates) {
            val f = File(p)
            if (f.isFile && f.canExecute()) { cached = f.absolutePath; return cached }
        }
        return null
    }
}

/** Abstract PCM output sink (real SourceDataLine in production; injectable capture sink for headless JVM tests). */
interface PcmAudioSink {
    val bufferFrames: Int
    val queuedFrames: Int
    fun start()
    fun pause()
    fun flush()
    fun drain()
    fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int
    fun close()
}

private class SourceDataLineSink(private val line: SourceDataLine, private val frameBytes: Int) : PcmAudioSink {
    override val bufferFrames: Int get() = (line.bufferSize / frameBytes).coerceAtLeast(1)
    override val queuedFrames: Int get() = ((line.bufferSize - line.available()).coerceAtLeast(0)) / frameBytes
    override fun start() = line.start()
    override fun pause() = line.stop()
    override fun flush() = line.flush()
    override fun drain() = line.drain()
    override fun writePcm16LE(bytes: ByteArray, offset: Int, length: Int): Int = line.write(bytes, offset, length)
    override fun close() {
        try { line.stop() } catch (_: Throwable) { }
        try { line.flush() } catch (_: Throwable) { }
        try { line.close() } catch (_: Throwable) { }
    }
}

/**
 * Cross-platform Desktop PCM deck implementing :core [AudioDeck]:
 *  - Decodes WAV/AIFF directly via JDK AudioSystem, and all compressed formats (Opus/WebM, AAC/fMP4, MP3, FLAC, OGG, HLS)
 *    via FFmpeg pipe (serving [StreamProxy.ProgressiveTrack] through StreamProxy's loopback HTTP server).
 *  - Runs the EXACT same :core [MasterAudioChain] (64-bit 10-band EQ + DSEE + 64-frame Lookahead Limiter + TPDF dither)
 *    and feeds [SpectrumTap] for 60fps audio spectrum sync.
 *  - Outputs directly to JDK [SourceDataLine] (Windows / macOS / Linux) with live device switching.
 *
 * shortcut: FFmpeg runs as a subprocess for compressed formats; upgrade to in-process libavcodec via Java FFM API when sub-5ms seek or zero-spawn gapless crossfade is needed.
 */
class JvmPcmDseeDeck(
    private val sinkFactory: ((AudioFormat, String?, Int) -> PcmAudioSink)? = null,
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
        val input: InputStream
    }

    private val lock = Object()
    private var sourceSpec: SourceSpec? = null

    @Volatile private var onPrep: ((AudioDeck) -> Unit)? = null
    @Volatile private var onComp: ((AudioDeck) -> Unit)? = null
    @Volatile private var onErr: ((AudioDeck, Int, Int) -> Boolean)? = null
    @Volatile private var onBuf: ((AudioDeck, Int) -> Unit)? = null
    @Volatile private var onInf: ((AudioDeck, Int, Int) -> Boolean)? = null
    @Volatile private var onSeek: ((AudioDeck) -> Unit)? = null
    @Volatile private var onRoute: (() -> Unit)? = null

    @Volatile private var prepared = false
    @Volatile private var playing = false
    @Volatile private var stopped = false
    @Volatile private var released = false
    @Volatile private var volL = 1f
    @Volatile private var volR = 1f
    @Volatile private var curPosMs = 0
    @Volatile private var durMs = 0
    @Volatile private var pendingSeekMs = -1L
    @Volatile private var currentSpeed = 1f
    @Volatile private var preferredOutputName: String? = null
    @Volatile private var activeSampleRate = 48000
    @Volatile private var activeQueuedFrames = 0L
    @Volatile private var activeProcess: Process? = null
    @Volatile private var activeSink: PcmAudioSink? = null
    @Volatile private var rebuildOutputRequested = false

    private var worker: Thread? = null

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
        volL = left.coerceIn(0f, 1.80f)
        volR = right.coerceIn(0f, 1.80f)
    }

    override fun setPreferredOutputName(name: String?): Boolean {
        preferredOutputName = name
        rebuildOutputRequested = true
        synchronized(lock) { lock.notifyAll() }
        return true
    }

    override fun refreshDseeSettings() {
        synchronized(lock) { lock.notifyAll() }
    }

    override fun estimatedEffectApplyMs(): Long {
        if (!isPlaying) return 0L
        val sr = activeSampleRate.coerceAtLeast(16000)
        return ((activeQueuedFrames.coerceAtLeast(0L) * 1000L) / sr + 20L).coerceIn(25L, 1200L)
    }

    override fun prepareAsync() {
        val spec = sourceSpec ?: run {
            SonivaRuntime.ui { onErr?.invoke(this, 1, -1) }
            return
        }
        stopped = false
        val t = Thread({ runPipeline(spec) }, "soniva-desktop-pcm").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
        worker = t
        t.start()
    }

    override fun start() {
        if (released || !prepared) return
        synchronized(lock) {
            playing = true
            try { activeSink?.start() } catch (_: Throwable) { }
            lock.notifyAll()
        }
    }

    override fun pause() {
        synchronized(lock) {
            playing = false
            try { activeSink?.pause() } catch (_: Throwable) { }
            lock.notifyAll()
        }
    }

    override fun stop() {
        synchronized(lock) {
            playing = false
            stopped = true
            try { activeSink?.pause(); activeSink?.flush() } catch (_: Throwable) { }
            killActiveProcess()
            lock.notifyAll()
        }
    }

    override fun reset() {
        stop()
        prepared = false
        curPosMs = 0
        durMs = 0
        pendingSeekMs = -1L
        sourceSpec = null
    }

    override fun release() {
        released = true
        stop()
        val w = worker
        worker = null
        if (w != null && w !== Thread.currentThread()) {
            try { w.join(400L) } catch (_: Throwable) { }
        }
    }

    override fun seekTo(ms: Long) {
        val clamped = ms.coerceAtLeast(0L)
        synchronized(lock) {
            pendingSeekMs = clamped
            curPosMs = clamped.toInt()
            try { activeSink?.flush() } catch (_: Throwable) { }
            killActiveProcess()
            lock.notifyAll()
        }
    }

    override fun setSpeedIfPlaying(speed: Float): Boolean {
        val c = speed.coerceIn(0.50f, 2.00f)
        if (abs(c - currentSpeed) < 0.002f) return true
        currentSpeed = c
        return true
    }

    override fun resetSpeedIfPlaying() {
        currentSpeed = 1f
    }

    private fun killActiveProcess() {
        val p = activeProcess
        activeProcess = null
        if (p != null) {
            try { p.destroyForcibly() } catch (_: Throwable) { }
        }
    }

    private fun openSink(sampleRate: Int, channels: Int): PcmAudioSink {
        val fmt = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
        val frameBytes = channels * 2
        // ~90ms hardware buffer: low latency for instant DSEE/EQ toggles while underrun-free across Win/macOS/Linux
        val bufBytes = (((sampleRate * 90L) / 1000L).toInt().coerceAtLeast(1024)) * frameBytes
        val custom = sinkFactory
        if (custom != null) return custom(fmt, preferredOutputName, bufBytes)
        val line = DesktopAudioOutputs.openLine(fmt, preferredOutputName, bufBytes)
        return SourceDataLineSink(line, frameBytes)
    }

    private fun openStream(spec: SourceSpec, startMs: Long, speed: Float): PcmStream {
        // Native JDK AudioSystem fast-path for uncompressed WAV / AIFF / AU local files (zero external binaries needed)
        if (spec is SourceSpec.LocalFile && abs(speed - 1f) < 0.002f) {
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
        return openFfmpegStream(inputTarget, startMs, speed, durMs)
    }

    private fun openNativePcmStream(file: File, startMs: Long): PcmStream {
        val raw = AudioSystem.getAudioInputStream(file)
        val base = raw.format
        val sr = base.sampleRate.takeIf { it > 0f }?.toInt() ?: 44100
        val ch = base.channels.coerceIn(1, 2)
        val targetFmt = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sr.toFloat(), 16, ch, ch * 2, sr.toFloat(), false)
        val decoded: AudioInputStream = if (
            base.encoding == AudioFormat.Encoding.PCM_SIGNED &&
            base.sampleSizeInBits == 16 &&
            !base.isBigEndian &&
            base.channels == ch
        ) raw else AudioSystem.getAudioInputStream(targetFmt, raw)

        val totalFrames = raw.frameLength
        val totalMs = if (totalFrames > 0 && sr > 0) ((totalFrames * 1000L) / sr).toInt() else 0
        if (startMs > 0L) {
            val skipBytes = ((startMs * sr) / 1000L) * (ch * 2L)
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
            override val input: InputStream = bis
            override fun close() {
                try { bis.close() } catch (_: Throwable) { }
                try { decoded.close() } catch (_: Throwable) { }
                try { raw.close() } catch (_: Throwable) { }
            }
        }
    }

    private fun openFfmpegStream(target: String, startMs: Long, speed: Float, hintDurMs: Int): PcmStream {
        val ffmpeg = FfmpegLocator.find()
            ?: throw IOException("FFmpeg が見つかりません。PATH または SONIVA_FFMPEG に ffmpeg を配置してください。")
        val sr = 48000
        val ch = 2
        val cmd = ArrayList<String>(16).apply {
            add(ffmpeg)
            add("-hide_banner")
            add("-loglevel"); add("error")
            if (target.startsWith("http://") || target.startsWith("https://")) {
                add("-reconnect"); add("1")
                add("-reconnect_streamed"); add("1")
                add("-reconnect_delay_max"); add("2")
            }
            if (startMs > 0L) {
                add("-ss"); add(String.format(Locale.US, "%.3f", startMs / 1000.0))
            }
            add("-i"); add(target)
            add("-vn")
            if (abs(speed - 1f) > 0.002f) {
                add("-af"); add(String.format(Locale.US, "atempo=%.4f", speed.coerceIn(0.5f, 2.0f)))
            }
            add("-f"); add("s16le")
            add("-acodec"); add("pcm_s16le")
            add("-ar"); add(sr.toString())
            add("-ac"); add(ch.toString())
            add("pipe:1")
        }
        val proc = ProcessBuilder(cmd).start()
        activeProcess = proc
        // Drain stderr asynchronously so FFmpeg can never stall on a full pipe buffer
        val errBuf = StringBuilder()
        Thread({
            try {
                proc.errorStream.bufferedReader().useLines { lines ->
                    lines.take(8).forEach { if (errBuf.length < 512) errBuf.append(it).append('\n') }
                }
            } catch (_: Throwable) { }
        }, "soniva-ffmpeg-err").apply { isDaemon = true }.start()

        val bis = BufferedInputStream(proc.inputStream, 32768)
        return object : PcmStream {
            override val sampleRate: Int = sr
            override val channels: Int = ch
            override val durationMs: Int = hintDurMs
            override val input: InputStream = bis
            override fun close() {
                try { bis.close() } catch (_: Throwable) { }
                if (activeProcess === proc) activeProcess = null
                try { proc.destroyForcibly() } catch (_: Throwable) { }
            }
        }
    }

    private fun runPipeline(spec: SourceSpec) {
        var stream: PcmStream? = null
        var sink: PcmAudioSink? = null
        try {
            var baseTimeMs = 0L
            stream = openStream(spec, 0L, currentSpeed)
            val sr = stream.sampleRate
            val ch = stream.channels
            activeSampleRate = sr
            if (stream.durationMs > 0) durMs = stream.durationMs

            sink = openSink(sr, ch)
            activeSink = sink
            val chain = MasterAudioChain(sr)

            val sliceFrames = 1024 // ~21.3 ms at 48 kHz
            val sliceSamples = sliceFrames * ch
            val rawBytes = ByteArray(sliceSamples * 2)
            val pcmShorts = ShortArray(sliceSamples)
            val floatBuf = FloatArray(sliceSamples)
            val outBytes = ByteArray(sliceSamples * 2)
            var framesEmitted = 0L

            prepared = true
            SonivaRuntime.ui { if (!released) onPrep?.invoke(this) }

            while (!released && !stopped) {
                var seekTarget = -1L
                synchronized(lock) {
                    while (!playing && pendingSeekMs < 0L && !released && !stopped) {
                        try { lock.wait(200L) } catch (_: InterruptedException) { }
                    }
                    if (pendingSeekMs >= 0L) {
                        seekTarget = pendingSeekMs
                        pendingSeekMs = -1L
                    }
                }
                if (released || stopped) break

                if (rebuildOutputRequested) {
                    rebuildOutputRequested = false
                    try { sink?.close() } catch (_: Throwable) { }
                    sink = openSink(sr, ch)
                    activeSink = sink
                    if (playing) sink.start()
                    SonivaRuntime.ui { if (!released) onRoute?.invoke() }
                }

                if (seekTarget >= 0L) {
                    try { stream?.close() } catch (_: Throwable) { }
                    stream = openStream(spec, seekTarget, currentSpeed)
                    chain.reset()
                    sink?.flush()
                    baseTimeMs = seekTarget
                    framesEmitted = 0L
                    curPosMs = seekTarget.toInt()
                    SonivaRuntime.ui { if (!released) onSeek?.invoke(this) }
                    continue
                }

                val inp = stream?.input ?: break
                val frameBytes = ch * 2
                var got = 0
                while (got < rawBytes.size && playing && pendingSeekMs < 0L && !released && !stopped) {
                    val n = inp.read(rawBytes, got, rawBytes.size - got)
                    if (n < 0) break
                    got += n
                    if (got >= frameBytes * 256) break // low-latency early emit
                }
                if (released || stopped) break
                if (pendingSeekMs >= 0L) continue

                if (got < frameBytes) {
                    // End of stream: drain remaining hardware buffer then notify completion
                    try { sink?.drain() } catch (_: Throwable) { }
                    synchronized(lock) { playing = false }
                    if (!released && !stopped) {
                        SonivaRuntime.ui { if (!released && !stopped) onComp?.invoke(this) }
                    }
                    synchronized(lock) {
                        while (!playing && pendingSeekMs < 0L && !released && !stopped) {
                            try { lock.wait(250L) } catch (_: InterruptedException) { }
                        }
                    }
                    continue
                }

                val alignedBytes = got - (got % frameBytes)
                val nSamples = alignedBytes ushr 1
                var bi = 0
                for (si in 0 until nSamples) {
                    val lo = rawBytes[bi].toInt() and 0xFF
                    val hi = rawBytes[bi + 1].toInt()
                    pcmShorts[si] = ((hi shl 8) or lo).toShort()
                    bi += 2
                }

                chain.processToFloat(
                    inPcm = pcmShorts,
                    offset = 0,
                    sampleCount = nSamples,
                    outFloat = floatBuf,
                    channels = ch,
                    eqEnabled = Prefs.rtEqEnabled,
                    eqPresetId = Prefs.rtEqPreset,
                    eqCustomRaw = Prefs.rtEqCustomBands,
                    dseeEnabled = Prefs.rtDseeEnabled,
                    dseeMode = Prefs.rtDseeMode,
                    gainL = volL,
                    gainR = volR,
                )
                chain.quantizeWithDither(floatBuf, pcmShorts, 0, nSamples)

                var ob = 0
                for (si in 0 until nSamples) {
                    val s = pcmShorts[si].toInt()
                    outBytes[ob] = (s and 0xFF).toByte()
                    outBytes[ob + 1] = ((s ushr 8) and 0xFF).toByte()
                    ob += 2
                }

                val active = sink ?: break
                val writtenBytes = active.writePcm16LE(outBytes, 0, alignedBytes)
                if (writtenBytes > 0) {
                    val qFrames = active.queuedFrames.toLong()
                    activeQueuedFrames = qFrames
                    if (SpectrumTap.shouldCapture()) {
                        SpectrumTap.pushInterleaved(floatBuf, writtenBytes ushr 1, ch, sr, qFrames)
                    }
                    framesEmitted += (writtenBytes / frameBytes)
                    val playedFrames = (framesEmitted - qFrames).coerceAtLeast(0L)
                    curPosMs = (baseTimeMs + (playedFrames * 1000L) / sr).toInt()
                }
            }
        } catch (t: Throwable) {
            if (!released && !stopped) {
                SonivaRuntime.logW("JvmPcmDseeDeck", "PCM pipeline error", t)
                SonivaRuntime.ui { onErr?.invoke(this, 1, -1004) }
            }
        } finally {
            killActiveProcess()
            try { stream?.close() } catch (_: Throwable) { }
            try { sink?.close() } catch (_: Throwable) { }
            if (activeSink === sink) activeSink = null
        }
    }
}
