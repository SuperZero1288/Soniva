package app.soniva.desktop

import app.soniva.net.BpmMath
import app.soniva.player.LocalTrackMeta
import app.soniva.player.OutroTrim
import app.soniva.player.WaveformMath
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Unified Desktop media analyzer (FFprobe / FFmpeg + built-in JDK WAV/AIFF fallback):
 *  - Local metadata tags (title / artist / album / duration)
 *  - Embedded artwork bytes (ID3 APIC / FLAC PICTURE / MP4 covr) + sibling cover.jpg/folder.jpg
 *  - Loudness waveform extraction -> :core [WaveformMath]
 *  - Local PCM BPM onset-autocorrelation -> :core [BpmMath.estimateBpmFromEnvelope]
 *  - Outro trailing silence scan -> :core [OutroTrim.findTrimEndMs]
 */
object DesktopMediaProbe {
    data class ProbedMeta(
        val title: String,
        val artist: String,
        val album: String,
        val durationSec: Int,
    )

    private fun findFfprobe(): String? {
        val ff = FfmpegLocator.find() ?: return null
        val f = File(ff)
        val probeName = if (f.name.endsWith(".exe", ignoreCase = true)) "ffprobe.exe" else "ffprobe"
        val sibling = f.parentFile?.let { File(it, probeName) }
        if (sibling != null && sibling.isFile && sibling.canExecute()) return sibling.absolutePath
        return null
    }

