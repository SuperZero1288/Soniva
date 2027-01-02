package app.soniva.player

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import app.soniva.App
import app.soniva.Prefs
import app.soniva.model.MixEq
import app.soniva.model.MixFx
import app.soniva.model.MixStyle
import app.soniva.model.MixTransition
import app.soniva.model.Setlist
import app.soniva.model.SetlistStore
import app.soniva.model.Song
import app.soniva.model.Stream
import app.soniva.net.BpmMath
import app.soniva.net.BpmProvider
import app.soniva.net.BpmResult
import app.soniva.net.LyricsProvider
import app.soniva.net.LyricsResult
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.ui.Theme
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

enum class PState { IDLE, LOADING, PLAYING, PAUSED, ERROR }
enum class Repeat { OFF, ALL, ONE }

interface PlayerListener {
    fun onPlayerState() {}
    fun onQueueChanged() {}
}

/** Playback engine: queue, AudioDeck (Real-Time PCM DSEE + MediaPlayer fallback), stream resolving and audio focus. Lives as a process singleton. */
object Player : AudioManager.OnAudioFocusChangeListener {
    private const val TAG = "Player"
    const val PREMIUM_UNSUPPORTED_MSG = "プレミアム楽曲は現在非対応です"

    /** Pure-Kotlin detector for YouTube Music Premium / SoundCloud Go+ paywall rejection messages. */
    fun isPremiumErrorMessage(msg: String?): Boolean {
        if (msg.isNullOrBlank()) return false
        val low = msg.lowercase()
        return low.contains("music premium") ||
            low.contains("youtube premium") ||
            low.contains("premium のメンバー") ||
            low.contains("premiumメンバー") ||
            low.contains("premiumのみ") ||
            low.contains("premium のみ") ||
            low.contains("premium only") ||
            low.contains("premium members") ||
            low.contains("プレミアム") ||
            low.contains("soundcloud go+") ||
            low.contains("go+ only")
    }
    private val ctx: Context get() = App.instance

    val queue = ArrayList<Song>()
    private var original: List<Song>? = null
    var index = -1
        private set
    var state = PState.IDLE
        private set
    var repeat = Repeat.OFF
        private set
    var shuffle = false
        private set
    var error: String? = null
        private set
    var isPremiumBlocked: Boolean = false
        private set
    var errorSeq: Int = 0
        private set
    @Volatile var bufferedFraction: Float = 0f
        private set
    var queueTitle: String = ""
    var activeSetlistId: String? = null
        private set
    private var setlistTransitions: Map<Int, MixTransition> = emptyMap()
    private var radioContinuation: String? = null
    private var radioPlaylistId: String? = null
    private var radioMode = false
    private var loadingMore = false

    private var mp: AudioDeck? = null
    private var prepared = false
    private var playWhenReady = true
    private var adts = false
    private var adtsFullTrack = false
    private var adtsNextWindowMs = -1L
    private var forceAdtsFallback = false
    private var baseOffset = 0L
    private var pendingSeek = -1L
    private var lastValidPos = 0L
    private var lastPosAtMs = 0L
    private var seekGraceUntilMs = 0L
    private var trackPreparedAt = 0L
    private var outroConfirm = 0
    private var activeProgTrack: StreamProxy.ProgressiveTrack? = null
    private var activeHlsTrack: StreamProxy.HlsTrack? = null
    private var stream: Stream? = null

    // Dual-deck crossfade state (preloaded next deck + fading-out outgoing deck)
    private var nextMp: AudioDeck? = null
    private var nextPrepared = false
    private var nextPrepToken = -1
    private var nextIndex = -1
    private var nextSong: Song? = null
    private var nextStream: Stream? = null
    private var nextProgTrack: StreamProxy.ProgressiveTrack? = null
    private var nextHlsTrack: StreamProxy.HlsTrack? = null
    private var nextAdts = false
    private var nextAdtsFullTrack = false
    private var nextAdtsNextWindowMs = -1L
    private var nextBaseOffset = 0L
    private var nextInStartMs = 0L
    private var nextLocalFile: File? = null

    private var outMp: AudioDeck? = null
    private var outLoudnessFx: Any? = null
    private var outStream: Stream? = null
    private var outGain = 0f
    private var crossfading = false
    private var crossfadeStartMs = 0L
    private var crossfadeDurMs = 0L
    private var crossfadeCurveActive = 0
    private var crossfadeEqActive = MixEq.OFF
    private var crossfadeFxActive = MixFx.OFF
    private var outEqFx: Any? = null
    private var inEqFx: Any? = null
    private var activeTempoPlan: BpmMath.TempoMatchPlan? = null
    private var tempoTickCount = 0
    private var nextBpmPrefetchedKey = ""
    var preferredDeviceId: Int? = null
        private set

    val isCrossfading: Boolean get() = crossfading
    var isTempoMatched: Boolean = false
        private set
    var crossfadeProgress: Float = 0f
        private set
    var outgoingSong: Song? = null
        private set
    var outgoingBpm: BpmResult? = null
        private set
    private var playCpn = ""
    private var historyReportedToken = -1
    private var watchtimeTask: Runnable? = null
    private var token = 0
    private var retried = false
    private val streamCache = HashMap<String, Stream>()
    private val listeners = ArrayList<PlayerListener>()
    private var focus = false
    private var duckVolume = 1f
    private var fadeVolume = 1f
    private var loudnessFx: Any? = null
    @Volatile private var outroTrimMs = -1L
    @Volatile private var userSoughtPastTrim = false
    private var outroSkippedToken = -1
    private var wifiLock: WifiManager.WifiLock? = null
    var likedIds = HashSet<String>()

    val current: Song? get() = queue.getOrNull(index)
    val isPlaying get() = state == PState.PLAYING
    val isActive get() = state == PState.PLAYING || state == PState.LOADING

    fun addListener(l: PlayerListener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: PlayerListener) { listeners.remove(l) }
    private fun notifyState() = App.ui {
        listeners.toList().forEach { it.onPlayerState() }
        PlaybackService.update()
        if (PlaybackService.instance == null) app.soniva.widget.JacketWidget.refresh(ctx)
    }
    private fun notifyQueue() = App.ui { listeners.toList().forEach { it.onQueueChanged() }; saveQueue() }

    val useAdts: Boolean get() = forceAdtsFallback || when (Prefs.streamMode) { 1 -> false; 2 -> true; else -> Build.VERSION.SDK_INT < 21 }

    // ---------------- queue API ----------------

    fun playQueue(
        songs: List<Song>,
        start: Int = 0,
        title: String = "",
        radioFrom: String? = null,
    ) {
        if (songs.isEmpty()) return
        queue.clear(); queue.addAll(songs); original = null; shuffle = false
        radioContinuation = null; radioPlaylistId = radioFrom
        radioMode = radioFrom != null
        queueTitle = title
        activeSetlistId = null
        setlistTransitions = emptyMap()
        notifyQueue()
        playAt(start.coerceIn(0, songs.size - 1))
    }

    /** Starts a user-created Setlist with its custom track-to-track Mix transitions enabled. */
    fun playSetlist(sl: Setlist, start: Int = 0) {
        if (sl.songs.isEmpty()) return
        queue.clear(); queue.addAll(sl.songs); original = null; shuffle = false
        radioContinuation = null; radioPlaylistId = null; radioMode = false
        queueTitle = sl.title
        activeSetlistId = sl.id
        setlistTransitions = HashMap(sl.transitions)
        notifyQueue()
        playAt(start.coerceIn(0, sl.songs.size - 1))
    }

    /** Updates live transitions if the user edits the currently playing Setlist. */
    fun updateActiveSetlist(sl: Setlist) {
        if (activeSetlistId != sl.id) return
        setlistTransitions = HashMap(sl.transitions)
        validateNextDeck()
        scheduleOutroWatcher()
    }

    /** Previews a single Setlist transition live, starting 3.5s before Track A's Out point into Track B's In point. */
    fun previewSetlistTransition(songA: Song, songB: Song, tr: MixTransition) {
        queue.clear(); queue.add(songA); queue.add(songB); original = null; shuffle = false
        radioContinuation = null; radioPlaylistId = null; radioMode = false
        queueTitle = "Mix プレビュー"
        activeSetlistId = "__preview__"
        val activeTr = tr.copy(enabled = true)
        setlistTransitions = mapOf(0 to activeTr)
        val estDurMs = (songA.durationSec * 1000L).coerceAtLeast(20_000L)
        val trig = MixStyle.computeTriggerMs(activeTr, estDurMs)
        val startAt = (trig - 3_500L).coerceAtLeast(0L)
        notifyQueue()
        playAt(0, startMs = startAt, autoPlay = true)
    }

    /** Start a song and fill the queue with personalized YouTube Music or SoundCloud radio recommendations (not limited to visible shelf items). */
    fun playRadio(
        song: Song,
        playlistId: String? = null,
        params: String? = null,
        title: String? = null,
        fallbackQueue: List<Song> = emptyList(),
    ) {
        if (LocalMusic.isLocal(song.videoId)) {
            val list = if (fallbackQueue.isNotEmpty()) {
                if (fallbackQueue.any { it.videoId == song.videoId }) fallbackQueue else listOf(song) + fallbackQueue
            } else listOf(song)
            val idx = list.indexOfFirst { it.videoId == song.videoId }.coerceAtLeast(0)
            playQueue(list, idx, title?.ifEmpty { null } ?: "ローカル")
            return
        }
        val radioTitle = title?.ifEmpty { null } ?: if (SoundCloud.isTrack(song.videoId)) "SoundCloud ラジオ" else "ラジオ"
        playQueue(listOf(song), 0, radioTitle, radioFrom = playlistId ?: song.playlistId ?: if (SoundCloud.isTrack(song.videoId)) "sc_radio" else "RDAMVM${song.videoId}")
        radioMode = true
        val vid = song.videoId
        fun appendFallbackIfEmpty() {
            if (current?.videoId != vid || queue.size > 1 || fallbackQueue.isEmpty()) return
            val known = queue.map { it.videoId }.toHashSet()
            val extra = fallbackQueue.filter { it.videoId !in known }
            if (extra.isNotEmpty()) { queue.addAll(extra); notifyQueue() }
        }
        if (SoundCloud.isTrack(vid)) {
            App.bg({ SoundCloud.related(SoundCloud.trackId(vid)) }) { r ->
                if (current?.videoId != vid) return@bg
                r.onSuccess { rel ->
                    val known = queue.map { it.videoId }.toHashSet()
                    val fresh = rel.filter { it.videoId !in known }
                    if (fresh.isNotEmpty()) {
                        queue.addAll(fresh)
                        currentRelatedId = vid
                        notifyQueue()
                    } else appendFallbackIfEmpty()
                }
                r.onFailure { appendFallbackIfEmpty() }
            }
            return
        }
        App.bg({ YTM.next(vid, playlistId ?: song.playlistId ?: "RDAMVM$vid", params ?: song.params) }) { r ->
            if (current?.videoId != vid) return@bg
            r.onSuccess { q ->
                val known = queue.map { it.videoId }.toHashSet()
                val rest = q.songs.filter { it.videoId !in known }
                val head = q.songs.firstOrNull { it.videoId == vid }
                if (head != null && queue.isNotEmpty() && queue[0].videoId == vid) queue[0] = mergeSong(queue[0], head)
                if (rest.isNotEmpty()) {
                    queue.addAll(rest)
                    radioContinuation = q.continuation
                    radioPlaylistId = q.playlistId ?: "RDAMVM$vid"
                    currentLyricsId = q.lyricsId; currentRelatedId = q.relatedId
                    notifyQueue()
                } else {
                    appendFallbackIfEmpty()
                }
            }
            r.onFailure { appendFallbackIfEmpty() }
        }
    }

