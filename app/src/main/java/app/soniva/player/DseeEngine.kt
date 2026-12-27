package app.soniva.player

import android.annotation.TargetApi
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Log
import app.soniva.App
import app.soniva.Prefs
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Android-specific extension of [AudioDeck] supporting ContentResolver Uris and AudioDeviceInfo routing. */
interface AndroidAudioDeck : AudioDeck {
    fun setDataSourceUri(uri: android.net.Uri)
    fun setPreferredOutput(info: AudioDeviceInfo?): Boolean
}
object AudioDecks {
    fun create(ctx: Context): AndroidAudioDeck =
        if (Build.VERSION.SDK_INT >= 21) PcmDseeDeck(ctx) else NativeMediaDeck(ctx, attachLegacyEnhancer = true)
}

/** Standard MediaPlayer-backed deck (used directly on Android 4.0-4.4 API 14-20, and as transparent safety fallback on API 21+). */
class NativeMediaDeck(ctx: Context, private val attachLegacyEnhancer: Boolean = false) : AndroidAudioDeck {
    private val appCtx = ctx.applicationContext
    private val mp = MediaPlayer()
    private var dseeEq: Equalizer? = null
    private var onPrep: ((AudioDeck) -> Unit)? = null
    private var onComp: ((AudioDeck) -> Unit)? = null
    private var onErr: ((AudioDeck, Int, Int) -> Boolean)? = null
    private var onBuf: ((AudioDeck, Int) -> Unit)? = null
    private var onInf: ((AudioDeck, Int, Int) -> Boolean)? = null
    private var onSeek: ((AudioDeck) -> Unit)? = null
    private var onRoute: (() -> Unit)? = null
    private var mpRouteCookie: Any? = null

