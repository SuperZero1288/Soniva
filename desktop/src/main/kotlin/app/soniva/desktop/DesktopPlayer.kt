package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.discord.DiscordRpc
import app.soniva.model.Ref
import app.soniva.model.Song
import app.soniva.model.Stream
import app.soniva.net.BpmProvider
import app.soniva.net.BpmResult
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsProvider
import app.soniva.net.LyricsResult
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.AudioDeck
import app.soniva.player.AudioNorm
import app.soniva.player.History
import app.soniva.player.LocalTrackMeta
import app.soniva.player.PState
import app.soniva.player.PlayerListener
import app.soniva.player.Repeat
import app.soniva.player.StreamGoneException
import app.soniva.player.StreamProxy
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight Desktop playback engine built on :core (YTM / SoundCloud / StreamProxy / Lyrics / BPM / DiscordRpc)
 * and [JvmPcmDseeDeck] (real-time MasterAudioChain DSEE + 10-band EQ + SpectrumTap -> SourceDataLine).
 */
object DesktopPlayer {
    val queue = ArrayList<Song>()
    private var originalQueue: List<Song>? = null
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
        private set
    var currentLyrics: LyricsResult? = null
        private set
    var currentBpm: BpmResult? = null
        private set
    var masterVolume: Float = 1f
        private set
    var preferredOutput: String? = null
        private set

    private var deck: AudioDeck? = null
    private var currentStream: Stream? = null
    private var prepared = false
    private var playWhenReady = true
    private var pendingSeekMs = -1L
    private var token = 0
    private val streamCache = HashMap<String, Stream>()
    private val localFileRegistry = ConcurrentHashMap<String, File>()
    private val listeners = ArrayList<PlayerListener>()

    val current: Song? get() = queue.getOrNull(index)
    val isPlaying: Boolean get() = state == PState.PLAYING
    val position: Long get() = (deck?.currentPosition?.toLong() ?: 0L).coerceAtLeast(0L)
    val duration: Long
        get() {
            val d = deck?.duration?.toLong() ?: 0L
            if (d > 0L) return d
            val s = currentStream?.durationMs ?: 0L
            if (s > 0L) return s
            return (current?.durationSec?.toLong() ?: 0L) * 1000L
        }

    fun addListener(l: PlayerListener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: PlayerListener) { listeners.remove(l) }

    private fun notifyState() = SonivaRuntime.ui {
        listeners.toList().forEach { it.onPlayerState() }
        DiscordRpc.onPlayback()
    }

    private fun notifyQueue() = SonivaRuntime.ui {
        listeners.toList().forEach { it.onQueueChanged() }
    }

    fun registerLocalFile(file: File): Song {
        val abs = file.canonicalFile
        val id = "${LocalTrackMeta.PREFIX}file:${md5(abs.path).take(20)}"
        localFileRegistry[id] = abs
        val meta = LocalTrackMeta.parseMetadata(null, null, null, abs.name)
        return Song(
            videoId = id,
            title = meta.title,
            artists = if (meta.artist.isNotEmpty()) listOf(Ref(meta.artist, null)) else emptyList(),
            album = if (meta.album.isNotEmpty()) Ref(meta.album, null) else null,
            durationSec = 0,
            thumb = LocalTrackMeta.buildArtThumbUrl(id, meta.title, meta.artist),
        )
    }

    fun scanLocalDirectory(dir: File): List<Song> {
        if (!dir.isDirectory) return emptyList()
        return dir.walkTopDown()
            .filter { it.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(it.name) }
            .sortedBy { it.name.lowercase() }
            .take(500)
            .map { registerLocalFile(it) }
            .toList()
    }

    fun loadSidecarLyrics(song: Song): LyricsResult? {
        val f = localFileRegistry[song.videoId] ?: return null
        val parent = f.parentFile ?: return null
        val stem = f.nameWithoutExtension
        val lrc = File(parent, "$stem.lrc").takeIf { it.isFile && it.canRead() }
            ?: parent.listFiles()?.firstOrNull { it.isFile && it.name.equals("$stem.lrc", ignoreCase = true) && it.canRead() }
            ?: return null
        return try {
            val text = LocalLyricsStore.decodeBytes(lrc.readBytes()) ?: return null
            LocalLyricsStore.parseToResult(text)
        } catch (_: Throwable) { null }
    }

    fun playFile(file: File) {
        val song = registerLocalFile(file)
        playQueue(listOf(song), 0, "ローカル")
    }

    fun playQueue(songs: List<Song>, start: Int = 0, title: String = "") {
        if (songs.isEmpty()) return
        queue.clear()
        queue.addAll(songs)
        originalQueue = null
        shuffle = false
        queueTitle = title
        notifyQueue()
        playAt(start.coerceIn(0, queue.lastIndex))
    }

