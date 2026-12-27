package app.soniva.ui

import app.soniva.AppTheme
import app.soniva.Prefs
import java.util.Calendar


/** Global & per-category background card modes for Home tab sections. */
object HomeCategoryBg {
    const val INHERIT = -1
    const val NONE = 0
    const val ACCENT = 1
    const val GRAY = 2

    fun label(mode: Int): String = when (mode) {
        ACCENT -> "アクセント"
        GRAY -> "グレー"
        NONE -> "なし"
        else -> "共通"
    }

    /** Cycles per-category override in Home Layout editor: INHERIT -> ACCENT -> GRAY -> NONE -> INHERIT. */
    fun nextOverride(cur: Int): Int = when (cur) {
        INHERIT -> ACCENT
        ACCENT -> GRAY
        GRAY -> NONE
        else -> INHERIT
    }

    /** Resolves effective background mode for a category (global default unless overridden). */
    fun resolveEffective(overrideMode: Int, globalMode: Int = Prefs.homeCategoryBg): Int =
        if (overrideMode == INHERIT) globalMode.coerceIn(NONE, GRAY) else overrideMode.coerceIn(NONE, GRAY)

    /** Computes card fill color for ACCENT or GRAY mode (returns 0 for NONE). */
    fun cardFillColor(effectiveMode: Int, s: Scheme, isEverything: Boolean = AppTheme.isEverything(), isGraphite: Boolean = AppTheme.isGraphite()): Int {
        return when (effectiveMode) {
            ACCENT -> when {
                isEverything -> if (s.dark) 0xFF1A1A1E.toInt() else 0xFFEFEFF2.toInt()
                isGraphite -> ColorMath.blend(s.surfaceContainer, s.primary, if (s.dark) 0.14f else 0.09f)
                else -> ColorMath.blend(s.surfaceContainer, s.primaryContainer, if (s.dark) 0.38f else 0.42f)
            }
            GRAY -> if (s.dark) 0xFF1A1B1F.toInt() else 0xFFEDEEF2.toInt()
            else -> 0
        }
    }
}

/**
 * Independent seasonal color & decorative motif system for Home seasonal sections
 * (completely decoupled from the app's accent color / dynamic artwork seed).
 */
object SeasonStyle {
    enum class Season(val jaLabel: String) {
        WINTER("冬"),
        SPRING("春"),
        SUMMER("夏"),
        AUTUMN("秋"),
    }

    data class Palette(
        val season: Season,
        val bgStart: Int,
        val bgEnd: Int,
        val glowColor: Int,
        val accent: Int,
        val chipBg: Int,
        val chipFg: Int,
        val titleColor: Int,
        val subColor: Int,
        val motifColor: Int,
    )

    fun seasonForMonth(monthOneBased: Int): Season = when (monthOneBased) {
        3, 4, 5 -> Season.SPRING
        6, 7, 8 -> Season.SUMMER
        9, 10, 11 -> Season.AUTUMN
        else -> Season.WINTER
    }

    fun currentSeason(): Season = seasonForMonth(Calendar.getInstance().get(Calendar.MONTH) + 1)

    /**
     * Detects whether a Home category/chip title is seasonal and maps it to its Season.
     * Generic seasonal titles ("季節", "シーズン", "今年のアウトロ", "ホリデー", etc.) resolve to the calendar season.
     */
    fun detectSeason(title: String, monthOneBased: Int = Calendar.getInstance().get(Calendar.MONTH) + 1): Season? {
        val raw = title.trim()
        if (raw.isEmpty()) return null
        val t = raw.lowercase()
        return when {
            t.contains("冬") || t.contains("winter") || t.contains("雪") || t.contains("snow") ||
                t.contains("クリスマス") || t.contains("christmas") || t.contains("xmas") ||
                t.contains("ウィンター") || t.contains("ホリデー") || t.contains("holiday") ||
                t.contains("年末") || t.contains("イルミネーション") -> Season.WINTER
            t.contains("春") || t.contains("spring") || t.contains("桜") || t.contains("さくら") ||
                t.contains("sakura") || t.contains("卒業") || t.contains("新生活") -> Season.SPRING
            t.contains("夏") || t.contains("summer") || t.contains("サマー") || t.contains("花火") ||
                t.contains("ビーチ") || t.contains("beach") || t.contains("真夏") -> Season.SUMMER
            t.contains("秋") || t.contains("autumn") || t.contains("fall ") || t == "fall" ||
                t.contains("紅葉") || t.contains("オータム") || t.contains("ハロウィン") || t.contains("halloween") -> Season.AUTUMN
            t.contains("季節") || t.contains("シーズン") || t.contains("seasonal") || t.contains("season") ||
                t.contains("今年のアウトロ") -> seasonForMonth(monthOneBased)
            else -> null
        }
    }