    init {
        try {
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK)
        } catch (_: Throwable) { }
        mp.setOnPreparedListener {
            if (attachLegacyEnhancer) refreshDseeSettings()
            onPrep?.invoke(this)
        }
        mp.setOnCompletionListener { onComp?.invoke(this) }
        mp.setOnErrorListener { _, w, e -> onErr?.invoke(this, w, e) ?: true }
        mp.setOnBufferingUpdateListener { _, pct -> onBuf?.invoke(this, pct) }
        mp.setOnInfoListener { _, w, e -> onInf?.invoke(this, w, e) ?: false }
        mp.setOnSeekCompleteListener { onSeek?.invoke(this) }
    }

    override val isPlaying: Boolean get() = try { mp.isPlaying } catch (_: Throwable) { false }
    override val currentPosition: Int get() = try { mp.currentPosition } catch (_: Throwable) { 0 }
    override val duration: Int get() = try { mp.duration } catch (_: Throwable) { 0 }
    override val audioSessionId: Int get() = try { mp.audioSessionId } catch (_: Throwable) { 0 }
    override val routedDeviceId: Int get() = if (Build.VERSION.SDK_INT >= 28) Api28MpRoute.routedId(mp) else 0

    override fun setOnPreparedListener(l: ((AudioDeck) -> Unit)?) { onPrep = l }
    override fun setOnCompletionListener(l: ((AudioDeck) -> Unit)?) { onComp = l }
    override fun setOnErrorListener(l: ((AudioDeck, Int, Int) -> Boolean)?) { onErr = l }
    override fun setOnBufferingUpdateListener(l: ((AudioDeck, Int) -> Unit)?) { onBuf = l }
    override fun setOnInfoListener(l: ((AudioDeck, Int, Int) -> Boolean)?) { onInf = l }
    override fun setOnSeekCompleteListener(l: ((AudioDeck) -> Unit)?) { onSeek = l }
    override fun setOnRoutingChangedListener(l: (() -> Unit)?) {
        onRoute = l
        if (Build.VERSION.SDK_INT >= 28 && mpRouteCookie == null && l != null) {
            mpRouteCookie = Api28MpRoute.attachListener(mp) { App.ui { onRoute?.invoke() } }
        }
    }

    override fun setDataSourceFile(file: File) {
        FileInputStream(file).use { fis -> mp.setDataSource(fis.fd) }
    }

    override fun setDataSourceUri(uri: android.net.Uri) {
        mp.setDataSource(appCtx, uri)
    }

    override fun setDataSourceUrl(url: String) {
        mp.setDataSource(url)
    }

    @TargetApi(23)
    override fun setDataSourceProgressive(track: StreamProxy.ProgressiveTrack) {
        mp.setDataSource(object : MediaDataSource() {
            override fun getSize(): Long = track.total
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                track.readAt(position, buffer, offset, size)
            override fun close() { track.closeReader() }
        })
    }

    override fun prepareAsync() = mp.prepareAsync()
    override fun start() { mp.start(); if (attachLegacyEnhancer) refreshDseeSettings() }
    override fun pause() = mp.pause()
    override fun stop() { releaseLegacyEq(); mp.stop() }
    override fun reset() { releaseLegacyEq(); mp.reset() }
    override fun release() {
        if (Build.VERSION.SDK_INT >= 28 && mpRouteCookie != null) {
            Api28MpRoute.detachListener(mp, mpRouteCookie); mpRouteCookie = null
        }
        releaseLegacyEq(); mp.release()
    }

    override fun seekTo(ms: Long) {
        try {
            if (Build.VERSION.SDK_INT >= 26) Api26MpSeek.seekExact(mp, ms)
            else mp.seekTo(ms.toInt())
        } catch (_: Throwable) { }
    }

    override fun setVolume(left: Float, right: Float) = mp.setVolume(left, right)

    override fun setSpeedIfPlaying(speed: Float): Boolean {
        if (Build.VERSION.SDK_INT < 23) return false
        return Api23MpTempo.setSpeedIfPlaying(mp, speed)
    }

    override fun resetSpeedIfPlaying() {
        if (Build.VERSION.SDK_INT >= 23) Api23MpTempo.resetIfPlaying(mp)
    }

    override fun setPreferredOutput(info: AudioDeviceInfo?): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return Api28MpRoute.setPreferred(mp, info)
    }

    override fun refreshDseeSettings() {
        if (!attachLegacyEnhancer) return
        try {
            val useDsee = Prefs.dseeEnabled
            val useEq = Prefs.eqEnabled
            if (!useDsee && !useEq) {
                dseeEq?.enabled = false
                return
            }
            val sid = audioSessionId
            if (sid <= 0) return
            val eq = dseeEq ?: Equalizer(0, sid).also { dseeEq = it }
            val bands = eq.numberOfBands.toInt()
            val minMb = eq.bandLevelRange[0].toInt()
            val maxMb = eq.bandLevelRange[1].toInt().coerceAtLeast(100)
            val eqCurve = if (useEq) EqPresets.bandsFor(Prefs.eqPreset, Prefs.eqCustomBands) else null
            val dseeTopMb = if (!useDsee) 0 else when (Prefs.dseeMode) {
                DseeMode.CLEAR -> (maxMb.coerceAtMost(360) * 0.72f).toInt()
                DseeMode.DYNAMIC -> maxMb.coerceAtMost(360)
                else -> (maxMb.coerceAtMost(360) * 0.48f).toInt()
            }
            for (b in 0 until bands) {
                val centerHz = (eq.getCenterFreq(b.toShort()) / 1000f).coerceAtLeast(25f)
                var mb = if (eqCurve != null) (EqPresets.gainAtHz(eqCurve, centerHz) * 100f).roundToInt() else 0
                if (useDsee) {
                    mb += when {
                        b == bands - 1 -> dseeTopMb
                        b == bands - 2 -> (dseeTopMb * 0.45f).toInt()
                        b == 0 && Prefs.dseeMode == DseeMode.DYNAMIC -> (dseeTopMb * 0.30f).toInt()
                        else -> 0
                    }
                }
                eq.setBandLevel(b.toShort(), mb.coerceIn(minMb, maxMb).toShort())
            }
            eq.enabled = true
        } catch (_: Throwable) { }
    }

    private fun releaseLegacyEq() {
        try { dseeEq?.release() } catch (_: Throwable) { }
        dseeEq = null
    }
}

/**
 * Real-Time MediaExtractor + MediaCodec + DseeProcessor + AudioTrack deck (API 21+).
 * Supports live zero-gap DSEE toggle & preset switching mid-song, AudioSessionId effects, tempo matching (API 23+),
 * output device routing (API 28+), and automatic transparent fallback to NativeMediaDeck if any container fails MediaExtractor.
 */
@TargetApi(21)
class PcmDseeDeck(private val ctx: Context) : AndroidAudioDeck {
    private sealed class SourceSpec {
        class LocalFile(val file: File) : SourceSpec()
        class ContentUri(val uri: android.net.Uri) : SourceSpec()
        class Url(val url: String) : SourceSpec()
        class Progressive(val track: StreamProxy.ProgressiveTrack) : SourceSpec()
    }

    private val lock = Object()
    private var sourceSpec: SourceSpec? = null
    @Volatile private var fallback: NativeMediaDeck? = null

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
    @Volatile private var sessionId = 0
    @Volatile private var pendingSeekUs = -1L
    @Volatile private var currentSpeed = 1f
    @Volatile private var preferredInfo: AudioDeviceInfo? = null

    private var audioTrack: AudioTrack? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var activeExtractorSource: AbortableExtractorSource? = null
    @Volatile private var activeSampleRate = 48000
    @Volatile private var activeQueuedFrames = 0L

