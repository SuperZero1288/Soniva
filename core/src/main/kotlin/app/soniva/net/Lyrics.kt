package app.soniva.net

import app.soniva.SonivaRuntime
import app.soniva.model.Song
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs

enum class LyricsSource(val isSyncedSource: Boolean, val sourceName: String) {
    LOCAL_LRC_SYNCED(true, "ローカル LRC"),
    LOCAL_LRC_PLAIN(false, "ローカル歌詞"),
    YTM_SYNCED(true, "YouTube Music"),
    SIMPMUSIC_SYNCED(true, "SimpMusic"),
    LRCLIB_SYNCED(true, "LRCLIB"),
    LYRICSPLUS_SYNCED(true, "LyricsPlus"),
    KUGOU_SYNCED(true, "KuGou"),
    NETEASE_SYNCED(true, "NetEase"),
    SUBEKASHI_PLAIN(false, "全て歌詞の所為です。"),
    YTM_PLAIN(false, "YouTube Music"),
    VOCADB_PLAIN(false, "VocaDB"),
    UTAITEDB_PLAIN(false, "UtaiteDB"),
    TOUHOUDB_PLAIN(false, "TouhouDB"),
    LRCLIB_PLAIN(false, "LRCLIB"),
    SIMPMUSIC_PLAIN(false, "SimpMusic"),
    SC_DESC_PLAIN(false, "SoundCloud 概要欄"),
    YT_DESC_PLAIN(false, "YouTube 概要欄"),
}

data class LyricWord(val text: String, val startMs: Long, val endMs: Long)

data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
)

data class LyricsResult(
    val source: LyricsSource,
    val lines: List<LyricLine>,
    val plainText: String,
    val footer: String = "",
    val subeanaStyle: Boolean = false,
) {
    val isSynced: Boolean get() = lines.isNotEmpty()
    val formatLabel: String get() = "${if (isSynced) "同期" else "非同期"} ・ ${source.sourceName}"

    companion object {
        const val NOTICE_DESC = "曲により表示形式や同期の有無が異なる場合があります。"
    }
}