    /**
     * Runs a short-lived probe subprocess with discarded stderr (zero stderr pipe deadlock!),
     * bounded stdout cap, and hard `destroyForcibly()` enforcement when [timeoutMs] expires.
     */
    internal fun runBoundedProcess(cmd: List<String>, timeoutMs: Long, maxBytes: Int): ByteArray? {
        val proc = try {
            ProcessBuilder(cmd)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Throwable) {
            return null
        }
        val out = ByteArrayOutputStream()
        val reader = Thread({
            try {
                val buf = ByteArray(8192)
                var total = 0
                proc.inputStream.use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (total < maxBytes) {
                            val keep = min(n, maxBytes - total)
                            out.write(buf, 0, keep)
                            total += keep
                        }
                    }
                }
            } catch (_: Throwable) { }
        }, "soniva-probe-read").apply { isDaemon = true }
        reader.start()
        return try {
            val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                proc.waitFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
                reader.join(250)
                return null
            }
            reader.join(500)
            out.toByteArray()
        } catch (_: Throwable) {
            try { proc.destroyForcibly() } catch (_: Throwable) { }
            null
        }
    }

    fun probeMetadata(file: File): ProbedMeta {
        var rawTitle: String? = null
        var rawArtist: String? = null
        var rawAlbum: String? = null
        var durSec = 0

        // 1) Try ffprobe JSON tags if available (hard 4s timeout, discarded stderr)
        val probe = findFfprobe()
        if (probe != null) {
            try {
                val bytes = runBoundedProcess(
                    listOf(probe, "-v", "quiet", "-print_format", "json", "-show_format", file.absolutePath),
                    timeoutMs = 4_000L,
                    maxBytes = 256 * 1024,
                )
                val out = bytes?.toString(Charsets.UTF_8).orEmpty()
                if (out.startsWith("{")) {
                    val fmt = JSONObject(out).optJSONObject("format")
                    if (fmt != null) {
                        durSec = fmt.optString("duration").toDoubleOrNull()?.toInt()?.coerceAtLeast(0) ?: 0
                        val tags = fmt.optJSONObject("tags")
                        if (tags != null) {
                            fun tag(vararg keys: String): String? {
                                for (k in keys) {
                                    val it = tags.keys()
                                    while (it.hasNext()) {
                                        val tk = it.next()
                                        if (tk.equals(k, ignoreCase = true)) {
                                            val v = tags.optString(tk).trim()
                                            if (v.isNotEmpty()) return v
                                        }
                                    }
                                }
                                return null
                            }
                            rawTitle = tag("title")
                            rawArtist = tag("artist", "album_artist", "composer")
                            rawAlbum = tag("album")
                        }
                    }
                }
            } catch (_: Throwable) { }
        }

        // 2) Built-in JDK AudioSystem duration for WAV / AIFF / AU
        if (durSec <= 0) {
            val ext = file.extension.lowercase(Locale.US)
            if (ext == "wav" || ext == "aif" || ext == "aiff" || ext == "au") {
                try {
                    AudioSystem.getAudioInputStream(file).use { ais ->
                        val sr = ais.format.frameRate
                        if (sr > 0f && ais.frameLength > 0L) {
                            durSec = (ais.frameLength / sr).toInt().coerceAtLeast(0)
                        }
                    }
                } catch (_: Throwable) { }
            }
        }

        // 3) Zero-dependency OS duration probes when ffprobe is absent (Windows MF / macOS CoreAudio / afinfo)
        if (durSec <= 0) {
            val nativeDec = WinMediaFoundationLocator.find() ?: MacCoreAudioLocator.find()
            if (nativeDec != null) {
                val out = runBoundedProcess(
                    listOf(nativeDec, "--probe", file.absolutePath),
                    timeoutMs = 3_000L,
                    maxBytes = 256,
                )?.toString(Charsets.UTF_8)?.trim()
                val ms = out?.toLongOrNull() ?: 0L
                if (ms > 0L) durSec = ((ms + 500L) / 1000L).toInt().coerceAtLeast(1)
            }
            if (durSec <= 0 && System.getProperty("os.name", "").lowercase(Locale.US).contains("mac")) {
                val out = runBoundedProcess(
                    listOf("afinfo", file.absolutePath),
                    timeoutMs = 3_000L,
                    maxBytes = 8192,
                )?.toString(Charsets.UTF_8).orEmpty()
                val sec = Regex("""estimated duration:\s*([0-9]+(?:\.[0-9]+)?)""").find(out)
                    ?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                if (sec != null && sec > 0.0) durSec = (sec + 0.5).toInt().coerceAtLeast(1)
            }
        }

        val clean = LocalTrackMeta.parseMetadata(rawTitle, rawArtist, rawAlbum, file.name)
        return ProbedMeta(clean.title, clean.artist, clean.album, durSec)
    }

    fun extractEmbeddedArt(file: File): ByteArray? {
        // 1) Embedded artwork stream via FFmpeg (hard 4s timeout, max 8 MB, discarded stderr)
        val ff = FfmpegLocator.find()
        if (ff != null) {
            val bytes = runBoundedProcess(
                listOf(
                    ff, "-hide_banner", "-loglevel", "error",
                    "-i", file.absolutePath,
                    "-an", "-vcodec", "mjpeg", "-frames:v", "1", "-f", "image2pipe", "pipe:1",
                ),
                timeoutMs = 4_000L,
                maxBytes = 8 * 1024 * 1024,
            )
            if (bytes != null && bytes.size > 256) return bytes
        }
        // 2) Sibling album art image in same directory
        val dir = file.parentFile ?: return null
        val names = listOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "album.jpg", "front.jpg")
        for (n in names) {
            val f = File(dir, n)
            if (f.isFile && f.length() in 256L..(8L * 1024 * 1024)) {
                try { return f.readBytes() } catch (_: Throwable) { }
            }
        }
        return null
    }

    fun extractWaveform(file: File, durationMs: Long, bins: Int = WaveformMath.BINS): FloatArray? {
        if (!file.isFile || file.length() < 1024L) return null
        val pcm = decodeMonoPcm16(file, sampleRate = 8000, startSec = 0.0, maxDurationSec = 600.0) ?: return null
        if (pcm.size < bins * 8) return null
        return computeWaveformBinsFromPcm(pcm, bins = bins, sampleRate = 8000)
    }

    /**
     * Matches mobile `Api16WaveformExtractor`'s ~46ms local RMS sampling window at each bin center
     * so loud mastered tracks keep crisp rhythmic dynamics instead of flattening over multi-second bins.
     */
    internal fun computeWaveformBinsFromPcm(
        pcm: ShortArray,
        bins: Int = WaveformMath.BINS,
        sampleRate: Int = 8000,
    ): FloatArray {
        val raw = FloatArray(bins)
        val step = pcm.size.toDouble() / bins
        val maxHalfWin = ((sampleRate * 0.024).toInt()).coerceAtLeast(32) // ~48ms total window (~mobile 46ms)
        for (i in 0 until bins) {
            val b0 = (i * step).toInt().coerceIn(0, pcm.lastIndex)
            val b1 = (((i + 1) * step).toInt()).coerceIn(b0 + 1, pcm.size)
            val mid = (b0 + b1) / 2
            val half = min(maxHalfWin, ((b1 - b0) / 2).coerceAtLeast(1))
            val s0 = (mid - half).coerceIn(b0, b1 - 1)
            val s1 = (mid + half).coerceIn(s0 + 1, b1)
            var sumSq = 0.0
            for (k in s0 until s1) {
                val v = pcm[k] / 32768.0
                sumSq += v * v
            }
            raw[i] = sqrt(sumSq / (s1 - s0)).toFloat()
        }
        return WaveformMath.normalize(raw)
    }

    fun analyzeLocalBpm(file: File, durationMs: Long): Float? {
        if (!file.isFile || durationMs in 1L..14_999L) return null
        val sr = 11025
        val startSec = when {
            durationMs > 70_000L -> (durationMs / 1000.0) * 0.25
            durationMs >= 25_000L -> 5.0
            else -> 12.0 // unknown duration (0L) when ffprobe is absent: try mid-track first
        }
        var pcm = decodeMonoPcm16(file, sampleRate = sr, startSec = startSec, maxDurationSec = 42.0)
        if ((pcm == null || pcm.size < sr * 4) && startSec > 0.5) {
            pcm = decodeMonoPcm16(file, sampleRate = sr, startSec = 0.0, maxDurationSec = 42.0)
        }
        val samples = pcm ?: return null
        val hopSamples = (sr * 0.02f).toInt().coerceAtLeast(64)
        val frames = samples.size / hopSamples
        if (frames < 120) return null
        val env = FloatArray(frames)
        var prevEnergy = 0f
        for (f in 0 until frames) {
            val base = f * hopSamples
            var sumSq = 0.0
            for (k in 0 until hopSamples) {
                val v = samples[base + k] / 32768.0
                sumSq += v * v
            }
            val e = sqrt(sumSq / hopSamples).toFloat()
            env[f] = (e - prevEnergy).coerceAtLeast(0f)
            prevEnergy = e
        }
        return BpmMath.estimateBpmFromEnvelope(env, hopSec = 0.02f)
    }

    fun analyzeOutroSilence(file: File, totalDurationMs: Long): Long? {
        if (!file.isFile || totalDurationMs < 25_000L) return null
        val scanLenMs = min(25_000L, totalDurationMs - 10_000L)
        val startMs = (totalDurationMs - scanLenMs).coerceAtLeast(0L)
        val sr = 8000
        val pcm = decodeMonoPcm16(file, sampleRate = sr, startSec = startMs / 1000.0, maxDurationSec = (scanLenMs / 1000.0) + 1.0) ?: return null
        val winMs = 100L
        val samplesPerWin = ((sr * winMs) / 1000L).toInt().coerceAtLeast(1)
        val count = pcm.size / samplesPerWin
        if (count < 5) return null
        val dbBuckets = FloatArray(count) { i ->
            val base = i * samplesPerWin
            var sumSq = 0.0
            for (k in 0 until samplesPerWin) {
                val v = pcm[base + k] / 32768.0
                sumSq += v * v
            }
            val rms = sqrt(sumSq / samplesPerWin)
            if (rms <= 1e-6) -100f else (20.0 * log10(rms)).toFloat()
        }
        return OutroTrim.findTrimEndMs(dbBuckets, startMs, winMs, totalDurationMs)
    }

    private fun decodeMonoPcm16(file: File, sampleRate: Int, startSec: Double, maxDurationSec: Double): ShortArray? {
        val ext = file.extension.lowercase(Locale.US)
        if (ext == "wav" || ext == "aif" || ext == "aiff" || ext == "au") {
            return decodeWavMono(file, sampleRate, startSec, maxDurationSec)
        }
        val ff = FfmpegLocator.find()
        if (ff == null) {
            val nativeDec = WinMediaFoundationLocator.find() ?: MacCoreAudioLocator.find() ?: return null
            return decodeWithNativeSpf2Decoder(nativeDec, file, sampleRate, startSec, maxDurationSec)
        }
        return try {
            val cmd = ArrayList<String>(14).apply {
                add(ff); add("-hide_banner"); add("-loglevel"); add("error")
                if (startSec > 0.01) { add("-ss"); add(String.format(Locale.US, "%.3f", startSec)) }
                add("-i"); add(file.absolutePath)
                add("-t"); add(String.format(Locale.US, "%.3f", maxDurationSec))
                add("-vn"); add("-f"); add("s16le"); add("-acodec"); add("pcm_s16le")
                add("-ar"); add(sampleRate.toString()); add("-ac"); add("1"); add("pipe:1")
            }
            val maxBytes = ((maxDurationSec * sampleRate).toInt() * 2 + 65536).coerceIn(65536, 16 * 1024 * 1024)
            val bytes = runBoundedProcess(cmd, timeoutMs = 8_000L, maxBytes = maxBytes) ?: return null
            if (bytes.size < 64) return null
            val n = bytes.size ushr 1
            ShortArray(n) { i ->
                val lo = bytes[i * 2].toInt() and 0xFF
                val hi = bytes[i * 2 + 1].toInt()
                ((hi shl 8) or lo).toShort()
            }
        } catch (_: Throwable) { null }
    }

    /** Bounded native OS (Windows Media Foundation / macOS CoreAudio) SPF2/SPC PCM reader without FFmpeg. */
    private fun decodeWithNativeSpf2Decoder(
        decBin: String,
        file: File,
        targetSr: Int,
        startSec: Double,
        maxDurationSec: Double,
    ): ShortArray? {
        val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
        val proc = try {
            ProcessBuilder(decBin, file.absolutePath, startMs.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Throwable) { return null }
        return try {
            val bis = BufferedInputStream(proc.inputStream, 32768)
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
                return null
            }
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val srcSr = bb.getInt(4).coerceIn(8000, 192000)
            val ch = bb.getShort(8).toInt().coerceIn(1, 2)
            val bps = if (isFloat) 4 else 2
            val frameBytes = ch * bps
            val maxSrcFrames = (maxDurationSec * srcSr).toLong().coerceAtLeast(1L)
            val step = (srcSr.toDouble() / targetSr.coerceAtLeast(1000)).coerceAtLeast(1.0)
            val estOut = ((maxDurationSec * targetSr).toInt() + 64).coerceIn(256, 8_000_000)
            var out = ShortArray(min(estOut, 524_288))
            var outCount = 0
            var srcFrameIdx = 0L
            var nextSampleAt = 0.0
            val buf = ByteArray(16384 - (16384 % frameBytes))
            val bufBB = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            var rem = 0
            while (srcFrameIdx < maxSrcFrames) {
                var n = rem
                while (n < frameBytes) {
                    val r = bis.read(buf, n, buf.size - n)
                    if (r <= 0) break
                    n += r
                }
                if (n < frameBytes) break
                val frames = n / frameBytes
                for (f in 0 until frames) {
                    if (srcFrameIdx.toDouble() >= nextSampleAt) {
                        val off = f * frameBytes
                        val mono = if (isFloat) {
                            val fL = bufBB.getFloat(off).let { if (it.isFinite()) it else 0f }
                            val fM = if (ch >= 2) {
                                val fR = bufBB.getFloat(off + 4).let { if (it.isFinite()) it else 0f }
                                (fL + fR) * 0.5f
                            } else fL
                            (fM.coerceIn(-1f, 1f) * 32767f).toInt()
                        } else {
                            val sL = bufBB.getShort(off).toInt()
                            if (ch >= 2) (sL + bufBB.getShort(off + 2).toInt()) / 2 else sL
                        }
                        if (outCount >= out.size) {
                            out = out.copyOf(out.size * 2)
                        }
                        out[outCount++] = mono.toShort()
                        nextSampleAt += step
                    }
                    srcFrameIdx++
                    if (srcFrameIdx >= maxSrcFrames) break
                }
                val used = frames * frameBytes
                rem = n - used
                if (rem > 0) System.arraycopy(buf, used, buf, 0, rem)
            }
            if (outCount < 32) null else if (outCount == out.size) out else out.copyOf(outCount)
        } catch (_: Throwable) {
            null
        } finally {
            try { proc.inputStream.close() } catch (_: Throwable) { }
            try { proc.outputStream.close() } catch (_: Throwable) { }
            try { proc.destroyForcibly() } catch (_: Throwable) { }
            try { proc.waitFor(250, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Throwable) { }
        }
    }

    private fun decodeWavMono(file: File, targetSr: Int, startSec: Double, maxDurationSec: Double): ShortArray? {
        return try {
            AudioSystem.getAudioInputStream(file).use { raw ->
                val base = raw.format
                val srcSr = base.sampleRate.takeIf { it > 0f }?.toInt() ?: 44100
                val ch = base.channels.coerceIn(1, 2)
                val pcmFmt = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, srcSr.toFloat(), 16, ch, ch * 2, srcSr.toFloat(), false)
                AudioSystem.getAudioInputStream(pcmFmt, raw).use { ais ->
                    val skipBytes = ((startSec * srcSr).toLong() * ch * 2L).coerceAtLeast(0L)
                    var left = skipBytes
                    val tmp = ByteArray(8192)
                    while (left > 0L) {
                        val n = ais.read(tmp, 0, min(left, tmp.size.toLong()).toInt())
                        if (n < 0) break
                        left -= n
                    }
                    val maxSrcFrames = (maxDurationSec * srcSr).toLong().coerceAtLeast(1L)
                    val step = (srcSr.toDouble() / targetSr).coerceAtLeast(1.0)
                    val out = ByteArrayOutputStream()
                    var srcFrameIdx = 0L
                    var nextSampleAt = 0.0
                    val buf = ByteArray(8192)
                    while (srcFrameIdx < maxSrcFrames) {
                        val n = ais.read(buf)
                        if (n <= 0) break
                        val frameBytes = ch * 2
                        val frames = n / frameBytes
                        for (f in 0 until frames) {
                            if (srcFrameIdx.toDouble() >= nextSampleAt) {
                                val off = f * frameBytes
                                val sL = ((buf[off + 1].toInt() shl 8) or (buf[off].toInt() and 0xFF)).toShort().toInt()
                                val mono = if (ch >= 2) {
                                    val sR = ((buf[off + 3].toInt() shl 8) or (buf[off + 2].toInt() and 0xFF)).toShort().toInt()
                                    (sL + sR) / 2
                                } else sL
                                out.write(mono and 0xFF)
                                out.write((mono ushr 8) and 0xFF)
                                nextSampleAt += step
                            }
                            srcFrameIdx++
                            if (srcFrameIdx >= maxSrcFrames) break
                        }
                    }
                    val rawOut = out.toByteArray()
                    val n = rawOut.size ushr 1
                    ShortArray(n) { i -> ((rawOut[i * 2 + 1].toInt() shl 8) or (rawOut[i * 2].toInt() and 0xFF)).toShort() }
                }
            }
        } catch (_: Throwable) { null }
    }
}