    override val isPlaying: Boolean get() = fallback?.isPlaying ?: (prepared && playing && !stopped && !released)
    override val currentPosition: Int get() = fallback?.currentPosition ?: curPosMs
    override val duration: Int get() = fallback?.duration ?: durMs
    override val audioSessionId: Int get() = fallback?.audioSessionId ?: sessionId
    override val routedDeviceId: Int
        get() = fallback?.routedDeviceId ?: if (Build.VERSION.SDK_INT >= 23) audioTrack?.let { Api23AtRoute.routedId(it) } ?: 0 else 0

    override fun setOnPreparedListener(l: ((AudioDeck) -> Unit)?) { onPrep = l; fallback?.setOnPreparedListener(l) }
    override fun setOnCompletionListener(l: ((AudioDeck) -> Unit)?) { onComp = l; fallback?.setOnCompletionListener(l) }
    override fun setOnErrorListener(l: ((AudioDeck, Int, Int) -> Boolean)?) { onErr = l; fallback?.setOnErrorListener(l) }
    override fun setOnBufferingUpdateListener(l: ((AudioDeck, Int) -> Unit)?) { onBuf = l; fallback?.setOnBufferingUpdateListener(l) }
    override fun setOnInfoListener(l: ((AudioDeck, Int, Int) -> Boolean)?) { onInf = l; fallback?.setOnInfoListener(l) }
    override fun setOnSeekCompleteListener(l: ((AudioDeck) -> Unit)?) { onSeek = l; fallback?.setOnSeekCompleteListener(l) }
    override fun setOnRoutingChangedListener(l: (() -> Unit)?) { onRoute = l; fallback?.setOnRoutingChangedListener(l) }
    override fun refreshDseeSettings() {
        val fb = fallback
        if (fb != null) {
            fb.refreshDseeSettings()
            return
        }
        synchronized(lock) { lock.notifyAll() }
    }

    override fun estimatedEffectApplyMs(): Long {
        val fb = fallback
        if (fb != null) return if (fb.isPlaying) 120L else 0L
        if (!isPlaying) return 0L
        val sr = activeSampleRate.coerceAtLeast(16000)
        val qMs = (activeQueuedFrames.coerceAtLeast(0L) * 1000L) / sr
        return (qMs + 30L).coerceIn(40L, 2500L)
    }

    override fun setDataSourceFile(file: File) { sourceSpec = SourceSpec.LocalFile(file) }
    override fun setDataSourceUri(uri: android.net.Uri) { sourceSpec = SourceSpec.ContentUri(uri) }
    override fun setDataSourceUrl(url: String) { sourceSpec = SourceSpec.Url(url) }
    override fun setDataSourceProgressive(track: StreamProxy.ProgressiveTrack) { sourceSpec = SourceSpec.Progressive(track) }

    override fun setVolume(left: Float, right: Float) {
        volL = left.coerceIn(0f, 1.80f)
        volR = right.coerceIn(0f, 1.80f)
        fallback?.setVolume(volL.coerceAtMost(1f), volR.coerceAtMost(1f))
    }

    override fun start() {
        val fb = fallback
        if (fb != null) { fb.start(); return }
        if (released || !prepared) return
        acquireWake()
        synchronized(lock) {
            playing = true
            try { audioTrack?.play() } catch (_: Throwable) { }
            lock.notifyAll()
        }
    }

    override fun pause() {
        val fb = fallback
        if (fb != null) { fb.pause(); return }
        synchronized(lock) {
            playing = false
            try { audioTrack?.pause() } catch (_: Throwable) { }
            lock.notifyAll()
        }
        releaseWake()
    }

    override fun stop() {
        val fb = fallback
        if (fb != null) { fb.stop(); return }
        activeExtractorSource?.abort()
        (sourceSpec as? SourceSpec.Progressive)?.track?.wakeReaders()
        synchronized(lock) {
            playing = false
            stopped = true
            try { audioTrack?.pause(); audioTrack?.flush() } catch (_: Throwable) { }
            lock.notifyAll()
        }
        releaseWake()
    }

    override fun reset() {
        stop()
        fallback?.reset()
    }

    override fun release() {
        val fb = fallback
        fallback = null
        activeExtractorSource?.abort()
        (sourceSpec as? SourceSpec.Progressive)?.track?.wakeReaders()
        synchronized(lock) {
            playing = false
            stopped = true
            released = true
            try { audioTrack?.pause(); audioTrack?.flush() } catch (_: Throwable) { }
            lock.notifyAll()
        }
        releaseWake()
        try { worker?.interrupt() } catch (_: Throwable) { }
        fb?.release()
    }

