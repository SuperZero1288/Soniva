package app.soniva.player

import android.annotation.TargetApi
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.audiofx.Equalizer
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import app.soniva.ui.Theme
import java.io.File
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/** Android implementation of :core [PlayerHost] (AudioManager focus, WifiLock, AudioDeviceInfo routing, Equalizer MixEQ, MediaCodec OutroScan). */
class AndroidPlayerHost(private val ctx: Context) : PlayerHost, AudioManager.OnAudioFocusChangeListener {
    private val appCtx = ctx.applicationContext
    private val am: AudioManager get() = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focus = false
    private var resumeOnGain = false
    private var wifiLock: WifiManager.WifiLock? = null

    override fun createDeck(): AudioDeck = AudioDecks.create(appCtx)
    override fun supportsLinearMakeupBoost(deck: AudioDeck): Boolean = deck is PcmDseeDeck
    override fun supportsDirectProgressive(): Boolean = Build.VERSION.SDK_INT >= 23
    override fun supportsTempoMatch(): Boolean = Build.VERSION.SDK_INT >= 23
    override fun preferAdtsByDefault(): Boolean = Build.VERSION.SDK_INT < 21
    override fun allowAdtsErrorFallback(): Boolean = true

    override fun resolveLocalSource(videoId: String): LocalAudioSource? {
        val uri = LocalMusic.resolveAudioUri(videoId) ?: return null
        val file = LocalMusic.readableFile(videoId)
        return LocalAudioSource(file = file, uriString = uri.toString(), platformUri = uri)
    }

    override fun attachPlatformUri(deck: AudioDeck, platformUri: Any) {
        (deck as? AndroidAudioDeck)?.setDataSourceUri(platformUri as Uri)
    }

    override fun applyPreferredRoute(deck: AudioDeck, preferredDeviceId: Int?, preferredDeviceName: String?): Boolean {
        if (Build.VERSION.SDK_INT < 23) return false
        val info = if (preferredDeviceId != null) Api23Routing.findById(am, preferredDeviceId) else null
        if (preferredDeviceId != null && info == null) return false
        return (deck as? AndroidAudioDeck)?.setPreferredOutput(info) ?: false
    }

    override fun isRouteDeviceAvailable(deviceId: Int): Boolean {
        if (Build.VERSION.SDK_INT < 23) return false
        val devs = Api23Routing.listOutputTypes(am)
        val has35mm = devs.any { it.second == 3 || it.second == 4 }
        val match = devs.firstOrNull { it.first == deviceId }
        return match != null && !(has35mm && match.second == 2)
    }

    override fun onNotifyState() {
        PlaybackService.update()
        if (PlaybackService.instance == null) app.soniva.widget.JacketWidget.refresh(appCtx)
    }

    override fun onPlaybackStarted() {
        PlaybackService.ensureStarted(appCtx)
    }

    override fun onMonochromeAdaptive(active: Boolean) {
        Theme.setMonochromeAdaptive(appCtx, active)
    }

    @Suppress("DEPRECATION")
    override fun requestAudioFocus(): Boolean {
        if (focus) return true
        val r = am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        focus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return focus
    }

    @Suppress("DEPRECATION")
    override fun abandonAudioFocus() {
        am.abandonAudioFocus(this)
        focus = false
    }