    /** Returns an app-accent-independent decorative seasonal palette for dark or light mode. */
    fun palette(season: Season, dark: Boolean): Palette = when (season) {
        Season.WINTER -> if (dark) Palette(
            season = Season.WINTER,
            bgStart = 0xFF132238.toInt(),
            bgEnd = 0xFF1D3352.toInt(),
            glowColor = 0xFF6BB9F0.toInt(),
            accent = 0xFF8BD0FF.toInt(),
            chipBg = 0x388BD0FF,
            chipFg = 0xFFD9F0FF.toInt(),
            titleColor = 0xFFF2F8FF.toInt(),
            subColor = 0xB8C7E2FA.toInt(),
            motifColor = 0x36BAE3FF,
        ) else Palette(
            season = Season.WINTER,
            bgStart = 0xFFE6F2FC.toInt(),
            bgEnd = 0xFFD4E8FA.toInt(),
            glowColor = 0xFF5CAEE8.toInt(),
            accent = 0xFF1669A8.toInt(),
            chipBg = 0x241669A8,
            chipFg = 0xFF115285.toInt(),
            titleColor = 0xFF0E2438.toInt(),
            subColor = 0xB82B4B6B.toInt(),
            motifColor = 0x361669A8,
        )
        Season.SPRING -> if (dark) Palette(
            season = Season.SPRING,
            bgStart = 0xFF2D1924.toInt(),
            bgEnd = 0xFF422234.toInt(),
            glowColor = 0xFFF49BC0.toInt(),
            accent = 0xFFFFB3D1.toInt(),
            chipBg = 0x38FFB3D1,
            chipFg = 0xFFFFE5F0.toInt(),
            titleColor = 0xFFFFF4F8.toInt(),
            subColor = 0xB8F7D2E2.toInt(),
            motifColor = 0x38FFC4DC,
        ) else Palette(
            season = Season.SPRING,
            bgStart = 0xFFFDEEF4.toInt(),
            bgEnd = 0xFFF8DCE8.toInt(),
            glowColor = 0xFFEB8CB4.toInt(),
            accent = 0xFFC23B72.toInt(),
            chipBg = 0x24C23B72,
            chipFg = 0xFF9E2B59.toInt(),
            titleColor = 0xFF381423.toInt(),
            subColor = 0xB86E344C.toInt(),
            motifColor = 0x34C23B72,
        )
        Season.SUMMER -> if (dark) Palette(
            season = Season.SUMMER,
            bgStart = 0xFF0E2C36.toInt(),
            bgEnd = 0xFF174552.toInt(),
            glowColor = 0xFF47D8DF.toInt(),
            accent = 0xFF6BEAF0.toInt(),
            chipBg = 0x386BEAF0,
            chipFg = 0xFFD9FCFE.toInt(),
            titleColor = 0xFFF0FEFF.toInt(),
            subColor = 0xB8BEEEF0.toInt(),
            motifColor = 0x3470EEF4,
        ) else Palette(
            season = Season.SUMMER,
            bgStart = 0xFFE3F7F9.toInt(),
            bgEnd = 0xFFCBF0F4.toInt(),
            glowColor = 0xFF2BC5CE.toInt(),
            accent = 0xFF0B7B85.toInt(),
            chipBg = 0x240B7B85,
            chipFg = 0xFF086169.toInt(),
            titleColor = 0xFF0B2C30.toInt(),
            subColor = 0xB82A5B61.toInt(),
            motifColor = 0x300B7B85,
        )
        Season.AUTUMN -> if (dark) Palette(
            season = Season.AUTUMN,
            bgStart = 0xFF2F1D14.toInt(),
            bgEnd = 0xFF482B1B.toInt(),
            glowColor = 0xFFED9A53.toInt(),
            accent = 0xFFFFB878.toInt(),
            chipBg = 0x38FFB878,
            chipFg = 0xFFFFEBDA.toInt(),
            titleColor = 0xFFFFF6EE.toInt(),
            subColor = 0xB8F2D4BA.toInt(),
            motifColor = 0x38FFC085,
        ) else Palette(
            season = Season.AUTUMN,
            bgStart = 0xFFFDF0E4.toInt(),
            bgEnd = 0xFFF8DFC8.toInt(),
            glowColor = 0xFFE08B45.toInt(),
            accent = 0xFFB55414.toInt(),
            chipBg = 0x24B55414,
            chipFg = 0xFF8F400D.toInt(),
            titleColor = 0xFF361D0D.toInt(),
            subColor = 0xB86B4126.toInt(),
            motifColor = 0x32B55414,
        )
    }

}