    override fun seekTo(ms: Long) {
        val fb = fallback
        if (fb != null) { fb.seekTo(ms); return }
        val targetMs = ms.coerceAtLeast(0L)
        curPosMs = targetMs.toInt()
        synchronized(lock) {
            pendingSeekUs = targetMs * 1000L
            try {
                val at = audioTrack
                if (at != null) {
                    at.pause()
                    at.flush()
                    if (playing) at.play()
                }
            } catch (_: Throwable) { }
            lock.notifyAll()
        }
    }

    override fun setSpeedIfPlaying(speed: Float): Boolean {
        val fb = fallback
        if (fb != null) return fb.setSpeedIfPlaying(speed)
        if (Build.VERSION.SDK_INT < 23 || !isPlaying) return false
        val at = audioTrack ?: return false
        val clamped = speed.coerceIn(0.50f, 2.00f)
        val ok = Api23AtTempo.setSpeed(at, clamped)
        if (ok) currentSpeed = clamped
        return ok
    }

    override fun resetSpeedIfPlaying() {
        val fb = fallback
        if (fb != null) { fb.resetSpeedIfPlaying(); return }
        if (Build.VERSION.SDK_INT >= 23 && abs(currentSpeed - 1f) > 0.002f) {
            audioTrack?.let { if (Api23AtTempo.setSpeed(it, 1f)) currentSpeed = 1f }
        }
    }

    override fun setPreferredOutput(info: AudioDeviceInfo?): Boolean {
        preferredInfo = info
        val fb = fallback
        if (fb != null) return fb.setPreferredOutput(info)
        if (Build.VERSION.SDK_INT < 23) return false
        val at = audioTrack ?: return true
        return Api23AtRoute.setPreferred(at, info)
    }

    override fun prepareAsync() {
        val spec = sourceSpec
        if (spec == null) {
            App.ui { onErr?.invoke(this, -1, 0) }
            return
        }
        val t = Thread({ runPipeline(spec) }, "soniva-dsee-pcm")
        worker = t
        t.start()
    }

    private fun switchToFallbackOnPrepareFailure(spec: SourceSpec) {
        if (released) return
        Log.w("PcmDseeDeck", "Falling back to NativeMediaDeck for current stream")
        try {
            val fb = NativeMediaDeck(ctx, attachLegacyEnhancer = true)
            fb.setOnPreparedListener { onPrep?.invoke(this) }
            fb.setOnCompletionListener { onComp?.invoke(this) }
            fb.setOnErrorListener { _, w, e -> onErr?.invoke(this, w, e) ?: true }
            fb.setOnBufferingUpdateListener { _, p -> onBuf?.invoke(this, p) }
            fb.setOnInfoListener { _, w, e -> onInf?.invoke(this, w, e) ?: false }
            fb.setOnSeekCompleteListener { onSeek?.invoke(this) }
            fb.setOnRoutingChangedListener(onRoute)
            fb.setVolume(volL, volR)
            preferredInfo?.let { fb.setPreferredOutput(it) }
            when (spec) {
                is SourceSpec.LocalFile -> fb.setDataSourceFile(spec.file)
                is SourceSpec.ContentUri -> fb.setDataSourceUri(spec.uri)
                is SourceSpec.Url -> fb.setDataSourceUrl(spec.url)
                is SourceSpec.Progressive -> if (Build.VERSION.SDK_INT >= 23) fb.setDataSourceProgressive(spec.track) else throw IllegalStateException()
            }
            fallback = fb
            fb.prepareAsync()
        } catch (_: Throwable) {
            if (!released) App.ui { onErr?.invoke(this, 1, -1010) }
        }
    }