/**
 * Zero-allocation real-time live audio BPM tracker fed directly from `DesktopMasterMixer`'s 48 kHz float bus:
 *  - Audio thread (`pushInterleaved`) computes a ~93.75 Hz bass+fullband onset-flux stream into a 1024-hop ring buffer (~11s).
 *  - UI/background thread (`estimateLiveBpm`) runs a ~6s sliding-window comb-harmonic autocorrelation (<0.3ms) so BPM
 *    continuously tracks real-time tempo changes on YTM, SoundCloud, and Local tracks (even without osu! charts!).
 */
object DesktopRealtimeBpmTracker {
    private const val HOP_FRAMES = 512
    private const val RING_SIZE = 1024
    private const val WINDOW_HOPS = 540 // ~5.76s @ 48kHz / 512
    private const val MIN_HOPS = 175    // ~1.87s warmup
    private const val MIN_BPM = 62f
    private const val MAX_BPM = 205f

    private val ring = FloatArray(RING_SIZE)
    private val work = FloatArray(WINDOW_HOPS)
    private val centered = FloatArray(WINDOW_HOPS)
    private val acf = FloatArray(260)
    private val recentRaw = FloatArray(3)
    private var recentCount = 0
    private var recentIdx = 0

    @Volatile private var writePos = 0
    @Volatile private var totalHops = 0L
    @Volatile private var sampleRate = 48_000
    @Volatile private var lastEstimatedBpm: Float? = null