    fun playAt(idx: Int, startMs: Long = 0L, autoPlay: Boolean = true) {
        if (idx !in queue.indices) return
        val myToken = ++token
        index = idx
        val song = queue[idx]
        error = null
        bufferedFraction = 0f
        currentLyrics = null
        currentBpm = null
        playWhenReady = autoPlay
        pendingSeekMs = if (startMs > 0L) startMs else -1L
        releaseDeck()
        state = PState.LOADING
        notifyState()

        History.add(song)
        resolveMetadataAsync(song, myToken)

        if (LocalTrackMeta.isLocal(song.videoId)) {
            val file = localFileRegistry[song.videoId]
            if (file == null || !file.isFile) {
                failed("ローカルファイルが見つかりません")
                return
            }
            val s = Stream(file.toURI().toString(), 0, "audio/*", file.length(), -1, -1, -1, song.durationSec * 1000L, 0.0, "LOCAL", Long.MAX_VALUE)
            currentStream = s
            startDeck(myToken, s, directFile = file)
            return
        }

        if (SoundCloud.isTrack(song.videoId)) {
            SonivaRuntime.playBg({
                SoundCloud.resolveForPlayback(
                    cacheDir = SonivaRuntime.cacheDir,
                    trackId = SoundCloud.trackId(song.videoId),
                    videoId = song.videoId,
                    metered = false,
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
                            currentStream = src.stream
                            startDeck(myToken, src.stream, directFile = src.file)
                        }
                        is SoundCloud.PlaybackSource.Progressive -> {
                            currentStream = src.stream
                            startDeck(myToken, src.stream, progressive = src.track)
                        }
                        is SoundCloud.PlaybackSource.Hls -> {
                            currentStream = src.stream
                            val key = song.videoId.replace(Regex("[^A-Za-z0-9_-]"), "_") + "_$myToken"
                            StreamProxy.registerHls(key, src.track)
                            startDeck(myToken, src.stream, url = StreamProxy.hlsUrl(key, startMs))
                        }
                    }
                }
                r.onFailure { failed(it.message ?: "SoundCloud の曲を再生できません") }
            }
            return
        }