    private fun runPipeline(spec: SourceSpec) {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) } catch (_: Throwable) { }
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var at: AudioTrack? = null
        var progDataSource: java.io.Closeable? = null
        try {
            when (spec) {
                is SourceSpec.LocalFile -> FileInputStream(spec.file).use { fis -> ex.setDataSource(fis.fd) }
                is SourceSpec.ContentUri -> ex.setDataSource(ctx, spec.uri, null)
                is SourceSpec.Url -> ex.setDataSource(spec.url)
                is SourceSpec.Progressive -> {
                    if (Build.VERSION.SDK_INT >= 23) {
                        val ds = Api23ExtractorSource.wrap(spec.track) { released || stopped }
                        activeExtractorSource = ds
                        progDataSource = ds.closeable
                        Api23ExtractorSource.attach(ex, ds.closeable)
                    } else {
                        ex.release()
                        switchToFallbackOnPrepareFailure(spec)
                        return
                    }
                }
            }
            if (released) return

            var trackIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIdx = i; fmt = f; break
                }
            }
            if (trackIdx < 0 || fmt == null) {
                ex.release()
                try { progDataSource?.close() } catch (_: Throwable) { }
                switchToFallbackOnPrepareFailure(spec)
                return
            }
            ex.selectTrack(trackIdx)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: run {
                ex.release()
                try { progDataSource?.close() } catch (_: Throwable) { }
                switchToFallbackOnPrepareFailure(spec)
                return
            }
            var sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2) else 2
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                durMs = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).toInt().coerceAtLeast(0)
            }

            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()

            var atRouteCookie: Any? = null
            var useFloatTrack = true
            fun buildTrack(sr: Int, ch: Int): AudioTrack {
                val chMask = if (ch >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val leadFloorMs = if (Build.VERSION.SDK_INT <= 28) 320 else 220

                fun tryCreate(floatEnc: Boolean): AudioTrack? {
                    val enc = if (floatEnc) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
                    val bps = if (floatEnc) 4 else 2
                    val minBuf = AudioTrack.getMinBufferSize(sr, chMask, enc)
                    if (minBuf <= 0) return null
                    val targetBuf = maxOf(minBuf.coerceAtLeast(4096), ((sr.toLong() * ch * bps * leadFloorMs) / 1000L).toInt())
                    val af = AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setChannelMask(chMask)
                        .setEncoding(enc)
                        .build()
                    val reqSession = if (sessionId > 0) sessionId else AudioManager.AUDIO_SESSION_ID_GENERATE
                    var trk = AudioTrack(attrs, af, targetBuf, AudioTrack.MODE_STREAM, reqSession)
                    if (trk.state != AudioTrack.STATE_INITIALIZED && reqSession != AudioManager.AUDIO_SESSION_ID_GENERATE) {
                        try { trk.release() } catch (_: Throwable) { }
                        trk = AudioTrack(attrs, af, targetBuf, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
                    }
                    if (trk.state != AudioTrack.STATE_INITIALIZED) {
                        try { trk.release() } catch (_: Throwable) { }
                        return null
                    }
                    return trk
                }

                // Prefer 32-bit IEEE Float direct into AudioFlinger's native float mixer (zero 16-bit quantization loss!)
                val trk = (if (useFloatTrack) tryCreate(true)?.also { useFloatTrack = true } else null)
                    ?: tryCreate(false)?.also { useFloatTrack = false }
                    ?: throw IllegalStateException("AudioTrack failed to initialize (sr=$sr ch=$ch)")
                sessionId = trk.audioSessionId
                activeSampleRate = sr
                if (Build.VERSION.SDK_INT >= 23 && abs(currentSpeed - 1f) > 0.002f) {
                    Api23AtTempo.setSpeed(trk, currentSpeed)
                }
                preferredInfo?.let { info -> if (Build.VERSION.SDK_INT >= 23) Api23AtRoute.setPreferred(trk, info) }
                if (Build.VERSION.SDK_INT >= 24) {
                    atRouteCookie = Api24AtRouteListener.attach(trk) {
                        if (!released) App.ui { onRoute?.invoke() }
                    }
                }
                return trk
            }

            var framesWritten = 0L
            var headBase = 0L
            var lastRawHead = 0L
            var lastHeadValue = 0L
            var lastHeadMoveMs = 0L
            var primed = false

            fun resetHeadTracking() {
                framesWritten = 0L
                headBase = 0L
                lastRawHead = 0L
                lastHeadValue = 0L
                lastHeadMoveMs = 0L
                primed = false
                activeQueuedFrames = 0L
            }

            fun readUnwrappedHead(trk: AudioTrack): Long {
                val raw = try { trk.playbackHeadPosition.toLong() and 0xFFFFFFFFL } catch (_: Throwable) { 0L }
                if (raw < lastRawHead) headBase += 0x100000000L
                lastRawHead = raw
                val total = headBase + raw
                val now = android.os.SystemClock.uptimeMillis()
                if (total > lastHeadValue) {
                    lastHeadValue = total
                    lastHeadMoveMs = now
                    primed = true
                } else if (primed && lastHeadMoveMs > 0L && now - lastHeadMoveMs > 95L) {
                    // Re-enter unthrottled priming if AudioFlinger ever stalled/re-entered FS_FILLING
                    primed = false
                }
                return total
            }

            fun rebuildTrackLive(): AudioTrack? {
                if (released || stopped) return null
                return try {
                    if (Build.VERSION.SDK_INT >= 24 && at != null && atRouteCookie != null) {
                        Api24AtRouteListener.detach(at!!, atRouteCookie); atRouteCookie = null
                    }
                    try { at?.pause(); at?.flush(); at?.release() } catch (_: Throwable) { }
                    sessionId = 0
                    resetHeadTracking()
                    val fresh = buildTrack(sampleRate, channels)
                    at = fresh
                    audioTrack = fresh
                    if (playing) fresh.play()
                    fresh
                } catch (e: Throwable) {
                    Log.w("PcmDseeDeck", "Live AudioTrack rebuild failed", e)
                    null
                }
            }

            at = buildTrack(sampleRate, channels)
            audioTrack = at
            val masterChain = MasterAudioChain(sampleRate)
            var pcmBuf = ShortArray(8192)
            var rawByteBuf = ByteArray(16384)
            val floatChunkBuf = FloatArray(4096)
            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var zeroWrites = 0

            prepared = true
            App.ui { if (!released) onPrep?.invoke(this) }

            while (!released && !stopped) {
                // 1) Park cleanly while paused (unless a seek is pending)
                var seekUs = -1L
                synchronized(lock) {
                    while (!playing && pendingSeekUs < 0L && !released && !stopped) {
                        try { lock.wait(250L) } catch (_: InterruptedException) { }
                    }
                    if (pendingSeekUs >= 0L) {
                        seekUs = pendingSeekUs
                        pendingSeekUs = -1L
                    }
                }
                if (released || stopped) break
                // Reset stall clock right after unpausing so priming stays clean
                if (primed && lastHeadMoveMs > 0L) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastHeadMoveMs > 200L) lastHeadMoveMs = now
                }

                // 2) Handle instant seek
                if (seekUs >= 0L) {
                    try {
                        ex.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        dec.flush()
                        masterChain.reset()
                        resetHeadTracking()
                        inputEos = false
                        outputEos = false
                        curPosMs = (seekUs / 1000L).toInt()
                        App.ui { if (!released) onSeek?.invoke(this) }
                    } catch (_: Throwable) { }
                    continue
                }

                if (outputEos) {
                    // Drain remaining queued AudioTrack frames before signalling completion
                    val drainMs = ((activeQueuedFrames.coerceIn(0L, sampleRate.toLong() * 2L) * 1000L) / sampleRate.coerceAtLeast(16000)).coerceIn(80L, 600L)
                    try { Thread.sleep(drainMs) } catch (_: Throwable) { }
                    synchronized(lock) { playing = false }
                    releaseWake()
                    if (!released && !stopped) {
                        App.ui { if (!released && !stopped) onComp?.invoke(this) }
                    }
                    synchronized(lock) {
                        while (!playing && pendingSeekUs < 0L && !released && !stopped) {
                            try { lock.wait(300L) } catch (_: InterruptedException) { }
                        }
                    }
                    continue
                }

                // 3) Feed encoded packets into MediaCodec
                if (!inputEos) {
                    val inIdx = dec.dequeueInputBuffer(4_000L)
                    if (inIdx >= 0) {
                        val ib = dec.getInputBuffer(inIdx)
                        if (ib != null) {
                            ib.clear()
                            val read = ex.readSampleData(ib, 0)
                            if (read < 0) {
                                if (!released && !stopped && activeExtractorSource?.hadReadError == true) {
                                    throw IOException("Progressive stream read aborted mid-track")
                                }
                                dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                val pts = ex.sampleTime.coerceAtLeast(0L)
                                dec.queueInputBuffer(inIdx, 0, read, pts, 0)
                                ex.advance()
                            }
                        }
                    }
                }

                // 4) Zero-allocation PCM decode -> Unified 64-bit/32-bit float MasterAudioChain -> AudioTrack (underrun-proof lead on legacy devices!)
                val outIdx = dec.dequeueOutputBuffer(info, 6_000L)
                when {
                    outIdx >= 0 -> {
                        val ob = dec.getOutputBuffer(outIdx)
                        if (ob != null && info.size > 1 && pendingSeekUs < 0L) {
                            val byteCount = info.size and 0x7FFFFFFE // even byte count
                            ob.position(info.offset)
                            ob.limit(info.offset + byteCount)
                            val nShorts = byteCount ushr 1
                            if (nShorts > 0) {
                                if (rawByteBuf.size < byteCount) rawByteBuf = ByteArray(byteCount + 2048)
                                if (pcmBuf.size < nShorts) pcmBuf = ShortArray(nShorts + 1024)
                                // Zero-allocation ByteBuffer bulk copy (eliminates per-frame asShortBuffer() GC allocations!)
                                ob.get(rawByteBuf, 0, byteCount)
                                var bi = 0
                                for (si in 0 until nShorts) {
                                    val lo = rawByteBuf[bi].toInt() and 0xFF
                                    val hi = rawByteBuf[bi + 1].toInt()
                                    pcmBuf[si] = ((hi shl 8) or lo).toShort()
                                    bi += 2
                                }
                                var written = 0
                                val chSafe = channels.coerceAtLeast(1)
                                val stepShorts = (chSafe * 1024).coerceAtMost(floatChunkBuf.size) // ~21.3ms slice: half the JNI/wakeup overhead
                                val leadMs = if (Build.VERSION.SDK_INT <= 28) 220L else 150L      // underrun-proof on Snapdragon 810 / 2GB RAM
                                val steadyLeadFrames = (sampleRate * leadMs) / 1000L
                                val paceWaitMs = if (Build.VERSION.SDK_INT <= 28) 12L else 8L
                                while (written < nShorts && playing && pendingSeekUs < 0L && !released && !stopped) {
                                    var curAt = at!!
                                    while (primed && playing && pendingSeekUs < 0L && !released && !stopped) {
                                        val head = readUnwrappedHead(curAt)
                                        val queued = (framesWritten - head).coerceAtLeast(0L)
                                        activeQueuedFrames = queued
                                        if (!primed || queued < steadyLeadFrames) break
                                        synchronized(lock) {
                                            if (playing && pendingSeekUs < 0L && !released && !stopped) {
                                                try { lock.wait(paceWaitMs) } catch (_: InterruptedException) { }
                                            }
                                        }
                                    }
                                    if (!playing || pendingSeekUs >= 0L || released || stopped) break

                                    val chunk = min(nShorts - written, stepShorts)
                                    masterChain.processToFloat(
                                        inPcm = pcmBuf,
                                        offset = written,
                                        sampleCount = chunk,
                                        outFloat = floatChunkBuf,
                                        channels = channels,
                                        eqEnabled = Prefs.rtEqEnabled,
                                        eqPresetId = Prefs.rtEqPreset,
                                        eqCustomRaw = Prefs.rtEqCustomBands,
                                        dseeEnabled = Prefs.rtDseeEnabled,
                                        dseeMode = Prefs.rtDseeMode,
                                        gainL = volL,
                                        gainR = volR,
                                    )
                                    if (playing && curAt.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                        try { curAt.play() } catch (_: Throwable) { }
                                    }
                                    val w = try {
                                        if (useFloatTrack) {
                                            curAt.write(floatChunkBuf, 0, chunk, AudioTrack.WRITE_BLOCKING)
                                        } else {
                                            masterChain.quantizeWithDither(floatChunkBuf, pcmBuf, written, chunk)
                                            curAt.write(pcmBuf, written, chunk)
                                        }
                                    } catch (_: Throwable) { AudioTrack.ERROR_DEAD_OBJECT }
                                    if (w > 0) {
                                        if (SpectrumTap.shouldCapture()) {
                                            SpectrumTap.pushInterleaved(floatChunkBuf, w, chSafe, sampleRate, activeQueuedFrames)
                                        }
                                        written += w
                                        framesWritten += (w / chSafe)
                                        val head = readUnwrappedHead(curAt)
                                        activeQueuedFrames = (framesWritten - head).coerceAtLeast(0L)
                                        zeroWrites = 0
                                    } else if (w < 0 || ++zeroWrites >= 16) {
                                        zeroWrites = 0
                                        curAt = rebuildTrackLive() ?: throw IllegalStateException("AudioTrack write failed ($w)")
                                    } else {
                                        try { Thread.sleep(8L) } catch (_: Throwable) { }
                                    }
                                }
                                val rawMs = (info.presentationTimeUs / 1000L).toInt()
                                if (rawMs >= 0 && pendingSeekUs < 0L) {
                                    val dynLatMs = ((activeQueuedFrames * 1000L) / sampleRate.coerceAtLeast(16000)).toInt().coerceIn(40, 1200)
                                    curPosMs = (rawMs - dynLatMs).coerceAtLeast(0)
                                }
                            }
                        }
                        dec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val nf = dec.outputFormat
                        val nSr = if (nf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) nf.getInteger(MediaFormat.KEY_SAMPLE_RATE) else sampleRate
                        val nCh = if (nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2) else channels
                        if (nSr != sampleRate || nCh != channels) {
                            sampleRate = nSr; channels = nCh
                            masterChain.configure(sampleRate)
                            if (Build.VERSION.SDK_INT >= 24 && at != null && atRouteCookie != null) {
                                Api24AtRouteListener.detach(at!!, atRouteCookie); atRouteCookie = null
                            }
                            try { at?.pause(); at?.flush(); at?.release() } catch (_: Throwable) { }
                            resetHeadTracking()
                            val newAt = buildTrack(sampleRate, channels)
                            at = newAt
                            audioTrack = newAt
                            if (playing) newAt.play()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w("PcmDseeDeck", "PCM pipeline failed (prepared=$prepared)", t)
            if (!prepared && !released) {
                try { codec?.stop(); codec?.release() } catch (_: Throwable) { }; codec = null
                try { at?.release() } catch (_: Throwable) { }; at = null
                try { ex.release() } catch (_: Throwable) { }
                try { progDataSource?.close() } catch (_: Throwable) { }
                switchToFallbackOnPrepareFailure(spec)
                return
            } else if (!released && !stopped) {
                App.ui { onErr?.invoke(this, 1, -1004) }
            }
        } finally {
            activeExtractorSource = null
            releaseWake()
            try { at?.pause(); at?.flush(); at?.release() } catch (_: Throwable) { }
            if (audioTrack === at) audioTrack = null
            try { codec?.stop(); codec?.release() } catch (_: Throwable) { }
            try { ex.release() } catch (_: Throwable) { }
            try { progDataSource?.close() } catch (_: Throwable) { }
        }
    }

    private fun acquireWake() {
        try {
            if (wakeLock == null) {
                val pm = ctx.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "soniva:dsee_pcm").apply { setReferenceCounted(false) }
            }
            wakeLock?.acquire(6 * 60 * 60 * 1000L)
        } catch (_: Throwable) { }
    }

    private fun releaseWake() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) { }
    }
}

