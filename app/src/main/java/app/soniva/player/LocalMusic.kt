package app.soniva.player

import android.Manifest
import android.annotation.TargetApi
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.soniva.App
import app.soniva.Prefs
import app.soniva.model.Ref
import app.soniva.model.Song
import app.soniva.net.Http
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LrcParser
import app.soniva.net.LyricsResult
import app.soniva.net.YTM
import app.soniva.ui.ImageLoader
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * On-device local audio scanner, SAF picked-file registry, embedded/online artwork resolver,
 * and strict title + artist/composer matcher (API 14 - 37, zero AndroidX).
 */
object LocalMusic {
    const val PREFIX = LocalTrackMeta.PREFIX
    private const val MS_PREFIX = "local:ms:"
    private const val URI_PREFIX = "local:uri:"
    const val ART_SCHEME = LocalTrackMeta.ART_SCHEME
    private const val PREF_PICKED = "local_picked_tracks"

    /** Cache of verified online HTTPS cover URLs by local videoId (reused by Discord Rich Presence & ImageLoader). */
    private val onlineArtUrlCache = ConcurrentHashMap<String, String>()
    /** File paths indexed by local videoId (kept out of Song.extra so untagged tracks have blank artistText). */
    private val filePathCache = ConcurrentHashMap<String, String>()

    fun isLocal(videoId: String): Boolean = LocalTrackMeta.isLocal(videoId)

    fun cachedOnlineArtUrl(videoId: String): String? = onlineArtUrlCache[videoId]?.takeIf { it.isNotEmpty() }

