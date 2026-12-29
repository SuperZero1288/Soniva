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

    fun probeMetadata(file: File): ProbedMeta {
        var rawTitle: String? = null
        var rawArtist: String? = null
        var rawAlbum: String? = null
        var durSec = 0

        // 1) Try ffprobe JSON tags if available
        val probe = findFfprobe()
        if (probe != null) {
            try {
                val p = ProcessBuilder(
                    probe, "-v", "quiet", "-print_format", "json", "-show_format", file.absolutePath
                ).start()
                val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
                p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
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

        val clean = LocalTrackMeta.parseMetadata(rawTitle, rawArtist, rawAlbum, file.name)
        return ProbedMeta(clean.title, clean.artist, clean.album, durSec)
    }

    fun extractEmbeddedArt(file: File): ByteArray? {
        // 1) Embedded artwork stream via FFmpeg
        val ff = FfmpegLocator.find()
        if (ff != null) {
            try {
                val p = ProcessBuilder(
                    ff, "-hide_banner", "-loglevel", "error",
                    "-i", file.absolutePath,
                    "-an", "-vcodec", "mjpeg", "-frames:v", "1", "-f", "image2pipe", "pipe:1"
                ).start()
                val bytes = p.inputStream.readBytes()
                p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
                if (bytes.size > 256) return bytes
            } catch (_: Throwable) { }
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
        val raw = FloatArray(bins)
        val step = pcm.size.toDouble() / bins
        for (i in 0 until bins) {
            val s0 = (i * step).toInt().coerceIn(0, pcm.lastIndex)
            val s1 = (((i + 1) * step).toInt()).coerceIn(s0 + 1, pcm.size)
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
            val winDec = WinMediaFoundationLocator.find() ?: return null
            return decodeWithWinMediaFoundation(winDec, file, sampleRate, startSec, maxDurationSec)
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
            val p = ProcessBuilder(cmd).start()
            val bytes = p.inputStream.readBytes()
            p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)
            if (bytes.size < 64) return null
            val n = bytes.size ushr 1
            ShortArray(n) { i ->
                val lo = bytes[i * 2].toInt() and 0xFF
                val hi = bytes[i * 2 + 1].toInt()
                ((hi shl 8) or lo).toShort()
            }
        } catch (_: Throwable) { null }
    }

    /** Bounded Windows Media Foundation PCM reader for BPM, waveform, and outro silence analysis without FFmpeg. */
    private fun decodeWithWinMediaFoundation(
        winDec: String,
        file: File,
        targetSr: Int,
        startSec: Double,
        maxDurationSec: Double,
    ): ShortArray? {
        val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
        val proc = try {
            ProcessBuilder(winDec, file.absolutePath, startMs.toString()).start()
        } catch (_: Throwable) { return null }
        return try {
            val bis = BufferedInputStream(proc.inputStream, 32768)
            val hdr = ByteArray(12)
            var read = 0
            while (read < 12) {
                val n = bis.read(hdr, read, 12 - read)
                if (n < 0) break
                read += n
            }
            val isSpc = read == 12 && hdr[0] == 'S'.code.toByte() && hdr[1] == 'P'.code.toByte() && hdr[2] == 'C'.code.toByte()
            val isFloat = isSpc && hdr[3] == 'F'.code.toByte()
            val isPcm16 = isSpc && hdr[3] == 'M'.code.toByte()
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
            try { proc.destroyForcibly() } catch (_: Throwable) { }
        }
    }

    private fun decodeWavMono(file: File, targetSr: Int, startSec: Double, maxDurationSec: Double): ShortArray? {
        return try {
            AudioSystem.getAudioInputStream(file).use { raw ->
                val base = raw.format
                val srcSr = base.sampleRate.takeIf { it > 0f }?.toInt() ?: 44100
                val ch = base.channels.coerceIn(1, 2)
                val pcmFmt = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, srcSr.toFloat(), 16, ch, ch * 2, srcSr.toFloat(), false)
                val ais = AudioSystem.getAudioInputStream(pcmFmt, raw)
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
        } catch (_: Throwable) { null }
    }
}