internal class AbortableExtractorSource(
    private val wakeFn: () -> Unit,
) {
    lateinit var closeable: java.io.Closeable
    @Volatile var aborted = false
    @Volatile var hadReadError = false
    fun abort() {
        aborted = true
        wakeFn()
    }
}

@TargetApi(23)
private object Api23ExtractorSource {
    fun wrap(track: StreamProxy.ProgressiveTrack, parentStopped: () -> Boolean): AbortableExtractorSource {
        val holder = AbortableExtractorSource { track.wakeReaders() }
        holder.closeable = object : MediaDataSource() {
            override fun getSize(): Long = track.total
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (holder.aborted || parentStopped()) return -1
                return try {
                    track.readAt(position, buffer, offset, size) { holder.aborted || parentStopped() }
                } catch (e: IOException) {
                    if (!holder.aborted && !parentStopped()) holder.hadReadError = true
                    throw e
                }
            }
            override fun close() {
                holder.aborted = true
                track.closeReader()
            }
        }
        return holder
    }

    fun attach(ex: MediaExtractor, ds: java.io.Closeable) {
        ex.setDataSource(ds as MediaDataSource)
    }
}

@TargetApi(23)
private object Api23AtTempo {
    fun setSpeed(at: AudioTrack, speed: Float): Boolean = try {
        at.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
        true
    } catch (_: Throwable) { false }
}

