package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.model.Ref
import app.soniva.model.Song
import app.soniva.net.Http
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsResult
import app.soniva.net.YTM
import app.soniva.player.LocalTrackMeta
import app.soniva.ui.ImageUrls
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Desktop local audio library manager:
 *  - Watches user-added folders + individually opened audio files (persisted in PrefStore)
 *  - Safe symlink-cycle-free bounded walk (`MAX_DEPTH = 8`) & instant filename-first scan (never freezes
 *    `/api/home` or `/api/library` with 1,000 synchronous `ffprobe` spawns — enriches tags in background!)
 *  - Hydrates `fileById` on startup so local tracks in History play immediately before opening Library.
 */
object DesktopLocalLibrary {
    private const val KEY_DIRS = "desktop_local_dirs"
    private const val KEY_FILES = "desktop_local_files"
    private const val MAX_DEPTH = 8
    private const val MAX_TRACKS_PER_DIR = 1000
    private const val MAX_ONLINE_ART_CACHE = 512

    private val fileById = ConcurrentHashMap<String, File>()
    private val onlineArtUrlCache = ConcurrentHashMap<String, String>()
    private val songCache = ConcurrentHashMap<String, Song>()
    private val probedIds = ConcurrentHashMap.newKeySet<String>()
    private val metaExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "soniva-local-meta").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    fun watchedDirectories(): List<File> = readPaths(KEY_DIRS).map(::File).filter { it.isDirectory }

    fun addDirectory(dir: File) {
        if (!dir.isDirectory) return
        val cur = readPaths(KEY_DIRS).toMutableList()
        val p = dir.canonicalPath
        if (p !in cur) {
            cur.add(p)
            writePaths(KEY_DIRS, cur)
        }
    }

    fun removeDirectory(dir: File) {
        val p = try { dir.canonicalPath } catch (_: Throwable) { dir.absolutePath }
        val prefix = if (p.endsWith(File.separatorChar)) p else p + File.separatorChar
        val next = readPaths(KEY_DIRS).filterNot { it == p }
        writePaths(KEY_DIRS, next)
        val removedIds = fileById.entries
            .filter { (_, f) -> f.path == p || f.path.startsWith(prefix) }
            .map { it.key }
        for (id in removedIds) {
            fileById.remove(id)
            songCache.remove(id)
            probedIds.remove(id)
        }
    }

    /** Fast non-blocking path hydration on engine startup so local History items resolve immediately. */
    fun hydratePathIndexAsync() {
        if (!Prefs.localMediaEnabled) return
        metaExec.execute {
            try {
                for (p in readPaths(KEY_FILES)) {
                    val f = File(p)
                    if (f.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(f.name)) {
                        indexFast(f)
                    }
                }
                for (dir in watchedDirectories()) {
                    walkAudioSafe(dir).forEach(::indexFast)
                }
            } catch (_: Throwable) { }
        }
    }

    private fun indexFast(file: File): Song {
        val abs = try { file.canonicalFile } catch (_: Throwable) { file.absoluteFile }
        val id = "${LocalTrackMeta.PREFIX}file:${md5(abs.path).take(20)}"
        fileById[id] = abs
        return songCache.computeIfAbsent(id) {
            val clean = LocalTrackMeta.parseMetadata(null, null, null, abs.name)
            Song(
                videoId = id,
                title = clean.title,
                artists = if (clean.artist.isNotEmpty()) listOf(Ref(clean.artist, null)) else emptyList(),
                album = if (clean.album.isNotEmpty()) Ref(clean.album, null) else null,
                durationSec = 0,
                thumb = LocalTrackMeta.buildArtThumbUrl(id, clean.title, clean.artist),
            )
        }
    }

    private fun scheduleBackgroundProbe(id: String, abs: File) {
        if (!probedIds.add(id)) return
        metaExec.execute {
            try {
                if (!abs.isFile) return@execute
                val meta = DesktopMediaProbe.probeMetadata(abs)
                songCache[id] = Song(
                    videoId = id,
                    title = meta.title,
                    artists = if (meta.artist.isNotEmpty()) listOf(Ref(meta.artist, null)) else emptyList(),
                    album = if (meta.album.isNotEmpty()) Ref(meta.album, null) else null,
                    durationSec = meta.durationSec,
                    thumb = LocalTrackMeta.buildArtThumbUrl(id, meta.title, meta.artist),
                )
            } catch (_: Throwable) { }
        }
    }

    fun registerFile(file: File, persist: Boolean = true, probeNow: Boolean = true): Song {
        val abs = try { file.canonicalFile } catch (_: Throwable) { file.absoluteFile }
        val id = "${LocalTrackMeta.PREFIX}file:${md5(abs.path).take(20)}"
        fileById[id] = abs
        if (persist) {
            val cur = readPaths(KEY_FILES).toMutableList()
            if (abs.path !in cur) {
                cur.add(0, abs.path)
                writePaths(KEY_FILES, cur.take(200))
            }
        }
        if (!probeNow) {
            val song = indexFast(abs)
            scheduleBackgroundProbe(id, abs)
            return song
        }
        val cached = songCache[id]
        if (cached != null && cached.durationSec > 0) return cached
        probedIds.add(id)
        val meta = DesktopMediaProbe.probeMetadata(abs)
        return Song(
            videoId = id,
            title = meta.title,
            artists = if (meta.artist.isNotEmpty()) listOf(Ref(meta.artist, null)) else emptyList(),
            album = if (meta.album.isNotEmpty()) Ref(meta.album, null) else null,
            durationSec = meta.durationSec,
            thumb = LocalTrackMeta.buildArtThumbUrl(id, meta.title, meta.artist),
        ).also { songCache[id] = it }
    }

    private fun walkAudioSafe(root: File): List<File> {
        val out = ArrayList<File>()
        val visitedDirs = HashSet<String>()
        fun dfs(dir: File, depth: Int) {
            if (depth > MAX_DEPTH || out.size >= MAX_TRACKS_PER_DIR) return
            val canon = try { dir.canonicalPath } catch (_: Throwable) { return }
            if (!visitedDirs.add(canon)) return // symlink cycle protection
            val children = dir.listFiles() ?: return
            children.sortBy { it.name.lowercase() }
            for (c in children) {
                if (out.size >= MAX_TRACKS_PER_DIR) break
                if (c.isDirectory) dfs(c, depth + 1)
                else if (c.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(c.name)) out.add(c)
            }
        }
        dfs(root, 0)
        return out
    }

    fun scanAll(): List<Song> {
        val out = ArrayList<Song>()
        val seen = HashSet<String>()
        for (p in readPaths(KEY_FILES)) {
            val f = File(p)
            if (f.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(f.name)) {
                val s = registerFile(f, persist = false, probeNow = false)
                if (seen.add(s.videoId)) out.add(s)
            }
        }
        for (dir in watchedDirectories()) {
            for (f in walkAudioSafe(dir)) {
                val s = registerFile(f, persist = false, probeNow = false)
                if (seen.add(s.videoId)) out.add(s)
            }
        }
        return out
    }

    fun scanDirectory(dir: File): List<Song> {
        if (!dir.isDirectory) return emptyList()
        addDirectory(dir)
        return walkAudioSafe(dir).map { registerFile(it, persist = false, probeNow = false) }
    }

    fun resolveFile(videoId: String): File? = fileById[videoId]?.takeIf { it.isFile && it.canRead() }

    fun cachedOnlineArtUrl(videoId: String): String? = onlineArtUrlCache[videoId]?.takeIf { it.isNotEmpty() }

    fun loadSidecarLyrics(song: Song): LyricsResult? {
        val f = resolveFile(song.videoId) ?: return null
        val parent = f.parentFile ?: return null
        val stem = f.nameWithoutExtension
        val lrc = File(parent, "$stem.lrc").takeIf { it.isFile && it.canRead() }
            ?: parent.listFiles()?.firstOrNull { it.isFile && it.name.equals("$stem.lrc", ignoreCase = true) && it.canRead() }
            ?: return null
        return try {
            if (lrc.length() > 2L * 1024 * 1024) return null
            val text = LocalLyricsStore.decodeBytes(lrc.readBytes()) ?: return null
            LocalLyricsStore.parseToResult(text)
        } catch (_: Throwable) { null }
    }

    fun loadArtworkBytes(artUrl: String): ByteArray? {
        val (vid, title, artist) = LocalTrackMeta.parseArtThumbQuery(artUrl) ?: return null
        val f = resolveFile(vid)
        if (f != null) {
            DesktopMediaProbe.extractEmbeddedArt(f)?.let { return it }
        }
        if (title.isBlank() || artist.isBlank()) return null
        val online = findMatchedOnlineArtUrl(vid, title, artist) ?: return null
        return try {
            val req = Request.Builder().url(online).header("User-Agent", Http.desktopUA).build()
            Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body()?.bytes()?.takeIf { it.isNotEmpty() }
            }
        } catch (_: Throwable) { null }
    }

    private fun findMatchedOnlineArtUrl(vid: String, title: String, artist: String): String? {
        onlineArtUrlCache[vid]?.let { return it.ifEmpty { null } }
        return try {
            val songs = YTM.search("$artist $title", null).items.filterIsInstance<Song>()
                .filter { !it.thumb.isNullOrBlank() && LocalTrackMeta.isTitleArtistMatch(it.title, it.artistText, title, artist) }
            val best = songs.firstOrNull { !it.isVideo } ?: songs.firstOrNull()
            val url = best?.thumb?.let { ImageUrls.sized(it, 544) }.orEmpty()
            if (onlineArtUrlCache.size >= MAX_ONLINE_ART_CACHE) onlineArtUrlCache.clear()
            onlineArtUrlCache[vid] = url
            url.ifEmpty { null }
        } catch (_: Throwable) { null }
    }

    private fun readPaths(key: String): List<String> = try {
        val arr = JSONArray(Prefs.prefStore.getString(key, "[]"))
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
    } catch (_: Throwable) { emptyList() }

    private fun writePaths(key: String, paths: List<String>) {
        val arr = JSONArray().apply { paths.forEach { put(it) } }
        Prefs.prefStore.putString(key, arr.toString())
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