        SonivaRuntime.playBg({
            val cached = synchronized(streamCache) { streamCache[song.videoId] }
            var s = if (cached != null && cached.expiresAt > System.currentTimeMillis() + 60_000L) cached
            else YTM.stream(song.videoId, allowWebm = true).stream.also {
                synchronized(streamCache) { streamCache[song.videoId] = it }
            }
            val prog = try {
                StreamProxy.prepareProgressive(song.videoId, s, metered = false, onProgress = { f ->
                    if (myToken == token) bufferedFraction = f
                }, isCancelled = { myToken != token })
            } catch (_: StreamGoneException) {
                synchronized(streamCache) { streamCache.remove(song.videoId) }
                s = YTM.stream(song.videoId, allowWebm = true, excludeClient = s.client).stream.also {
                    synchronized(streamCache) { streamCache[song.videoId] = it }
                }
                StreamProxy.prepareProgressive(song.videoId, s, metered = false, onProgress = { f ->
                    if (myToken == token) bufferedFraction = f
                }, isCancelled = { myToken != token })
            } catch (_: Throwable) { null }
            s to prog
        }) { r ->
            if (myToken != token) return@playBg
            r.onSuccess { (s, prog) ->
                currentStream = s
                if (prog != null && prog.finished && prog.target.isFile) {
                    startDeck(myToken, s, directFile = prog.target)
                } else if (prog != null) {
                    startDeck(myToken, s, progressive = prog)
                } else {
                    startDeck(myToken, s, url = s.url)
                }
            }
            r.onFailure { failed(it.message ?: "再生できません") }
        }
    }

    private fun startDeck(
        myToken: Int,
        s: Stream,
        directFile: File? = null,
        progressive: StreamProxy.ProgressiveTrack? = null,
        url: String? = null,
    ) {
        if (myToken != token) return
        StreamProxy.stopAll(keepVideoId = progressive?.videoId)
        val d = JvmPcmDseeDeck()
        preferredOutput?.let { d.setPreferredOutputName(it) }
        deck = d
        prepared = false
        d.setOnPreparedListener {
            if (myToken != token || deck !== it) return@setOnPreparedListener
            prepared = true
            applyVolume()
            val seek = pendingSeekMs
            pendingSeekMs = -1L
            if (seek > 0L) it.seekTo(seek)
            if (playWhenReady) {
                it.start()
                state = PState.PLAYING
            } else {
                state = PState.PAUSED
            }
            notifyState()
        }
        d.setOnCompletionListener {
            if (myToken != token || deck !== it) return@setOnCompletionListener
            when (repeat) {
                Repeat.ONE -> playAt(index, 0L, autoPlay = true)
                Repeat.ALL -> playAt((index + 1) % queue.size, 0L, autoPlay = true)
                Repeat.OFF -> {
                    if (index + 1 < queue.size) playAt(index + 1, 0L, autoPlay = true)
                    else {
                        state = PState.PAUSED
                        notifyState()
                    }
                }
            }
        }
        d.setOnErrorListener { _, _, _ ->
            if (myToken == token) failed("デコードまたは音声出力エラー（FFmpeg の有無を確認してください）")
            true
        }
        when {
            directFile != null -> { bufferedFraction = 1f; d.setDataSourceFile(directFile) }
            progressive != null -> {
                val key = "${current?.videoId ?: "x"}_$myToken"
                StreamProxy.register(key, s, progressive.videoId)
                d.setDataSourceUrl(StreamProxy.url(key, adts = false, startMs = 0L))
            }
            url != null -> d.setDataSourceUrl(url)
            else -> { failed("再生ソースがありません"); return }
        }
        d.prepareAsync()
    }

    private fun resolveMetadataAsync(song: Song, myToken: Int) {
        SonivaRuntime.bg({ LyricsProvider.resolve(song, null) }) { r ->
            if (myToken == token) {
                currentLyrics = r.getOrNull()
                notifyState()
            }
        }
        val localFile = localFileRegistry[song.videoId]
        BpmProvider.resolveAsync(song, localFile) { res ->
            if (myToken == token && res != null) {
                SonivaRuntime.ui {
                    if (myToken == token) {
                        currentBpm = res
                        notifyState()
                    }
                }
            }
        }
    }

    fun play() {
        val d = deck ?: return
        if (!prepared) { playWhenReady = true; return }
        d.start()
        state = PState.PLAYING
        notifyState()
    }

    fun pause() {
        playWhenReady = false
        deck?.pause()
        if (state == PState.PLAYING || state == PState.LOADING) state = PState.PAUSED
        notifyState()
    }

    fun toggle() {
        if (state == PState.PLAYING) pause() else play()
    }

    fun stop() {
        token++
        releaseDeck()
        state = PState.IDLE
        notifyState()
    }

    fun next() {
        if (queue.isEmpty()) return
        val nextIdx = if (index + 1 < queue.size) index + 1 else if (repeat == Repeat.ALL) 0 else return
        playAt(nextIdx)
    }

    fun previous() {
        if (queue.isEmpty()) return
        if (position > 3_000L) {
            seekTo(0L)
            return
        }
        val prevIdx = if (index > 0) index - 1 else if (repeat == Repeat.ALL) queue.lastIndex else 0
        playAt(prevIdx)
    }

    fun seekTo(ms: Long) {
        val d = deck ?: return
        val target = ms.coerceAtLeast(0L)
        if (prepared) d.seekTo(target) else pendingSeekMs = target
        notifyState()
    }

    fun setVolume(vol: Float) {
        masterVolume = vol.coerceIn(0f, 1f)
        applyVolume()
        notifyState()
    }

    fun setOutputDevice(name: String?) {
        preferredOutput = name?.takeIf { it.isNotBlank() }
        deck?.setPreferredOutputName(preferredOutput)
        notifyState()
    }

    fun toggleShuffle() {
        if (queue.size <= 1) return
        val cur = current
        if (!shuffle) {
            originalQueue = queue.toList()
            val rest = queue.filterIndexed { i, _ -> i != index }.shuffled()
            queue.clear()
            if (cur != null) queue.add(cur)
            queue.addAll(rest)
            index = 0
            shuffle = true
        } else {
            val orig = originalQueue
            if (orig != null) {
                queue.clear()
                queue.addAll(orig)
                index = if (cur != null) queue.indexOfFirst { it.videoId == cur.videoId }.coerceAtLeast(0) else 0
            }
            originalQueue = null
            shuffle = false
        }
        notifyQueue()
        notifyState()
    }

    fun cycleRepeat() {
        repeat = when (repeat) {
            Repeat.OFF -> Repeat.ALL
            Repeat.ALL -> Repeat.ONE
            Repeat.ONE -> Repeat.OFF
        }
        notifyState()
    }

    fun refreshAudioEffects() {
        deck?.refreshDseeSettings()
        applyVolume()
        notifyState()
    }

    private fun applyVolume() {
        val norm = AudioNorm.computeLinearGain(currentStream?.loudnessDb ?: 0.0, Prefs.normalizeAudio, allowLinearBoost = true)
        val g = (masterVolume * norm).coerceIn(0f, 1.55f)
        deck?.setVolume(g, g)
    }

    private fun releaseDeck() {
        val old = deck
        deck = null
        prepared = false
        if (old != null) {
            SonivaRuntime.playIo.execute {
                try { old.stop(); old.release() } catch (_: Throwable) { }
            }
        }
    }

    private fun failed(msg: String) {
        error = msg
        state = PState.ERROR
        notifyState()
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