@TargetApi(23)
private object Api23AtRoute {
    fun setPreferred(at: AudioTrack, info: AudioDeviceInfo?): Boolean = try {
        at.setPreferredDevice(info)
    } catch (_: Throwable) { false }

    fun routedId(at: AudioTrack): Int = try {
        at.routedDevice?.id ?: 0
    } catch (_: Throwable) { 0 }
}

@TargetApi(24)
private object Api24AtRouteListener {
    fun attach(at: AudioTrack, onChange: () -> Unit): Any? = try {
        val l = AudioRouting.OnRoutingChangedListener { onChange() }
        at.addOnRoutingChangedListener(l, App.main)
        l
    } catch (_: Throwable) { null }

    fun detach(at: AudioTrack, cookie: Any?) {
        try { (cookie as? AudioRouting.OnRoutingChangedListener)?.let { at.removeOnRoutingChangedListener(it) } } catch (_: Throwable) { }
    }
}

@TargetApi(23)
private object Api23MpTempo {
    fun setSpeedIfPlaying(mp: MediaPlayer, speed: Float): Boolean = try {
        if (!mp.isPlaying) false else {
            mp.playbackParams = PlaybackParams().setSpeed(speed.coerceIn(0.50f, 2.00f)).setPitch(1f)
            true
        }
    } catch (_: Throwable) { false }