    /** Play a playlist / mix by id through the `next` endpoint (used for mixes & shuffle). */
    fun playPlaylistId(playlistId: String, params: String? = null, title: String = "") {
        state = PState.LOADING; notifyState()
        App.bg({ YTM.next(null, playlistId, params) }) { r ->
            r.onSuccess { q -> if (q.songs.isNotEmpty()) { playQueue(q.songs, 0, title, q.playlistId); radioContinuation = q.continuation } else failed("曲が見つかりません") }
            r.onFailure { failed(it.message ?: "読み込みに失敗しました") }
        }
    }

    private fun mergeSong(a: Song, b: Song) = a.copy(
        artists = a.artists.ifEmpty { b.artists }, album = a.album ?: b.album,
        durationSec = if (a.durationSec > 0) a.durationSec else b.durationSec, thumb = b.thumb ?: a.thumb,
        isVideo = b.isVideo
    )

    fun playNext(song: Song) {
        if (queue.isEmpty()) { playQueue(listOf(song)); return }
        queue.add(index + 1, song); validateNextDeck(); notifyQueue()
    }

    fun addToQueue(song: Song) {
        if (queue.isEmpty()) { playQueue(listOf(song)); return }
        queue.add(song); validateNextDeck(); notifyQueue()
    }

    fun removeAt(i: Int) {
        if (i == index || i !in queue.indices) return
        queue.removeAt(i); if (i < index) index--
        validateNextDeck(); notifyQueue()
    }

    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices) return
        val s = queue.removeAt(from); queue.add(to, s)
        index = when { from == index -> to; from < index && to >= index -> index - 1; from > index && to <= index -> index + 1; else -> index }
        validateNextDeck(); notifyQueue()
    }

    fun toggleShuffle() {
        val cur = current ?: return
        if (!shuffle) {
            original = ArrayList(queue)
            val rest = queue.filterIndexed { i, _ -> i != index }.shuffled()
            queue.clear(); queue.add(cur); queue.addAll(rest); index = 0
        } else {
            val orig = original
            if (orig != null) { queue.clear(); queue.addAll(orig); index = queue.indexOfFirst { it.videoId == cur.videoId }.coerceAtLeast(0) }
            original = null
        }
        shuffle = !shuffle
        validateNextDeck(); notifyQueue(); notifyState()
    }

    fun cycleRepeat() {
        repeat = when (repeat) { Repeat.OFF -> Repeat.ALL; Repeat.ALL -> Repeat.ONE; Repeat.ONE -> Repeat.OFF }
        validateNextDeck(); notifyState()
    }

    // ---------------- transport ----------------

    var currentLyricsId: String? = null
        private set
    var currentRelatedId: String? = null
        private set
    var currentLyrics: LyricsResult? = null
        private set
    var lyricsResolved: Boolean = false
        private set
    var currentBpm: BpmResult? = null
        private set
    var currentWaveform: FloatArray? = null
        private set
    private var currentLocalFile: File? = null
    private var currentLocalDurMs: Long = 0L
    private var lyricsToken = 0

    private fun isMetered(): Boolean =
        if (Build.VERSION.SDK_INT >= 16) Api16Net.isMetered(ctx) else false

    fun playAt(i: Int, startMs: Long = 0, autoPlay: Boolean = true, fromAutoSkip: Boolean = false) {
        if (i !in queue.indices) return
        autoSkipTask?.let { App.main.removeCallbacks(it) }; autoSkipTask = null
        if (!fromAutoSkip) consecutiveErrors = 0
        reportFinalWatchtimeIfNeeded()
        index = i
        val song = queue[i]
        token++
        val myToken = token
        retried = false
        error = null
        isPremiumBlocked = false
        releasePlayer(keepVideoId = song.videoId)
        playWhenReady = autoPlay
        state = PState.LOADING
        bufferedFraction = 0f
        baseOffset = 0; pendingSeek = -1
        lastValidPos = startMs.coerceAtLeast(0L)
        lastPosAtMs = SystemClock.uptimeMillis()
        seekGraceUntilMs = if (startMs > 0L) lastPosAtMs + 4_000L else 0L
        trackPreparedAt = 0L; outroConfirm = 0
        playCpn = newCpn(); historyReportedToken = -1
        fadeVolume = 1f; outroTrimMs = -1L; userSoughtPastTrim = false; outroSkippedToken = -1
        currentLyricsId = null; currentRelatedId = null
        val (hit, cachedLyr) = LyricsProvider.getCached(song.videoId)
        currentLyrics = if (hit) cachedLyr else null
        lyricsResolved = hit
        currentBpm = BpmProvider.getCached(song.videoId)
        currentLocalFile = null; currentLocalDurMs = 0L
        currentWaveform = if (Prefs.seekWaveform) WaveformProvider.getCached(song.videoId) else null
        Theme.setMonochromeAdaptive(ctx, currentLyrics?.subeanaStyle == true)
        notifyState(); notifyQueue()
        PlaybackService.ensureStarted(ctx)
        History.add(song)
        resolveAndPlay(song, myToken, startMs)
        resolveBpmForCurrent(song, myToken)
        if (Prefs.seekWaveform && currentWaveform == null && SoundCloud.isTrack(song.videoId)) {
            resolveSoundCloudWaveform(song.videoId, myToken)
        }
        maybeLoadMore()
        fetchTrackMetadata(song, myToken)
    }

    private fun fetchTrackMetadata(song: Song, myToken: Int) {
        if (LocalMusic.isLocal(song.videoId)) {
            if (!lyricsResolved) resolveLyrics(song, null, myToken)
            return
        }
        if (SoundCloud.isTrack(song.videoId)) {
            currentRelatedId = song.videoId
            if (!lyricsResolved) resolveLyrics(song, null, myToken)
            return
        }
        App.bg({ YTM.next(song.videoId, null) }) { r ->
            if (myToken != token) return@bg
            var targetSong = song
            r.onSuccess { q ->
                currentLyricsId = q.lyricsId; currentRelatedId = q.relatedId
                val full = q.songs.firstOrNull { it.videoId == song.videoId }
                if (full != null && index in queue.indices && queue[index].videoId == song.videoId) {
                    targetSong = mergeSong(queue[index], full)
                    queue[index] = targetSong; notifyQueue()
                }
                notifyState()
            }
            if (!lyricsResolved) resolveLyrics(targetSong, currentLyricsId, myToken)
        }
    }

    private fun resolveBpmForCurrent(song: Song, myToken: Int) {
        if (currentBpm == null || (currentBpm?.source == app.soniva.net.BpmSource.OSU && currentBpm?.timelineChecked == false)) {
            val localF = if (LocalMusic.isLocal(song.videoId)) LocalMusic.readableFile(song.videoId) else null
            BpmProvider.resolveAsync(song, localFile = localF) { res ->
                if (res != null && myToken == token && current?.videoId == song.videoId) {
                    App.ui {
                        if (myToken == token) {
                            currentBpm = res
                            notifyState()
                        }
                    }
                }
            }
        }
        val tr = activeSetlistTransition()
        val nIdx = if (tr != null) nextTrackIndex() else -1
        val nxt = if (nIdx in queue.indices) queue[nIdx] else null
        if (nxt != null && BpmProvider.getCached(nxt.videoId) == null) {
            nextBpmPrefetchedKey = "$myToken:${nxt.videoId}"
            BpmProvider.resolveAsync(nxt) { res ->
                if (res != null && myToken == token) App.ui { notifyState() }
            }
        }
    }

    private fun resolveLyrics(song: Song, lyricsId: String?, myToken: Int) {
        val lt = ++lyricsToken
        App.bg({ LyricsProvider.resolve(song, lyricsId) }) { r ->
            if (myToken != token || lt != lyricsToken) return@bg
            currentLyrics = r.getOrNull()
            lyricsResolved = true
            Theme.setMonochromeAdaptive(ctx, currentLyrics?.subeanaStyle == true)
            notifyState()
        }
    }

    /** Retries lyrics fetch on demand if the user opens the Lyrics tab before background resolution finished. */
    fun ensureLyrics() {
        val song = current ?: return
        if (lyricsResolved) return
        resolveLyrics(song, currentLyricsId, token)
    }

    /** Immediately refreshes lyrics for the active track (e.g. after importing or deleting a local .lrc file). */
    fun reloadCurrentLyrics() {
        val song = current ?: return
        LyricsProvider.invalidate(song.videoId)
        val local = app.soniva.net.LocalLyricsStore.load(song.videoId)
        if (local != null) {
            ++lyricsToken
            currentLyrics = local
            lyricsResolved = true
            Theme.setMonochromeAdaptive(ctx, local.subeanaStyle)
            notifyState()
        } else {
            currentLyrics = null
            lyricsResolved = false
            Theme.setMonochromeAdaptive(ctx, false)
            notifyState()
            resolveLyrics(song, currentLyricsId, token)
        }
    }

    private fun newCpn(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val rnd = java.util.Random()
        return CharArray(16) { chars[rnd.nextInt(chars.length)] }.concatToString()
    }

    private fun resolveAndPlay(song: Song, myToken: Int, startMs: Long) {
        if (LocalMusic.isLocal(song.videoId)) {
            val uri = LocalMusic.resolveAudioUri(song.videoId)
            if (uri == null) {
                failed("ローカル音源が見つかりません")
                return
            }
            val directFile = LocalMusic.readableFile(song.videoId)
            val s = Stream(
                url = uri.toString(),
                itag = 0,
                mime = "audio/*",
                contentLength = directFile?.length() ?: 0L,
                initEnd = 0L,
                indexStart = 0L,
                indexEnd = 0L,
                durationMs = (song.durationSec * 1000L).coerceAtLeast(0L),
                loudnessDb = 0.0,
                client = "LOCAL",
                expiresAt = Long.MAX_VALUE,
            )
            stream = s
            startStream(s, startMs, null, null, myToken, directFile = directFile, contentUri = uri)
            return
        }
        if (SoundCloud.isTrack(song.videoId)) {
            val metered = isMetered()
            App.playBg({
                SoundCloud.resolveForPlayback(
                    ctx = ctx,
                    trackId = SoundCloud.trackId(song.videoId),
                    videoId = song.videoId,
                    metered = metered,
                    startMs = startMs,
                    knownDurationMs = (song.durationSec * 1000L).coerceAtLeast(0L),
                    permalinkUrl = song.extra,
                    onProgress = { f -> if (myToken == token) bufferedFraction = f },
                    isCancelled = { myToken != token },
                )
            }) { r ->
                if (myToken != token) return@playBg
                r.onSuccess { src ->
                    when (src) {
                        is SoundCloud.PlaybackSource.CachedFile -> {
                            stream = src.stream
                            startStream(src.stream, startMs, null, null, myToken, directFile = src.file)
                        }
                        is SoundCloud.PlaybackSource.Progressive -> {
                            stream = src.stream
                            startStream(src.stream, startMs, null, src.track, myToken)
                        }
                        is SoundCloud.PlaybackSource.Hls -> {
                            stream = src.stream
                            startStream(src.stream, startMs, null, null, myToken, hlsTrack = src.track)
                        }
                    }
                }
                r.onFailure { failed(it.message ?: "SoundCloud の曲を再生できません") }
            }
            return
        }
        val metered = isMetered()
        App.playBg({
            val cached = synchronized(streamCache) { streamCache[song.videoId] }
            var playerSong: Song? = null
            var s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 60_000 && (!useAdts || cached.mime.contains("mp4"))) cached
            else YTM.stream(song.videoId, !useAdts).also { playerSong = it.song }.stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
            val localAdts = if (useAdts && s.mime.contains("mp4")) {
                try {
                    AdtsCache.prepare(ctx, song.videoId, s, startMs)
                } catch (e: StreamGoneException) {
                    synchronized(streamCache) { streamCache.remove(song.videoId) }
                    s = YTM.stream(song.videoId, !useAdts, excludeClient = s.client).also { if (playerSong == null) playerSong = it.song }.stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
                    AdtsCache.prepare(ctx, song.videoId, s, startMs)
                }
            } else null
            val progTrack = if (!useAdts && (s.mime.contains("mp4") || s.mime.contains("webm"))) {
                val prog: (Float) -> Unit = { f -> if (myToken == token) bufferedFraction = f }
                try {
                    StreamProxy.prepareProgressive(song.videoId, s, metered, prog) { myToken != token }
                } catch (e: StreamGoneException) {
                    synchronized(streamCache) { streamCache.remove(song.videoId) }
                    s = YTM.stream(song.videoId, !useAdts, excludeClient = s.client).also { if (playerSong == null) playerSong = it.song }.stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
                    StreamProxy.prepareProgressive(song.videoId, s, metered, prog) { myToken != token }
                } catch (_: Throwable) { null }
            } else null
            Pair(Triple(s, localAdts, progTrack), playerSong)
        }) { r ->
            if (myToken != token) return@playBg
            r.onSuccess { (triple, pSong) ->
                val (s, localAdts, progTrack) = triple
                if (pSong != null && pSong.isVideo && index in queue.indices && queue[index].videoId == song.videoId && !queue[index].isVideo) {
                    queue[index] = queue[index].copy(isVideo = true)
                    notifyQueue()
                }
                stream = s; startStream(s, startMs, localAdts, progTrack, myToken)
            }
            r.onFailure { failed(it.message ?: "再生できません") }
        }
    }

    private fun startStream(
        s: Stream,
        startMs: Long,
        prebuilt: AdtsCache.LocalAdts? = null,
        progTrack: StreamProxy.ProgressiveTrack? = null,
        myToken: Int = token,
        directFile: File? = null,
        contentUri: android.net.Uri? = null,
        hlsTrack: StreamProxy.HlsTrack? = null,
    ) {
        adts = directFile == null && contentUri == null && hlsTrack == null && useAdts && s.mime.contains("mp4")
        if (adts && prebuilt == null) {
            val vid = current?.videoId ?: "x"
            App.bg({ AdtsCache.prepare(ctx, vid, s, startMs) }) { r ->
                if (myToken != token) return@bg
                r.onSuccess { startStream(s, startMs, it, null, myToken) }
                r.onFailure { failed(it.message ?: "AAC 変換に失敗しました") }
            }
            return
        }
        StreamProxy.stopAll(keepVideoId = progTrack?.videoId ?: hlsTrack?.videoId)
        val p = AudioDecks.create(ctx)
        mp = p
        prepared = false
        try {
            applyPreferredRoute(p)
            p.setOnRoutingChangedListener {
                val pref = preferredDeviceId
                val routed = p.routedDeviceId
                if (pref != null && routed > 0 && routed != pref) {
                    markRouteBlocked(pref)
                    preferredDeviceId = null
                }
                notifyState()
            }
            p.setOnPreparedListener { onDeckPrepared(it) }
            p.setOnCompletionListener { onDeckCompletion(it) }
            p.setOnErrorListener { d, w, e -> onDeckError(d, w, e) }
            p.setOnBufferingUpdateListener { mpRef, percent ->
                if (mpRef === mp && !adtsFullTrack && progTrack == null && hlsTrack == null) bufferedFraction = (percent / 100f).coerceIn(0f, 1f)
            }
            p.setOnInfoListener { _, what, _ ->
                when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> if (state == PState.PLAYING) { state = PState.LOADING; notifyState() }
                    MediaPlayer.MEDIA_INFO_BUFFERING_END -> if (state == PState.LOADING && prepared) { state = if (p.isPlaying) PState.PLAYING else PState.PAUSED; notifyState() }
                }
                false
            }
            if (directFile != null && directFile.exists()) {
                adtsFullTrack = true
                adtsNextWindowMs = -1L
                baseOffset = 0
                bufferedFraction = 1f
                pendingSeek = if (startMs > 0) startMs else -1
                p.setDataSourceFile(directFile)
                scheduleDeferredMediaAnalysis(current?.videoId, directFile, s.durationMs, myToken, includeOutro = true)
            } else if (contentUri != null) {
                adtsFullTrack = true
                adtsNextWindowMs = -1L
                baseOffset = 0
                bufferedFraction = 1f
                pendingSeek = if (startMs > 0) startMs else -1
                p.setDataSourceUri(contentUri)
            } else if (hlsTrack != null && hlsTrack.finished && hlsTrack.target.exists()) {
                adtsFullTrack = true
                adtsNextWindowMs = -1L
                baseOffset = 0
                bufferedFraction = 1f
                pendingSeek = if (startMs > 0) startMs else -1
                p.setDataSourceFile(hlsTrack.target)
                scheduleDeferredMediaAnalysis(current?.videoId, hlsTrack.target, s.durationMs, myToken, includeOutro = true)
            } else if (hlsTrack != null) {
                // Demand-driven SoundCloud HLS stream: plays right after initial segment while downloading ahead & seeks on-demand
                adtsFullTrack = false
                activeHlsTrack = hlsTrack
                adtsNextWindowMs = -1L
                val alignedStart = startMs.coerceAtLeast(0L)
                baseOffset = alignedStart
                pendingSeek = -1L
                bufferedFraction = hlsTrack.bufferedFractionFrom()
                hlsTrack.onProgress = { f -> if (myToken == token) bufferedFraction = f }
                hlsTrack.onCommitted = { f ->
                    scheduleDeferredMediaAnalysis(current?.videoId, f, s.durationMs, myToken, includeOutro = true)
                }
                val key = (current?.videoId ?: "sc").replace(Regex("[^A-Za-z0-9_-]"), "_") + "_" + myToken
                StreamProxy.registerHls(key, hlsTrack)
                p.setDataSourceUrl(StreamProxy.hlsUrl(key, alignedStart))
            } else if (adts && prebuilt != null) {
                adtsFullTrack = prebuilt.isFullTrack
                adtsNextWindowMs = prebuilt.nextWindowMs
                baseOffset = prebuilt.baseOffsetMs
                bufferedFraction = if (prebuilt.isFullTrack) 1f else if (s.durationMs > 0 && prebuilt.nextWindowMs > 0) (prebuilt.nextWindowMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 1f
                pendingSeek = if (prebuilt.isFullTrack && startMs > 0) startMs else -1
                p.setDataSourceFile(prebuilt.file)
                if (prebuilt.isFullTrack) {
                    scheduleDeferredMediaAnalysis(current?.videoId, prebuilt.file, s.durationMs, myToken, includeOutro = false)
                }
            } else if (progTrack != null && progTrack.finished && progTrack.target.exists()) {
                adtsFullTrack = true
                adtsNextWindowMs = -1L
                baseOffset = 0
                bufferedFraction = 1f
                pendingSeek = if (startMs > 0) startMs else -1
                p.setDataSourceFile(progTrack.target)
                scheduleDeferredMediaAnalysis(current?.videoId, progTrack.target, s.durationMs, myToken, includeOutro = true)
            } else if (progTrack != null && Build.VERSION.SDK_INT >= 23) {
                // Direct progressive MediaDataSource: starts after 256 KB head with zero NuPlayer HTTP buffer stalls
                adtsFullTrack = true
                activeProgTrack = progTrack
                adtsNextWindowMs = -1L
                baseOffset = 0
                bufferedFraction = progTrack.bufferedFraction
                pendingSeek = if (startMs > 0) startMs else -1
                progTrack.onCommitted = { f ->
                    scheduleDeferredMediaAnalysis(current?.videoId, f, s.durationMs, myToken, includeOutro = true)
                }
                p.setDataSourceProgressive(progTrack)
            } else {
                adtsFullTrack = false
                adtsNextWindowMs = -1L
                val key = (current?.videoId ?: "x") + "_" + token
                StreamProxy.register(key, s)
                val url = StreamProxy.url(key, false, 0)
                baseOffset = 0
                pendingSeek = if (startMs > 0) startMs else -1
                p.setDataSourceUrl(url)
            }
            p.prepareAsync()
            if (contentUri == null) acquireWifi()
        } catch (t: Throwable) {
            Log.w(TAG, "start failed", t); failed("プレーヤーの初期化に失敗しました")
        }
    }

    private fun scheduleDeferredMediaAnalysis(videoId: String?, file: File, durMs: Long, myToken: Int, includeOutro: Boolean = true) {
        // Defer secondary MediaCodec scanners by 1.8s so track start & Now Playing animations get 100% uncontested CPU/IO on legacy devices!
        App.main.postDelayed({
            if (myToken != token || state == PState.IDLE || state == PState.ERROR) return@postDelayed
            if (includeOutro) scheduleOutroScan(file, durMs, myToken)
            if (currentBpm == null) scheduleLocalBpmFallback(videoId, file, durMs, myToken)
            scheduleWaveformExtraction(videoId, file, durMs, myToken)
        }, 1800L)
    }

    private val prefetchTask = Runnable { prefetchNext() }

    private fun scheduleLocalBpmFallback(videoId: String?, file: File, durMs: Long, myToken: Int) {
        if (videoId.isNullOrEmpty() || Build.VERSION.SDK_INT < 16 || currentBpm != null) return
        BpmProvider.analyzeLocalFallbackAsync(videoId, file, durMs) { res ->
            if (res != null && myToken == token && current?.videoId == videoId) {
                App.ui {
                    if (myToken == token) {
                        currentBpm = res
                        notifyState()
                    }
                }
            }
        }
    }

    private fun resolveSoundCloudWaveform(videoId: String, myToken: Int) {
        WaveformProvider.resolveSoundCloudAsync(videoId) { peaks ->
            if (peaks != null && myToken == token && current?.videoId == videoId) {
                App.ui {
                    if (myToken == token) {
                        currentWaveform = peaks
                        notifyState()
                    }
                }
            }
        }
    }

    private fun scheduleWaveformExtraction(videoId: String?, file: File, durMs: Long, myToken: Int) {
        if (videoId.isNullOrEmpty()) return
        if (myToken == token) {
            currentLocalFile = file
            currentLocalDurMs = durMs
        }
        if (!Prefs.seekWaveform || Build.VERSION.SDK_INT < 16) return
        WaveformProvider.analyzeLocalAsync(videoId, file, durMs) { peaks ->
            if (peaks != null && myToken == token && current?.videoId == videoId) {
                App.ui {
                    if (myToken == token) {
                        currentWaveform = peaks
                        notifyState()
                    }
                }
            }
        }
    }

    /** Called when user enables Prefs.seekWaveform mid-song so the active track immediately resolves its loudness waveform. */
    fun ensureWaveform() {
        if (!Prefs.seekWaveform) return
        val song = current ?: return
        val vid = song.videoId
        val cached = WaveformProvider.getCached(vid)
        if (cached != null) {
            if (currentWaveform !== cached) { currentWaveform = cached; notifyState() }
            return
        }
        val myToken = token
        if (SoundCloud.isTrack(vid)) resolveSoundCloudWaveform(vid, myToken)
        val f = currentLocalFile
        if (f != null && f.isFile) scheduleWaveformExtraction(vid, f, currentLocalDurMs.coerceAtLeast(duration), myToken)
    }

    private fun nextTrackIndex(): Int {
        if (repeat == Repeat.ONE || queue.size <= 1) return -1
        return when {
            index in 0 until (queue.size - 1) -> index + 1
            repeat == Repeat.ALL && index == queue.lastIndex -> 0
            else -> -1
        }
    }

    /** Returns the user-crafted Setlist Mix transition for the current track, or null for normal playback. */
    private fun activeSetlistTransition(): MixTransition? {
        if (activeSetlistId == null || shuffle || repeat == Repeat.ONE) return null
        if (index !in 0 until (queue.size - 1)) return null
        val tr = setlistTransitions[index] ?: return null
        return if (tr.enabled) tr else null
    }

    private fun validateNextDeck() {
        val tr = activeSetlistTransition()
        val want = if (tr != null) index + 1 else -1
        val wantId = queue.getOrNull(want)?.videoId
        if (want < 0 || nextIndex != want || nextSong?.videoId != wantId || (tr != null && nextInStartMs != tr.inStartMs)) {
            releaseNextDeck()
        }
    }

    private fun releaseNextDeck() {
        val p = nextMp
        nextMp = null
        nextPrepared = false
        nextPrepToken = -1
        nextIndex = -1
        nextSong = null
        nextStream = null
        nextProgTrack = null
        nextHlsTrack = null
        nextAdts = false
        nextAdtsFullTrack = false
        nextAdtsNextWindowMs = -1L
        nextBaseOffset = 0L
        nextInStartMs = 0L
        nextLocalFile = null
        if (p != null) {
            try { p.setOnPreparedListener(null); p.setOnSeekCompleteListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null) } catch (_: Throwable) { }
            try { p.stop() } catch (_: Throwable) { }
            App.playIo.execute { try { p.reset(); p.release() } catch (_: Throwable) { } }
        }
    }

    private fun releaseOutgoingDeck(notify: Boolean = false) {
        val wasCrossfading = crossfading
        App.main.removeCallbacks(crossfadeTicker)
        crossfading = false
        crossfadeProgress = 0f
        activeTempoPlan = null
        isTempoMatched = false
        outgoingSong = null
        outgoingBpm = null
        outGain = 0f
        val fx = outLoudnessFx; outLoudnessFx = null
        if (fx != null && Build.VERSION.SDK_INT >= 19) Api19Loudness.release(fx)
        releaseMixEq(outEqFx); outEqFx = null
        releaseMixEq(inEqFx); inEqFx = null
        crossfadeEqActive = MixEq.OFF; crossfadeFxActive = MixFx.OFF
        val p = outMp
        outMp = null
        outStream = null
        if (p != null) {
            try { p.setOnPreparedListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null) } catch (_: Throwable) { }
            try { p.stop() } catch (_: Throwable) { }
            App.playIo.execute { try { p.reset(); p.release() } catch (_: Throwable) { } }
        }
        mp?.setSpectrumPrimary(true)
        if (Build.VERSION.SDK_INT >= 23) mp?.resetSpeedIfPlaying()
        fadeVolume = 1f
        applyVolume()
        if (notify && wasCrossfading) notifyState()
    }

    private val crossfadeTicker = object : Runnable {
        override fun run() {
            if (!crossfading || state != PState.PLAYING) return
            val elapsed = (SystemClock.uptimeMillis() - crossfadeStartMs).coerceAtLeast(0L)
            val t = (elapsed.toFloat() / crossfadeDurMs.coerceAtLeast(250L).toFloat()).coerceIn(0f, 1f)
            crossfadeProgress = t
            val (og, ig) = MixStyle.computeGains(t, crossfadeCurveActive)
            outGain = og
            fadeVolume = ig
            applyVolume()
            val plan = activeTempoPlan
            val eqOn = crossfadeEqActive != MixEq.OFF || crossfadeFxActive != MixFx.OFF
            if ((plan != null || eqOn) && (++tempoTickCount % 3 == 0 || t >= 1f)) {
                if (plan != null && Build.VERSION.SDK_INT >= 23) {
                    val (outSpd, inSpd) = BpmMath.speedsAtProgress(plan, t)
                    outMp?.setSpeedIfPlaying(outSpd)
                    mp?.setSpeedIfPlaying(inSpd)
                }
                if (eqOn) {
                    val (outLow, inLow) = MixEq.levelsAt(t, crossfadeEqActive)
                    val (outHigh, inHigh) = MixFx.levelsAt(t, crossfadeFxActive)
                    applyMixEq(outEqFx, outLow, outHigh)
                    applyMixEq(inEqFx, inLow, inHigh)
                }
            }
            if (t >= 1f || outMp == null) {
                releaseOutgoingDeck(notify = true)
                scheduleOutroWatcher()
                App.main.removeCallbacks(prefetchTask)
                App.main.postDelayed(prefetchTask, 900L)
            } else {
                App.main.postDelayed(this, 40L)
            }
        }
    }

    private fun prepareNextDeck(nIdx: Int, myToken: Int, inStartMs: Long) {
        val song = queue.getOrNull(nIdx) ?: return
        releaseNextDeck()
        nextPrepToken = myToken
        nextIndex = nIdx
        nextSong = song
        nextInStartMs = inStartMs.coerceAtLeast(0L)
        val metered = isMetered()
        App.playBg({
            if (LocalMusic.isLocal(song.videoId)) {
                val uri = LocalMusic.resolveAudioUri(song.videoId) ?: throw IllegalStateException("Local URI missing")
                val directFile = LocalMusic.readableFile(song.videoId)
                val s = Stream(
                    url = uri.toString(),
                    itag = 0,
                    mime = "audio/*",
                    contentLength = directFile?.length() ?: 0L,
                    initEnd = 0L,
                    indexStart = 0L,
                    indexEnd = 0L,
                    durationMs = (song.durationSec * 1000L).coerceAtLeast(0L),
                    loudnessDb = 0.0,
                    client = "LOCAL",
                    expiresAt = Long.MAX_VALUE,
                )
                Triple(s, null as AdtsCache.LocalAdts?, Triple(null as StreamProxy.ProgressiveTrack?, directFile, uri))
            } else if (SoundCloud.isTrack(song.videoId)) {
                when (val src = SoundCloud.resolveForPlayback(
                    ctx = ctx,
                    trackId = SoundCloud.trackId(song.videoId),
                    videoId = song.videoId,
                    metered = metered,
                    startMs = nextInStartMs,
                    knownDurationMs = (song.durationSec * 1000L).coerceAtLeast(0L),
                    permalinkUrl = song.extra,
                    onProgress = {},
                    isCancelled = { myToken != token },
                )) {
                    is SoundCloud.PlaybackSource.CachedFile -> Triple(src.stream, null as AdtsCache.LocalAdts?, Triple(null as StreamProxy.ProgressiveTrack?, src.file as File?, null as Any?))
                    is SoundCloud.PlaybackSource.Progressive -> Triple(src.stream, null as AdtsCache.LocalAdts?, Triple(src.track, null as File?, null as Any?))
                    is SoundCloud.PlaybackSource.Hls -> Triple(src.stream, null as AdtsCache.LocalAdts?, Triple(null as StreamProxy.ProgressiveTrack?, null as File?, src.track as Any?))
                }
            } else {
                val cached = synchronized(streamCache) { streamCache[song.videoId] }
                var s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 60_000 && (!useAdts || cached.mime.contains("mp4"))) cached
                else YTM.stream(song.videoId, !useAdts).stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
                val localAdts = if (useAdts && s.mime.contains("mp4")) {
                    try { AdtsCache.prepare(ctx, song.videoId, s, nextInStartMs) } catch (_: Throwable) { null }
                } else null
                val progTrack = if (!useAdts && (s.mime.contains("mp4") || s.mime.contains("webm"))) {
                    try { StreamProxy.prepareProgressive(song.videoId, s, metered, isCancelled = { myToken != token }) } catch (_: Throwable) { null }
                } else null
                Triple(s, localAdts, Triple(progTrack, null as File?, null as Any?))
            }
        }) { r ->
            if (myToken != token || nextPrepToken != myToken || nextIndex != nIdx) return@playBg
            r.onFailure { releaseNextDeck() }
            r.onSuccess { (s, localAdts, pf) ->
                val (progTrack, directFile, extraSrc) = pf
                val contentUri = extraSrc as? android.net.Uri
                val hlsTrack = extraSrc as? StreamProxy.HlsTrack
                val useAdtsNext = directFile == null && contentUri == null && hlsTrack == null && useAdts && s.mime.contains("mp4")
                if (useAdtsNext && localAdts == null) { releaseNextDeck(); return@onSuccess }
                val p = AudioDecks.create(ctx)
                nextMp = p
                nextStream = s
                nextAdts = useAdtsNext
                try {
                    applyPreferredRoute(p)
                    p.setOnRoutingChangedListener { notifyState() }
                    p.setVolume(0f, 0f)
                    val wantSeek = nextInStartMs
                    p.setOnPreparedListener { mpRef ->
                        if (mpRef !== nextMp || myToken != token) return@setOnPreparedListener
                        val needSeek = wantSeek > 0L && hlsTrack == null && (!useAdtsNext || nextAdtsFullTrack)
                        if (needSeek) {
                            mpRef.setOnSeekCompleteListener { sought ->
                                if (sought === nextMp && myToken == token) nextPrepared = true
                            }
                            mpRef.seekTo(wantSeek)
                            App.main.postDelayed({ if (mpRef === nextMp && myToken == token) nextPrepared = true }, 450L)
                        } else {
                            nextPrepared = true
                        }
                    }
                    p.setOnErrorListener { mpRef, _, _ ->
                        if (mpRef === nextMp) releaseNextDeck()
                        true
                    }
                    when {
                        directFile != null && directFile.exists() -> {
                            nextAdtsFullTrack = true; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L; nextLocalFile = directFile
                            p.setDataSourceFile(directFile)
                        }
                        contentUri != null -> {
                            nextAdtsFullTrack = true; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L
                            p.setDataSourceUri(contentUri)
                        }
                        hlsTrack != null && hlsTrack.finished && hlsTrack.target.exists() -> {
                            nextAdtsFullTrack = true; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L; nextLocalFile = hlsTrack.target
                            p.setDataSourceFile(hlsTrack.target)
                        }
                        hlsTrack != null -> {
                            nextAdtsFullTrack = false; nextAdtsNextWindowMs = -1L; nextBaseOffset = wantSeek; nextHlsTrack = hlsTrack
                            val key = "${song.videoId.replace(Regex("[^A-Za-z0-9_-]"), "_")}_xf_$myToken"
                            StreamProxy.registerHls(key, hlsTrack)
                            p.setDataSourceUrl(StreamProxy.hlsUrl(key, wantSeek))
                        }
                        useAdtsNext && localAdts != null -> {
                            nextAdtsFullTrack = localAdts.isFullTrack; nextAdtsNextWindowMs = localAdts.nextWindowMs; nextBaseOffset = localAdts.baseOffsetMs
                            if (localAdts.isFullTrack) nextLocalFile = localAdts.file
                            p.setDataSourceFile(localAdts.file)
                        }
                        progTrack != null && progTrack.finished && progTrack.target.exists() -> {
                            nextAdtsFullTrack = true; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L; nextLocalFile = progTrack.target
                            p.setDataSourceFile(progTrack.target)
                        }
                        progTrack != null && Build.VERSION.SDK_INT >= 23 -> {
                            nextAdtsFullTrack = true; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L; nextProgTrack = progTrack
                            p.setDataSourceProgressive(progTrack)
                        }
                        else -> {
                            nextAdtsFullTrack = false; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L
                            val key = "${song.videoId}_xf_$myToken"
                            StreamProxy.register(key, s)
                            p.setDataSourceUrl(StreamProxy.url(key, false, 0))
                        }
                    }
                    p.prepareAsync()
                } catch (_: Throwable) {
                    releaseNextDeck()
                }
            }
        }
    }

    private fun beginSetlistCrossfade(tr: MixTransition) {
        val incomingMp = nextMp ?: return
        val incomingSong = nextSong ?: return
        val incomingIdx = nextIndex
        if (!nextPrepared || incomingIdx !in queue.indices) return

        val oldSong = current
        val oldBpm = currentBpm
        val oldSwitchPos = lastValidPos
        val incomingBpm = BpmProvider.getCached(incomingSong.videoId)
        reportFinalWatchtimeIfNeeded()
        releaseOutgoingDeck()

        // 1) Move active deck -> outgoing fading deck
        val oldMp = mp
        outMp = oldMp
        outLoudnessFx = loudnessFx; loudnessFx = null
        outStream = stream
        outgoingSong = oldSong
        outgoingBpm = oldBpm
        outGain = 1f
        if (oldMp != null) {
            oldMp.setSpectrumPrimary(false)
            try {
                oldMp.setOnPreparedListener(null)
                oldMp.setOnErrorListener { _, _, _ -> releaseOutgoingDeck(notify = true); true }
                oldMp.setOnCompletionListener { releaseOutgoingDeck(notify = true) }
            } catch (_: Throwable) { }
        }

        // 2) Promote preloaded & pre-cued next deck -> active deck
        val incomingStream = nextStream
        val incomingProg = nextProgTrack
        val incomingHls = nextHlsTrack
        val incomingAdts = nextAdts
        val incomingAdtsFull = nextAdtsFullTrack
        val incomingAdtsWin = nextAdtsNextWindowMs
        val incomingBaseOff = nextBaseOffset
        val incomingStartPos = nextInStartMs.coerceAtLeast(incomingBaseOff)
        val incomingFile = nextLocalFile

        nextMp = null; nextPrepared = false; nextPrepToken = -1; nextIndex = -1
        nextSong = null; nextStream = null; nextProgTrack = null; nextHlsTrack = null; nextLocalFile = null
        nextBaseOffset = 0L; nextInStartMs = 0L

        index = incomingIdx
        val newToken = ++token
        incomingMp.setSpectrumPrimary(true)
        mp = incomingMp
        stream = incomingStream
        activeProgTrack = incomingProg
        activeHlsTrack = incomingHls
        adts = incomingAdts
        adtsFullTrack = incomingAdtsFull
        adtsNextWindowMs = incomingAdtsWin
        prepared = true
        playWhenReady = true
        retried = false
        error = null
        isPremiumBlocked = false
        baseOffset = incomingBaseOff
        pendingSeek = -1L
        val now = SystemClock.uptimeMillis()
        lastValidPos = incomingStartPos
        lastPosAtMs = now
        trackPreparedAt = now
        seekGraceUntilMs = now + 2_500L
        outroConfirm = 0
        outroTrimMs = -1L
        userSoughtPastTrim = false
        outroSkippedToken = -1
        playCpn = newCpn()
        historyReportedToken = -1
        bufferedFraction = incomingProg?.bufferedFraction ?: 1f

        incomingMp.setOnPreparedListener { onDeckPrepared(it) }
        incomingMp.setOnSeekCompleteListener(null)
        incomingMp.setOnCompletionListener { onDeckCompletion(it) }
        incomingMp.setOnErrorListener { d, w, e -> onDeckError(d, w, e) }
        incomingMp.setOnInfoListener { _, what, _ ->
            when (what) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> if (state == PState.PLAYING) { state = PState.LOADING; notifyState() }
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> if (state == PState.LOADING && prepared) { state = if (incomingMp.isPlaying) PState.PLAYING else PState.PAUSED; notifyState() }
            }
            false
        }

        // 3) Start incoming deck at custom In point & launch Setlist crossfade sweep
        val fadeMs = MixStyle.effectiveDurationMs(tr)
        fadeVolume = 0f
        crossfading = true
        crossfadeProgress = 0f
        crossfadeStartMs = now
        crossfadeDurMs = fadeMs
        crossfadeCurveActive = tr.curve
        crossfadeEqActive = tr.eqMode
        crossfadeFxActive = tr.fxMode
        if (tr.eqMode != MixEq.OFF || tr.fxMode != MixFx.OFF) {
            outEqFx = oldMp?.let { createMixEq(it) }
            inEqFx = createMixEq(incomingMp)
            val (oL, iL) = MixEq.levelsAt(0f, tr.eqMode)
            val (oH, iH) = MixFx.levelsAt(0f, tr.fxMode)
            applyMixEq(outEqFx, oL, oH)
            applyMixEq(inEqFx, iL, iH)
        }
        val plan = if (Build.VERSION.SDK_INT >= 23) {
            BpmMath.resolveMixTempoPlan(
                oldBpm?.bpmAt(oldSwitchPos),
                incomingBpm?.bpmAt(incomingStartPos),
                tr.effectiveTempoMode(),
                tr.outSpeed,
                tr.inSpeed,
            )
        } else null
        activeTempoPlan = plan
        tempoTickCount = 0
        isTempoMatched = plan != null
        applyVolume()
        try {
            incomingMp.start()
            state = PState.PLAYING
            if (plan != null && Build.VERSION.SDK_INT >= 23) {
                if (!incomingMp.setSpeedIfPlaying(plan.inStartSpeed)) {
                    activeTempoPlan = null
                    isTempoMatched = false
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "setlist crossfade start failed", t)
            releaseOutgoingDeck()
            playAt(incomingIdx, startMs = incomingStartPos)
            return
        }

        // 4) Refresh UI, lyrics, BPM, history & theme for incoming track immediately
        currentLyricsId = null; currentRelatedId = null
        val (hit, cachedLyr) = LyricsProvider.getCached(incomingSong.videoId)
        currentLyrics = if (hit) cachedLyr else null
        lyricsResolved = hit
        currentBpm = incomingBpm
        Theme.setMonochromeAdaptive(ctx, currentLyrics?.subeanaStyle == true)
        History.add(incomingSong)
        reportYouTubeHistoryIfNeeded()
        resolveBpmForCurrent(incomingSong, newToken)
        fetchTrackMetadata(incomingSong, newToken)
        if (incomingFile != null && incomingFile.exists()) {
            scheduleOutroScan(incomingFile, incomingStream?.durationMs ?: 0L, newToken)
            scheduleLocalBpmFallback(incomingSong.videoId, incomingFile, incomingStream?.durationMs ?: 0L, newToken)
        } else if (incomingProg != null) {
            incomingProg.onCommitted = { f ->
                scheduleOutroScan(f, incomingStream?.durationMs ?: 0L, newToken)
                scheduleLocalBpmFallback(incomingSong.videoId, f, incomingStream?.durationMs ?: 0L, newToken)
            }
        }
        notifyState(); notifyQueue()
        App.main.removeCallbacks(outroWatcher)
        App.main.postDelayed(crossfadeTicker, 40L)
    }

    private val outroWatcher = object : Runnable {
        override fun run() {
            if (state != PState.PLAYING) return
            val dur = duration
            val pos = position
            val sincePrepared = SystemClock.uptimeMillis() - trackPreparedAt
            val trim = outroTrimMs
            val effectiveEnd = if (Prefs.skipOutroSilence && trim > 0L && !userSoughtPastTrim) trim else dur

            // 1) User-crafted Setlist Mix transition ONLY (zero automatic crossfade for normal playback)
            val tr = activeSetlistTransition()
            if (tr != null && !crossfading && dur >= 5_000L && effectiveEnd > 3_000L && sincePrepared > 600L) {
                val nIdx = index + 1
                val triggerMs = MixStyle.computeTriggerMs(tr, effectiveEnd)
                val untilTrigger = triggerMs - pos
                if (untilTrigger in -1_500L..35_000L) {
                    val nxt = queue.getOrNull(nIdx)
                    if (nxt != null) {
                        val pfKey = "$token:${nxt.videoId}"
                        if (nextBpmPrefetchedKey != pfKey) {
                            nextBpmPrefetchedKey = pfKey
                            if (BpmProvider.getCached(nxt.videoId) == null) {
                                val tok = token
                                BpmProvider.resolveAsync(nxt) { res ->
                                    if (res != null && tok == token) App.ui { notifyState() }
                                }
                            }
                        }
                    }
                }
                if (untilTrigger in -1_500L..10_000L && nextPrepToken != token) {
                    prepareNextDeck(nIdx, token, tr.inStartMs)
                }
                if (untilTrigger <= 120L && untilTrigger >= -2_500L && nextPrepared && nextMp != null && nextIndex == nIdx) {
                    beginSetlistCrossfade(tr)
                    return
                }
                App.main.postDelayed(this, if (untilTrigger <= 12_000L) 120L else 350L)
                return
            }

            // 2) Standard outro trailing-silence skip
            if (Prefs.skipOutroSilence && trim > 0L && dur > 25_000L && sincePrepared > 3_500L && !userSoughtPastTrim && outroSkippedToken != token) {
                if (pos in trim..(dur + 1_500L)) {
                    if (++outroConfirm >= 2) {
                        val tok = token
                        outroSkippedToken = tok
                        outroConfirm = 0
                        fadeVolume = 0.45f; applyVolume()
                        App.main.postDelayed({
                            if (token == tok && state == PState.PLAYING) {
                                fadeVolume = 0.15f; applyVolume()
                                App.main.postDelayed({
                                    if (token == tok && state == PState.PLAYING) advanceAfterTrackEnd()
                                }, 90L)
                            }
                        }, 90L)
                        return
                    }
                } else {
                    outroConfirm = 0
                }
            }
            App.main.postDelayed(this, 350L)
        }
    }

    private fun scheduleOutroWatcher() {
        App.main.removeCallbacks(outroWatcher)
        val needOutro = Prefs.skipOutroSilence && outroTrimMs > 0L && !userSoughtPastTrim
        val needSetlist = activeSetlistTransition() != null
        if (state == PState.PLAYING && (needOutro || needSetlist)) {
            App.main.postDelayed(outroWatcher, if (needSetlist) 120L else 350L)
        }
    }

    private fun scheduleOutroScan(file: File, durMs: Long, myToken: Int) {
        if (!Prefs.skipOutroSilence || Build.VERSION.SDK_INT < 16 || durMs < 25_000L) return
        App.mediaScanIo.execute {
            val trim = try { Api16OutroScan.analyze(file, durMs) } catch (_: Throwable) { null }
            if (trim != null && myToken == token) {
                outroTrimMs = trim
                App.ui { scheduleOutroWatcher() }
            }
        }
    }

    private fun seekMediaPlayer(p: AudioDeck, ms: Long) {
        p.seekTo(ms)
    }

    private fun onDeckPrepared(p: AudioDeck) {
        if (p !== mp) return
        prepared = true
        consecutiveErrors = 0
        val now = SystemClock.uptimeMillis()
        trackPreparedAt = now
        lastPosAtMs = now
        outroConfirm = 0
        if (pendingSeek > 0) {
            lastValidPos = pendingSeek
            seekGraceUntilMs = now + 2_500L
            seekMediaPlayer(p, pendingSeek)
            pendingSeek = -1
        } else {
            lastValidPos = baseOffset.coerceAtLeast(0L)
        }
        fadeVolume = 1f
        applyVolume()
        if (playWhenReady && requestFocus()) {
            p.start(); state = PState.PLAYING
            scheduleOutroWatcher()
            reportYouTubeHistoryIfNeeded()
        } else state = PState.PAUSED
        notifyState()
        App.main.removeCallbacks(prefetchTask)
        App.main.postDelayed(prefetchTask, 1200L)
    }

    private var watchSession: app.soniva.net.WatchtimeSession? = null

    private fun cancelWatchtimeHeartbeat() {
        watchtimeTask?.let { App.main.removeCallbacks(it) }
        watchtimeTask = null
    }

    private fun dispatchWatchPing(sess: app.soniva.net.WatchtimeSession, ping: app.soniva.net.WatchtimeSession.Ping?) {
        if (ping == null) return
        App.io.execute { YTM.reportPlaybackPing(sess, ping) }
    }

    private fun scheduleWatchtimeHeartbeat(tok: Int, delayMs: Long) {
        cancelWatchtimeHeartbeat()
        val wt = object : Runnable {
            override fun run() {
                val sess = watchSession ?: return
                if (token != tok || state != PState.PLAYING || current?.videoId != sess.videoId || sess.finished) return
                val ping = sess.flush(position, SystemClock.uptimeMillis(), nextState = "playing", isFinal = false)
                dispatchWatchPing(sess, ping)
                if (!sess.finished && token == tok && state == PState.PLAYING) {
                    App.main.postDelayed(this, app.soniva.net.WatchtimeSession.PERIODIC_HEARTBEAT_MS)
                }
            }
        }
        watchtimeTask = wt
        App.main.postDelayed(wt, delayMs)
    }

    private fun reportYouTubeHistoryIfNeeded() {
        val song = current ?: return
        if (LocalMusic.isLocal(song.videoId) || historyReportedToken == token) return
        if (SoundCloud.isTrack(song.videoId)) {
            if (!Prefs.scLoggedIn) return
            historyReportedToken = token
            val tid = SoundCloud.trackId(song.videoId)
            val ctxPid = radioPlaylistId?.takeIf { SoundCloud.isPlaylist(it) }
            App.io.execute { SoundCloud.reportPlayHistory(tid, ctxPid) }
            return
        }
        if (!Prefs.loggedIn) return
        val tok = token
        val st = stream
        val durSec = (duration / 1000L).toInt().coerceAtLeast(song.durationSec)
        historyReportedToken = tok
        val sess = app.soniva.net.WatchtimeSession(
            videoId = song.videoId,
            cpn = playCpn,
            playbackUrl = st?.playbackUrl,
            watchtimeUrl = st?.watchtimeUrl,
            durationSec = durSec,
            startUptimeMs = SystemClock.uptimeMillis(),
            initialPosMs = position,
        )
        watchSession = sess
        dispatchWatchPing(sess, sess.initialPing())
        scheduleWatchtimeHeartbeat(tok, app.soniva.net.WatchtimeSession.FIRST_HEARTBEAT_MS)
    }

    private fun onWatchtimePause() {
        cancelWatchtimeHeartbeat()
        val sess = watchSession ?: return
        if (historyReportedToken != token || sess.finished) return
        dispatchWatchPing(sess, sess.flush(position, SystemClock.uptimeMillis(), nextState = "paused", isFinal = false))
    }

    private fun onWatchtimeResume() {
        val sess = watchSession
        if (sess == null || historyReportedToken != token || sess.finished) {
            reportYouTubeHistoryIfNeeded()
            return
        }
        sess.onResume(position, SystemClock.uptimeMillis())
        scheduleWatchtimeHeartbeat(token, app.soniva.net.WatchtimeSession.PERIODIC_HEARTBEAT_MS)
    }

    private fun onWatchtimeSeek(fromMs: Long, toMs: Long) {
        val sess = watchSession ?: return
        if (historyReportedToken != token || sess.finished) return
        dispatchWatchPing(sess, sess.onSeek(fromMs, toMs, SystemClock.uptimeMillis()))
        if (state == PState.PLAYING) {
            scheduleWatchtimeHeartbeat(token, app.soniva.net.WatchtimeSession.PERIODIC_HEARTBEAT_MS)
        }
    }

    private fun reportFinalWatchtimeIfNeeded() {
        cancelWatchtimeHeartbeat()
        val sess = watchSession ?: return
        if (historyReportedToken != token || sess.finished) return
        watchSession = null
        dispatchWatchPing(sess, sess.flush(position, SystemClock.uptimeMillis(), nextState = "paused", isFinal = true))
    }

    private var likedSyncGen = 0

    /** Pure per-service merger for [likedIds] so account switches clear stale service likes while transient offline errors preserve known state. */
    internal fun mergeSyncedLikes(
        existing: Set<String>,
        ytLogged: Boolean,
        ytFetched: Set<String>?,
        scLogged: Boolean,
        scFetched: Set<String>?,
    ): HashSet<String> {
        val next = HashSet<String>()
        for (id in existing) {
            val isSc = SoundCloud.isTrack(id)
            if (isSc && scLogged && scFetched == null) next.add(id)
            else if (!isSc && ytLogged && ytFetched == null) next.add(id)
        }
        if (ytLogged && ytFetched != null) next.addAll(ytFetched)
        if (scLogged && scFetched != null) next.addAll(scFetched)
        return next
    }

    /** Hydrates likedIds from YouTube Music and SoundCloud so heart icons reflect account state across restarts/switches. */
    fun syncLikedIds() {
        val gen = ++likedSyncGen
        val ytOn = Prefs.loggedIn
        val scOn = Prefs.scLoggedIn
        var pruned = false
        if (!ytOn && likedIds.removeAll { !SoundCloud.isTrack(it) }) pruned = true
        if (!scOn && likedIds.removeAll { SoundCloud.isTrack(it) }) pruned = true
        if (!ytOn && !scOn) {
            if (pruned) notifyState()
            return
        }
        if (pruned) notifyState()
        App.bg({
            val yt = if (ytOn) try { YTM.likedVideoIds() } catch (_: Throwable) { null } else null
            val sc = if (scOn) try { SoundCloud.likedTrackIds() } catch (_: Throwable) { null } else null
            yt to sc
        }) { r ->
            if (gen != likedSyncGen) return@bg
            r.onSuccess { (ytIds, scIds) ->
                val merged = mergeSyncedLikes(likedIds, Prefs.loggedIn, ytIds, Prefs.scLoggedIn, scIds)
                if (merged != likedIds) {
                    likedIds.clear()
                    likedIds.addAll(merged)
                    notifyState()
                }
            }
        }
    }

    private fun onDeckCompletion(p: AudioDeck) {
        if (p !== mp) return
        if (adts && !adtsFullTrack && adtsNextWindowMs > 0) {
            restartAt(adtsNextWindowMs, true)
            return
        }
        // Guard against early EOF from network hiccups (including incomplete ProgressiveTrack / HlsTrack downloads)
        val dur = duration
        val pos = position
        val fullyCached = adtsFullTrack && (activeProgTrack == null || activeProgTrack!!.finished) && (activeHlsTrack == null || activeHlsTrack!!.finished)
        if (!fullyCached && dur > 0 && pos < dur - 5_000L) {
            Log.w(TAG, "early completion at $pos/$dur (progFinished=${activeProgTrack?.finished}, hlsFinished=${activeHlsTrack?.finished}), resuming")
            val hls = activeHlsTrack
            if (hls != null && !hls.cancelled && hls.error == null) restartHlsAt(hls, pos, true) else playAt(index, pos, true)
            return
        }
        advanceAfterTrackEnd()
    }

    private fun advanceAfterTrackEnd() {
        reportFinalWatchtimeIfNeeded()
        when {
            repeat == Repeat.ONE -> playAt(index)
            index < queue.size - 1 -> playAt(index + 1)
            repeat == Repeat.ALL && queue.isNotEmpty() -> playAt(0)
            else -> { state = PState.PAUSED; seekState(0); notifyState() }
        }
    }

    private fun seekState(ms: Long) { baseOffset = ms; releasePlayer(); prepared = false; stream?.let { pendingRestartAt = ms } }
    private var pendingRestartAt = -1L

    private fun onDeckError(p: AudioDeck, what: Int, extra: Int): Boolean {
        if (p !== mp) return true
        Log.w(TAG, "MediaPlayer error $what/$extra (${StreamProxy.lastError?.message})")
        val pos = position
        if (!retried) {
            retried = true
            if (!adts && activeHlsTrack == null) forceAdtsFallback = true
            current?.let { synchronized(streamCache) { streamCache.remove(it.videoId) } }
            val myToken = ++token
            releasePlayer()
            state = PState.LOADING; notifyState()
            current?.let { resolveAndPlay(it, myToken, pos) }
        } else failed("再生エラー ($what/$extra)")
        return true
    }

    private var autoSkipTask: Runnable? = null
    private var consecutiveErrors = 0

    private fun failed(msg: String) {
        autoSkipTask?.let { App.main.removeCallbacks(it) }; autoSkipTask = null
        val premium = isPremiumErrorMessage(msg)
        isPremiumBlocked = premium
        error = if (premium) PREMIUM_UNSUPPORTED_MSG else msg
        errorSeq++
        state = PState.ERROR
        releasePlayer()
        notifyState()
        if (premium) return
        val failedToken = token
        if (++consecutiveErrors <= 3 && index < queue.size - 1) {
            val task = Runnable {
                autoSkipTask = null
                if (token == failedToken && state == PState.ERROR && index < queue.size - 1) {
                    playAt(index + 1, fromAutoSkip = true)
                }
            }
            autoSkipTask = task
            App.main.postDelayed(task, 2500)
        }
    }

    fun play() {
        val p = mp
        if (state == PState.PAUSED && pendingRestartAt >= 0 && p == null) {
            val at = pendingRestartAt; pendingRestartAt = -1; playAt(index, at); return
        }
        if (p == null || !prepared) {
            if (current != null && state != PState.LOADING) playAt(index, position) else playWhenReady = true
            return
        }
        if (!requestFocus()) return
        fadeVolume = 1f; applyVolume()
        p.start(); state = PState.PLAYING
        if (Build.VERSION.SDK_INT >= 23 && !crossfading) p.resetSpeedIfPlaying()
        onWatchtimeResume()
        notifyState()
        scheduleOutroWatcher()
        PlaybackService.ensureStarted(ctx)
    }

    fun pause() {
        autoSkipTask?.let { App.main.removeCallbacks(it) }; autoSkipTask = null
        onWatchtimePause()
        playWhenReady = false
        App.main.removeCallbacks(outroWatcher)
        if (crossfading) releaseOutgoingDeck(notify = false)
        val p = mp
        if (p != null && prepared && p.isPlaying) p.pause()
        if (state == PState.PLAYING || state == PState.LOADING) { state = PState.PAUSED; notifyState() }
    }

    fun toggle() { if (state == PState.PLAYING || (state == PState.LOADING && playWhenReady)) pause() else play() }

    fun next() {
        if (queue.isEmpty()) return
        if (index < queue.size - 1) playAt(index + 1) else if (repeat == Repeat.ALL) playAt(0)
    }

    fun previous() {
        if (position > 3000 || index == 0) seekTo(0) else playAt(index - 1)
    }

    fun seekTo(ms: Long) {
        val prevPos = position
        if (crossfading) releaseOutgoingDeck(notify = true)
        val target = ms.coerceAtLeast(0L)
        onWatchtimeSeek(prevPos, target)
        if (outroTrimMs > 0L && target >= outroTrimMs - 1000L) userSoughtPastTrim = true
        outroConfirm = 0
        lastValidPos = target
        val now = SystemClock.uptimeMillis()
        lastPosAtMs = now
        seekGraceUntilMs = now + 2_500L
        val p = mp
        val hls = activeHlsTrack
        if (hls != null && !hls.cancelled) {
            val wasPlaying = state == PState.PLAYING || playWhenReady
            if (hls.finished && hls.target.exists()) {
                val s = stream
                if (s != null) {
                    val myToken = ++token
                    releasePlayer()
                    playWhenReady = wasPlaying
                    state = PState.LOADING
                    notifyState()
                    startStream(s, target, null, null, myToken, directFile = hls.target)
                    return
                }
            }
            restartHlsAt(hls, target, wasPlaying)
            return
        }
        if (adts && !adtsFullTrack) {
            if (current != null) { val wasPlaying = state == PState.PLAYING || playWhenReady; restartAt(target, wasPlaying) }
            return
        }
        if (p != null && prepared) { seekMediaPlayer(p, target); notifyState() }
        else if (current != null) { pendingRestartAt = target }
    }

    /** Immediately reprioritizes SoundCloud HLS downloads to [ms] and restarts playback as soon as that single target segment is ready. */
    private fun restartHlsAt(hls: StreamProxy.HlsTrack, ms: Long, autoPlay: Boolean) {
        val s = stream ?: return
        val myToken = ++token
        val target = ms.coerceAtLeast(0L)
        hls.reprioritizeMs(target)
        releasePlayer(keepVideoId = hls.videoId)
        activeHlsTrack = hls
        playWhenReady = autoPlay
        state = PState.LOADING
        baseOffset = target
        lastValidPos = target
        val now = SystemClock.uptimeMillis()
        lastPosAtMs = now
        seekGraceUntilMs = now + 3_500L
        bufferedFraction = hls.bufferedFractionFrom()
        notifyState()
        val metered = isMetered()
        App.playBg({
            val ok = hls.prepareFrom(
                startMs = target,
                metered = metered,
                progress = { f -> if (myToken == token) bufferedFraction = f },
                isCancelled = { myToken != token },
            )
            if (!ok && myToken == token) throw IllegalStateException("SoundCloud セグメントの読み込みに失敗しました")
        }) { r ->
            if (myToken != token) return@playBg
            r.onSuccess { startStream(s, target, null, null, myToken, hlsTrack = hls) }
            r.onFailure {
                val cur = current
                if (cur != null) resolveAndPlay(cur, myToken, target)
                else failed(it.message ?: "シークに失敗しました")
            }
        }
    }

    private fun restartAt(ms: Long, autoPlay: Boolean) {
        val s = stream ?: return
        val myToken = ++token
        releasePlayer()
        playWhenReady = autoPlay
        state = PState.LOADING
        baseOffset = ms
        notifyState()
        if (s.expiresAt < System.currentTimeMillis() + 30_000) current?.let { streamCache.remove(it.videoId); resolveAndPlay(it, myToken, ms) }
        else startStream(s, ms)
    }

    val position: Long
        get() {
            val p = mp
            return try {
                if (p != null && prepared) {
                    val raw = baseOffset + p.currentPosition.toLong()
                    val now = SystemClock.uptimeMillis()
                    val dur = duration
                    val elapsed = if (lastPosAtMs > 0L) (now - lastPosAtMs).coerceAtLeast(0L) else 0L
                    val afterSeek = now < seekGraceUntilMs
                    val clean = PosSanitizer.sanitize(raw, lastValidPos, dur, elapsed, afterSeek)
                    val accepted = raw >= 0L && (dur <= 0L || raw <= dur + 3_000L) && (afterSeek || raw <= lastValidPos + elapsed + 15_000L)
                    if (accepted) {
                        lastValidPos = clean
                        lastPosAtMs = now
                    }
                    clean
                } else if (pendingRestartAt >= 0) pendingRestartAt else baseOffset
            } catch (_: Throwable) { lastValidPos.coerceAtLeast(baseOffset) }
        }

    val duration: Long
        get() {
            val s = stream
            if (s != null && s.durationMs > 0) return s.durationMs
            val p = mp
            if (!adts && p != null && prepared) try { val d = p.duration.toLong(); if (d > 0) return d } catch (_: Throwable) { }
            return (current?.durationSec ?: 0) * 1000L
        }

    private fun releasePlayer(keepVideoId: String? = null) {
        App.main.removeCallbacks(prefetchTask)
        App.main.removeCallbacks(outroWatcher)
        App.main.removeCallbacks(crossfadeTicker)
        watchtimeTask?.let { App.main.removeCallbacks(it) }; watchtimeTask = null
        releaseNextDeck()
        releaseOutgoingDeck()
        val fx = loudnessFx; loudnessFx = null
        if (fx != null && Build.VERSION.SDK_INT >= 19) Api19Loudness.release(fx)
        val p = mp
        mp = null
        prepared = false
        activeProgTrack = null
        activeHlsTrack = null
        if (p != null) {
            try { p.setOnPreparedListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null) } catch (_: Throwable) { }
            try { p.stop() } catch (_: Throwable) { }
            App.playIo.execute { try { p.reset(); p.release() } catch (_: Throwable) { } }
        }
        StreamProxy.stopAll(keepVideoId)
        releaseWifi()
    }

    fun stop() {
        reportFinalWatchtimeIfNeeded()
        autoSkipTask?.let { App.main.removeCallbacks(it) }; autoSkipTask = null
        consecutiveErrors = 0
        token++
        releasePlayer()
        state = PState.IDLE
        abandonFocus()
        notifyState()
    }

    private fun prefetchNext() {
        val n = queue.getOrNull(index + 1) ?: return
        if (SoundCloud.isTrack(n.videoId) || LocalMusic.isLocal(n.videoId)) return
        val headOnly = isMetered()
        App.io.execute {
            try {
                val cached = synchronized(streamCache) { streamCache[n.videoId] }
                val s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 600_000) cached
                else YTM.stream(n.videoId, !useAdts).stream.also { synchronized(streamCache) { streamCache[n.videoId] = it } }
                if (useAdts && s.mime.contains("mp4")) {
                    if (!headOnly) AdtsCache.prepare(ctx, n.videoId, s, 0)
                } else {
                    StreamProxy.prefetch(n.videoId, s, headOnly)
                }
            } catch (_: Throwable) { }
        }
    }

    private fun maybeLoadMore() {
        if (!radioMode || loadingMore || index < queue.size - 3) return
        val c = radioContinuation
        val seed = queue.lastOrNull() ?: current ?: return
        if (LocalMusic.isLocal(seed.videoId)) return
        val myToken = token
        loadingMore = true
        if (c != null) {
            App.bg({ YTM.next(null, radioPlaylistId, null, c) }) { r ->
                loadingMore = false
                if (myToken != token) return@bg
                r.onSuccess { q ->
                    val known = queue.map { it.videoId }.toHashSet()
                    queue.addAll(q.songs.filter { it.videoId !in known })
                    radioContinuation = q.continuation
                    notifyQueue()
                }
            }
        } else if (SoundCloud.isTrack(seed.videoId)) {
            App.bg({ SoundCloud.related(SoundCloud.trackId(seed.videoId)) }) { r ->
                loadingMore = false
                if (myToken != token) return@bg
                r.onSuccess { rel ->
                    val known = queue.map { it.videoId }.toHashSet()
                    val fresh = rel.filter { it.videoId !in known }
                    if (fresh.isNotEmpty()) { queue.addAll(fresh); notifyQueue() }
                }
            }
        } else {
            App.bg({ YTM.next(seed.videoId, "RDAMVM${seed.videoId}") }) { r ->
                loadingMore = false
                if (myToken != token) return@bg
                r.onSuccess { q ->
                    val known = queue.map { it.videoId }.toHashSet()
                    val fresh = q.songs.filter { it.videoId !in known }
                    if (fresh.isNotEmpty()) {
                        queue.addAll(fresh)
                        radioContinuation = q.continuation
                        radioPlaylistId = q.playlistId ?: "RDAMVM${seed.videoId}"
                        notifyQueue()
                    }
                }
            }
        }
    }

    // ---------------- audio focus ----------------

    private val am: AudioManager get() = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Suppress("DEPRECATION")
    private fun requestFocus(): Boolean {
        if (focus) return true
        val r = am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        focus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return focus
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() { am.abandonAudioFocus(this); focus = false }

    private var resumeOnGain = false
    override fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { focus = false; resumeOnGain = false; pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { resumeOnGain = isPlaying; pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { duckVolume = 0.25f; applyVolume() }
            AudioManager.AUDIOFOCUS_GAIN -> { focus = true; duckVolume = 1f; applyVolume(); if (resumeOnGain) { resumeOnGain = false; play() } }
        }
    }

    private val blockedRouteIds = HashSet<Int>()

    val actualRoutedDeviceId: Int get() = mp?.routedDeviceId ?: 0

    fun blockedRoutesSnapshot(): Set<Int> = synchronized(blockedRouteIds) { HashSet(blockedRouteIds) }

    fun markRouteBlocked(deviceId: Int) {
        if (deviceId > 0) synchronized(blockedRouteIds) { blockedRouteIds.add(deviceId) }
    }

    fun clearBlockedRoutes() {
        synchronized(blockedRouteIds) { blockedRouteIds.clear() }
    }

    fun onAudioDevicesChanged() {
        clearBlockedRoutes()
        val id = preferredDeviceId
        if (id != null && Build.VERSION.SDK_INT >= 23) {
            val devs = Api23Routing.listOutputTypes(am)
            val has35mm = devs.any { it.second == 3 || it.second == 4 }
            val match = devs.firstOrNull { it.first == id }
            if (match == null || (has35mm && match.second == 2)) {
                setPreferredOutputDevice(null)
                return
            }
        }
        notifyState()
    }

    /** Routes playback to a specific Android AudioDeviceInfo id (API 23+ on AudioTrack, API 28+ on MediaPlayer), or null for system auto routing. */
    fun setPreferredOutputDevice(deviceId: Int?): Boolean {
        preferredDeviceId = deviceId
        val ok = if (Build.VERSION.SDK_INT >= 23) {
            val info = if (deviceId != null) Api23Routing.findById(am, deviceId) else null
            if (deviceId != null && info == null) {
                preferredDeviceId = null
                false
            } else {
                var applied = true
                mp?.let { if (!it.setPreferredOutput(info)) applied = false }
                nextMp?.setPreferredOutput(info)
                outMp?.setPreferredOutput(info)
                applied
            }
        } else false
        notifyState()
        return ok
    }

    /** Attempts an in-app output route switch and verifies actual AudioFlinger hardware routing so restricted HAL routes never fake-switch. */
    fun switchOutputDevice(targetDeviceId: Int, isSystemDefault: Boolean, onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 23 || targetDeviceId <= 0) {
            onResult(false)
            return
        }
        val wantId = if (isSystemDefault) null else targetDeviceId
        val ok = setPreferredOutputDevice(wantId)
        if (!ok) {
            if (!isSystemDefault) markRouteBlocked(targetDeviceId)
            setPreferredOutputDevice(null)
            onResult(false)
            return
        }
        if (isPlaying) {
            App.main.postDelayed({
                val routed = actualRoutedDeviceId
                if (routed > 0 && routed != targetDeviceId) {
                    if (!isSystemDefault) markRouteBlocked(targetDeviceId)
                    setPreferredOutputDevice(null)
                    onResult(false)
                } else {
                    notifyState()
                    onResult(true)
                }
            }, 130L)
        } else {
            onResult(true)
        }
    }

    private fun applyPreferredRoute(p: AudioDeck) {
        val id = preferredDeviceId ?: return
        if (Build.VERSION.SDK_INT >= 23) {
            val info = Api23Routing.findById(am, id)
            if (info != null) p.setPreferredOutput(info) else preferredDeviceId = null
        }
    }

    private fun createMixEq(deck: AudioDeck): Any? {
        if (deck is PcmDseeDeck) return deck
        val sessionId = deck.audioSessionId
        return try {
            if (sessionId <= 0) null else Equalizer(0, sessionId).apply { enabled = true }
        } catch (_: Throwable) { null }
    }

    private fun applyMixEq(eqObj: Any?, lowLevel: Float, highLevel: Float) {
        if (eqObj == null) return
        if (eqObj is AudioDeck) {
            eqObj.setMixEqLevels(lowLevel, highLevel)
            return
        }
        val eq = eqObj as? Equalizer ?: return
        try {
            val bands = eq.numberOfBands.toInt()
            if (bands < 2) return
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt().coerceAtLeast(0)
            val lowMb = (minMb * (1f - lowLevel.coerceIn(0f, 1f))).toInt().coerceIn(minMb, maxMb).toShort()
            val highMb = (minMb * (1f - highLevel.coerceIn(0f, 1f))).toInt().coerceIn(minMb, maxMb).toShort()
            eq.setBandLevel(0, lowMb)
            if (bands >= 3) eq.setBandLevel(1, (lowMb / 2).toShort())
            eq.setBandLevel((bands - 1).toShort(), highMb)
        } catch (_: Throwable) { }
    }

    private fun releaseMixEq(eqObj: Any?) {
        if (eqObj is AudioDeck) {
            eqObj.setMixEqLevels(1f, 1f)
            return
        }
        try { (eqObj as? Equalizer)?.release() } catch (_: Throwable) { }
    }

    fun refreshAudioEffects() {
        mp?.refreshDseeSettings()
        nextMp?.refreshDseeSettings()
        outMp?.refreshDseeSettings()
        applyVolume()
        validateNextDeck()
        scheduleOutroWatcher()
        notifyState()
    }

    /**
     * Applies updated DSEE / Equalizer settings immediately and returns estimated total propagation latency (ms)
     * before the newly processed audio physically reaches the output hardware (AudioTrack queue + OS HAL / Bluetooth sink).
     */
    fun refreshAudioEffectsAndEstimateDelayMs(): Long {
        refreshAudioEffects()
        val p = mp ?: return 0L
        if (!isPlaying) return 0L
        val swMs = p.estimatedEffectApplyMs()
        val btActive = if (Build.VERSION.SDK_INT >= 23) {
            val devs = Api23Routing.listOutputTypes(am)
            val routed = p.routedDeviceId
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
        val hwSinkMs = if (btActive) 430L else 120L
        return (swMs + hwSinkMs).coerceIn(180L, 2600L)
    }

    fun clearStreamCache() = synchronized(streamCache) { streamCache.clear() }

    private fun applyVolume() {
        val p = mp
        if (p != null) {
            // Pure-linear floating-point ReplayGain inside MasterAudioChain (NEVER use Android's LoudnessEnhancer DRC compressor!)
            if (loudnessFx != null && Build.VERSION.SDK_INT >= 19) {
                Api19Loudness.release(loudnessFx)
                loudnessFx = null
            }
            val normGain = AudioNorm.computeLinearGain(stream?.loudnessDb ?: 0.0, Prefs.normalizeAudio, allowLinearBoost = p is PcmDseeDeck)
            val vol = (duckVolume * fadeVolume * normGain).coerceIn(0f, 1.55f)
            try { p.setVolume(vol, vol) } catch (_: Throwable) { }
        }
        val op = outMp
        if (op != null && crossfading) {
            val oNorm = AudioNorm.computeLinearGain(outStream?.loudnessDb ?: 0.0, Prefs.normalizeAudio, allowLinearBoost = op is PcmDseeDeck)
            val oVol = (duckVolume * outGain * oNorm).coerceIn(0f, 1.55f)
            try { op.setVolume(oVol, oVol) } catch (_: Throwable) { }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifi() {
        if (wifiLock == null) {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "soniva:stream").apply { setReferenceCounted(false) }
        }
        try { wifiLock?.acquire() } catch (_: Throwable) { }
    }

    private fun releaseWifi() { try { wifiLock?.release() } catch (_: Throwable) { } }

    // ---------------- persistence ----------------

    private fun saveQueue() {
        // Keep cold launch player empty per user specification
    }

    fun restore() {
        App.io.execute { YTM.warmup() }
        syncLikedIds()
        if (queue.isNotEmpty()) return
        if (Prefs.lastQueue.isNotEmpty()) Prefs.lastQueue = ""
    }

    fun handleCommand(action: String?) {
        when (action) {
            ACTION_TOGGLE -> toggle()
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_NEXT -> next()
            ACTION_PREV -> previous()
            ACTION_SHUFFLE -> toggleShuffle()
            ACTION_REPEAT -> cycleRepeat()
            ACTION_STOP -> { pause(); PlaybackService.stop(ctx) }
        }
    }

    const val ACTION_TOGGLE = "app.soniva.TOGGLE"
    const val ACTION_PLAY = "app.soniva.PLAY"
    const val ACTION_PAUSE = "app.soniva.PAUSE"
    const val ACTION_NEXT = "app.soniva.NEXT"
    const val ACTION_PREV = "app.soniva.PREV"
    const val ACTION_SHUFFLE = "app.soniva.SHUFFLE"
    const val ACTION_REPEAT = "app.soniva.REPEAT"
    const val ACTION_STOP = "app.soniva.STOP"

    fun intent(action: String) = Intent(ctx, PlaybackService::class.java).setAction(action)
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

@TargetApi(16)
private object Api16Net {
    fun isMetered(ctx: Context): Boolean = try {
        (ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered == true
    } catch (_: Throwable) { false }
}

@TargetApi(23)
private object Api23MediaSource {
    fun attach(mp: MediaPlayer, track: StreamProxy.ProgressiveTrack) {
        mp.setDataSource(object : MediaDataSource() {
            override fun getSize(): Long = track.total
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                track.readAt(position, buffer, offset, size)
            override fun close() { track.closeReader() }
        })
    }
}

@TargetApi(23)
private object Api23Tempo {
    /** Safely adjusts pitch-preserved playback speed on Android 6.0+ while playing (OEM HAL resilient). */
    fun setSpeedIfPlaying(mp: MediaPlayer, speed: Float): Boolean = try {
        if (!mp.isPlaying) false
        else {
            val clamped = speed.coerceIn(0.50f, 2.00f)
            val params = PlaybackParams().setSpeed(clamped).setPitch(1.0f)
            mp.playbackParams = params
            true
        }
    } catch (_: Throwable) { false }

    fun resetIfPlaying(mp: MediaPlayer) {
        try {
            if (!mp.isPlaying) return
            val cur = mp.playbackParams.speed
            if (kotlin.math.abs(cur - 1.0f) > 0.002f) {
                mp.playbackParams = PlaybackParams().setSpeed(1.0f).setPitch(1.0f)
            }
        } catch (_: Throwable) { }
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

@TargetApi(26)
private object Api26Seek {
    fun seekExact(mp: MediaPlayer, ms: Long) {
        mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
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

@TargetApi(19)
private object Api19Loudness {
    fun apply(sessionId: Int, existing: Any?, boostMb: Int): Any? {
        if (sessionId <= 0) return existing
        return try {
            if (boostMb <= 0) {
                (existing as? LoudnessEnhancer)?.let { it.setTargetGain(0); it.enabled = false }
                existing
            } else {
                val fx = (existing as? LoudnessEnhancer) ?: LoudnessEnhancer(sessionId)
                fx.setTargetGain(boostMb)
                fx.enabled = true
                fx
            }
        } catch (_: Throwable) { existing }
    }

    fun release(fx: Any?) {
        try { (fx as? LoudnessEnhancer)?.release() } catch (_: Throwable) { }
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

internal object PosSanitizer {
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
