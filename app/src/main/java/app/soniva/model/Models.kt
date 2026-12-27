package app.soniva.model

import org.json.JSONArray
import org.json.JSONObject

data class Ref(val name: String, val id: String?)

/** Something the user can tap in a list / carousel. */
sealed class Item {
    abstract val title: String
    abstract val subtitle: String
    abstract val thumb: String?
}

data class Song(
    val videoId: String,
    override val title: String,
    val artists: List<Ref> = emptyList(),
    val album: Ref? = null,
    val durationSec: Int = 0,
    override val thumb: String? = null,
    val explicit: Boolean = false,
    val isVideo: Boolean = false,
    val playlistId: String? = null,
    val params: String? = null,
    val extra: String = "",
    val setVideoId: String? = null,
) : Item() {
    val artistText get() = artists.joinToString("、") { it.name }.ifEmpty { extra }
    override val subtitle: String get() = listOf(artistText, album?.name).filter { !it.isNullOrEmpty() }.joinToString(" • ")

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", videoId); put("t", title); put("d", durationSec); put("th", thumb ?: "")
        put("a", JSONArray().apply { artists.forEach { put(JSONObject().put("n", it.name).put("i", it.id ?: "")) } })
        album?.let { put("al", JSONObject().put("n", it.name).put("i", it.id ?: "")) }
        if (explicit) put("e", true)
        if (isVideo) put("vid", true)
    }

    companion object {
        fun fromJson(o: JSONObject): Song {
            val a = o.optJSONArray("a") ?: JSONArray()
            val artists = (0 until a.length()).map { val x = a.getJSONObject(it); Ref(x.optString("n"), x.optString("i").ifEmpty { null }) }
            val al = o.optJSONObject("al")?.let { Ref(it.optString("n"), it.optString("i").ifEmpty { null }) }
            return Song(o.getString("v"), o.optString("t"), artists, al, o.optInt("d"), o.optString("th").ifEmpty { null }, o.optBoolean("e"), o.optBoolean("vid"))
        }
    }
}

/**
 * Distinguishes track origin for Now Playing & list badges (unit-tested on JVM):
 * - YTM: Distributed / indexed for YouTube Music (Art Track `MUSIC_VIDEO_TYPE_ATV`, `isVideo == false`)
 * - YT: Video uploaded to regular YouTube and played via YouTube Music (`isVideo == true`)
 * - SOUNDCLOUD: SoundCloud track (`sc:...`)
 * - LOCAL: On-device local audio file (`local:...`)
 */
object TrackSource {
    enum class Kind { YTM, YT, SOUNDCLOUD, LOCAL }

    fun classify(song: Song): Kind = when {
        song.videoId.startsWith("local:") -> Kind.LOCAL
        song.videoId.startsWith("sc:") -> Kind.SOUNDCLOUD
        song.isVideo -> Kind.YT
        else -> Kind.YTM
    }

    fun playerChipLabel(song: Song): String = when (classify(song)) {
        Kind.LOCAL -> "ローカル"
        Kind.SOUNDCLOUD -> "SoundCloud"
        Kind.YT -> "YT"
        Kind.YTM -> "YTM"
    }

    fun listChipLabel(song: Song, compactMono: Boolean = false): String = when (classify(song)) {
        Kind.LOCAL -> if (compactMono) "LOCAL" else "ローカル"
        Kind.SOUNDCLOUD -> "SC"
        Kind.YT -> "YT"
        Kind.YTM -> "YTM"
    }

    /**
     * Determines whether a track's source badge should be shown:
     * respects the master toggle [showChip], and even in single-service YTM mode still highlights `YT` (YouTube-only upload) & `ローカル`.
     */
    fun shouldShowChip(
        song: Song,
        showChip: Boolean = app.soniva.Prefs.showSourceChip,
        serviceMode: Int = app.soniva.Prefs.serviceMode,
        singleService: Int = app.soniva.Prefs.singleService,
    ): Boolean {
        if (!showChip) return false
        if (serviceMode != app.soniva.ServicePolicy.MODE_SINGLE) return true
        return when (classify(song)) {
            Kind.YT, Kind.LOCAL -> true
            Kind.SOUNDCLOUD -> singleService != app.soniva.ServicePolicy.SVC_SC
            Kind.YTM -> singleService != app.soniva.ServicePolicy.SVC_YTM
        }
    }
}

data class Album(val browseId: String, override val title: String, override val subtitle: String, override val thumb: String?, val playlistId: String? = null, val year: String? = null) : Item()
data class Playlist(val browseId: String, override val title: String, override val subtitle: String, override val thumb: String?, val watchPlaylistId: String? = null, val isMix: Boolean = false) : Item()
data class Artist(val browseId: String, override val title: String, override val subtitle: String, override val thumb: String?) : Item()
/** Moods & genres tile / category button */
data class Category(override val title: String, val browseId: String, val params: String?, val color: Int) : Item() {
    override val subtitle = ""
    override val thumb: String? = null
}

data class Endpoint(val browseId: String, val params: String? = null)

data class Shelf(
    val title: String,
    val items: List<Item>,
    val strapline: String? = null,
    val more: Endpoint? = null,
    val thumb: String? = null,
    val listStyle: Boolean = false,
) {
    val isSongList get() = items.isNotEmpty() && items.count { it is Song } > items.size / 2
}

data class Chip(val title: String, val params: String?, val browseId: String = "FEmusic_home")

data class HomePage(val chips: List<Chip>, val shelves: List<Shelf>, val continuation: String?)

data class BrowsePage(
    val title: String,
    val subtitle: String = "",
    val secondSubtitle: String = "",
    val description: String = "",
    val thumb: String? = null,
    val bannerThumb: String? = null,
    val songs: List<Song> = emptyList(),
    val shelves: List<Shelf> = emptyList(),
    val continuation: String? = null,
    val playlistId: String? = null,
    val radioPlaylistId: String? = null,
    val shufflePlaylistId: String? = null,
    val topSongsMore: Endpoint? = null,
    val isArtist: Boolean = false,
    val isAlbum: Boolean = false,
    val artistRef: Ref? = null,
)

data class SearchResult(val shelves: List<Shelf>, val items: List<Item>, val continuation: String?)

data class WatchQueue(val songs: List<Song>, val continuation: String?, val lyricsId: String?, val relatedId: String?, val playlistId: String?)

data class Stream(
    val url: String,
    val itag: Int,
    val mime: String,
    val contentLength: Long,
    val initEnd: Long,
    val indexStart: Long,
    val indexEnd: Long,
    val durationMs: Long,
    val loudnessDb: Double,
    val client: String,
    val expiresAt: Long,
    val userAgent: String = "Mozilla/5.0",
    val playbackUrl: String? = null,
    val watchtimeUrl: String? = null,
)

data class Account(val name: String, val handle: String, val photo: String?)