    // Audio-thread accumulators (only touched on the single DesktopMasterMixer thread or under reset lock)
    private var hopAccFrames = 0
    private var fullSqSum = 0.0
    private var bassSqSum = 0.0
    private var lpState = 0f
    private var prevEnv = 0f
    private var smoothBpm = 0f
    private val resetEpoch = java.util.concurrent.atomic.AtomicLong(0L)

    @Synchronized
    fun reset() {
        resetEpoch.incrementAndGet()
        ring.fill(0f)
        recentRaw.fill(0f)
        recentCount = 0
        recentIdx = 0
        writePos = 0
        totalHops = 0L
        hopAccFrames = 0
        fullSqSum = 0.0
        bassSqSum = 0.0
        lpState = 0f
        prevEnv = 0f
        smoothBpm = 0f
        lastEstimatedBpm = null
    }

    /** Called on the audio mixer thread after DSP processing; strictly zero allocations & reset-epoch safe. */
    fun pushInterleaved(interleaved: FloatArray, sampleCount: Int, channels: Int, sr: Int) {
        if (sampleCount <= 0 || channels <= 0 || sr <= 0) return
        val epoch = resetEpoch.get()
        if (sampleRate != sr) sampleRate = sr
        // 1-pole low-pass around ~180 Hz to emphasize kick/bass rhythmic transients
        val lpAlpha = (1130f / sr.toFloat()).coerceIn(0.01f, 0.25f)
        val frames = sampleCount / channels
        var idx = 0
        var accF = hopAccFrames
        var fSum = fullSqSum
        var bSum = bassSqSum
        var lp = lpState
        var pEnv = prevEnv

        for (f in 0 until frames) {
            if (resetEpoch.get() != epoch) return
            val mono = if (channels >= 2) {
                (interleaved[idx] + interleaved[idx + 1]) * 0.5f
            } else {
                interleaved[idx]
            }
            idx += channels
            lp += lpAlpha * (mono - lp)
            fSum += (mono * mono).toDouble()
            bSum += (lp * lp).toDouble()
            accF++
            if (accF >= HOP_FRAMES) {
                val inv = 1.0 / HOP_FRAMES.toDouble()
                val env = (0.68 * sqrt(bSum * inv) + 0.32 * sqrt(fSum * inv)).toFloat()
                val onset = (env - pEnv).coerceAtLeast(0f)
                pEnv = env * 0.85f + pEnv * 0.15f
                val wp = writePos
                ring[wp] = onset
                writePos = (wp + 1) and (RING_SIZE - 1)
                totalHops++
                accF = 0
                fSum = 0.0
                bSum = 0.0
            }
        }
        if (resetEpoch.get() != epoch) return
        hopAccFrames = accF
        fullSqSum = fSum
        bassSqSum = bSum
        lpState = lp
        prevEnv = pEnv
    }