/** Pure-Kotlin LRC / caption parser, SoundCloud/VocaDB/Subekashi helpers, and timing matcher (unit-tested on JVM). */
object LrcParser {
    private val TAG_RE = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val INLINE_TAG_RE = Regex("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>")
    private val OFFSET_RE = Regex("\\[offset:\\s*([+-]?\\d+)\\s*]", RegexOption.IGNORE_CASE)
    private val LEADING_TAG_RE = Regex(
        "^\\s*(?:【[^】]{1,36}】|\\[(?:(?:sdvx|sound\\s*voltex|chunithm|maimai|ongeki|arcaea|phigros|bemani|iidx|beatmania|ddr|pop'?n|jubeat|wacca|cytus|deemo|muse\\s*dash|rotaeno|lanota|bms|bof|g2r|taiko|osu!?|twc|kac|mv|pv|bga|full|short|long|official|original|game\\s*size|hd|4k|東方|音ゲー|公式|歌詞|プロセカ|オンゲキ|チュウニズム|太鼓)[^\\]]{0,28})\\])\\s*",
        RegexOption.IGNORE_CASE
    )
    private val NOISE_SUFFIX_RE = Regex(
        "\\s*[(\\[【（](?:official\\s*(?:music\\s*)?(?:video|audio|mv|lyric(?:s)?)?|mv|pv|bga|lyrics?|audio|full\\s*(?:ver(?:sion)?\\.?)?|short\\s*(?:ver(?:sion)?\\.?)?|long\\s*(?:ver(?:sion)?\\.?)?|game\\s*(?:size|ver(?:sion)?\\.?)|tv\\s*(?:size|ver\\.?)|extended(?:\\s*(?:mix|ver(?:sion)?\\.?))?|original(?:\\s*(?:mix|ver(?:sion)?\\.?))?|album\\s*ver(?:sion)?\\.?|(?:arcaea|sdvx|chunithm|maimai|ongeki|bemani|game|radio)\\s*edit|hd|4k|remastered(?:\\s*\\d{4})?|prod\\.?[^)\\]】）]*|free\\s*(?:dl|download)[^)\\]】）]*|out\\s*now|feat\\.?[^)\\]】）]*|ft\\.?[^)\\]】）]*|cv\\.?[^)\\]】）]*|with\\s+[^)\\]】）]*|from\\s+[^)\\]】）]*|(?:twc|kac|bof|g2r)\\s*\\d{0,4}[^)\\]】）]*|chunithm[^)\\]】）]*|maimai[^)\\]】）]*|arcaea[^)\\]】）]*|sdvx[^)\\]】）]*|sound\\s*voltex[^)\\]】）]*|bemani[^)\\]】）]*|オンゲキ[^)\\]】）]*|チュウニズム[^)\\]】）]*|プロセカ[^)\\]】）]*|太鼓の達人[^)\\]】）]*|音ゲー[^)\\]】）]*|ゲームサイズ|フル(?:バージョン|ver\\.?)?|ロング(?:バージョン|ver\\.?)?|原曲|公式|歌詞(?:付き|あり)?|字幕付き)[)\\]】）]\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_INLINE_RE = Regex("\\s+(?:feat\\.?|ft\\.?|prod\\.?)\\s+.*$", RegexOption.IGNORE_CASE)
    private val SUBTITLE_SUFFIX_RE = Regex("\\s*(?:[〜～~][^〜～~]{2,48}[〜～~]|-[^-]{2,40}-)\\s*$")
    private val XML_TEXT_RE = Regex("<text\\s+[^>]*start=\"([\\d.]+)\"(?:[^>]*dur=\"([\\d.]+)\")?[^>]*>(.*?)</text>", setOf(RegexOption.DOT_MATCHES_ALL))
    private val CAPTION_ARTIFACT_RE = Regex(
        "(?:[\\[［【（(]\\s*(?:音楽|歌声|歌|歌唱|拍手|歓声|笑い|笑|効果音|雑音|無音|間奏|演奏|音声|セリフ|コーラス|前奏|後奏|music|singing|song|vocals?|applause|cheering|laughter|laughing|instrumental|sound(?:\\s+effects?)?|noise|silence|foreign|inaudible|__+)[^\\]］】）)]*[\\]］】）)])",
        RegexOption.IGNORE_CASE
    )
    private val PURE_BRACKET_CUE_RE = Regex("^[\\[［【][^\\]］】]{1,24}[\\]］】]$")

    data class CaptionParseResult(val lines: List<LyricLine>, val artifactCount: Int)
    private val DESC_LYRICS_HEADER_RE = Regex(
        "^(?:[\\s\\-*_=~━─═▼▽■□◆◇●○★☆♪♫【\\[「『]*)(?:lyrics?|歌詞|かし|セリフ|替え歌)(?:[\\s\\-*_=~━─═▼▽■□◆◇●○★☆♪♫】\\]」』:：]*)$",
        RegexOption.IGNORE_CASE
    )
    private val DESC_FOOTER_LINE_RE = Regex(
        "^(?:https?://|#|@|[-_=━─═]{4,}|\\d{1,2}:\\d{2}\\s+\\S|twitter\\b|x\\s*[:：]|instagram\\b|tiktok\\b|youtube\\b|spotify\\b|apple\\s*music|follow\\b|subscribe\\b|download\\b|streaming\\b|free\\s*dl|stream\\b|prod(?:uced)?\\.?\\s*by|mix(?:ed)?\\s*[:：]|master(?:ed|ing)?\\s*[:：]|credit(?:s)?\\s*[:：]|vocal\\s*[:：]|illust(?:ration)?\\s*[:：]|movie\\s*[:：]|bpm\\s*[:：]|曲[:：]|作詞|作曲|編曲|動画|イラスト|連絡先|配信|購入|収録|使用素材|原曲|provided\\s+to\\s+youtube\\s+by|auto-generated\\s+by\\s+youtube)",
        RegexOption.IGNORE_CASE
    )
    private val CHAPTER_LINE_RE = Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?\\s+.+")

    private fun parseTagMs(minStr: String, secStr: String, fracRaw: String, offsetMs: Long): Long? {
        val min = minStr.toLongOrNull() ?: return null
        val sec = secStr.toLongOrNull() ?: return null
        val fracMs = when (fracRaw.length) {
            0 -> 0L
            1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
            2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
            else -> fracRaw.take(3).toLongOrNull() ?: 0L
        }
        return (min * 60_000L + sec * 1_000L + fracMs - offsetMs).coerceAtLeast(0L)
    }

    /** Parses inline `<mm:ss.xx>` word/syllable tags from Enhanced LRC / RichSync lines. */
    private fun parseInlineWords(bodyWithoutLineTags: String, lineStartMs: Long, offsetMs: Long): List<LyricWord> {
        val tags = INLINE_TAG_RE.findAll(bodyWithoutLineTags).toList()
        if (tags.isEmpty()) return emptyList()
        val raw = ArrayList<Triple<String, Long, Long>>(tags.size + 1)
        val firstRange = tags[0].range
        if (firstRange.first > 0) {
            val lead = bodyWithoutLineTags.substring(0, firstRange.first)
            if (lead.isNotBlank()) {
                val firstTagTs = parseTagMs(tags[0].groupValues[1], tags[0].groupValues[2], tags[0].groupValues[3], offsetMs) ?: lineStartMs
                raw.add(Triple(lead, lineStartMs, maxOf(lineStartMs + 80L, firstTagTs)))
            }
        }
        for (i in tags.indices) {
            val m = tags[i]
            val ts = parseTagMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], offsetMs) ?: continue
            val segStart = m.range.last + 1
            val segEnd = if (i + 1 < tags.size) tags[i + 1].range.first else bodyWithoutLineTags.length
            if (segStart >= segEnd) continue
            val seg = bodyWithoutLineTags.substring(segStart, segEnd)
            if (seg.isEmpty()) continue
            val nextTs = if (i + 1 < tags.size) {
                parseTagMs(tags[i + 1].groupValues[1], tags[i + 1].groupValues[2], tags[i + 1].groupValues[3], offsetMs) ?: (ts + 260L)
            } else {
                ts + 340L
            }
            raw.add(Triple(seg, ts, maxOf(ts + 80L, nextTs)))
        }
        return coalesceSyllables(raw)
    }

    private fun isCjkChar(c: Char): Boolean {
        val code = c.code
        return (code in 0x3040..0x30FF) || (code in 0x3400..0x9FFF) || (code in 0xF900..0xFAFF)
    }

    private fun isKanji(c: Char): Boolean = c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF
    private fun isHiragana(c: Char): Boolean = c.code in 0x3040..0x309F
    private fun isKatakana(c: Char): Boolean = c.code in 0x30A0..0x30FF

    /**
     * Coalesces fine sub-word syllables (e.g. `"occ"` + `"u"` + `"pied "` from Apple/KPOE `syllabus`, or 1-char CJK particles)
     * into natural singing word units while preserving exact start..end timing and whitespace.
     */
    fun coalesceSyllables(raw: List<Triple<String, Long, Long>>): List<LyricWord> {
        if (raw.isEmpty()) return emptyList()
        val merged = ArrayList<LyricWord>(raw.size)
        var accText = StringBuilder()
        var accStart = -1L
        var accEnd = -1L

        fun flush() {
            if (accText.isNotEmpty() && accText.any { !it.isWhitespace() }) {
                merged.add(LyricWord(accText.toString(), accStart, maxOf(accStart + 80L, accEnd)))
            }
            accText = StringBuilder()
            accStart = -1L
            accEnd = -1L
        }

        for ((txt, s, e) in raw) {
            if (txt.isEmpty()) continue
            if (txt.all { it.isWhitespace() }) {
                if (accText.isNotEmpty()) {
                    accText.append(' ')
                    accEnd = maxOf(accEnd, e)
                    flush()
                }
                continue
            }
            val leadWs = txt.first().isWhitespace()
            if (leadWs) {
                if (accText.isNotEmpty()) {
                    accText.append(' ')
                    flush()
                } else if (merged.isNotEmpty() && !merged.last().text.endsWith(" ")) {
                    val prev = merged.last()
                    merged[merged.lastIndex] = prev.copy(text = "${prev.text} ")
                }
            }
            val clean = if (leadWs) txt.trimStart() else txt
            if (accText.isEmpty()) {
                accStart = s
                accEnd = maxOf(s + 80L, e)
                accText.append(clean)
            } else {
                val curHasCjk = accText.any { isCjkChar(it) }
                val nextHasCjk = clean.any { isCjkChar(it) }
                // For CJK without spaces: keep natural 2-4 char phrase units; for Latin without trailing space: join sub-word syllables!
                val shouldSplitBefore = when {
                    curHasCjk && nextHasCjk -> {
                        val curLen = accText.count { !it.isWhitespace() }
                        curLen >= 3 || (curLen >= 2 && !(clean.length == 1 && isHiragana(clean[0])))
                    }
                    curHasCjk != nextHasCjk -> true
                    else -> false
                }
                if (shouldSplitBefore) {
                    flush()
                    accStart = s
                    accEnd = maxOf(s + 80L, e)
                    accText.append(clean)
                } else {
                    accText.append(clean)
                    accEnd = maxOf(accEnd, e)
                }
            }
            if (accText.isNotEmpty() && accText.last().isWhitespace()) {
                flush()
            }
        }
        flush()
        return merged
    }

    /** Tokenizes a plain primary lyric line into natural singing words (Latin/Korean spaces or Japanese bunsetsu phrases). */
    fun tokenizeNaturalWords(primaryLine: String): List<String> {
        val trimmed = primaryLine.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var i = 0
        val n = trimmed.length
        while (i < n) {
            while (i < n && trimmed[i].isWhitespace()) i++
            if (i >= n) break
            // Non-CJK run (Latin / Korean / numbers): consume up to next whitespace (or CJK boundary) + trailing single space
            if (!isCjkChar(trimmed[i])) {
                val start = i
                while (i < n && !trimmed[i].isWhitespace() && !isCjkChar(trimmed[i])) i++
                val hasSpace = i < n && trimmed[i].isWhitespace()
                while (i < n && trimmed[i].isWhitespace()) i++
                out.add(trimmed.substring(start, start + (if (hasSpace) (i - start).coerceAtLeast(1) else (i - start))).let {
                    val core = trimmed.substring(start, if (hasSpace) trimmed.indexOfFirstFrom(start) { c -> c.isWhitespace() } else i)
                    if (hasSpace && i < n) "$core " else core
                })
                continue
            }
            // Japanese / CJK bunsetsu grouping (Kanji + okurigana/particle, Katakana word, or 2-3 Hiragana phrase)
            val start = i
            val c0 = trimmed[i]
            when {
                isKanji(c0) -> {
                    while (i < n && isKanji(trimmed[i]) && i - start < 3) i++
                    var hiraCount = 0
                    while (i < n && isHiragana(trimmed[i]) && hiraCount < 2 && i - start < 4) { i++; hiraCount++ }
                }
                isKatakana(c0) -> {
                    while (i < n && (isKatakana(trimmed[i]) || trimmed[i] == 'ー') && i - start < 6) i++
                    if (i < n && isHiragana(trimmed[i]) && i - start <= 4) i++
                }
                else -> {
                    while (i < n && isHiragana(trimmed[i]) && i - start < 3) i++
                    if (i == start) i++
                }
            }
            // Attach trailing punctuation (、。！？!?,.)
            while (i < n && "、。，．！？!?,.…・〜～」』）)".indexOf(trimmed[i]) >= 0) i++
            val hasSpace = i < n && trimmed[i].isWhitespace()
            while (i < n && trimmed[i].isWhitespace()) i++
            val chunk = trimmed.substring(start, if (hasSpace) trimmed.indexOfFirstFrom(start) { c -> c.isWhitespace() } else i)
            out.add(if (hasSpace && i < n) "$chunk " else chunk)
        }
        return out
    }

    private inline fun String.indexOfFirstFrom(startIdx: Int, predicate: (Char) -> Boolean): Int {
        for (k in startIdx until length) if (predicate(this[k])) return k
        return length
    }

    /** Returns word-level timing for [line], preferring true source word timestamps and synthesizing musical phrase timing otherwise. */
    fun resolveWords(line: LyricLine): List<LyricWord> {
        if (line.words.isNotEmpty()) return line.words
        val primary = line.text.substringBefore('\n').trim()
        if (primary.isEmpty()) return emptyList()
        val tokens = tokenizeNaturalWords(primary)
        if (tokens.isEmpty()) return emptyList()
        val rawSpan = (line.endMs - line.startMs).coerceAtLeast(320L)
        val totalChars = tokens.sumOf { tok -> tok.count { !it.isWhitespace() }.coerceAtLeast(1) }
        // Cap singing sweep so short lines followed by long instrumental gaps sing at natural tempo rather than dragging across the pause
        val naturalCapMs = (totalChars * 240L + tokens.size * 95L).coerceIn(850L, 5400L)
        val singSpan = minOf((rawSpan - 120L).coerceAtLeast(280L), naturalCapMs)
        val weights = FloatArray(tokens.size) { idx ->
            val t = tokens[idx].trim()
            val base = t.length.coerceAtLeast(1).toFloat()
            val punctBonus = if (t.endsWith("、") || t.endsWith(",") || t.endsWith("。") || t.endsWith("!") || t.endsWith("?")) 0.75f else 0f
            base + 0.45f + punctBonus
        }
        val wSum = weights.sum().coerceAtLeast(1f)
        val out = ArrayList<LyricWord>(tokens.size)
        var cursor = line.startMs
        for (idx in tokens.indices) {
            val dur = if (idx == tokens.lastIndex) {
                (line.startMs + singSpan - cursor).coerceAtLeast(110L)
            } else {
                ((singSpan * (weights[idx] / wSum)).toLong()).coerceAtLeast(110L)
            }
            val end = cursor + dur
            out.add(LyricWord(tokens[idx], cursor, end))
            cursor = end
        }
        return out
    }

    /**
     * Evaluates smooth 60fps word emphasis at [posMs] (unit-tested on JVM):
     * - [sung] (0..1): 0 = unreached (sharp muted white), 1 = reached/already sung (bright white).
     * - [pop]  (0..1): inline scale-up + outer white bloom peak while actively sung, with smooth 170ms overlap tail.
     */
    data class WordEmphasis(val sung: Float, val pop: Float)

    fun evaluateWordEmphasis(posMs: Long, startMs: Long, endMs: Long): WordEmphasis {
        val dur = (endMs - startMs).coerceAtLeast(110L)
        val leadMs = 55L
        val tailMs = 175L
        if (posMs <= startMs - leadMs) return WordEmphasis(0f, 0f)
        val sungWindow = minOf((dur * 0.68f).toLong().coerceAtLeast(90L), 260L) + leadMs
        val uSung = ((posMs - (startMs - leadMs)).toFloat() / sungWindow.toFloat()).coerceIn(0f, 1f)
        val sung = uSung * uSung * (3f - 2f * uSung)
        if (posMs >= endMs + tailMs) return WordEmphasis(1f, 0f)
        val attackSpan = minOf((dur * 0.40f).toLong().coerceAtLeast(75L), 155L) + leadMs
        val pop = if (posMs < startMs - leadMs + attackSpan) {
            val a = ((posMs - (startMs - leadMs)).toFloat() / attackSpan.toFloat()).coerceIn(0f, 1f)
            a * a * (3f - 2f * a)
        } else if (posMs <= endMs) {
            1f
        } else {
            val d = (1f - (posMs - endMs).toFloat() / tailMs.toFloat()).coerceIn(0f, 1f)
            d * d * (3f - 2f * d)
        }
        return WordEmphasis(sung, pop)
    }

    fun parse(raw: String): List<LyricLine> {
        if (raw.isBlank()) return emptyList()
        var offsetMs = 0L
        OFFSET_RE.find(raw)?.groupValues?.get(1)?.toLongOrNull()?.let { offsetMs = it }
        data class RawEntry(val ts: Long, val text: String, val words: List<LyricWord>)
        val entries = ArrayList<RawEntry>()
        for (line in raw.lineSequence()) {
            val matches = TAG_RE.findAll(line).toList()
            if (matches.isEmpty()) continue
            val withoutLineTags = line.replace(TAG_RE, "")
            val hasInline = INLINE_TAG_RE.containsMatchIn(withoutLineTags)
            val text = if (hasInline) {
                // Strip inline <mm:ss.xx> tags without injecting extra spaces inside words
                withoutLineTags.replace(INLINE_TAG_RE, "").replace(Regex("\\s{2,}"), " ").trim()
            } else {
                withoutLineTags.replace(Regex("\\s{2,}"), " ").trim()
            }
            if (text.isEmpty()) continue
            for (m in matches) {
                val ts = parseTagMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], offsetMs) ?: continue
                val inlineWords = if (hasInline && matches.size == 1) parseInlineWords(withoutLineTags, ts, offsetMs) else emptyList()
                entries.add(RawEntry(ts, text, inlineWords))
            }
        }
        if (entries.isEmpty()) return emptyList()
        entries.sortBy { it.ts }
        // Merge entries sharing the exact same timestamp (common for dual-language / Romaji LRC)
        val merged = ArrayList<RawEntry>(entries.size)
        for (e in entries) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.ts == e.ts) {
                val existingLines = prev.text.split("\n")
                if (existingLines.none { it.equals(e.text, ignoreCase = true) }) {
                    val keepWords = if (prev.words.isNotEmpty()) prev.words else e.words
                    merged[merged.lastIndex] = RawEntry(e.ts, "${prev.text}\n${e.text}", keepWords)
                }
            } else {
                merged.add(e)
            }
        }
        return merged.mapIndexed { i, entry ->
            val nextStart = merged.getOrNull(i + 1)?.ts ?: (entry.ts + 5_000L)
            val lineEnd = maxOf(entry.ts + 300L, nextStart)
            val boundedWords = if (entry.words.isNotEmpty()) {
                entry.words.mapIndexed { wi, w ->
                    if (wi == entry.words.lastIndex) w.copy(endMs = minOf(maxOf(w.startMs + 100L, w.endMs), lineEnd))
                    else w
                }
            } else emptyList()
            LyricLine(entry.ts, lineEnd, entry.text, boundedWords)
        }
    }

    /** Counts auto-caption / non-lyric cue artifacts like [音楽], [歌声], [拍手], [Music], or standalone ♪ lines. */
    fun countCaptionArtifacts(rawTexts: Iterable<String>): Int {
        var count = 0
        for (raw in rawTexts) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            val hits = CAPTION_ARTIFACT_RE.findAll(t).count()
            if (hits > 0) {
                count += hits
            } else if (PURE_BRACKET_CUE_RE.matches(t) || t.all { it == '♪' || it == '♫' || it == ' ' }) {
                count++
            }
        }
        return count
    }

    /** Prefers a stable unsynced source when YouTube captions contain 2+ unparsed cue artifacts ([音楽], [歌声], etc.). */
    fun chooseYoutubeCaptionsOrStable(
        ytCaptions: LyricsResult?,
        captionArtifactCount: Int,
        stablePlain: LyricsResult?,
    ): LyricsResult? {
        if (ytCaptions == null) return stablePlain
        if (captionArtifactCount >= 2 && stablePlain != null) return stablePlain
        return ytCaptions
    }

    /** Parses YouTube TimedText XML captions while counting [音楽]/[歌声] cue artifacts before filtering. */
    fun parseXmlCaptionsWithQuality(xml: String): CaptionParseResult {
        if (xml.isBlank()) return CaptionParseResult(emptyList(), 0)
        val out = ArrayList<LyricLine>()
        val rawTexts = ArrayList<String>()
        for (m in XML_TEXT_RE.findAll(xml)) {
            val startMs = ((m.groupValues[1].toDoubleOrNull() ?: continue) * 1000.0).toLong().coerceAtLeast(0L)
            val durMs = ((m.groupValues[2].toDoubleOrNull() ?: 3.5) * 1000.0).toLong().coerceAtLeast(300L)
            val txt = unescapeXml(m.groupValues[3]).replace(Regex("\\s+"), " ").trim()
            if (txt.isEmpty()) continue
            rawTexts.add(txt)
            if (PURE_BRACKET_CUE_RE.matches(txt) || (txt.startsWith("♪") && txt.length <= 2)) continue
            out.add(LyricLine(startMs, startMs + durMs, txt))
        }
        return CaptionParseResult(out.sortedBy { it.startMs }, countCaptionArtifacts(rawTexts))
    }

    /** Parses YouTube TimedText XML captions (<text start="..." dur="...">...</text>). */
    fun parseXmlCaptions(xml: String): List<LyricLine> = parseXmlCaptionsWithQuality(xml).lines

    /** Parses YouTube TimedText json3 captions while counting [音楽]/[歌声] cue artifacts before filtering. */
    fun parseJson3CaptionsWithQuality(raw: String): CaptionParseResult {
        if (raw.isBlank()) return CaptionParseResult(emptyList(), 0)
        val events = JSONObject(raw).optJSONArray("events") ?: return CaptionParseResult(emptyList(), 0)
        val out = ArrayList<LyricLine>(events.length())
        val rawTexts = ArrayList<String>(events.length())
        for (i in 0 until events.length()) {
            val ev = events.optJSONObject(i) ?: continue
            val startMs = ev.optLong("tStartMs", -1L)
            if (startMs < 0L) continue
            val durMs = ev.optLong("dDurationMs", 3500L).coerceAtLeast(300L)
            val segs = ev.optJSONArray("segs") ?: continue
            val sb = StringBuilder()
            for (k in 0 until segs.length()) sb.append(segs.optJSONObject(k)?.optString("utf8").orEmpty())
            val txt = sb.toString().replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
            if (txt.isEmpty()) continue
            rawTexts.add(txt)
            if (PURE_BRACKET_CUE_RE.matches(txt) || (txt.startsWith("♪") && txt.length <= 2)) continue
            out.add(LyricLine(startMs, startMs + durMs, txt))
        }
        return CaptionParseResult(out.sortedBy { it.startMs }, countCaptionArtifacts(rawTexts))
    }

    /** Parses YouTube TimedText json3 captions. */
    fun parseJson3Captions(raw: String): List<LyricLine> = parseJson3CaptionsWithQuality(raw).lines

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")

    /** Returns the active lyric index at [posMs] (+ slight [lookaheadMs] so highlight lands on the beat), or -1 before start. */
    fun activeIndex(lines: List<LyricLine>, posMs: Long, lookaheadMs: Long = 120L): Int {
        if (lines.isEmpty()) return -1
        val target = posMs + lookaheadMs
        if (target < lines[0].startMs) return -1
        var lo = 0
        var hi = lines.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].startMs <= target) lo = mid + 1 else hi = mid - 1
        }
        return hi
    }

    /** Strips YouTube / SoundCloud / rhythm-game noise tags (leading & trailing) and inline feat./prod. suffixes. */
    fun cleanTitle(title: String): String {
        var cur = title.trim()
        repeat(4) {
            var next = cur.replace(LEADING_TAG_RE, "").trim()
            if (next.isEmpty()) next = cur
            val stripped = next.replace(NOISE_SUFFIX_RE, "").trim()
            if (stripped.isNotEmpty()) next = stripped
            if (next == cur) return cur.replace(FEAT_INLINE_RE, "").trim().ifEmpty { cur }
            cur = next
        }
        return cur.replace(FEAT_INLINE_RE, "").trim().ifEmpty { cur }
    }

    fun cleanArtist(artist: String): String = artist
        .removeSuffix(" - Topic")
        .removeSuffix("VEVO")
        .replace(FEAT_INLINE_RE, "")
        .trim()

    /**
     * Normalizes title/artist pair, handling "Artist - Title" / "Artist – Title" / "Title / Artist".
     * On SoundCloud, uploader usernames are frequently labels or reposters, so "Left - Right" is split unconditionally.
     */
    fun extractTitleArtist(rawTitle: String, rawArtist: String, isSoundCloud: Boolean = false): Pair<String, String> {
        val cleaned = cleanTitle(rawTitle)
        val a = cleanArtist(rawArtist)
        val sep = listOf(" - ", " – ", " — ").firstOrNull { cleaned.contains(it) }
        if (sep != null) {
            val left = cleaned.substringBefore(sep).trim()
            val right = cleanTitle(cleaned.substringAfter(sep).trim())
            val allowSplit = isSoundCloud && left.length in 1..48
            if (right.isNotEmpty() && (allowSplit || a.isEmpty() || left.equals(a, ignoreCase = true) || a.contains(left, ignoreCase = true))) {
                val chosenArtist = if (allowSplit && left.isNotEmpty()) cleanArtist(left) else a.ifEmpty { cleanArtist(left) }
                return right to chosenArtist
            }
        }
        if (cleaned.contains(" / ")) {
            val left = cleanTitle(cleaned.substringBefore(" / ").trim())
            val right = cleanArtist(cleaned.substringAfter(" / ").trim())
            if (left.isNotEmpty() && right.isNotEmpty() && (a.isEmpty() || isSoundCloud || right.equals(a, ignoreCase = true) || a.contains(right, ignoreCase = true))) {
                return left to right
            }
        }
        return cleaned to a
    }

    /**
     * Returns ordered (title, artist) search candidates: primary cleaned pair first, followed by at most 2
     * rhythm-game / doujin fallbacks (e.g. "Artist - Title" uploaded by a label channel, or stripping "〜Subtitle〜").
     */
    fun titleCandidates(rawTitle: String, rawArtist: String, isSoundCloud: Boolean = false): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(3)
        fun addUnique(t: String, a: String) {
            val nt = t.trim()
            val na = a.trim()
            if (nt.isEmpty()) return
            if (out.none { it.first.equals(nt, ignoreCase = true) && it.second.equals(na, ignoreCase = true) }) {
                out.add(nt to na)
            }
        }
        val primary = extractTitleArtist(rawTitle, rawArtist, isSoundCloud)
        addUnique(primary.first, primary.second)

        val curTitle = primary.first
        // Fallback A: YouTube label/fan uploads formatted as "Composer - Song Title" or "Song Title / Composer"
        val sep = listOf(" - ", " – ", " — ").firstOrNull { curTitle.contains(it) }
        if (sep != null) {
            val left = cleanArtist(curTitle.substringBefore(sep))
            val right = cleanTitle(curTitle.substringAfter(sep))
            if (left.length in 1..36 && right.length >= 2 && !right.endsWith("-")) {
                addUnique(right, left)
            }
        } else if (curTitle.contains(" / ")) {
            val left = cleanTitle(curTitle.substringBefore(" / "))
            val right = cleanArtist(curTitle.substringAfter(" / "))
            if (left.length >= 2 && right.length in 1..36) addUnique(left, right)
        }

        // Fallback B: strip trailing rhythm-game/doujin subtitle ("Title 〜Subtitle〜" or "Title -Subtitle-")
        val snapshot = out.toList()
        for ((t, a) in snapshot) {
            val main = t.replace(SUBTITLE_SUFFIX_RE, "").trim()
            if (main.length >= 3 && main != t) addUnique(main, a)
        }
        return out
    }

    /** Builds the URL query token for 全て歌詞の所為です。 (/api/song/?url=...). */
    fun subekashiUrlQuery(videoId: String, extraUrl: String): String? {
        if (SoundCloud.isTrack(videoId)) {
            val raw = extraUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/')
            val idx = raw.lowercase().indexOf("soundcloud.com/")
            if (idx < 0) return null
            val path = raw.substring(idx)
            return if (path.count { it == '/' } >= 2) path else null
        }
        return videoId.trim().takeIf { it.length >= 6 }
    }

    /** Builds VocaDB / UtaiteDB / TouhouDB pvId for SoundCloud ("<trackId> <user>/<track>"). */
    fun vocaDbSoundCloudPvId(trackId: String, permalinkUrl: String): String? {
        val tid = trackId.trim().takeIf { it.isNotEmpty() } ?: return null
        val raw = permalinkUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        val idx = raw.lowercase().indexOf("soundcloud.com/")
        if (idx < 0) return null
        val path = raw.substring(idx + "soundcloud.com/".length).trim('/')
        return if (path.contains('/')) "$tid $path" else null
    }

    /** Picks the best lyric text from VocaDB-family entries: (translationType, cultureCode, value). */
    fun pickVocaDbLyric(entries: List<Triple<String, String, String>>): String? {
        val valid = entries.filter { it.third.isNotBlank() }
        if (valid.isEmpty()) return null
        return valid.firstOrNull { it.first.equals("Original", ignoreCase = true) }?.third?.trim()
            ?: valid.firstOrNull { it.second.equals("ja", ignoreCase = true) }?.third?.trim()
            ?: valid.first().third.trim()
    }

    /**
     * Extracts a dedicated lyrics block from a YouTube or SoundCloud description ONLY when an explicit
     * lyrics header (e.g. "【歌詞】", "▼歌詞", "Lyrics:") is present, filtering out Topic boilerplate & chapter lists.
     */
    fun extractDescLyrics(desc: String?): String? {
        if (desc.isNullOrBlank()) return null
        if (desc.contains("Auto-generated by YouTube.", ignoreCase = true) && desc.contains("Provided to YouTube by", ignoreCase = true)) {
            return null
        }
        val lines = desc.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val headerIdx = lines.indexOfFirst { DESC_LYRICS_HEADER_RE.matches(it.trim()) }
        if (headerIdx < 0) return null
        val collected = ArrayList<String>()
        var nonEmpty = 0
        var chapterLines = 0
        var blankRun = 0
        for (i in (headerIdx + 1) until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty()) {
                blankRun++
                if (nonEmpty >= 4 && blankRun >= 3) break
                if (collected.isNotEmpty()) collected.add("")
                continue
            }
            if (DESC_FOOTER_LINE_RE.containsMatchIn(trimmed)) {
                if (nonEmpty >= 4) break else continue
            }
            if (CHAPTER_LINE_RE.matches(trimmed)) {
                chapterLines++
                if (nonEmpty >= 4) break else continue
            }
            blankRun = 0
            collected.add(trimmed)
            nonEmpty++
        }
        while (collected.isNotEmpty() && collected.last().isEmpty()) collected.removeAt(collected.lastIndex)
        if (chapterLines >= 3 && nonEmpty < chapterLines * 2) return null
        val joined = collected.joinToString("\n").trim()
        return if (nonEmpty >= 4 && joined.length >= 40) joined else null
    }

    fun extractSoundCloudDescLyrics(desc: String?): String? = extractDescLyrics(desc)

    /**
     * Strict title/artist fuzzy comparison that preserves punctuation-only titles (e.g. ".", "..", "?")
     * so punctuation-only songs NEVER match unrelated titles by the same artist.
     */
    fun fuzzyMatch(a: String, b: String, allowSubstring: Boolean = true): Boolean {
        val ta = a.trim().lowercase()
        val tb = b.trim().lowercase()
        if (ta.isEmpty() || tb.isEmpty()) return false
        if (ta == tb) return true
        val na = ta.replace(Regex("[\\s\\p{Punct}　・。、？！「」『』【】（）()]"), "")
        val nb = tb.replace(Regex("[\\s\\p{Punct}　・。、？！「」『』【】（）()]"), "")
        // If either title is punctuation/symbol-only (like "." or ".."), require exact trimmed equality only!
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return true
        if (!allowSubstring) return false
        // Guard short 1-3 char titles from accidental substring matches inside unrelated long titles
        val minLen = minOf(na.length, nb.length)
        val maxLen = maxOf(na.length, nb.length)
        if (minLen <= 3 && maxLen > minLen + 2) return false
        return na.contains(nb) || nb.contains(na)
    }

    /** Detects broken / auto-caption placeholder lyrics like "[Music]" or "♪" spam. */
    fun isGarbageLyrics(lines: List<LyricLine>): Boolean {
        if (lines.isEmpty()) return true
        var meaningful = 0
        var bracketNoise = 0
        for (l in lines) {
            val t = l.text.trim()
            if (t.isEmpty()) continue
            if ((t.startsWith("[") && t.endsWith("]")) || (t.startsWith("(") && t.endsWith(")")) || t.all { it == '♪' || it == '♫' || it == ' ' }) {
                bracketNoise++
            } else {
                meaningful++
            }
        }
        return meaningful < 3 || (bracketNoise > 0 && meaningful <= bracketNoise)
    }

    private fun extractContentChars(text: String): String =
        text.lowercase().filter { ch ->
            ch.isLetterOrDigit() || ch.code in 0x3041..0x30FA || ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF
        }

    /**
     * Cross-verifies synced lyrics text against 全て歌詞の所為です。 ground-truth lyrics via character bigram overlap.
     * Prevents wrong-song matches (e.g. ".." matching another song) or broken ASR captions (e.g. "見舞い") from overriding Subekashi.
     */
    fun lyricsMatchSubekashi(syncedLines: List<LyricLine>, subekashiText: String): Boolean {
        if (isGarbageLyrics(syncedLines)) return false
        val a = extractContentChars(syncedLines.joinToString("") { it.text })
        val b = extractContentChars(subekashiText)
        if (a.length < 12 || b.length < 12) return a == b
        val setA = HashSet<String>(a.length)
        for (i in 0 until a.length - 1) setA.add(a.substring(i, i + 2))
        val setB = HashSet<String>(b.length)
        for (i in 0 until b.length - 1) setB.add(b.substring(i, i + 2))
        if (setA.isEmpty() || setB.isEmpty()) return false
        var inter = 0
        for (g in setA) if (g in setB) inter++
        val overlap = inter.toFloat() / minOf(setA.size, setB.size).toFloat()
        return overlap >= 0.25f
    }

    /**
     * Applies the 全て歌詞の所為です。 priority & Subeana Easter-egg rule:
     *  - If synced lyrics exist AND Subekashi has lyrics: cross-verify that the synced lyrics actually match Subekashi!
     *    - If verified -> keep synced lyrics with subeanaStyle=true.
     *    - If mismatched / garbage -> discard wrong synced lyrics and use Subekashi with subeanaStyle=true.
     *  - If no synced lyrics exist AND Subekashi has lyrics -> prioritize Subekashi over all other unsynced sources with subeanaStyle=true.
     *  - Otherwise return syncedResult or otherPlainResult unchanged.
     */
    fun resolveSubekashiRule(
        syncedResult: LyricsResult?,
        subekashiLyrics: String?,
        otherPlainResult: LyricsResult?,
    ): LyricsResult? {
        val hasSubekashi = !subekashiLyrics.isNullOrBlank()
        if (syncedResult != null) {
            if (!hasSubekashi) return syncedResult
            return if (lyricsMatchSubekashi(syncedResult.lines, subekashiLyrics!!)) {
                syncedResult.copy(subeanaStyle = true)
            } else {
                LyricsResult(
                    LyricsSource.SUBEKASHI_PLAIN,
                    emptyList(),
                    subekashiLyrics.trim(),
                    "Lyrics provided by 全て歌詞の所為です。",
                    subeanaStyle = true
                )
            }
        }
        if (hasSubekashi) {
            return LyricsResult(
                LyricsSource.SUBEKASHI_PLAIN,
                emptyList(),
                subekashiLyrics!!.trim(),
                "Lyrics provided by 全て歌詞の所為です。",
                subeanaStyle = true
            )
        }
        return otherPlainResult
    }
}