    override fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { focus = false; resumeOnGain = false; Player.pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { resumeOnGain = Player.isPlaying; Player.pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Player.onFocusDuck(0.25f)
            AudioManager.AUDIOFOCUS_GAIN -> {
                focus = true
                Player.onFocusDuck(1f)
                if (resumeOnGain) { resumeOnGain = false; Player.play() }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun acquireNetworkLock() {
        if (wifiLock == null) {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "soniva:stream").apply { setReferenceCounted(false) }
        }
        try { wifiLock?.acquire() } catch (_: Throwable) { }
    }

    override fun releaseNetworkLock() {
        try { wifiLock?.release() } catch (_: Throwable) { }
    }

    override fun analyzeOutroSilence(file: File, durMs: Long): Long? =
        if (Build.VERSION.SDK_INT >= 16) Api16OutroScan.analyze(file, durMs) else null

    override fun createMixEq(deck: AudioDeck): Any? = try {
        val sid = deck.audioSessionId
        if (sid <= 0) null else Equalizer(0, sid).apply { enabled = true }
    } catch (_: Throwable) { null }

    override fun applyMixEq(handle: Any?, lowLevel: Float, highLevel: Float) {
        val eq = handle as? Equalizer ?: return
        try {
            val bands = eq.numberOfBands.toInt()
            if (bands < 2) return
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val lowMb = (minMb * (1f - lowLevel.coerceIn(0f, 1f))).toInt().coerceIn(minMb, 0).toShort()
            val highMb = (minMb * (1f - highLevel.coerceIn(0f, 1f))).toInt().coerceIn(minMb, 0).toShort()
            eq.setBandLevel(0, lowMb)
            if (bands >= 3) eq.setBandLevel(1, (lowMb / 2).toShort())
            eq.setBandLevel((bands - 1).toShort(), highMb)
        } catch (_: Throwable) { }
    }

    override fun releaseMixEq(handle: Any?) {
        try { (handle as? Equalizer)?.release() } catch (_: Throwable) { }
    }

    override fun estimateHardwareSinkLatencyMs(deck: AudioDeck): Long {
        val btActive = if (Build.VERSION.SDK_INT >= 23) {
            val devs = Api23Routing.listOutputTypes(am)
            val routed = deck.routedDeviceId
            if (routed > 0) {
                val t = devs.firstOrNull { it.first == routed }?.second ?: 0
                t == 7 || t == 8 || t == 26 || t == 27
            } else {
                val hasWired = devs.any { it.second == 3 || it.second == 4 || it.second == 11 || it.second == 22 }
                !hasWired && devs.any { it.second == 7 || it.second == 8 || it.second == 26 || it.second == 27 }
            }
        } else {
            @Suppress("DEPRECATION")
            try { am.isBluetoothA2dpOn } catch (_: Throwable) { false }
        }
        return if (btActive) 430L else 120L
    }

    override fun onCommandStop() {
        Player.pause()
        PlaybackService.stop(appCtx)
    }
}

@TargetApi(23)
private object Api23Routing {
    fun findById(am: AudioManager, id: Int): AudioDeviceInfo? = try {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
    } catch (_: Throwable) { null }

    fun listOutputTypes(am: AudioManager): List<Pair<Int, Int>> = try {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id to it.type }
    } catch (_: Throwable) { emptyList() }
}

@TargetApi(16)
private object Api16OutroScan {
    @Suppress("DEPRECATION")
    fun analyze(file: File, totalDurationMs: Long): Long? {
        if (!file.exists() || totalDurationMs < 25_000L) return null
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.absolutePath)
            var trackIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIdx = i; fmt = f; break
                }
            }
            if (trackIdx < 0 || fmt == null) return null
            ex.selectTrack(trackIdx)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val scanLenMs = minOf(25_000L, totalDurationMs - 10_000L)
            val startMs = (totalDurationMs - scanLenMs).coerceAtLeast(0L)
            ex.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val actualStartMs = (ex.sampleTime / 1000L).coerceAtLeast(0L)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val windowMs = 100L
            val samplesPerWin = ((sampleRate * channels * windowMs) / 1000L).toInt().coerceAtLeast(1)
            val buckets = ArrayList<Float>(300)
            var sumSq = 0.0
            var count = 0

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val inBufs = codec.inputBuffers
            var outBufs = codec.outputBuffers
            var loops = 0
            while (!outputDone && loops++ < 6000) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5000)
                    if (inIdx >= 0) {
                        val ib = inBufs[inIdx]
                        val n = ex.readSampleData(ib, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5000)
                when {
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val ob = outBufs[outIdx]
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val sb = ob.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val nShorts = sb.remaining()
                            for (k in 0 until nShorts) {
                                val v = sb.get(k) / 32768.0
                                sumSq += v * v
                                count++
                                if (count >= samplesPerWin) {
                                    val rms = sqrt(sumSq / count)
                                    val db = if (rms <= 1e-6) -100f else (20.0 * log10(rms)).toFloat()
                                    buckets.add(db)
                                    sumSq = 0.0; count = 0
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> outBufs = codec.outputBuffers
                }
            }
            if (count > 0) {
                val rms = sqrt(sumSq / count)
                buckets.add(if (rms <= 1e-6) -100f else (20.0 * log10(rms)).toFloat())
            }
            return OutroTrim.findTrimEndMs(buckets.toFloatArray(), actualStartMs, windowMs, totalDurationMs)
        } finally {
            try { codec?.stop(); codec?.release() } catch (_: Throwable) { }
            try { ex.release() } catch (_: Throwable) { }
        }
    }
}