    fun readableFile(videoId: String): File? {
        val cached = filePathCache[videoId]?.takeIf { it.isNotEmpty() }
        if (cached != null) return File(cached).takeIf { it.isFile && it.canRead() }
        if (videoId.startsWith(MS_PREFIX)) {
            val uri = resolveAudioUri(videoId) ?: return null
            try {
                @Suppress("DEPRECATION")
                App.instance.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val p = c.getString(0).orEmpty()
                        if (p.isNotEmpty()) {
                            filePathCache[videoId] = p
                            return File(p).takeIf { it.isFile && it.canRead() }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }
        return null
    }

    /** Normalizes MediaStore / ID3 / filename tags into clean (title, artist, album). Delegates to :core [LocalTrackMeta]. */
    fun parseMetadata(
        rawTitle: String?,
        rawArtist: String?,
        rawAlbum: String?,
        displayName: String?,
    ): LocalTrackMeta.ParsedMeta = LocalTrackMeta.parseMetadata(rawTitle, rawArtist, rawAlbum, displayName)

    /** Strict matcher for local music online lyrics & cover art. Delegates to :core [LocalTrackMeta]. */
    fun isTitleArtistMatch(
        candTitle: String,
        candArtist: String,
        queryTitle: String,
        queryArtist: String,
    ): Boolean = LocalTrackMeta.isTitleArtistMatch(candTitle, candArtist, queryTitle, queryArtist)

    fun buildArtThumbUrl(videoId: String, title: String, artist: String): String =
        LocalTrackMeta.buildArtThumbUrl(videoId, title, artist)

    internal fun parseArtThumbQuery(url: String): Triple<String, String, String>? =
        LocalTrackMeta.parseArtThumbQuery(url)

    fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_AUDIO"
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        return Api23Perm.check(ctx, requiredPermission())
    }

    /** Resolves a local `videoId` (`local:ms:<id>` or `local:uri:<hash>`) to a playable Android `content://` or `file://` Uri. */
    fun resolveAudioUri(videoId: String): Uri? {
        if (!isLocal(videoId)) return null
        if (videoId.startsWith(MS_PREFIX)) {
            val id = videoId.removePrefix(MS_PREFIX).toLongOrNull() ?: return null
            return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        }
        if (videoId.startsWith(URI_PREFIX)) {
            val arr = readPickedJson()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("id") == videoId) {
                    val u = o.optString("uri")
                    if (u.isNotEmpty()) return Uri.parse(u)
                }
            }
        }
        return null
    }

    /** Scans device MediaStore audio (when permission granted) + user-picked SAF audio files. */
    fun scanDeviceSongs(ctx: Context): List<Song> {
        val out = ArrayList<Song>()
        val seenIds = HashSet<String>()
        val seenPaths = HashSet<String>()

        // 1) User-picked SAF files first (always accessible even without broad storage permission)
        for (s in loadPickedSongs()) {
            if (seenIds.add(s.videoId)) out.add(s)
        }

        // 2) Device MediaStore audio library
        if (hasPermission(ctx)) {
            @Suppress("DEPRECATION")
            val proj = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.IS_MUSIC,
                MediaStore.Audio.Media.DATA,
            )
            try {
                ctx.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    null,
                    null,
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    val iId = c.getColumnIndex(MediaStore.Audio.Media._ID)
                    val iTitle = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                    val iArtist = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                    val iAlbum = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                    val iDur = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                    val iName = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val iMusic = c.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                    val iData = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                    while (c.moveToNext()) {
                        if (iId < 0) continue
                        val id = c.getLong(iId)
                        val durMs = if (iDur >= 0) c.getLong(iDur) else 0L
                        val isMusic = if (iMusic >= 0) c.getInt(iMusic) != 0 else true
                        if (durMs in 1L..2_999L) continue
                        if (!isMusic && durMs < 15_000L) continue
                        val path = if (iData >= 0) c.getString(iData).orEmpty() else ""
                        if (path.isNotEmpty() && !seenPaths.add(path)) continue
                        val dispName = if (iName >= 0) c.getString(iName) else path.substringAfterLast('/')
                        val meta = parseMetadata(
                            rawTitle = if (iTitle >= 0) c.getString(iTitle) else null,
                            rawArtist = if (iArtist >= 0) c.getString(iArtist) else null,
                            rawAlbum = if (iAlbum >= 0) c.getString(iAlbum) else null,
                            displayName = dispName,
                        )
                        val vid = "$MS_PREFIX$id"
                        if (!seenIds.add(vid)) continue
                        if (path.isNotEmpty()) filePathCache[vid] = path
                        out.add(
                            Song(
                                videoId = vid,
                                title = meta.title,
                                artists = if (meta.artist.isNotEmpty()) listOf(Ref(meta.artist, null)) else emptyList(),
                                album = if (meta.album.isNotEmpty()) Ref(meta.album, null) else null,
                                durationSec = (durMs / 1000L).toInt().coerceAtLeast(0),
                                thumb = buildArtThumbUrl(vid, meta.title, meta.artist),
                            )
                        )
                    }
                }
            } catch (_: Throwable) { }
        }
        return out
    }

    /** Registers a user-picked audio file URI (persisting SAF read grant on API 19+) and returns the created Song. */
    fun registerPickedUri(ctx: Context, uri: Uri): Song? {
        if (Build.VERSION.SDK_INT >= 19) Api19Saf.takePersistable(ctx, uri)
        var dispName: String? = null
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) dispName = c.getString(0)
            }
        } catch (_: Throwable) { }
        if (dispName.isNullOrBlank()) dispName = uri.lastPathSegment?.substringAfterLast('/')

        var rawTitle: String? = null
        var rawArtist: String? = null
        var rawAlbum: String? = null
        var durMs = 0L
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            rawTitle = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            rawArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }
                ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            rawAlbum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
        } finally {
            try { mmr.release() } catch (_: Throwable) { }
        }

        val meta = parseMetadata(rawTitle, rawArtist, rawAlbum, dispName)
        val vid = "$URI_PREFIX${md5(uri.toString()).take(20)}"
        if (uri.scheme == "file" && !uri.path.isNullOrEmpty()) filePathCache[vid] = uri.path!!
        val song = Song(
            videoId = vid,
            title = meta.title,
            artists = if (meta.artist.isNotEmpty()) listOf(Ref(meta.artist, null)) else emptyList(),
            album = if (meta.album.isNotEmpty()) Ref(meta.album, null) else null,
            durationSec = (durMs / 1000L).toInt().coerceAtLeast(0),
            thumb = buildArtThumbUrl(vid, meta.title, meta.artist),
        )
        val old = readPickedJson()
        val next = JSONArray()
        next.put(
            JSONObject()
                .put("id", vid)
                .put("uri", uri.toString())
                .put("song", song.toJson())
        )
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") != vid) next.put(o)
        }
        App.instance.getSharedPreferences("soniva", Context.MODE_PRIVATE)
            .edit().putString(PREF_PICKED, next.toString()).apply()
        return song
    }

    private fun loadPickedSongs(): List<Song> {
        val arr = readPickedJson()
        val out = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val sj = arr.optJSONObject(i)?.optJSONObject("song") ?: continue
            try { out.add(Song.fromJson(sj)) } catch (_: Throwable) { }
        }
        return out
    }

    private fun readPickedJson(): JSONArray = try {
        val raw = App.instance.getSharedPreferences("soniva", Context.MODE_PRIVATE).getString(PREF_PICKED, "[]") ?: "[]"
        JSONArray(raw)
    } catch (_: Throwable) { JSONArray() }

    /** Loads a sibling `<same_filename>.lrc` next to the local audio file if readable on disk. */
    fun loadSidecarLyrics(song: Song): LyricsResult? {
        val audioFile = readableFile(song.videoId) ?: return null
        return try {
            val parent = audioFile.parentFile ?: return null
            val stem = audioFile.nameWithoutExtension
            if (stem.isEmpty()) return null
            val lrcFile = File(parent, "$stem.lrc").takeIf { it.isFile && it.canRead() }
                ?: parent.listFiles()?.firstOrNull { it.isFile && it.name.equals("$stem.lrc", ignoreCase = true) && it.canRead() }
                ?: return null
            val text = LocalLyricsStore.decodeBytes(lrcFile.readBytes()) ?: return null
            LocalLyricsStore.parseToResult(text)
        } catch (_: Throwable) { null }
    }

    /**
     * Resolves cover art bytes for `ImageLoader`:
     *  1) Embedded picture inside the audio file (ID3 APIC / FLAC PICTURE / MP4 covr)
     *  2) Sibling folder image (`cover.jpg` / `folder.jpg`) if readable
     *  3) Online high-res album artwork ONLY when BOTH title and artist/composer match (`isTitleArtistMatch`)
     */
    fun loadArtworkBytes(ctx: Context, artUrl: String): ByteArray? {
        val (videoId, title, artist) = parseArtThumbQuery(artUrl) ?: return null
        val uri = resolveAudioUri(videoId)

        // 1) Embedded cover art
        if (uri != null) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, uri)
                val pic = mmr.embeddedPicture
                if (pic != null && pic.isNotEmpty()) return pic
            } catch (_: Throwable) {
            } finally {
                try { mmr.release() } catch (_: Throwable) { }
            }
        }

        // 2) Strict online match when both title and composer/artist match
        if (title.isBlank() || artist.isBlank()) return null
        val onlineUrl = findMatchedOnlineArtworkUrl(videoId, title, artist) ?: return null
        return try {
            val req = Request.Builder().url(onlineUrl).header("User-Agent", Http.desktopUA).build()
            Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body()?.bytes()?.takeIf { it.isNotEmpty() }
            }
        } catch (_: Throwable) { null }
    }

    private fun findMatchedOnlineArtworkUrl(videoId: String, title: String, artist: String): String? {
        onlineArtUrlCache[videoId]?.let { return it.ifEmpty { null } }
        val q = "$artist $title"
        return try {
            val songs = YTM.search(q, null).items.filterIsInstance<Song>()
                .filter { !it.thumb.isNullOrBlank() && isTitleArtistMatch(it.title, it.artistText, title, artist) }
            // Prefer official YTM Art Track (!isVideo) for crisp 1:1 square album jacket
            val best = songs.firstOrNull { !it.isVideo } ?: songs.firstOrNull()
            val url = best?.thumb?.let { ImageLoader.sized(it, 544) }.orEmpty()
            onlineArtUrlCache[videoId] = url
            url.ifEmpty { null }
        } catch (_: Throwable) {
            null
        }
    }

    private fun enc(s: String): String = try { URLEncoder.encode(s, "UTF-8") } catch (_: Throwable) { s }
    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Throwable) { s }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return d.joinToString("") { String.format("%02x", it) }
    }
}

@TargetApi(23)
private object Api23Perm {
    fun check(ctx: Context, perm: String): Boolean =
        ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
}

@TargetApi(19)
private object Api19Saf {
    fun takePersistable(ctx: Context, uri: Uri) {
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) { }
    }
}