    fun resetIfPlaying(mp: MediaPlayer) {
        try {
            if (mp.isPlaying && abs(mp.playbackParams.speed - 1f) > 0.002f) {
                mp.playbackParams = PlaybackParams().setSpeed(1f).setPitch(1f)
            }
        } catch (_: Throwable) { }
    }
}

@TargetApi(26)
private object Api26MpSeek {
    fun seekExact(mp: MediaPlayer, ms: Long) { mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST) }
}

@TargetApi(28)
private object Api28MpRoute {
    fun setPreferred(mp: MediaPlayer, info: AudioDeviceInfo?): Boolean = try {
        mp.setPreferredDevice(info)
    } catch (_: Throwable) { false }

    fun routedId(mp: MediaPlayer): Int = try {
        mp.routedDevice?.id ?: 0
    } catch (_: Throwable) { 0 }

    fun attachListener(mp: MediaPlayer, onChange: () -> Unit): Any? = try {
        val l = AudioRouting.OnRoutingChangedListener { onChange() }
        mp.addOnRoutingChangedListener(l, App.main)
        l
    } catch (_: Throwable) { null }

    fun detachListener(mp: MediaPlayer, cookie: Any?) {
        try { (cookie as? AudioRouting.OnRoutingChangedListener)?.let { mp.removeOnRoutingChangedListener(it) } } catch (_: Throwable) { }
    }
}