/** Per-song local .lrc / .txt lyrics store in app-private storage (API 14-37, zero storage permissions). */
object LocalLyricsStore {
    const val MAX_BYTES = 512 * 1024
    @Volatile private var dir: File? = null

    fun initDir(target: File) { dir = target }

    private fun fileFor(videoId: String): File? {
        val d = dir ?: return null
        val key = videoId.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").take(96)
        if (key.isEmpty()) return null
        return File(d, "$key.lrc")
    }

    /** Decodes UTF-8 (strict), UTF-16 BOM, or legacy Japanese Shift_JIS/CP932 bytes without mojibake. */
    fun decodeBytes(bytes: ByteArray): String? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        val hasUtf16Bom = bytes.size >= 2 && (
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            )
        if (hasUtf16Bom) {
            val cs = if (bytes[0] == 0xFF.toByte()) Charsets.UTF_16LE else Charsets.UTF_16BE
            return String(bytes, 2, bytes.size - 2, cs).trim('\uFEFF')
        }
        // Reject obvious binary files (NUL bytes outside UTF-16)
        val scanLen = minOf(bytes.size, 4096)
        for (i in 0 until scanLen) if (bytes[i] == 0.toByte()) return null
        val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return dec.decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (_: Throwable) { }
        return try {
            String(bytes, start, bytes.size - start, Charset.forName("Shift_JIS"))
        } catch (_: Throwable) {
            String(bytes, start, bytes.size - start, Charsets.UTF_8)
        }
    }

    fun parseToResult(rawText: String): LyricsResult? {
        val clean = rawText.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (clean.isEmpty()) return null
        val synced = LrcParser.parse(clean)
        return if (synced.isNotEmpty()) {
            LyricsResult(LyricsSource.LOCAL_LRC_SYNCED, synced, "", "ローカル .lrc ファイル")
        } else {
            LyricsResult(LyricsSource.LOCAL_LRC_PLAIN, emptyList(), clean, "ローカル歌詞ファイル")
        }
    }

    fun has(videoId: String): Boolean = fileFor(videoId)?.isFile == true

    fun load(videoId: String): LyricsResult? {
        val f = fileFor(videoId) ?: return null
        if (!f.isFile) return null
        return try {
            val text = decodeBytes(f.readBytes()) ?: return null
            parseToResult(text)
        } catch (_: Throwable) { null }
    }

    fun save(videoId: String, bytes: ByteArray): LyricsResult? {
        val text = decodeBytes(bytes) ?: return null
        val res = parseToResult(text) ?: return null
        val f = fileFor(videoId) ?: return null
        f.parentFile?.mkdirs()
        f.writeText(text, Charsets.UTF_8)
        return res
    }

    fun delete(videoId: String): Boolean = fileFor(videoId)?.let { it.exists() && it.delete() } == true

    fun count(): Int = dir?.listFiles { f -> f.isFile && f.name.endsWith(".lrc") }?.size ?: 0

    fun clearAll(): Int {
        val files = dir?.listFiles { f -> f.isFile && f.name.endsWith(".lrc") } ?: return 0
        var n = 0
        for (f in files) if (f.delete()) n++
        return n
    }
}

