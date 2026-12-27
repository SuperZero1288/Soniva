package app.soniva.desktop

import app.soniva.Prefs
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

/**
 * Desktop local audio library manager:
 *  - Watches user-added folders + individually opened audio files (persisted in PrefStore)
 *  - Probes ID3/FLAC/MP4 tags via [DesktopMediaProbe] and resolves sidecar `.lrc` lyrics
 *  - Resolves `localart://` artwork (embedded -> folder image -> strict title+artist YTM match)
 */
object DesktopLocalLibrary {
    private const val KEY_DIRS = "desktop_local_dirs"
    private const val KEY_FILES = "desktop_local_files"

    private val fileById = ConcurrentHashMap<String, File>()
    private val onlineArtUrlCache = ConcurrentHashMap<String, String>()
    private val songCache = ConcurrentHashMap<String, Song>()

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
        val p = dir.canonicalPath
        val next = readPaths(KEY_DIRS).filterNot { it == p }
        writePaths(KEY_DIRS, next)
    }

    fun registerFile(file: File, persist: Boolean = true): Song {
        val abs = file.canonicalFile
        val id = "${LocalTrackMeta.PREFIX}file:${md5(abs.path).take(20)}"
        fileById[id] = abs
        if (persist) {
            val cur = readPaths(KEY_FILES).toMutableList()
            if (abs.path !in cur) {
                cur.add(0, abs.path)
                writePaths(KEY_FILES, cur.take(200))
            }
        }
        return songCache.computeIfAbsent(id) {
            val meta = DesktopMediaProbe.probeMetadata(abs)
            Song(
                videoId = id,
                title = meta.title,
                artists = if (meta.artist.isNotEmpty()) listOf(Ref(meta.artist, null)) else emptyList(),
                album = if (meta.album.isNotEmpty()) Ref(meta.album, null) else null,
                durationSec = meta.durationSec,
                thumb = LocalTrackMeta.buildArtThumbUrl(id, meta.title, meta.artist),
            )
        }
    }

    fun scanAll(): List<Song> {
        val out = ArrayList<Song>()
        val seen = HashSet<String>()
        for (p in readPaths(KEY_FILES)) {
            val f = File(p)
            if (f.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(f.name)) {
                val s = registerFile(f, persist = false)
                if (seen.add(s.videoId)) out.add(s)
            }
        }
        for (dir in watchedDirectories()) {
            dir.walkTopDown()
                .filter { it.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(it.name) }
                .sortedBy { it.name.lowercase() }
                .take(1000)
                .forEach { f ->
                    val s = registerFile(f, persist = false)
                    if (seen.add(s.videoId)) out.add(s)
                }
        }
        return out
    }

    fun scanDirectory(dir: File): List<Song> {
        if (!dir.isDirectory) return emptyList()
        addDirectory(dir)
        return dir.walkTopDown()
            .filter { it.isFile && LocalTrackMeta.AUDIO_EXT_RE.containsMatchIn(it.name) }
            .sortedBy { it.name.lowercase() }
            .take(1000)
            .map { registerFile(it, persist = false) }
            .toList()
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