    /**
     * Estimates the current live BPM from the sliding onset window.
     * Pass [anchorBpm] only to disambiguate half/double octave when the live beat is an exact octave multiple;
     * real tempo shifts are tracked freely without locking to a static value!
     */
    @Synchronized
    fun estimateLiveBpm(anchorBpm: Float? = null): Float? {
        val hops = totalHops
        if (hops < MIN_HOPS) return lastEstimatedBpm
        val n = min(hops.toInt(), WINDOW_HOPS)
        val wp = writePos
        var start = (wp - n) and (RING_SIZE - 1)
        var energySum = 0f
        for (i in 0 until n) {
            val v = ring[start]
            work[i] = v
            energySum += v
            start = (start + 1) and (RING_SIZE - 1)
        }
        if (energySum / n < 1e-4f) return lastEstimatedBpm

        // Local moving-average removal isolates crisp transient peaks regardless of loudness changes
        val halfWin = 7
        var sqNorm = 0f
        for (i in 0 until n) {
            val lo = (i - halfWin).coerceAtLeast(0)
            val hi = (i + halfWin).coerceAtMost(n - 1)
            var m = 0f
            for (j in lo..hi) m += work[j]
            m /= (hi - lo + 1)
            val c = (work[i] - m).coerceAtLeast(0f)
            centered[i] = c
            sqNorm += c * c
        }
        if (sqNorm <= 1e-8f) return lastEstimatedBpm

        val hopRate = sampleRate.toFloat() / HOP_FRAMES.toFloat()
        val minLag = (hopRate * 60f / MAX_BPM).toInt().coerceAtLeast(8)
        val maxLag = (hopRate * 60f / MIN_BPM).toInt().coerceAtMost(min(acf.size - 1, n / 2 - 1))
        if (maxLag <= minLag + 2) return lastEstimatedBpm

        acf.fill(0f)
        for (lag in minLag..maxLag) {
            var sum = 0f
            val limit = n - lag
            for (i in 0 until limit) {
                sum += centered[i] * centered[i + lag]
            }
            // Mild overlap normalization so longer lags aren't unfairly penalized on a 6s window
            acf[lag] = (sum / sqNorm) * (n.toFloat() / limit.toFloat()).coerceAtMost(1.45f)
        }

        var bestLag = -1
        var bestScore = 0f
        var bestRawAcf = 0f
        for (lag in minLag..maxLag) {
            val base = acf[lag]
            val h2 = if (lag * 2 <= maxLag) acf[lag * 2] else 0f
            val h3 = if (lag * 3 <= maxLag) acf[lag * 3] else 0f
            val bpm = hopRate * 60f / lag.toFloat()
            // Mild Gaussian perceptual prior peaking near 122 BPM to suppress spurious sub-harmonics
            val octDist = kotlin.math.ln((bpm / 122f).toDouble()).toFloat()
            val prior = kotlin.math.exp((-0.38f * octDist * octDist).toDouble()).toFloat()
            val score = (base + 0.50f * h2 + 0.25f * h3) * (0.80f + 0.20f * prior)
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
                bestRawAcf = base
            }
        }
        if (bestLag < 0 || bestRawAcf < 0.085f) return lastEstimatedBpm

