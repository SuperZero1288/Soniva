package app.soniva.player

import app.soniva.SonivaRuntime
import app.soniva.model.Song
import app.soniva.net.LrcParser
import app.soniva.net.LyricsResult
import java.net.URLDecoder
import java.net.URLEncoder

/** Platform-neutral local audio metadata parsing, strict title+artist matcher, and localart:// URL helpers. */
object LocalTrackMeta {
    const val PREFIX = "local:"
    const val ART_SCHEME = "localart://"

    val AUDIO_EXT_RE = Regex("\\.(?:mp3|flac|m4a|aac|wav|ogg|oga|opus|wma|alac|aiff?)$", RegexOption.IGNORE_CASE)
    private val LEADING_TRACK_NO_RE = Regex("^\\s*\\d{1,3}(?:\\s*[-._)]\\s+|\\s+)(?=\\S)")
    private val ARTIST_SPLIT_RE = Regex("\\s*(?:,|&|/|×|\\bx\\b|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bwith\\b|\\bcv\\.?\\b|、)\\s*", RegexOption.IGNORE_CASE)
    private val UNKNOWN_TOKENS = setOf("<unknown>", "unknown", "unknown artist", "unknown album", "不明", "不明なアーティスト", "不明なアルバム")

    data class ParsedMeta(val title: String, val artist: String, val album: String)

    fun isLocal(videoId: String): Boolean = videoId.startsWith(PREFIX)

    fun cachedOnlineArtUrl(videoId: String): String? = SonivaRuntime.platform.localCachedOnlineArtUrl(videoId)

    fun loadSidecarLyrics(song: Song): LyricsResult? = SonivaRuntime.platform.localSidecarLyrics(song)

    /** Normalizes ID3 / MediaStore / filename tags into clean (title, artist, album). Pure JVM-testable. */
    fun parseMetadata(
        rawTitle: String?,
        rawArtist: String?,
        rawAlbum: String?,
        displayName: String?,
    ): ParsedMeta {
        fun cleanTag(s: String?): String {
            val t = s?.trim().orEmpty()
            return if (t.isEmpty() || t.lowercase() in UNKNOWN_TOKENS) "" else t
        }
        val fileStem = displayName?.trim().orEmpty().replace(AUDIO_EXT_RE, "").trim()
        var title = cleanTag(rawTitle).replace(AUDIO_EXT_RE, "").trim()
        if (title.isEmpty()) title = fileStem
        var artist = cleanTag(rawArtist)
        val album = cleanTag(rawAlbum)

        if (artist.isEmpty()) {
            val candidate = if (fileStem.contains(" - ") || fileStem.contains(" – ") || fileStem.contains(" — ")) fileStem else title
            val stripped = candidate.replace(LEADING_TRACK_NO_RE, "").trim().ifEmpty { candidate }
            val sep = listOf(" - ", " – ", " — ").firstOrNull { stripped.contains(it) }
            if (sep != null) {
                val left = stripped.substringBefore(sep).trim()
                val right = stripped.substringAfter(sep).trim()
                if (left.isNotEmpty() && right.isNotEmpty()) {
                    artist = left
                    title = right
                }
            } else if (title == fileStem) {
                if (stripped.length >= 2) title = stripped
            }
        }
        if (title.isEmpty()) title = "不明な曲"
        return ParsedMeta(title = title, artist = artist, album = album)
    }

    /** Strict matcher for local music online lyrics & cover art: true ONLY when BOTH title AND artist match. */
    fun isTitleArtistMatch(
        candTitle: String,
        candArtist: String,
        queryTitle: String,
        queryArtist: String,
    ): Boolean {
        val qt = LrcParser.cleanTitle(queryTitle)
        val qa = LrcParser.cleanArtist(queryArtist)
        val ct = LrcParser.cleanTitle(candTitle)
        val ca = LrcParser.cleanArtist(candArtist)
        if (qt.isEmpty() || qa.isEmpty() || ct.isEmpty() || ca.isEmpty()) return false
        if (qa.lowercase() in UNKNOWN_TOKENS || ca.lowercase() in UNKNOWN_TOKENS) return false

        val titleOk = LrcParser.fuzzyMatch(ct, qt) || LrcParser.fuzzyMatch(candTitle.trim(), queryTitle.trim())
        if (!titleOk) return false

        if (LrcParser.fuzzyMatch(ca, qa) || LrcParser.fuzzyMatch(candArtist.trim(), queryArtist.trim())) return true
        val candTokens = candArtist.split(ARTIST_SPLIT_RE).map { LrcParser.cleanArtist(it) }.filter { it.isNotEmpty() }
        val queryTokens = queryArtist.split(ARTIST_SPLIT_RE).map { LrcParser.cleanArtist(it) }.filter { it.isNotEmpty() }
        return candTokens.any { c -> queryTokens.any { q -> LrcParser.fuzzyMatch(c, q) } }
    }

    fun buildArtThumbUrl(videoId: String, title: String, artist: String): String =
        "${ART_SCHEME}track?v=${enc(videoId)}&t=${enc(title)}&a=${enc(artist)}"

    fun parseArtThumbQuery(url: String): Triple<String, String, String>? {
        if (!url.startsWith(ART_SCHEME)) return null
        val q = url.substringAfter('?', "")
        if (q.isEmpty()) return null
        var vid = ""
        var title = ""
        var artist = ""
        for (part in q.split('&')) {
            val k = part.substringBefore('=')
            val v = dec(part.substringAfter('=', ""))
            when (k) {
                "v" -> vid = v
                "t" -> title = v
                "a" -> artist = v
            }
        }
        return if (vid.isNotEmpty()) Triple(vid, title, artist) else null
    }

    private fun enc(s: String): String = try { URLEncoder.encode(s, "UTF-8") } catch (_: Throwable) { s }
    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Throwable) { s }
}