/**
 * Multi-source synced + unsynced lyrics resolver:
 *  0) User-attached local .lrc / .txt file (highest priority, zero network)
 *  Synced chain:
 *   1) Official YouTube Music time-synced lyrics (ANDROID_MUSIC timedLyricsData)
 *   2) LRCLIB / LyricsPlus (Apple+Musixmatch+Spotify) / KuGou / NetEase (parallel + rhythm-game fallback pass)
 *   3) SoundCloud -> YouTube Music cross-lookup (SC tracks only, duration + title matched)
 *  Unsynced chain:
 *   4) 全て歌詞の所為です。 (URL-matched; prioritized before all other unsynced sources, and activates
 *      the GenZenGothicKai Subeana typography Easter egg on BOTH synced and unsynced lyrics!)
 *   5) YouTube Music official plain lyrics
 *   6) VocaDB / UtaiteDB / TouhouDB (PV URL match -> query fallback)
 *   7) LRCLIB plain
 *   8) SoundCloud / YouTube official video description lyrics section (last resort)
 */
object LyricsProvider {
    private const val TAG = "LyricsProvider"
    private const val MAX_CACHE = 64
    private val cache = object : LinkedHashMap<String, LyricsResult?>(96, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsResult?>?): Boolean = size > MAX_CACHE
    }
    private val subekashiCache = object : LinkedHashMap<String, String?>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?): Boolean = size > 128
    }
    private val subekashiRateLock = Any()
    private var lastSubekashiCallNs = 0L

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "lyrics-net").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    private val apiClient by lazy {
        Http.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun getCached(videoId: String): Pair<Boolean, LyricsResult?> {
        LocalLyricsStore.load(videoId)?.let { return true to it }
        return synchronized(cache) {
            if (cache.containsKey(videoId)) true to cache[videoId] else false to null
        }
    }

    fun invalidate(videoId: String) { synchronized(cache) { cache.remove(videoId) } }

    fun clearCache() { synchronized(cache) { cache.clear() } }

    fun resolve(song: Song, lyricsBrowseId: String?): LyricsResult? {
        LocalLyricsStore.load(song.videoId)?.let { return it }
        val isLocal = app.soniva.player.LocalTrackMeta.isLocal(song.videoId)
        if (isLocal) {
            app.soniva.player.LocalTrackMeta.loadSidecarLyrics(song)?.let { return putCache(song.videoId, it) }
        }
        synchronized(cache) {
            if (cache.containsKey(song.videoId)) return cache[song.videoId]
        }
        val isSc = SoundCloud.isTrack(song.videoId)
        val rawArtist = song.artists.firstOrNull()?.name?.trim().orEmpty().ifEmpty { song.artistText.substringBefore(",").trim() }
        // Local music rule: fetch online lyrics ONLY when both title and composer/artist are present and match
        if (isLocal && (song.title.isBlank() || rawArtist.isBlank())) {
            return putCache(song.videoId, null)
        }
        var hadNetworkError = false

        // Launch 全て歌詞の所為です。 URL lookup in parallel (rate-limited <= 2 req/s per IP per llms.txt)
        // so both synced hits (for the Subeana font Easter egg) and unsynced fallback have it ready with zero delay.
        val subekashiUrl = if (isLocal) null else LrcParser.subekashiUrlQuery(song.videoId, song.extra)
        val fSubekashi: Future<String?>? = if (subekashiUrl != null) {
            pool.submit(Callable {
                try { fetchSubekashi(subekashiUrl) } catch (t: Throwable) { SonivaRuntime.logD(TAG, "Subekashi: ${t.message}"); null }
            })
        } else null

        fun awaitSubekashi(ms: Long): String? = if (fSubekashi != null) awaitQuiet(fSubekashi, ms) else null

        fun finishSynced(res: LyricsResult): LyricsResult {
            val subText = awaitSubekashi(2200L)
            return putCache(song.videoId, LrcParser.resolveSubekashiRule(res, subText, null))!!
        }

        // 1) Official YouTube Music time-synced lyrics
        if (!isSc && !isLocal && !lyricsBrowseId.isNullOrEmpty()) {
            try {
                val timed = YTM.timedLyrics(lyricsBrowseId)
                if (timed != null && timed.first.isNotEmpty()) {
                    return finishSynced(LyricsResult(LyricsSource.YTM_SYNCED, timed.first, "", timed.second))
                }
            } catch (t: Throwable) {
                hadNetworkError = true
                SonivaRuntime.logD(TAG, "YTM timed lyrics failed: ${t.message}")
            }
        }

        // 2) Parallel synced batch: LRCLIB > LyricsPlus > KuGou > NetEase (SimpMusic removed due to wrong-song mismatches)
        val candidates = if (isLocal) {
            listOf(LrcParser.cleanTitle(song.title).ifEmpty { song.title.trim() } to LrcParser.cleanArtist(rawArtist).ifEmpty { rawArtist })
        } else {
            LrcParser.titleCandidates(song.title, rawArtist, isSoundCloud = isSc)
        }
        val (title, artist) = candidates.firstOrNull() ?: ("" to "")
        var lrclibPlain: String? = null

        val fLrc = if (title.isNotEmpty()) pool.submit(Callable { try { fetchLrclib(title, artist, song.durationSec, strictArtist = isLocal) } catch (t: Throwable) { SonivaRuntime.logD(TAG, "LRCLIB: ${t.message}"); null } }) else null
        val fLplus = if (title.isNotEmpty()) pool.submit(Callable { try { fetchLyricsPlus(title, artist, song.durationSec, strictArtist = isLocal) } catch (t: Throwable) { SonivaRuntime.logD(TAG, "LyricsPlus: ${t.message}"); null } }) else null
        val fKugou = if (title.isNotEmpty()) pool.submit(Callable { try { fetchKugou(title, artist, song.durationSec, strictArtist = isLocal) } catch (t: Throwable) { SonivaRuntime.logD(TAG, "KuGou: ${t.message}"); null } }) else null
        val fNetease = if (title.isNotEmpty()) pool.submit(Callable { try { fetchNetease(title, artist, song.durationSec, strictArtist = isLocal) } catch (t: Throwable) { SonivaRuntime.logD(TAG, "NetEase: ${t.message}"); null } }) else null

        fun cancelRemaining(vararg fs: Future<*>?) { fs.forEach { it?.cancel(true) } }

        val lrcRes = fLrc?.let { awaitQuiet(it, 6000L) }
        if (lrcRes != null) {
            if (lrcRes.first.isNotEmpty()) {
                cancelRemaining(fLplus, fKugou, fNetease)
                return finishSynced(LyricsResult(LyricsSource.LRCLIB_SYNCED, lrcRes.first, "", "Lyrics provided by LRCLIB"))
            }
            if (lrcRes.second.isNotBlank()) lrclibPlain = lrcRes.second
        }

        val lplusRes = fLplus?.let { awaitQuiet(it, 5000L) }
        if (lplusRes != null && lplusRes.first.isNotEmpty()) {
            cancelRemaining(fKugou, fNetease)
            val srcNote = lplusRes.second.ifEmpty { "LyricsPlus" }
            return finishSynced(LyricsResult(LyricsSource.LYRICSPLUS_SYNCED, lplusRes.first, "", "Lyrics provided by LyricsPlus ($srcNote)"))
        }

        val kugouRes = fKugou?.let { awaitQuiet(it, 5000L) }
        if (kugouRes != null && kugouRes.isNotEmpty()) {
            cancelRemaining(fNetease)
            return finishSynced(LyricsResult(LyricsSource.KUGOU_SYNCED, kugouRes, "", "Lyrics provided by KuGou"))
        }

        val neteaseRes = fNetease?.let { awaitQuiet(it, 5000L) }
        if (neteaseRes != null && neteaseRes.isNotEmpty()) {
            return finishSynced(LyricsResult(LyricsSource.NETEASE_SYNCED, neteaseRes, "", "Lyrics provided by NetEase"))
        }

        // 2b) Secondary normalized candidate pass for rhythm-game / label uploads (only if primary batch missed)
        for ((altTitle, altArtist) in candidates.drop(1)) {
            val fAltLrc = pool.submit(Callable { try { fetchLrclib(altTitle, altArtist, song.durationSec) } catch (_: Throwable) { null } })
            val fAltKg = pool.submit(Callable { try { fetchKugou(altTitle, altArtist, song.durationSec) } catch (_: Throwable) { null } })
            val fAltNe = pool.submit(Callable { try { fetchNetease(altTitle, altArtist, song.durationSec) } catch (_: Throwable) { null } })
            awaitQuiet(fAltLrc, 4500L)?.let { r ->
                if (r.first.isNotEmpty()) {
                    cancelRemaining(fAltKg, fAltNe)
                    return finishSynced(LyricsResult(LyricsSource.LRCLIB_SYNCED, r.first, "", "Lyrics provided by LRCLIB"))
                }
                if (lrclibPlain.isNullOrBlank() && r.second.isNotBlank()) lrclibPlain = r.second
            }
            awaitQuiet(fAltKg, 4500L)?.takeIf { it.isNotEmpty() }?.let {
                cancelRemaining(fAltNe)
                return finishSynced(LyricsResult(LyricsSource.KUGOU_SYNCED, it, "", "Lyrics provided by KuGou"))
            }
            awaitQuiet(fAltNe, 4500L)?.takeIf { it.isNotEmpty() }?.let {
                return finishSynced(LyricsResult(LyricsSource.NETEASE_SYNCED, it, "", "Lyrics provided by NetEase"))
            }
        }

        // 3) SoundCloud / Local -> YouTube Music cross-lookup (recovers synced YTM/SimpMusic lyrics + YTM plain backup)
        var scCrossPlain: Pair<String, String>? = null
        if ((isSc || isLocal) && title.isNotEmpty()) {
            try {
                val cross = crossLookupOnYtm(title, artist, song.durationSec, strictArtist = isLocal)
                if (cross != null) {
                    if (cross.first != null) return finishSynced(cross.first!!)
                    scCrossPlain = cross.second
                }
            } catch (t: Throwable) {
                SonivaRuntime.logD(TAG, "SC/Local->YTM cross lookup failed: ${t.message}")
            }
        }

        // 4) Unsynced priority #1: 全て歌詞の所為です。 (prioritized over ALL other unsynced sources + enables Subeana font)
        val subekashiText = awaitSubekashi(4500L)
        if (!subekashiText.isNullOrBlank()) {
            return putCache(song.videoId, LrcParser.resolveSubekashiRule(null, subekashiText, null))
        }

        // 5) Unsynced #2: YouTube Music official plain lyrics (or SoundCloud/Local cross-matched YTM plain)
        if (!isSc && !isLocal && !lyricsBrowseId.isNullOrEmpty()) {
            try {
                val plain = YTM.lyrics(lyricsBrowseId)
                if (plain != null && plain.first.isNotBlank()) {
                    return putCache(song.videoId, LyricsResult(LyricsSource.YTM_PLAIN, emptyList(), plain.first, plain.second))
                }
            } catch (t: Throwable) {
                hadNetworkError = true
                SonivaRuntime.logD(TAG, "YTM plain lyrics failed: ${t.message}")
            }
        } else if (scCrossPlain != null && scCrossPlain.first.isNotBlank()) {
            return putCache(song.videoId, LyricsResult(LyricsSource.YTM_PLAIN, emptyList(), scCrossPlain.first, scCrossPlain.second))
        }

        // 6) Unsynced #3: VocaDB / UtaiteDB / TouhouDB (parallel PV lookup -> query fallback)
        if (title.isNotEmpty() || (!isLocal && song.videoId.isNotEmpty())) {
            val fVoca = pool.submit(Callable { try { fetchVocaDbFamily("https://vocadb.net", song, title, artist, strictArtist = isLocal) } catch (_: Throwable) { null } })
            val fUtaite = pool.submit(Callable { try { fetchVocaDbFamily("https://utaitedb.net", song, title, artist, strictArtist = isLocal) } catch (_: Throwable) { null } })
            val fTouhou = pool.submit(Callable { try { fetchVocaDbFamily("https://touhoudb.com", song, title, artist, strictArtist = isLocal) } catch (_: Throwable) { null } })
            awaitQuiet(fVoca, 4500L)?.let {
                cancelRemaining(fUtaite, fTouhou)
                return putCache(song.videoId, LyricsResult(LyricsSource.VOCADB_PLAIN, emptyList(), it, "Lyrics provided by VocaDB"))
            }
            awaitQuiet(fUtaite, 4500L)?.let {
                cancelRemaining(fTouhou)
                return putCache(song.videoId, LyricsResult(LyricsSource.UTAITEDB_PLAIN, emptyList(), it, "Lyrics provided by UtaiteDB"))
            }
            awaitQuiet(fTouhou, 4500L)?.let {
                return putCache(song.videoId, LyricsResult(LyricsSource.TOUHOUDB_PLAIN, emptyList(), it, "Lyrics provided by TouhouDB"))
            }
        }

        // 7) Unsynced #4: LRCLIB plain
        if (!lrclibPlain.isNullOrBlank()) {
            return putCache(song.videoId, LyricsResult(LyricsSource.LRCLIB_PLAIN, emptyList(), lrclibPlain, "Lyrics provided by LRCLIB"))
        }

        // 8) Unsynced last resort: SoundCloud or YouTube official video description lyrics section
        if (isSc) {
            try {
                val desc = SoundCloud.trackDescription(SoundCloud.trackId(song.videoId))
                val descLyrics = LrcParser.extractDescLyrics(desc)
                if (!descLyrics.isNullOrBlank()) {
                    return putCache(song.videoId, LyricsResult(LyricsSource.SC_DESC_PLAIN, emptyList(), descLyrics, "SoundCloud 概要欄より抽出"))
                }
            } catch (t: Throwable) {
                SonivaRuntime.logD(TAG, "SC desc lyrics failed: ${t.message}")
            }
        } else if (!isLocal) {
            try {
                val desc = YTM.videoDescription(song.videoId)
                val descLyrics = LrcParser.extractDescLyrics(desc)
                if (!descLyrics.isNullOrBlank()) {
                    return putCache(song.videoId, LyricsResult(LyricsSource.YT_DESC_PLAIN, emptyList(), descLyrics, "YouTube 概要欄より抽出"))
                }
            } catch (t: Throwable) {
                SonivaRuntime.logD(TAG, "YT desc lyrics failed: ${t.message}")
            }
        }

        // 9) None — only cache negative result if no network failure interrupted lookup
        if (!hadNetworkError) putCache(song.videoId, null)
        return null
    }

    private fun <T> awaitQuiet(f: Future<T>, ms: Long): T? = try { f.get(ms, TimeUnit.MILLISECONDS) } catch (_: Throwable) { null }

    private fun putCache(videoId: String, res: LyricsResult?): LyricsResult? {
        synchronized(cache) { cache[videoId] = res }
        return res
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun JSONObject.optStr(key: String): String {
        if (isNull(key)) return ""
        val v = optString(key, "").trim()
        return if (v.equals("null", ignoreCase = true)) "" else v
    }

    // ---------------- 全て歌詞の所為です。 (official public read-only API, <= 2 req/s per IP) ----------------

    private fun fetchSubekashi(urlQuery: String): String? {
        synchronized(subekashiCache) {
            if (subekashiCache.containsKey(urlQuery)) return subekashiCache[urlQuery]
        }
        // Respect official llms.txt rate limit (max 2 requests/sec per IP -> >= 550ms spacing)
        synchronized(subekashiRateLock) {
            val now = System.nanoTime()
            val waitMs = 550L - (now - lastSubekashiCallNs) / 1_000_000L
            if (waitMs > 0L) try { Thread.sleep(waitMs) } catch (_: InterruptedException) { return null }
            lastSubekashiCallNs = System.nanoTime()
        }
        val j = httpJsonObj(
            "https://lyrics.imicomweb.com/api/song/?url=${enc(urlQuery)}&size=5",
            "Soniva/1.1.0 (Android)"
        ) ?: return null
        val arr = j.optJSONArray("result") ?: return cacheSubekashi(urlQuery, null)
        val qLow = urlQuery.lowercase()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("is_inst", false) || o.optBoolean("is_draft", false)) continue
            val lyr = o.optStr("lyrics")
            if (lyr.isEmpty()) continue
            val urls = o.optJSONArray("url")
            var matched = false
            if (urls != null) {
                for (k in 0 until urls.length()) {
                    val u = urls.optString(k).lowercase()
                    if (u.contains(qLow)) { matched = true; break }
                }
            }
            if (matched) return cacheSubekashi(urlQuery, lyr)
        }
        return cacheSubekashi(urlQuery, null)
    }

    private fun cacheSubekashi(key: String, value: String?): String? {
        synchronized(subekashiCache) { subekashiCache[key] = value }
        return value
    }

    // ---------------- LyricsPlus (KPOE / Apple+Musixmatch+Spotify aggregator) ----------------

    private fun fetchLyricsPlus(title: String, artist: String, durationSec: Int, strictArtist: Boolean = false): Pair<List<LyricLine>, String>? {
        if (strictArtist && (title.isBlank() || artist.isBlank())) return null
        val sb = StringBuilder("https://lyricsplus.binimum.org/v2/lyrics/get?title=${enc(title)}")
        if (artist.isNotEmpty()) sb.append("&artist=${enc(artist)}")
        if (durationSec > 0) sb.append("&duration=$durationSec")
        sb.append("&source=apple,lyricsplus,musixmatch,spotify")
        val j = httpJsonObj(sb.toString(), "Soniva/1.1.0 (Android)") ?: return null
        val meta = j.optJSONObject("metadata")
        if (meta != null) {
            val mTitle = meta.optStr("title")
            val mArtist = meta.optStr("artist")
            if (strictArtist) {
                if (!app.soniva.player.LocalTrackMeta.isTitleArtistMatch(mTitle, mArtist, title, artist)) return null
            } else {
                if (mTitle.isNotEmpty() && !fuzzyMatch(mTitle, title)) return null
                if (artist.isNotEmpty() && mArtist.isNotEmpty() && !fuzzyMatch(mArtist, artist) && !fuzzyMatch(mTitle, artist)) {
                    // Only allow artist mismatch when totalDuration matches closely
                    val mDur = parseTotalDurationSec(meta.optStr("totalDuration"))
                    if (durationSec <= 0 || mDur <= 0 || abs(mDur - durationSec) > 5) return null
                }
            }
        } else if (strictArtist) {
            return null
        }
        val arr = j.optJSONArray("lyrics") ?: return null
        val out = ArrayList<LyricLine>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val startMs = o.optLong("time", -1L)
            if (startMs < 0L) continue
            val durMs = o.optLong("duration", 3500L).coerceAtLeast(300L)
            val txt = o.optStr("text")
            if (txt.isEmpty()) continue
            val sylArr = o.optJSONArray("syllabus")
            val words = if (sylArr != null && sylArr.length() > 0) {
                val rawSyl = ArrayList<Triple<String, Long, Long>>(sylArr.length())
                for (si in 0 until sylArr.length()) {
                    val so = sylArr.optJSONObject(si) ?: continue
                    val st = so.optLong("time", -1L)
                    if (st < 0L) continue
                    val sd = so.optLong("duration", 220L).coerceAtLeast(60L)
                    val sTxt = if (so.isNull("text")) "" else so.optString("text", "")
                    if (sTxt.isEmpty() || sTxt.equals("null", ignoreCase = true)) continue
                    rawSyl.add(Triple(sTxt, st, st + sd))
                }
                LrcParser.coalesceSyllables(rawSyl)
            } else emptyList()
            out.add(LyricLine(startMs, startMs + durMs, txt, words))
        }
        if (out.size < 3) return null
        val src = meta?.optStr("source").orEmpty()
        return out.sortedBy { it.startMs } to src
    }

    private fun parseTotalDurationSec(raw: String): Int {
        if (raw.isEmpty()) return 0
        val parts = raw.split(':')
        if (parts.size != 2) return 0
        val min = parts[0].toIntOrNull() ?: return 0
        val sec = parts[1].substringBefore('.').toIntOrNull() ?: return 0
        return min * 60 + sec
    }

    // ---------------- LRCLIB ----------------

    private fun fetchLrclib(title: String, artist: String, durationSec: Int, strictArtist: Boolean = false): Pair<List<LyricLine>, String>? {
        if (strictArtist && (title.isBlank() || artist.isBlank())) return null
        var backupPlain = ""
        if (artist.isNotEmpty()) {
            val sb = StringBuilder("https://lrclib.net/api/get?track_name=${enc(title)}&artist_name=${enc(artist)}")
            if (durationSec > 0) sb.append("&duration=$durationSec")
            httpJsonObj(sb.toString(), "Soniva/1.1.0 (Android)")?.let { j ->
                val ok = !strictArtist || app.soniva.player.LocalTrackMeta.isTitleArtistMatch(j.optStr("trackName"), j.optStr("artistName"), title, artist)
                if (ok && !j.optBoolean("instrumental", false)) {
                    val synced = LrcParser.parse(j.optStr("syncedLyrics"))
                    val plain = j.optStr("plainLyrics")
                    if (synced.isNotEmpty()) return synced to plain
                    if (plain.isNotEmpty()) backupPlain = plain
                }
            }
        }
        // Always check /api/search if /api/get had no syncedLyrics (catches single vs album duration diffs)
        val queries = if (strictArtist) listOf("$title $artist") else if (artist.isNotEmpty()) listOf("$title $artist", title) else listOf(title)
        for (q in queries) {
            val arr = httpJsonArr("https://lrclib.net/api/search?q=${enc(q)}", "Soniva/1.1.0 (Android)") ?: continue
            var bestSynced: List<LyricLine>? = null
            var bestScore = Int.MAX_VALUE
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optBoolean("instrumental", false)) continue
                val candDur = o.optDouble("duration", -1.0).toInt()
                val diff = if (durationSec > 0 && candDur > 0) abs(candDur - durationSec) else 0
                if (durationSec > 0 && candDur > 0 && diff > 12) continue
                val candArtist = o.optStr("artistName")
                val candTitle = o.optStr("trackName")
                if (strictArtist && !app.soniva.player.LocalTrackMeta.isTitleArtistMatch(candTitle, candArtist, title, artist)) continue
                val titleMatch = fuzzyMatch(candTitle, title)
                if (!titleMatch) continue
                val artistMatch = if (strictArtist) true else (artist.isEmpty() || fuzzyMatch(candArtist, artist))
                if (q == title && artist.isNotEmpty() && !artistMatch) continue
                val penalty = (if (artistMatch) 0 else 25) + diff
                val synced = LrcParser.parse(o.optStr("syncedLyrics"))
                if (synced.isNotEmpty() && !LrcParser.isGarbageLyrics(synced) && penalty < bestScore) {
                    bestSynced = synced
                    bestScore = penalty
                }
                if (backupPlain.isEmpty() && artistMatch) {
                    val p = o.optStr("plainLyrics")
                    if (p.isNotEmpty()) backupPlain = p
                }
            }
            if (bestSynced != null) return bestSynced to backupPlain
        }
        return if (backupPlain.isNotEmpty()) emptyList<LyricLine>() to backupPlain else null
    }

    // ---------------- KuGou ----------------

    private fun fetchKugou(title: String, artist: String, durationSec: Int, strictArtist: Boolean = false): List<LyricLine>? {
        if (strictArtist && (title.isBlank() || artist.isBlank())) return null
        val kw = if (artist.isNotEmpty()) "$artist - $title" else title
        val durMs = if (durationSec > 0) durationSec * 1000L else 0L
        val sb = StringBuilder("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${enc(kw)}")
        if (durMs > 0) sb.append("&duration=$durMs")
        val j = httpJsonObj(sb.toString(), Http.desktopUA) ?: return null
        val arr = j.optJSONArray("candidates") ?: return null
        val cands = ArrayList<Triple<Int, String, String>>() // (penalty, id, accesskey)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id"); val key = o.optString("accesskey")
            if (id.isEmpty() || key.isEmpty()) continue
            val cDur = o.optLong("duration", 0L)
            val diffSec = if (durMs > 0 && cDur > 0) (abs(cDur - durMs) / 1000L).toInt() else 0
            if (durMs > 0 && cDur > 0 && diffSec > 12) continue
            val cSong = o.optStr("song")
            val cSinger = o.optStr("singer")
            if (strictArtist) {
                if (!app.soniva.player.LocalTrackMeta.isTitleArtistMatch(cSong, cSinger, title, artist)) continue
            } else if (cSong.isNotEmpty() && !fuzzyMatch(cSong, title)) continue
            val aMatch = if (strictArtist) true else (artist.isEmpty() || cSinger.isEmpty() || fuzzyMatch(cSinger, artist) || fuzzyMatch(cSong, artist))
            val score = o.optInt("score", 0)
            cands.add(Triple(diffSec * 10 + (if (aMatch) 0 else 30) - score, id, key))
        }
        cands.sortBy { it.first }
        for (cand in cands.take(2)) {
            val dl = httpJsonObj(
                "https://lyrics.kugou.com/download?ver=1&client=pc&id=${enc(cand.second)}&accesskey=${enc(cand.third)}&fmt=lrc&charset=utf8",
                Http.desktopUA
            ) ?: continue
            val b64 = dl.optStr("content")
            if (b64.isEmpty()) continue
            val text = try { String((okio.ByteString.decodeBase64(b64)?.toByteArray() ?: continue), Charsets.UTF_8) } catch (_: Throwable) { continue }
            val lines = LrcParser.parse(text)
            if (lines.size >= 3 && !LrcParser.isGarbageLyrics(lines)) return lines
        }
        return null
    }

    // ---------------- NetEase Cloud Music ----------------

    private fun fetchNetease(title: String, artist: String, durationSec: Int, strictArtist: Boolean = false): List<LyricLine>? {
        if (strictArtist && (title.isBlank() || artist.isBlank())) return null
        val kw = if (artist.isNotEmpty()) "$title $artist" else title
        val j = httpJsonObj(
            "https://music.163.com/api/search/get/web?s=${enc(kw)}&type=1&limit=8",
            Http.desktopUA,
            referer = "https://music.163.com/"
        ) ?: return null
        val songs = j.obj("result")?.optJSONArray("songs") ?: return null
        val cands = ArrayList<Pair<Int, Long>>() // (penalty, songId)
        for (i in 0 until songs.length()) {
            val o = songs.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L); if (id <= 0L) continue
            val name = o.optString("name")
            val cDurSec = (o.optLong("duration", 0L) / 1000L).toInt()
            val diff = if (durationSec > 0 && cDurSec > 0) abs(cDurSec - durationSec) else 0
            if (durationSec > 0 && cDurSec > 0 && diff > 12) continue
            val arts = o.optJSONArray("artists").objs().map { it.optString("name") }
            if (strictArtist) {
                if (!app.soniva.player.LocalTrackMeta.isTitleArtistMatch(name, arts.joinToString(", "), title, artist)) continue
            } else if (!fuzzyMatch(name, title)) continue
            val artistMatch = if (strictArtist) true else (artist.isEmpty() || arts.any { fuzzyMatch(it, artist) })
            val penalty = (if (artistMatch) 0 else 25) + diff
            cands.add(penalty to id)
        }
        cands.sortBy { it.first }
        for ((_, id) in cands.take(2)) {
            val lj = httpJsonObj(
                "https://music.163.com/api/song/lyric?id=$id&lv=1&kv=1&tv=-1",
                Http.desktopUA,
                referer = "https://music.163.com/"
            ) ?: continue
            val lrc = lj.obj("lrc")?.optStr("lyric").orEmpty()
            val lines = LrcParser.parse(lrc)
            if (lines.size >= 3 && !LrcParser.isGarbageLyrics(lines)) return lines
        }
        return null
    }

    // ---------------- VocaDB / UtaiteDB / TouhouDB (shared API schema) ----------------

    private fun fetchVocaDbFamily(baseUrl: String, song: Song, title: String, artist: String, strictArtist: Boolean = false): String? {
        if (strictArtist && (title.isBlank() || artist.isBlank())) return null
        // 1) Exact PV match first (zero false positives; skipped for local files)
        val pvUrl = if (app.soniva.player.LocalTrackMeta.isLocal(song.videoId)) {
            null
        } else if (SoundCloud.isTrack(song.videoId)) {
            LrcParser.vocaDbSoundCloudPvId(SoundCloud.trackId(song.videoId), song.extra)?.let {
                "$baseUrl/api/songs/byPv?pvService=SoundCloud&pvId=${enc(it)}&fields=Lyrics"
            }
        } else {
            "$baseUrl/api/songs/byPv?pvService=Youtube&pvId=${enc(song.videoId)}&fields=Lyrics"
        }
        if (pvUrl != null) {
            httpJsonObj(pvUrl, "Soniva/1.1.0 (Android)")?.let { j ->
                extractVocaDbLyrics(j)?.let { return it }
            }
        }
        // 2) Fallback query search (strict title + artist/duration verification)
        if (title.length < 2) return null
        val j = httpJsonObj(
            "$baseUrl/api/songs?query=${enc(title)}&fields=Lyrics&maxResults=5&nameMatchMode=Auto",
            "Soniva/1.1.0 (Android)"
        ) ?: return null
        val items = j.optJSONArray("items") ?: return null
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val name = o.optStr("defaultName").ifEmpty { o.optStr("name") }
            val arts = o.optStr("artistString")
            if (strictArtist) {
                if (!app.soniva.player.LocalTrackMeta.isTitleArtistMatch(name, arts, title, artist)) continue
            } else {
                if (!fuzzyMatch(name, title)) continue
                val cDur = o.optInt("lengthSeconds", 0)
                val durOk = song.durationSec > 0 && cDur > 0 && abs(cDur - song.durationSec) <= 8
                val artOk = artist.isEmpty() || fuzzyMatch(arts, artist)
                if (!durOk && !artOk) continue
            }
            extractVocaDbLyrics(o)?.let { return it }
        }
        return null
    }

    private fun extractVocaDbLyrics(songObj: JSONObject): String? {
        val arr = songObj.optJSONArray("lyrics") ?: return null
        if (arr.length() == 0) return null
        val list = ArrayList<Triple<String, String, String>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(Triple(o.optStr("translationType"), o.optStr("cultureCode"), o.optStr("value")))
        }
        return LrcParser.pickVocaDbLyric(list)
    }

    // ---------------- SoundCloud / Local -> YouTube Music cross-lookup ----------------

    private fun crossLookupOnYtm(title: String, artist: String, durationSec: Int, strictArtist: Boolean = false): Pair<LyricsResult?, Pair<String, String>?>? {
        if (strictArtist && (title.isBlank() || artist.isBlank())) return null
        val q = if (artist.isNotEmpty()) "$artist $title" else title
        val items = YTM.search(q, null).items.filterIsInstance<Song>()
        val match = items.firstOrNull { cand ->
            val durOk = durationSec <= 0 || cand.durationSec <= 0 || abs(cand.durationSec - durationSec) <= 8
            if (strictArtist) {
                durOk && app.soniva.player.LocalTrackMeta.isTitleArtistMatch(cand.title, cand.artistText, title, artist)
            } else {
                val tOk = fuzzyMatch(cand.title, title)
                val aOk = artist.isEmpty() || fuzzyMatch(cand.artistText, artist)
                tOk && durOk && (aOk || (durationSec > 0 && cand.durationSec > 0 && abs(cand.durationSec - durationSec) <= 4))
            }
        } ?: return null
        val watch = YTM.next(match.videoId, null)
        val lid = watch.lyricsId
        val subText = if (strictArtist) try { fetchSubekashi(match.videoId) } catch (_: Throwable) { null } else null
        if (!lid.isNullOrEmpty()) {
            try {
                val timed = YTM.timedLyrics(lid)
                if (timed != null && timed.first.isNotEmpty()) {
                    val base = LyricsResult(LyricsSource.YTM_SYNCED, timed.first, "", timed.second)
                    return LrcParser.resolveSubekashiRule(base, subText, null) to null
                }
            } catch (_: Throwable) { }
        }
        if (!subText.isNullOrBlank()) {
            return LrcParser.resolveSubekashiRule(null, subText, null) to null
        }
        val plain = if (!lid.isNullOrEmpty()) try { YTM.lyrics(lid) } catch (_: Throwable) { null } else null
        return if (plain != null && plain.first.isNotBlank()) null to plain else null
    }

    // ---------------- helpers ----------------

    private fun fuzzyMatch(a: String, b: String): Boolean = LrcParser.fuzzyMatch(a, b)

    private fun httpString(url: String, ua: String, referer: String? = null): String? {
        val rb = Request.Builder().url(url).header("User-Agent", ua)
        if (referer != null) rb.header("Referer", referer)
        apiClient.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) return null
            return r.body()?.string()
        }
    }

    private fun httpJsonObj(url: String, ua: String, referer: String? = null): JSONObject? {
        val s = httpString(url, ua, referer)?.trim().orEmpty()
        return if (s.startsWith("{")) JSONObject(s) else null
    }

    private fun httpJsonArr(url: String, ua: String, referer: String? = null): JSONArray? {
        val s = httpString(url, ua, referer)?.trim().orEmpty()
        return if (s.startsWith("[")) JSONArray(s) else null
    }
}