        // Parabolic interpolation around bestLag for sub-hop BPM precision
        val refinedLag = if (bestLag in (minLag + 1) until maxLag) {
            val yL = acf[bestLag - 1]
            val yC = acf[bestLag]
            val yR = acf[bestLag + 1]
            val denom = (yL - 2f * yC + yR)
            val delta = if (abs(denom) > 1e-6f) (0.5f * (yL - yR) / denom).coerceIn(-0.5f, 0.5f) else 0f
            bestLag.toFloat() + delta
        } else bestLag.toFloat()

        var cand = (hopRate * 60f / refinedLag).coerceIn(MIN_BPM, MAX_BPM)

        // Optional octave alignment when an external base BPM is known (half/double octave only!)
        if (anchorBpm != null && anchorBpm in 50f..240f) {
            val cands = floatArrayOf(cand, cand * 2f, cand * 0.5f)
            var bestOct = cand
            var bestRelErr = abs(cand - anchorBpm) / anchorBpm
            for (c in cands) {
                if (c in MIN_BPM..MAX_BPM) {
                    val rel = abs(c - anchorBpm) / anchorBpm
                    if (rel < bestRelErr && rel < 0.14f) {
                        bestRelErr = rel
                        bestOct = c
                    }
                }
            }
            cand = bestOct
        }

        // 3-sample median filter rejects single-window outlier spikes while staying responsive to tempo shifts
        recentRaw[recentIdx] = cand
        recentIdx = (recentIdx + 1) % recentRaw.size
        if (recentCount < recentRaw.size) recentCount++
        val med = when (recentCount) {
            1 -> recentRaw[0]
            2 -> (recentRaw[0] + recentRaw[1]) * 0.5f
            else -> {
                val a = recentRaw[0]; val b = recentRaw[1]; val c = recentRaw[2]
                maxOf(minOf(a, b), minOf(maxOf(a, b), c))
            }
        }

        smoothBpm = if (smoothBpm <= 0f) {
            med
        } else {
            val diff = abs(med - smoothBpm)
            val alpha = when {
                diff >= 10f -> 0.72f
                diff >= 3f -> 0.48f
                else -> 0.35f
            }
            smoothBpm + (med - smoothBpm) * alpha
        }
        val rounded = (smoothBpm * 10f).toInt() / 10f
        lastEstimatedBpm = rounded
        return rounded
    }
}
