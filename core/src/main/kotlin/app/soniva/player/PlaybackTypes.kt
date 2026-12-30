package app.soniva.player

import app.soniva.Prefs
import app.soniva.model.Song
import org.json.JSONArray
import java.io.File

enum class PState { IDLE, LOADING, PLAYING, PAUSED, ERROR }
enum class Repeat { OFF, ALL, ONE }

interface PlayerListener {
    fun onPlayerState() {}
    fun onQueueChanged() {}
}

/** Platform-neutral playback deck interface implemented by Android (PcmDseeDeck / NativeMediaDeck) and Desktop (JvmPcmDseeDeck). */
interface AudioDeck {
    val isPlaying: Boolean
    val currentPosition: Int
    val duration: Int
    val audioSessionId: Int
    val routedDeviceId: Int get() = 0

    fun setOnPreparedListener(l: ((AudioDeck) -> Unit)?)
    fun setOnCompletionListener(l: ((AudioDeck) -> Unit)?)
    fun setOnErrorListener(l: ((AudioDeck, Int, Int) -> Boolean)?)
    fun setOnBufferingUpdateListener(l: ((AudioDeck, Int) -> Unit)?)
    fun setOnInfoListener(l: ((AudioDeck, Int, Int) -> Boolean)?)
    fun setOnSeekCompleteListener(l: ((AudioDeck) -> Unit)?)
    fun setOnRoutingChangedListener(l: (() -> Unit)?) {}

    fun setDataSourceFile(file: File)
    fun setDataSourceUrl(url: String)
    fun setDataSourceProgressive(track: StreamProxy.ProgressiveTrack)

    fun prepareAsync()
    fun start()
    fun pause()
    fun stop()
    fun reset()
    fun release()
    fun seekTo(ms: Long)
    fun setVolume(left: Float, right: Float)
    fun setSpeedIfPlaying(speed: Float): Boolean
    fun resetSpeedIfPlaying()
    fun setPreferredOutputName(name: String?): Boolean = false
    fun setMixEqLevels(lowLevel: Float, highLevel: Float) {}
    fun setSpectrumPrimary(primary: Boolean) {}
    fun refreshDseeSettings() {}
    /** Estimated unread software buffer latency (ms) before newly-processed DSP samples reach output hardware. */
    fun estimatedEffectApplyMs(): Long = 0L
}

object History {
    fun list(): List<Song> = try {
        val a = JSONArray(Prefs.history); (0 until a.length()).map { Song.fromJson(a.getJSONObject(it)) }
    } catch (_: Throwable) { emptyList() }

    fun add(s: Song) {
        val l = list().filter { it.videoId != s.videoId }.toMutableList()
        l.add(0, s)
        val a = JSONArray(); l.take(60).forEach { a.put(it.toJson()) }
        Prefs.history = a.toString()
    }

    fun clear() {
        Prefs.history = "[]"
    }
}

/** Pure-Kotlin lossless-transparent ReplayGain loudness normalization math (ref -14 LUFS, zero DRC pumping, unit-tested on JVM). */
object AudioNorm {
    /** Pure linear floating-point ReplayGain multiplier (attenuates loud masters; applies up to +3.5 dB linear makeup on quiet tracks when protected by lookahead true-peak ceiling). */
    fun computeLinearGain(loudnessDb: Double, enabled: Boolean, allowLinearBoost: Boolean = true): Float {
        if (!enabled || !loudnessDb.isFinite()) return 1f
        return if (loudnessDb >= 0.0) {
            Math.pow(10.0, -loudnessDb / 20.0).toFloat().coerceIn(0.20f, 1f)
        } else if (allowLinearBoost) {
            val makeupDb = (-loudnessDb).coerceIn(0.0, 3.5)
            Math.pow(10.0, makeupDb / 20.0).toFloat().coerceIn(1f, 1.50f)
        } else {
            1f
        }
    }

    fun compute(loudnessDb: Double, enabled: Boolean): Pair<Float, Int> {
        if (!enabled || !loudnessDb.isFinite()) return 1f to 0
        return if (loudnessDb > 0.0) {
            val gain = Math.pow(10.0, -loudnessDb / 20.0).toFloat().coerceIn(0.20f, 1f)
            gain to 0
        } else {
            val boostMb = ((-loudnessDb) * 100.0).toInt().coerceIn(0, 600)
            1f to boostMb
        }
    }
}

/** Pure-Kotlin outro trailing-silence detector math (unit-tested on JVM). */
object OutroTrim {
    const val SILENCE_THRESHOLD_DB = -46f
    const val TAIL_MARGIN_MS = 700L
    const val MIN_SKIP_MS = 2500L

    fun findTrimEndMs(windowRmsDb: FloatArray, startMs: Long, windowMs: Long, totalDurationMs: Long): Long? {
        if (windowRmsDb.isEmpty() || totalDurationMs < 25_000L) return null
        var lastAudible = -1
        for (i in windowRmsDb.lastIndex downTo 0) {
            if (windowRmsDb[i] > SILENCE_THRESHOLD_DB) { lastAudible = i; break }
        }
        if (lastAudible < 0) return null
        val trimEnd = startMs + (lastAudible + 1L) * windowMs + TAIL_MARGIN_MS
        if (trimEnd <= 15_000L) return null
        return if (totalDurationMs - trimEnd >= MIN_SKIP_MS) trimEnd else null
    }
}

object PosSanitizer {
    /** Rejects transient NuPlayer getCurrentPosition() clock glitches (e.g. ~2.5h spikes on poor mobile networks). */
    fun sanitize(rawMs: Long, lastValidMs: Long, durationMs: Long, elapsedSinceReadMs: Long, afterSeek: Boolean): Long {
        val safeLast = lastValidMs.coerceAtLeast(0L)
        if (rawMs < 0L) return safeLast
        if (durationMs > 0L && rawMs > durationMs + 3_000L) return safeLast.coerceAtMost(durationMs)
        if (!afterSeek && elapsedSinceReadMs >= 0L && rawMs > safeLast + elapsedSinceReadMs + 15_000L) {
            return if (durationMs > 0L) safeLast.coerceAtMost(durationMs) else safeLast
        }
        return if (durationMs > 0L) rawMs.coerceAtMost(durationMs) else rawMs
    }
}
