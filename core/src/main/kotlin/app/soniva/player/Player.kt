package app.soniva.player

import app.soniva.Prefs
import app.soniva.SonivaRuntime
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
import java.io.File
/** Playback engine: queue, AudioDeck (Real-Time PCM DSEE + MediaPlayer fallback), stream resolving and audio focus. Lives as a process singleton. */
object Player {
    private const val TAG = "Player"
    private const val MEDIA_INFO_BUFFERING_START = 701
    private const val MEDIA_INFO_BUFFERING_END = 702

    @Volatile private var host: PlayerHost = DefaultPlayerHost
    fun installHost(h: PlayerHost) { host = h }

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
    private var outStream: Stream? = null
    private var outGain = 0f
    private var crossfading = false
    private var crossfadeStartMs = 0L
    private var crossfadeDurMs = 0L
    private var crossfadePausedElapsedMs = 0L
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
    @Volatile private var outroTrimMs = -1L
    @Volatile private var userSoughtPastTrim = false
    private var outroSkippedToken = -1
    var preferredOutputName: String? = null
        private set
    var masterVolume: Float = 1f
        private set
    var likedIds = HashSet<String>()

    val current: Song? get() = queue.getOrNull(index)
    val isPlaying get() = state == PState.PLAYING
    val isActive get() = state == PState.PLAYING || state == PState.LOADING

    fun addListener(l: PlayerListener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: PlayerListener) { listeners.remove(l) }
    private fun notifyState() = SonivaRuntime.ui {
        listeners.toList().forEach { it.onPlayerState() }
        host.onNotifyState()
    }
    private fun notifyQueue() = SonivaRuntime.ui { listeners.toList().forEach { it.onQueueChanged() }; saveQueue() }