/**
 * Persisted ordering, visibility, and optional per-category background settings for the Home tab.
 * Pure-Kotlin core methods are JVM unit-tested without Android framework dependencies.
 */
object HomeLayoutStore {
    const val ID_PINNED = "__pinned__"
    const val ID_SPEED_DIAL = "__speed_dial__"

    data class Entry(
        val id: String,
        val title: String,
        val source: String = "",
        val hidden: Boolean = false,
        val bgOverride: Int = HomeCategoryBg.INHERIT,
    )

    /** Normalizes a dynamic shelf title into a stable section ID. */
    fun shelfId(title: String): String {
        val norm = title.trim().lowercase().replace(Regex("""\s+"""), " ")
        return "shelf:$norm"
    }

    private fun escJson(s: String): String = buildString(s.length + 4) {
        for (ch in s) when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }

    private fun unescJson(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    '\\', '"', '/' -> { append(n); i += 2 }
                    'n' -> { append('\n'); i += 2 }
                    'r' -> { append('\r'); i += 2 }
                    't' -> { append('\t'); i += 2 }
                    'u' -> if (i + 5 < s.length) {
                        val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                        if (code != null) { append(code.toChar()); i += 6 } else { append(ch); i++ }
                    } else { append(ch); i++ }
                    else -> { append(n); i += 2 }
                }
            } else {
                append(ch); i++
            }
        }
    }

    private val objRx = Regex("""\{([^{}]*)\}""")
    private val strFieldRx = Regex(""""([a-z]+)"\s*:\s*"((?:\\.|[^"\\])*)"""")
    private val boolFieldRx = Regex(""""hidden"\s*:\s*(true|false)""")
    private val intFieldRx = Regex(""""bg"\s*:\s*(-?\d+)""")

    fun parseJson(raw: String): List<Entry> {
        if (raw.isBlank() || raw == "[]") return emptyList()
        return try {
            val out = ArrayList<Entry>()
            val seen = HashSet<String>()
            for (m in objRx.findAll(raw)) {
                val body = m.groupValues[1]
                var id = ""; var title = ""; var source = ""
                for (sf in strFieldRx.findAll(body)) {
                    val v = unescJson(sf.groupValues[2])
                    when (sf.groupValues[1]) {
                        "id" -> id = v.trim()
                        "title" -> title = v.trim()
                        "source" -> source = v
                    }
                }
                if (id.isEmpty() || title.isEmpty() || !seen.add(id)) continue
                val hidden = boolFieldRx.find(body)?.groupValues?.get(1) == "true"
                val bg = (intFieldRx.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: HomeCategoryBg.INHERIT)
                    .coerceIn(HomeCategoryBg.INHERIT, HomeCategoryBg.GRAY)
                out.add(Entry(id = id, title = title, source = source, hidden = hidden, bgOverride = bg))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun toJson(entries: List<Entry>): String = buildString {
        append('[')
        entries.forEachIndexed { idx, e ->
            if (idx > 0) append(',')
            append("{\"id\":\"").append(escJson(e.id))
            append("\",\"title\":\"").append(escJson(e.title))
            append("\",\"source\":\"").append(escJson(e.source))
            append("\",\"hidden\":").append(e.hidden)
            append(",\"bg\":").append(e.bgOverride).append('}')
        }
        append(']')
    }

    /**
     * Merges freshly discovered Home sections into the persisted order:
     * - Preserves user's exact ordering, hidden flags, and bgOverride for all known IDs.
     * - Updates display title/source if refreshed.
     * - Inserts newly discovered sections at the end (or after their natural predecessor if brand-new & saved list was empty).
     */
    fun mergeDiscovered(saved: List<Entry>, discovered: List<Entry>): List<Entry> {
        if (saved.isEmpty()) return discovered.distinctBy { it.id }
        val discById = LinkedHashMap<String, Entry>()
        for (d in discovered) if (!discById.containsKey(d.id)) discById[d.id] = d
        val out = ArrayList<Entry>(saved.size + discById.size)
        val seen = HashSet<String>()
        for (s in saved) {
            if (!seen.add(s.id)) continue
            val fresh = discById[s.id]
            out.add(
                if (fresh != null) s.copy(title = fresh.title, source = fresh.source.ifEmpty { s.source })
                else s
            )
        }
        for ((id, d) in discById) {
            if (seen.add(id)) out.add(d)
        }
        return out
    }

    /** Reorders live Home items according to [entries] and filters out any section marked hidden. */
    fun <T> applyOrder(items: List<Pair<String, T>>, entries: List<Entry>): List<Pair<String, T>> {
        if (items.isEmpty()) return emptyList()
        val entryMap = entries.associateBy { it.id }
        val orderIdx = HashMap<String, Int>(entries.size)
        entries.forEachIndexed { idx, e -> orderIdx[e.id] = idx }
        return items
            .filter { (id, _) -> entryMap[id]?.hidden != true }
            .withIndex()
            .sortedWith(compareBy<IndexedValue<Pair<String, T>>> { orderIdx[it.value.first] ?: Int.MAX_VALUE }.thenBy { it.index })
            .map { it.value }
    }

    fun moveEntry(entries: List<Entry>, id: String, delta: Int): List<Entry> {
        val idx = entries.indexOfFirst { it.id == id }
        val dst = idx + delta
        if (idx < 0 || dst !in entries.indices || idx == dst) return entries
        val next = entries.toMutableList()
        val item = next.removeAt(idx)
        next.add(dst, item)
        return next
    }

    fun list(): List<Entry> = parseJson(Prefs.homeLayoutJson)

    fun save(entries: List<Entry>) {
        Prefs.homeLayoutJson = toJson(entries)
    }

    fun syncDiscovered(discovered: List<Entry>): List<Entry> {
        val merged = mergeDiscovered(list(), discovered)
        save(merged)
        return merged
    }

    fun move(id: String, delta: Int): List<Entry> {
        val next = moveEntry(list(), id, delta)
        save(next)
        return next
    }

    fun setHidden(id: String, hidden: Boolean): List<Entry> {
        val next = list().map { if (it.id == id) it.copy(hidden = hidden) else it }
        save(next)
        return next
    }

    fun cycleBgOverride(id: String): List<Entry> {
        val next = list().map { if (it.id == id) it.copy(bgOverride = HomeCategoryBg.nextOverride(it.bgOverride)) else it }
        save(next)
        return next
    }

    fun isHidden(id: String): Boolean = list().firstOrNull { it.id == id }?.hidden == true

    fun bgOverrideFor(id: String): Int = list().firstOrNull { it.id == id }?.bgOverride ?: HomeCategoryBg.INHERIT

    fun reset() {
        Prefs.homeLayoutJson = "[]"
    }
}