    val useAdts: Boolean get() = forceAdtsFallback || when (Prefs.streamMode) { 1 -> false; 2 -> true; else -> host.preferAdtsByDefault() }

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
        if (LocalTrackMeta.isLocal(song.videoId)) {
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
            SonivaRuntime.bg({ SoundCloud.related(SoundCloud.trackId(vid)) }) { r ->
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
        SonivaRuntime.bg({ YTM.next(vid, playlistId ?: song.playlistId ?: "RDAMVM$vid", params ?: song.params) }) { r ->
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
        SonivaRuntime.bg({ YTM.next(null, playlistId, params) }) { r ->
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
        SonivaRuntime.platform.isMeteredNetwork()

    fun playAt(i: Int, startMs: Long = 0, autoPlay: Boolean = true, fromAutoSkip: Boolean = false) {
        if (i !in queue.indices) return
        autoSkipTask?.let { SonivaRuntime.removeCallbacks(it) }; autoSkipTask = null
        if (!fromAutoSkip) consecutiveErrors = 0
        reportFinalWatchtimeIfNeeded()
        index = i
        val song = queue[i]
        token++
        val myToken = token
        retried = false
        error = null
        releasePlayer(keepVideoId = song.videoId)
        playWhenReady = autoPlay
        state = PState.LOADING
        bufferedFraction = 0f
        baseOffset = 0; pendingSeek = -1
        lastValidPos = startMs.coerceAtLeast(0L)
        lastPosAtMs = SonivaRuntime.uptimeMs()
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
        host.onMonochromeAdaptive(currentLyrics?.subeanaStyle == true)
        notifyState(); notifyQueue()
        host.onPlaybackStarted()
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
        if (LocalTrackMeta.isLocal(song.videoId)) {
            if (!lyricsResolved) resolveLyrics(song, null, myToken)
            return
        }
        if (SoundCloud.isTrack(song.videoId)) {
            currentRelatedId = song.videoId
            if (!lyricsResolved) resolveLyrics(song, null, myToken)
            return
        }
        SonivaRuntime.bg({ YTM.next(song.videoId, null) }) { r ->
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
            val localF = if (LocalTrackMeta.isLocal(song.videoId)) host.resolveLocalSource(song.videoId)?.file else null
            BpmProvider.resolveAsync(song, localFile = localF) { res ->
                if (res != null && myToken == token && current?.videoId == song.videoId) {
                    SonivaRuntime.ui {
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
                if (res != null && myToken == token) SonivaRuntime.ui { notifyState() }
            }
        }
    }

    private fun resolveLyrics(song: Song, lyricsId: String?, myToken: Int) {
        val lt = ++lyricsToken
        SonivaRuntime.bg({ LyricsProvider.resolve(song, lyricsId) }) { r ->
            if (myToken != token || lt != lyricsToken) return@bg
            currentLyrics = r.getOrNull()
            lyricsResolved = true
            host.onMonochromeAdaptive(currentLyrics?.subeanaStyle == true)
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
            host.onMonochromeAdaptive(local.subeanaStyle)
            notifyState()
        } else {
            currentLyrics = null
            lyricsResolved = false
            host.onMonochromeAdaptive(false)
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
        if (LocalTrackMeta.isLocal(song.videoId)) {
            val loc = host.resolveLocalSource(song.videoId)
            if (loc == null) {
                failed("ローカル音源が見つかりません")
                return
            }
            val directFile = loc.file
            val s = Stream(
                url = loc.uriString,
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
            startStream(s, startMs, null, null, myToken, directFile = directFile, platformUri = loc.platformUri)
            return
        }
        if (SoundCloud.isTrack(song.videoId)) {
            val metered = isMetered()
            SonivaRuntime.playBg({
                SoundCloud.resolveForPlayback(
                    cacheDir = SonivaRuntime.cacheDir,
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
        val allowWebm = !useAdts && host.supportsWebmAudio()
        SonivaRuntime.playBg({
            val cached = synchronized(streamCache) { streamCache[song.videoId] }
            var playerSong: Song? = null
            var s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 60_000 && (allowWebm || cached.mime.contains("mp4"))) cached
            else YTM.stream(song.videoId, allowWebm).also { playerSong = it.song }.stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
            val localAdts = if (useAdts && s.mime.contains("mp4")) {
                try {
                    AdtsCache.prepare(SonivaRuntime.cacheDir, song.videoId, s, startMs)
                } catch (e: StreamGoneException) {
                    synchronized(streamCache) { streamCache.remove(song.videoId) }
                    s = YTM.stream(song.videoId, allowWebm, excludeClient = s.client).also { if (playerSong == null) playerSong = it.song }.stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
                    AdtsCache.prepare(SonivaRuntime.cacheDir, song.videoId, s, startMs)
                }
            } else null
            val progTrack = if (!useAdts && (s.mime.contains("mp4") || s.mime.contains("webm"))) {
                val prog: (Float) -> Unit = { f -> if (myToken == token) bufferedFraction = f }
                try {
                    StreamProxy.prepareProgressive(song.videoId, s, metered, prog) { myToken != token }
                } catch (e: StreamGoneException) {
                    synchronized(streamCache) { streamCache.remove(song.videoId) }
                    s = YTM.stream(song.videoId, allowWebm, excludeClient = s.client).also { if (playerSong == null) playerSong = it.song }.stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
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
        platformUri: Any? = null,
        hlsTrack: StreamProxy.HlsTrack? = null,
    ) {
        adts = directFile == null && platformUri == null && hlsTrack == null && useAdts && s.mime.contains("mp4")
        if (adts && prebuilt == null) {
            val vid = current?.videoId ?: "x"
            SonivaRuntime.bg({ AdtsCache.prepare(SonivaRuntime.cacheDir, vid, s, startMs) }) { r ->
                if (myToken != token) return@bg
                r.onSuccess { startStream(s, startMs, it, null, myToken) }
                r.onFailure { failed(it.message ?: "AAC 変換に失敗しました") }
            }
            return
        }
        StreamProxy.stopAll(keepVideoId = progTrack?.videoId ?: hlsTrack?.videoId)
        val p = host.createDeck()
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
                    MEDIA_INFO_BUFFERING_START -> if (state == PState.PLAYING) { state = PState.LOADING; notifyState() }
                    MEDIA_INFO_BUFFERING_END -> if (state == PState.LOADING && prepared) { state = if (p.isPlaying) PState.PLAYING else PState.PAUSED; notifyState() }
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
            } else if (platformUri != null) {
                adtsFullTrack = true
                adtsNextWindowMs = -1L
                baseOffset = 0
                bufferedFraction = 1f
                pendingSeek = if (startMs > 0) startMs else -1
                host.attachPlatformUri(p, platformUri)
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
            } else if (progTrack != null && host.supportsDirectProgressive()) {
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
                activeProgTrack = progTrack
                adtsNextWindowMs = -1L
                if (progTrack != null) {
                    bufferedFraction = progTrack.bufferedFraction
                    progTrack.onCommitted = { f ->
                        scheduleDeferredMediaAnalysis(current?.videoId, f, s.durationMs, myToken, includeOutro = true)
                    }
                }
                val key = (current?.videoId ?: "x") + "_" + token
                StreamProxy.register(key, s)
                val url = StreamProxy.url(key, false, 0)
                baseOffset = 0
                pendingSeek = if (startMs > 0) startMs else -1
                p.setDataSourceUrl(url)
            }
            p.prepareAsync()
            if (platformUri == null) host.acquireNetworkLock()
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "start failed", t); failed("プレーヤーの初期化に失敗しました")
        }
    }

    private fun scheduleDeferredMediaAnalysis(videoId: String?, file: File, durMs: Long, myToken: Int, includeOutro: Boolean = true) {
        // Defer secondary MediaCodec scanners by 1.8s so track start & Now Playing animations get 100% uncontested CPU/IO on legacy devices!
        SonivaRuntime.postDelayed(1800L) {
            if (myToken != token || state == PState.IDLE || state == PState.ERROR) return@postDelayed
            if (includeOutro) scheduleOutroScan(file, durMs, myToken)
            if (currentBpm == null) scheduleLocalBpmFallback(videoId, file, durMs, myToken)
            scheduleWaveformExtraction(videoId, file, durMs, myToken)
        }
    }

    private val prefetchTask = Runnable { prefetchNext() }

    private fun scheduleLocalBpmFallback(videoId: String?, file: File, durMs: Long, myToken: Int) {
        if (videoId.isNullOrEmpty() || currentBpm != null) return
        BpmProvider.analyzeLocalFallbackAsync(videoId, file, durMs) { res ->
            if (res != null && myToken == token && current?.videoId == videoId) {
                SonivaRuntime.ui {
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
                SonivaRuntime.ui {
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
        if (!Prefs.seekWaveform) return
        WaveformProvider.analyzeLocalAsync(videoId, file, durMs) { peaks ->
            if (peaks != null && myToken == token && current?.videoId == videoId) {
                SonivaRuntime.ui {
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
            SonivaRuntime.playIo.execute { try { p.reset(); p.release() } catch (_: Throwable) { } }
        }
    }

    private fun releaseOutgoingDeck(notify: Boolean = false) {
        val wasCrossfading = crossfading
        SonivaRuntime.removeCallbacks(crossfadeTicker)
        crossfading = false
        crossfadeProgress = 0f
        crossfadePausedElapsedMs = 0L
        activeTempoPlan = null
        isTempoMatched = false
        outgoingSong = null
        outgoingBpm = null
        outGain = 0f
        host.releaseMixEq(outEqFx); outEqFx = null
        host.releaseMixEq(inEqFx); inEqFx = null
        crossfadeEqActive = MixEq.OFF; crossfadeFxActive = MixFx.OFF
        val p = outMp
        outMp = null
        outStream = null
        if (p != null) {
            try { p.setOnPreparedListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null) } catch (_: Throwable) { }
            try { p.stop() } catch (_: Throwable) { }
            SonivaRuntime.playIo.execute { try { p.reset(); p.release() } catch (_: Throwable) { } }
        }
        mp?.setSpectrumPrimary(true)
        if (host.supportsTempoMatch()) mp?.resetSpeedIfPlaying()
        fadeVolume = 1f
        applyVolume()
        if (notify && wasCrossfading) notifyState()
    }

    private val crossfadeTicker = object : Runnable {
        override fun run() {
            if (!crossfading || state != PState.PLAYING) return
            val elapsed = (SonivaRuntime.uptimeMs() - crossfadeStartMs).coerceAtLeast(0L)
            val t = (elapsed.toFloat() / crossfadeDurMs.coerceAtLeast(250L).toFloat()).coerceIn(0f, 1f)
            crossfadeProgress = t
            val (og, ig) = MixStyle.computeGains(t, crossfadeCurveActive)
            outGain = og
            fadeVolume = ig
            applyVolume()
            val plan = activeTempoPlan
            val eqOn = crossfadeEqActive != MixEq.OFF || crossfadeFxActive != MixFx.OFF
            if ((plan != null || eqOn) && (++tempoTickCount % 3 == 0 || t >= 1f)) {
                if (plan != null && host.supportsTempoMatch()) {
                    val (outSpd, inSpd) = BpmMath.speedsAtProgress(plan, t)
                    outMp?.setSpeedIfPlaying(outSpd)
                    mp?.setSpeedIfPlaying(inSpd)
                }
                if (eqOn) {
                    val (outLow, inLow) = MixEq.levelsAt(t, crossfadeEqActive)
                    val (outHigh, inHigh) = MixFx.levelsAt(t, crossfadeFxActive)
                    host.applyMixEq(outEqFx, outLow, outHigh)
                    host.applyMixEq(inEqFx, inLow, inHigh)
                }
            }
            if (t >= 1f || outMp == null) {
                releaseOutgoingDeck(notify = true)
                scheduleOutroWatcher()
                SonivaRuntime.removeCallbacks(prefetchTask)
                SonivaRuntime.postDelayed(prefetchTask, 900L)
            } else {
                SonivaRuntime.postDelayed(this, 40L)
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
        SonivaRuntime.playBg({
            if (LocalTrackMeta.isLocal(song.videoId)) {
                val loc = host.resolveLocalSource(song.videoId) ?: throw IllegalStateException("Local source missing")
                val directFile = loc.file
                val s = Stream(
                    url = loc.uriString,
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
                Triple(s, null as AdtsCache.LocalAdts?, Triple(null as StreamProxy.ProgressiveTrack?, directFile, loc.platformUri))
            } else if (SoundCloud.isTrack(song.videoId)) {
                when (val src = SoundCloud.resolveForPlayback(
                    cacheDir = SonivaRuntime.cacheDir,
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
                val allowWebm = !useAdts && host.supportsWebmAudio()
                val cached = synchronized(streamCache) { streamCache[song.videoId] }
                var s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 60_000 && (allowWebm || cached.mime.contains("mp4"))) cached
                else YTM.stream(song.videoId, allowWebm).stream.also { synchronized(streamCache) { streamCache[song.videoId] = it } }
                val localAdts = if (useAdts && s.mime.contains("mp4")) {
                    try { AdtsCache.prepare(SonivaRuntime.cacheDir, song.videoId, s, nextInStartMs) } catch (_: Throwable) { null }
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
                val platformUri = if (extraSrc !is StreamProxy.HlsTrack) extraSrc else null
                val hlsTrack = extraSrc as? StreamProxy.HlsTrack
                val useAdtsNext = directFile == null && platformUri == null && hlsTrack == null && useAdts && s.mime.contains("mp4")
                if (useAdtsNext && localAdts == null) { releaseNextDeck(); return@onSuccess }
                val p = host.createDeck()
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
                            SonivaRuntime.postDelayed(450L) { if (mpRef === nextMp && myToken == token) nextPrepared = true }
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
                        platformUri != null -> {
                            nextAdtsFullTrack = true; nextAdtsNextWindowMs = -1L; nextBaseOffset = 0L
                            host.attachPlatformUri(p, platformUri)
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
                        progTrack != null && host.supportsDirectProgressive() -> {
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
        oldMp?.setSpectrumPrimary(false)
        incomingMp.setSpectrumPrimary(true)
        outMp = oldMp
        outStream = stream
        outgoingSong = oldSong
        outgoingBpm = oldBpm
        outGain = 1f
        if (oldMp != null) {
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
        baseOffset = incomingBaseOff
        pendingSeek = -1L
        val now = SonivaRuntime.uptimeMs()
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
                MEDIA_INFO_BUFFERING_START -> if (state == PState.PLAYING) { state = PState.LOADING; notifyState() }
                MEDIA_INFO_BUFFERING_END -> if (state == PState.LOADING && prepared) { state = if (incomingMp.isPlaying) PState.PLAYING else PState.PAUSED; notifyState() }
            }
            false
        }

        // 3) Start incoming deck at custom In point & launch Setlist crossfade sweep
        val fadeMs = MixStyle.effectiveDurationMs(tr)
        fadeVolume = 0f
        crossfading = true
        crossfadeProgress = 0f
        crossfadePausedElapsedMs = 0L
        crossfadeStartMs = now
        crossfadeDurMs = fadeMs
        crossfadeCurveActive = tr.curve
        crossfadeEqActive = tr.eqMode
        crossfadeFxActive = tr.fxMode
        if (tr.eqMode != MixEq.OFF || tr.fxMode != MixFx.OFF) {
            outEqFx = oldMp?.let { host.createMixEq(it) }
            inEqFx = host.createMixEq(incomingMp)
            val (oL, iL) = MixEq.levelsAt(0f, tr.eqMode)
            val (oH, iH) = MixFx.levelsAt(0f, tr.fxMode)
            host.applyMixEq(outEqFx, oL, oH)
            host.applyMixEq(inEqFx, iL, iH)
        }
        val plan = if (host.supportsTempoMatch()) {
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
            if (plan != null && host.supportsTempoMatch()) {
                if (!incomingMp.setSpeedIfPlaying(plan.inStartSpeed)) {
                    activeTempoPlan = null
                    isTempoMatched = false
                }
            }
        } catch (t: Throwable) {
            SonivaRuntime.logW(TAG, "setlist crossfade start failed", t)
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
        host.onMonochromeAdaptive(currentLyrics?.subeanaStyle == true)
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
        SonivaRuntime.removeCallbacks(outroWatcher)
        SonivaRuntime.postDelayed(crossfadeTicker, 40L)
    }

    private val outroWatcher = object : Runnable {
        override fun run() {
            if (state != PState.PLAYING) return
            val dur = duration
            val pos = position
            val sincePrepared = SonivaRuntime.uptimeMs() - trackPreparedAt
            val trim = outroTrimMs
            val effectiveEnd = if (Prefs.skipOutroSilence && trim > 0L && !userSoughtPastTrim) trim else dur

            // 1) User-crafted Setlist Mix transition ONLY (zero automatic crossfade for normal playback)
            val tr = activeSetlistTransition()
            if (tr != null && !crossfading && dur >= 5_000L && effectiveEnd > 3_000L && sincePrepared > 600L) {
                val nIdx = index + 1
                val refEnd = if (tr.outStartMs >= 0L) dur else effectiveEnd
                val triggerMs = MixStyle.computeTriggerMs(tr, refEnd)
                val untilTrigger = triggerMs - pos
                if (untilTrigger in -5_000L..35_000L) {
                    val nxt = queue.getOrNull(nIdx)
                    if (nxt != null) {
                        val pfKey = "$token:${nxt.videoId}"
                        if (nextBpmPrefetchedKey != pfKey) {
                            nextBpmPrefetchedKey = pfKey
                            if (BpmProvider.getCached(nxt.videoId) == null) {
                                val tok = token
                                BpmProvider.resolveAsync(nxt) { res ->
                                    if (res != null && tok == token) SonivaRuntime.ui { notifyState() }
                                }
                            }
                        }
                    }
                }
                if (untilTrigger <= 25_000L && pos < refEnd - 600L && nextPrepToken != token) {
                    prepareNextDeck(nIdx, token, tr.inStartMs)
                }
                if (untilTrigger <= 120L && pos < refEnd - 400L && nextPrepared && nextMp != null && nextIndex == nIdx) {
                    beginSetlistCrossfade(tr)
                    return
                }
                SonivaRuntime.postDelayed(this, if (untilTrigger <= 12_000L) 100L else 300L)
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
                        SonivaRuntime.postDelayed(90L) {
                            if (token == tok && state == PState.PLAYING) {
                                fadeVolume = 0.15f; applyVolume()
                                SonivaRuntime.postDelayed(90L) {
                                    if (token == tok && state == PState.PLAYING) advanceAfterTrackEnd()
                                }
                            }
                        }
                        return
                    }
                } else {
                    outroConfirm = 0
                }
            }
            SonivaRuntime.postDelayed(this, 350L)
        }
    }

    private fun scheduleOutroWatcher() {
        SonivaRuntime.removeCallbacks(outroWatcher)
        val needOutro = Prefs.skipOutroSilence && outroTrimMs > 0L && !userSoughtPastTrim
        val needSetlist = activeSetlistTransition() != null
        if (state == PState.PLAYING && (needOutro || needSetlist)) {
            SonivaRuntime.postDelayed(outroWatcher, if (needSetlist) 120L else 350L)
        }
    }

    private fun scheduleOutroScan(file: File, durMs: Long, myToken: Int) {
        if (!Prefs.skipOutroSilence || durMs < 25_000L) return
        SonivaRuntime.mediaScanIo.execute {
            val trim = try { host.analyzeOutroSilence(file, durMs) } catch (_: Throwable) { null }
            if (trim != null && myToken == token) {
                outroTrimMs = trim
                SonivaRuntime.ui { scheduleOutroWatcher() }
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
        val now = SonivaRuntime.uptimeMs()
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
        if (playWhenReady && host.requestAudioFocus()) {
            p.start(); state = PState.PLAYING
            scheduleOutroWatcher()
            reportYouTubeHistoryIfNeeded()
        } else state = PState.PAUSED
        notifyState()
        SonivaRuntime.removeCallbacks(prefetchTask)
        SonivaRuntime.postDelayed(prefetchTask, 1200L)
    }

    private var watchSession: app.soniva.net.WatchtimeSession? = null

    private fun cancelWatchtimeHeartbeat() {
        watchtimeTask?.let { SonivaRuntime.removeCallbacks(it) }
        watchtimeTask = null
    }

    private fun dispatchWatchPing(sess: app.soniva.net.WatchtimeSession, ping: app.soniva.net.WatchtimeSession.Ping?) {
        if (ping == null) return
        SonivaRuntime.io.execute { YTM.reportPlaybackPing(sess, ping) }
    }

    private fun scheduleWatchtimeHeartbeat(tok: Int, delayMs: Long) {
        cancelWatchtimeHeartbeat()
        val wt = object : Runnable {
            override fun run() {
                val sess = watchSession ?: return
                if (token != tok || state != PState.PLAYING || current?.videoId != sess.videoId || sess.finished) return
                val ping = sess.flush(position, SonivaRuntime.uptimeMs(), nextState = "playing", isFinal = false)
                dispatchWatchPing(sess, ping)
                if (!sess.finished && token == tok && state == PState.PLAYING) {
                    SonivaRuntime.postDelayed(this, app.soniva.net.WatchtimeSession.PERIODIC_HEARTBEAT_MS)
                }
            }
        }
        watchtimeTask = wt
        SonivaRuntime.postDelayed(wt, delayMs)
    }

    private fun reportYouTubeHistoryIfNeeded() {
        val song = current ?: return
        if (LocalTrackMeta.isLocal(song.videoId) || historyReportedToken == token) return
        if (SoundCloud.isTrack(song.videoId)) {
            if (!Prefs.scLoggedIn) return
            historyReportedToken = token
            val tid = SoundCloud.trackId(song.videoId)
            val ctxPid = radioPlaylistId?.takeIf { SoundCloud.isPlaylist(it) }
            SonivaRuntime.io.execute { SoundCloud.reportPlayHistory(tid, ctxPid) }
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
            startUptimeMs = SonivaRuntime.uptimeMs(),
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
        dispatchWatchPing(sess, sess.flush(position, SonivaRuntime.uptimeMs(), nextState = "paused", isFinal = false))
    }

    private fun onWatchtimeResume() {
        val sess = watchSession
        if (sess == null || historyReportedToken != token || sess.finished) {
            reportYouTubeHistoryIfNeeded()
            return
        }
        sess.onResume(position, SonivaRuntime.uptimeMs())
        scheduleWatchtimeHeartbeat(token, app.soniva.net.WatchtimeSession.PERIODIC_HEARTBEAT_MS)
    }

    private fun onWatchtimeSeek(fromMs: Long, toMs: Long) {
        val sess = watchSession ?: return
        if (historyReportedToken != token || sess.finished) return
        dispatchWatchPing(sess, sess.onSeek(fromMs, toMs, SonivaRuntime.uptimeMs()))
        if (state == PState.PLAYING) {
            scheduleWatchtimeHeartbeat(token, app.soniva.net.WatchtimeSession.PERIODIC_HEARTBEAT_MS)
        }
    }

    private fun reportFinalWatchtimeIfNeeded() {
        cancelWatchtimeHeartbeat()
        val sess = watchSession ?: return
        if (historyReportedToken != token || sess.finished) return
        watchSession = null
        dispatchWatchPing(sess, sess.flush(position, SonivaRuntime.uptimeMs(), nextState = "paused", isFinal = true))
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
        SonivaRuntime.bg({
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
            SonivaRuntime.logW(TAG, "early completion at $pos/$dur (progFinished=${activeProgTrack?.finished}, hlsFinished=${activeHlsTrack?.finished}), resuming")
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
        SonivaRuntime.logW(TAG, "MediaPlayer error $what/$extra (${StreamProxy.lastError?.message})")
        val pos = position
        if (!retried) {
            retried = true
            if (!adts && activeHlsTrack == null && host.allowAdtsErrorFallback()) forceAdtsFallback = true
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
        autoSkipTask?.let { SonivaRuntime.removeCallbacks(it) }; autoSkipTask = null
        error = msg
        state = PState.ERROR
        releasePlayer()
        notifyState()
        val failedToken = token
        if (++consecutiveErrors <= 3 && index < queue.size - 1) {
            val task = Runnable {
                autoSkipTask = null
                if (token == failedToken && state == PState.ERROR && index < queue.size - 1) {
                    playAt(index + 1, fromAutoSkip = true)
                }
            }
            autoSkipTask = task
            SonivaRuntime.postDelayed(task, 2500)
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
        if (!host.requestAudioFocus()) return
        val resumingCrossfade = crossfading && outMp != null
        if (resumingCrossfade) {
            crossfadeStartMs = SonivaRuntime.uptimeMs() - crossfadePausedElapsedMs
            applyVolume()
            try { outMp?.start() } catch (_: Throwable) {}
        } else {
            if (crossfading) releaseOutgoingDeck(notify = false)
            fadeVolume = 1f; applyVolume()
        }
        p.start(); state = PState.PLAYING
        if (host.supportsTempoMatch()) {
            if (resumingCrossfade) {
                val plan = activeTempoPlan
                if (plan != null) {
                    val (outSpd, inSpd) = BpmMath.speedsAtProgress(plan, crossfadeProgress)
                    outMp?.setSpeedIfPlaying(outSpd)
                    p.setSpeedIfPlaying(inSpd)
                }
            } else {
                p.resetSpeedIfPlaying()
            }
        }
        onWatchtimeResume()
        notifyState()
        if (resumingCrossfade) {
            SonivaRuntime.removeCallbacks(crossfadeTicker)
            SonivaRuntime.postDelayed(crossfadeTicker, 40L)
        } else {
            scheduleOutroWatcher()
        }
        host.onPlaybackStarted()
    }

    fun pause() {
        autoSkipTask?.let { SonivaRuntime.removeCallbacks(it) }; autoSkipTask = null
        onWatchtimePause()
        playWhenReady = false
        SonivaRuntime.removeCallbacks(outroWatcher)
        if (crossfading) {
            // Preserve dual-deck crossfade state & UI while paused so Mix screen & bar stay intact!
            SonivaRuntime.removeCallbacks(crossfadeTicker)
            crossfadePausedElapsedMs =
                (SonivaRuntime.uptimeMs() - crossfadeStartMs).coerceIn(0L, crossfadeDurMs.coerceAtLeast(1L))
            val op = outMp
            if (op != null && op.isPlaying) {
                try { op.pause() } catch (_: Throwable) {}
            }
        }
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
        val now = SonivaRuntime.uptimeMs()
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
        if (p != null && prepared) {
            seekMediaPlayer(p, target)
            if (activeSetlistTransition() != null) {
                validateNextDeck()
                scheduleOutroWatcher()
            }
            notifyState()
        }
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
        val now = SonivaRuntime.uptimeMs()
        lastPosAtMs = now
        seekGraceUntilMs = now + 3_500L
        bufferedFraction = hls.bufferedFractionFrom()
        notifyState()
        val metered = isMetered()
        SonivaRuntime.playBg({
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
                    val now = SonivaRuntime.uptimeMs()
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
        SonivaRuntime.removeCallbacks(prefetchTask)
        SonivaRuntime.removeCallbacks(outroWatcher)
        SonivaRuntime.removeCallbacks(crossfadeTicker)
        watchtimeTask?.let { SonivaRuntime.removeCallbacks(it) }; watchtimeTask = null
        releaseNextDeck()
        releaseOutgoingDeck()
        val p = mp
        mp = null
        prepared = false
        activeProgTrack = null
        activeHlsTrack = null
        if (p != null) {
            try { p.setOnPreparedListener(null); p.setOnCompletionListener(null); p.setOnErrorListener(null) } catch (_: Throwable) { }
            try { p.stop() } catch (_: Throwable) { }
            SonivaRuntime.playIo.execute { try { p.reset(); p.release() } catch (_: Throwable) { } }
        }
        StreamProxy.stopAll(keepVideoId)
        host.releaseNetworkLock()
    }

    fun stop() {
        reportFinalWatchtimeIfNeeded()
        autoSkipTask?.let { SonivaRuntime.removeCallbacks(it) }; autoSkipTask = null
        consecutiveErrors = 0
        token++
        releasePlayer()
        state = PState.IDLE
        host.abandonAudioFocus()
        notifyState()
    }

    private fun prefetchNext() {
        val n = queue.getOrNull(index + 1) ?: return
        if (SoundCloud.isTrack(n.videoId) || LocalTrackMeta.isLocal(n.videoId)) return
        val headOnly = isMetered()
        SonivaRuntime.io.execute {
            try {
                val cached = synchronized(streamCache) { streamCache[n.videoId] }
                val s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 600_000) cached
                else YTM.stream(n.videoId, !useAdts).stream.also { synchronized(streamCache) { streamCache[n.videoId] = it } }
                if (useAdts && s.mime.contains("mp4")) {
                    if (!headOnly) AdtsCache.prepare(SonivaRuntime.cacheDir, n.videoId, s, 0)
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
        if (LocalTrackMeta.isLocal(seed.videoId)) return
        val myToken = token
        loadingMore = true
        if (c != null) {
            SonivaRuntime.bg({ YTM.next(null, radioPlaylistId, null, c) }) { r ->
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
            SonivaRuntime.bg({ SoundCloud.related(SoundCloud.trackId(seed.videoId)) }) { r ->
                loadingMore = false
                if (myToken != token) return@bg
                r.onSuccess { rel ->
                    val known = queue.map { it.videoId }.toHashSet()
                    val fresh = rel.filter { it.videoId !in known }
                    if (fresh.isNotEmpty()) { queue.addAll(fresh); notifyQueue() }
                }
            }
        } else {
            SonivaRuntime.bg({ YTM.next(seed.videoId, "RDAMVM${seed.videoId}") }) { r ->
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

    // ---------------- focus, routing & volume ----------------

    fun onFocusDuck(factor: Float) {
        duckVolume = factor.coerceIn(0f, 1f)
        applyVolume()
    }

    fun setMasterVolume(vol: Float) {
        masterVolume = vol.coerceIn(0f, 1f)
        applyVolume()
        notifyState()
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
        if (id != null && !host.isRouteDeviceAvailable(id)) {
            setPreferredOutputDevice(null)
            return
        }
        notifyState()
    }

    fun setPreferredOutputDevice(deviceId: Int?): Boolean {
        preferredDeviceId = deviceId
        var applied = true
        mp?.let { if (!host.applyPreferredRoute(it, deviceId, preferredOutputName)) applied = false }
        nextMp?.let { host.applyPreferredRoute(it, deviceId, preferredOutputName) }
        outMp?.let { host.applyPreferredRoute(it, deviceId, preferredOutputName) }
        if (deviceId != null && !applied) preferredDeviceId = null
        notifyState()
        return applied
    }

    fun setPreferredOutputName(name: String?): Boolean {
        preferredOutputName = name?.takeIf { it.isNotBlank() }
        var applied = true
        mp?.let { if (!host.applyPreferredRoute(it, preferredDeviceId, preferredOutputName)) applied = false }
        nextMp?.let { host.applyPreferredRoute(it, preferredDeviceId, preferredOutputName) }
        outMp?.let { host.applyPreferredRoute(it, preferredDeviceId, preferredOutputName) }
        notifyState()
        return applied
    }

    fun switchOutputDevice(targetDeviceId: Int, isSystemDefault: Boolean, onResult: (Boolean) -> Unit) {
        if (targetDeviceId <= 0) {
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
            SonivaRuntime.postDelayed(130L) {
                val routed = actualRoutedDeviceId
                if (routed > 0 && routed != targetDeviceId) {
                    if (!isSystemDefault) markRouteBlocked(targetDeviceId)
                    setPreferredOutputDevice(null)
                    onResult(false)
                } else {
                    notifyState()
                    onResult(true)
                }
            }
        } else {
            onResult(true)
        }
    }

    private fun applyPreferredRoute(p: AudioDeck) {
        if (preferredDeviceId != null || preferredOutputName != null) {
            if (!host.applyPreferredRoute(p, preferredDeviceId, preferredOutputName) && preferredDeviceId != null) {
                preferredDeviceId = null
            }
        }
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

    fun refreshAudioEffectsAndEstimateDelayMs(): Long {
        refreshAudioEffects()
        val p = mp ?: return 0L
        if (!isPlaying) return 0L
        val swMs = p.estimatedEffectApplyMs()
        val hwSinkMs = host.estimateHardwareSinkLatencyMs(p)
        return (swMs + hwSinkMs).coerceIn(60L, 2600L)
    }

    fun clearStreamCache() = synchronized(streamCache) { streamCache.clear() }

    private fun applyVolume() {
        val p = mp
        if (p != null) {
            val normGain = AudioNorm.computeLinearGain(
                stream?.loudnessDb ?: 0.0,
                Prefs.normalizeAudio,
                allowLinearBoost = host.supportsLinearMakeupBoost(p),
            )
            val vol = (masterVolume * duckVolume * fadeVolume * normGain).coerceIn(0f, 1.55f)
            try { p.setVolume(vol, vol) } catch (_: Throwable) { }
        }
        val op = outMp
        if (op != null && crossfading) {
            val oNorm = AudioNorm.computeLinearGain(
                outStream?.loudnessDb ?: 0.0,
                Prefs.normalizeAudio,
                allowLinearBoost = host.supportsLinearMakeupBoost(op),
            )
            val oVol = (masterVolume * duckVolume * outGain * oNorm).coerceIn(0f, 1.55f)
            try { op.setVolume(oVol, oVol) } catch (_: Throwable) { }
        }
    }

    private fun saveQueue() {
        // Keep cold launch player empty per user specification
    }

    fun restore() {
        SonivaRuntime.io.execute { YTM.warmup() }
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
            ACTION_STOP -> host.onCommandStop()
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
}

private object DefaultPlayerHost : PlayerHost {
    override fun createDeck(): AudioDeck = throw IllegalStateException("PlayerHost not installed")
}