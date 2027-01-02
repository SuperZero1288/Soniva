package app.soniva.net

import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Checks GitHub Releases for SuperZero1288/Soniva and downloads attached release binaries.
 * Pure-Kotlin FORM 1.0 version comparison, JSON parsing, and asset selection shared across Android and Desktop.
 */
object GitHubUpdater {
    const val REPOSITORY = "SuperZero1288/Soniva"
    const val RELEASES_PAGE_URL = "https://github.com/$REPOSITORY/releases"
    private const val API_RELEASES_URL = "https://api.github.com/repos/$REPOSITORY/releases?per_page=15"
    private const val TRUSTED_DOWNLOAD_PREFIX = "https://github.com/$REPOSITORY/releases/download/"
    private const val MAX_JSON_BYTES = 512 * 1024
    const val AUTHORITY = "app.soniva.apkprovider"
    /** Minimum interval between automatic background update checks (6 hours; stays well under GitHub API limits). */
    const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    sealed class UpdateResult {
        data class Available(
            val version: String,
            val tag: String,
            val title: String,
            val notes: String,
            val htmlUrl: String,
            val apkUrl: String?,
            val apkName: String?,
            val apkSizeBytes: Long,
        ) : UpdateResult()

        data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateResult()
        object NoReleases : UpdateResult()
        object RateLimited : UpdateResult()
        data class Failed(val reason: String) : UpdateResult()
    }

    data class AssetInfo(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
    )

    data class ReleaseInfo(
        val tag: String,
        val title: String,
        val body: String,
        val prerelease: Boolean,
        val draft: Boolean,
        val assets: List<AssetInfo>,
    )

    data class VersionBadge(
        val base: String,
        val chip: String?,
        val channel: String,
    )

    private val channels = listOf("dev", "alpha", "beta", "rc", "")
    // New FORM specification: MAJOR(2+ digits).CHANNEL(beta|rl).REVISION(0|[1-9]*) [-PATCH([1-9]*)]
    private val formV2Regex = Regex(
        """^([0-9]{2,9})\.(beta|rl)\.(0|[1-9][0-9]{0,8})(?:-([1-9][0-9]{0,8}))?$""",
    )
    private val versionRegex = Regex(
        """([0-9]{1,9}(?:\.[0-9]{1,9}){1,3})(?:-(dev|alpha|beta|rc)\.([1-9][0-9]{0,8}))?""",
    )
    private val loosePrereleaseRegex = Regex(
        """^(.*?)-(dev|alpha|beta|rc)(?:\.([0-9]+))?$""",
        RegexOption.IGNORE_CASE,
    )

    data class ParsedVersion(
        val parts: List<Int>,
        val channel: String,
        val revision: Int,
        val formStyle: Boolean = false,
        val majorWidth: Int = 2,
    ) : Comparable<ParsedVersion> {
        val maturity: Int get() = channels.indexOf(channel)
        val channelLabel: String get() = when {
            channel.isEmpty() -> if (formStyle) "RL" else "STABLE"
            else -> channel.uppercase()
        }
        /** Simple release-channel tag for UI chips (e.g. "BETA", never "BETA 6" or "beta.6"). */
        val prereleaseChip: String? get() = if (channel.isEmpty()) null else channel.uppercase()

        override fun compareTo(other: ParsedVersion): Int {
            val len = maxOf(parts.size, other.parts.size, 3)
            for (i in 0 until len) {
                val c = (parts.getOrNull(i) ?: 0).compareTo(other.parts.getOrNull(i) ?: 0)
                if (c != 0) return c
            }
            val mc = maturity.compareTo(other.maturity)
            if (mc != 0) return mc
            return revision.compareTo(other.revision)
        }

        /** Canonical SemVer 2.0.0 core string without prerelease suffix (e.g. 1.4.2, 0.1.0). */
        fun displayCanonicalCore(): String = parts.joinToString(".")

        /** Canonical SemVer 2.0.0 string without FORM prefix or leading zeroes (e.g. 1.4.2, 0.1.0-beta.1). */
        fun displayCanonical(): String {
            if (formStyle) return displayForm(includePrefix = false)
            val core = displayCanonicalCore()
            return if (channel.isEmpty()) core else "$core-$channel.$revision"
        }

        /** User-facing FORM core string (new FORM keeps full `00.beta.6[-patch]`; legacy FORM uses 2/2/3 widths). */
        fun displayFormCore(includePrefix: Boolean = true): String {
            if (formStyle) return displayForm(includePrefix = includePrefix)
            val widths = intArrayOf(2, 2, 3)
            val core = (0 until 3).joinToString(".") { i ->
                (parts.getOrNull(i) ?: 0).toString().padStart(widths[i], '0')
            }
            return if (includePrefix) "FORM $core" else core
        }

        /** User-facing FORM display string (`FORM 00.beta.6`, `FORM 01.rl.0`, `FORM 01.beta.1-1`, or legacy `FORM 01.04.002-beta.1`). */
        fun displayForm(includePrefix: Boolean = true): String {
            val body = if (formStyle) {
                val maj = (parts.getOrNull(0) ?: 0).toString().padStart(majorWidth.coerceAtLeast(2), '0')
                val ch = if (channel.isEmpty()) "rl" else channel
                val rev = parts.getOrNull(1) ?: 0
                val patchSuffix = if (revision > 0) "-$revision" else ""
                "$maj.$ch.$rev$patchSuffix"
            } else {
                val core = displayFormCore(includePrefix = false)
                if (channel.isEmpty()) core else "$core-$channel.$revision"
            }
            return if (includePrefix) "FORM $body" else body
        }

        fun display(asForm: Boolean): String = if (asForm || formStyle) displayForm() else displayCanonical()
    }

    /**
     * Parses a FORM version (`FORM 00.beta.6`, `FORM 01.rl.0`, `FORM 01.beta.1-1`), a FORM GitHub tag
     * (`FORM-00.beta.6`), a legacy FORM 1.0 version/tag (`FORM 00.04.000-beta.2`, `FORM-00.04.000-beta.2`),
     * or a canonical SemVer release tag (`0.1.0-beta.1`, `v1.3.83`).
     */
    fun parseVersion(raw: String, isTag: Boolean = false): ParsedVersion? {
        val trimmed = raw.trim()
        val formPrefix = if (isTag) "FORM-" else "FORM "
        val isForm = trimmed.startsWith(formPrefix)
        val body = when {
            isForm -> trimmed.removePrefix(formPrefix)
            trimmed.startsWith("Soniva-", ignoreCase = true) -> trimmed.substring(7).removePrefix("v").removePrefix("V")
            trimmed.startsWith("v", ignoreCase = true) -> trimmed.substring(1)
            else -> trimmed
        }

        // 1) New FORM specification: MAJOR.CHANNEL.REVISION[-PATCH]
        val fm = formV2Regex.matchEntire(body)
        if (fm != null) {
            val majRaw = fm.groupValues[1]
            val maj = majRaw.toIntOrNull() ?: return null
            val minWidth = maxOf(2, maj.toString().length)
            if (majRaw != maj.toString().padStart(minWidth, '0')) return null
            val chRaw = fm.groupValues[2]
            val rev = fm.groupValues[3].toIntOrNull() ?: return null
            val patch = fm.groupValues[4].toIntOrNull() ?: 0
            // Normative FORM rules: MAJOR 00 allows beta only; 01.beta.0 does not exist (00.beta.x -> 01.rl.0).
            if (maj == 0 && chRaw != "beta") return null
            if (maj == 1 && chRaw == "beta" && rev == 0) return null
            val normChannel = if (chRaw == "rl") "" else chRaw
            return ParsedVersion(
                parts = listOf(maj, rev, 0),
                channel = normChannel,
                revision = patch,
                formStyle = true,
                majorWidth = minWidth,
            )
        }

        // 2) Legacy FORM 1.0 & canonical SemVer 2.0.0 compatibility
        val m = versionRegex.matchEntire(body) ?: return null
        val rawParts = m.groupValues[1].split('.')
        val ch = m.groupValues[2]
        val rev = m.groupValues[3].toIntOrNull() ?: 0
        if (isForm) {
            if (rawParts.size != 3) return null
            val widths = intArrayOf(2, 2, 3)
            for (i in 0..2) {
                if (rawParts[i].length < widths[i]) return null
                val n = rawParts[i].toIntOrNull() ?: return null
                if (rawParts[i] != n.toString().padStart(widths[i], '0')) return null
            }
        } else {
            if (ch.isNotEmpty() && rawParts.size != 3) return null
            for (p in rawParts) {
                if (p.length > 1 && p.startsWith('0')) return null
            }
        }
        val parts = rawParts.mapNotNull { it.toIntOrNull() }
        if (parts.size != rawParts.size || parts.size < 2) return null
        val parsed = ParsedVersion(parts, ch, rev)
        if (isForm && parsed.displayForm(includePrefix = false) != body) return null
        return parsed
    }

    /** Formats a version string for user display without doubling `v` in front of `FORM ...`. */
    fun formatDisplay(ver: String): String {
        val t = ver.trim()
        return when {
            t.startsWith("FORM ") || t.startsWith("v", ignoreCase = true) -> t
            formV2Regex.matches(t) -> "FORM $t"
            else -> "v$t"
        }
    }

    /** Compact version text for tight UI tiles (omits `FORM ` prefix when surrounding UI identifies FORM). */
    fun formatCompact(ver: String): String {
        val t = ver.trim()
        return if (t.startsWith("FORM ")) t.removePrefix("FORM ") else formatDisplay(t)
    }

    /**
     * Splits a version string into its display base (`FORM 00.beta.6` / `00.beta.6` for new FORM, or core for legacy SemVer)
     * and an optional simple channel tag chip (`"BETA"`, `"ALPHA"`, `"DEV"`, `"RC"`). Stable / `rl` builds return `chip = null`.
     */
    fun splitDisplay(ver: String, compact: Boolean = false, addVPrefix: Boolean = true): VersionBadge {
        val t = ver.trim()
        val isForm = t.startsWith("FORM ")
        val parsed = parseVersion(t)
        if (parsed != null) {
            val base = when {
                parsed.formStyle -> parsed.displayForm(includePrefix = !compact && isForm)
                isForm -> parsed.displayFormCore(includePrefix = !compact)
                compact -> parsed.displayCanonicalCore()
                addVPrefix -> "v${parsed.displayCanonicalCore()}"
                else -> if (t.startsWith("v", ignoreCase = true)) "v${parsed.displayCanonicalCore()}" else parsed.displayCanonicalCore()
            }
            return VersionBadge(base = base, chip = parsed.prereleaseChip, channel = parsed.channel)
        }
        val loose = loosePrereleaseRegex.matchEntire(t)
        if (loose != null) {
            val rawBase = loose.groupValues[1].trim()
            val ch = loose.groupValues[2].lowercase()
            val base = when {
                rawBase.startsWith("FORM ") -> if (compact) rawBase.removePrefix("FORM ") else rawBase
                compact -> rawBase.removePrefix("v").removePrefix("V")
                addVPrefix -> formatDisplay(rawBase)
                else -> rawBase
            }
            return VersionBadge(base = base, chip = ch.uppercase(), channel = ch)
        }
        val base = when {
            isForm && compact -> t.removePrefix("FORM ")
            compact -> t.removePrefix("v").removePrefix("V")
            addVPrefix -> formatDisplay(t)
            else -> t
        }
        return VersionBadge(base = base, chip = null, channel = "")
    }

    fun channelLabelOf(ver: String): String = parseVersion(ver)?.channelLabel ?: "STABLE"

    fun isTrustedDownloadUrl(url: String): Boolean =
        url.startsWith(TRUSTED_DOWNLOAD_PREFIX) && !url.contains("..")

    fun pickBestApkAsset(assets: List<AssetInfo>): AssetInfo? {
        val apks = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) && isTrustedDownloadUrl(it.downloadUrl)
        }
        if (apks.isEmpty()) return null
        return apks.maxByOrNull { a ->
            var score = 0
            val low = a.name.lowercase()
            if ("release" in low) score += 20
            if ("universal" in low) score += 10
            if ("soniva" in low) score += 8
            if ("debug" in low) score -= 30
            if ("unsigned" in low) score -= 25
            score
        }
    }

    fun pickBestDesktopAsset(assets: List<AssetInfo>, osName: String = System.getProperty("os.name", "")): AssetInfo? {
        val os = osName.lowercase()
        val exts = when {
            "win" in os -> listOf("-setup.exe", ".exe", ".zip")
            "mac" in os -> listOf(".dmg", ".pkg", ".zip")
            else -> listOf(".appimage", ".deb", ".tar.gz")
        }
        val trusted = assets.filter { isTrustedDownloadUrl(it.downloadUrl) }
        for (ext in exts) {
            val hit = trusted.firstOrNull { it.name.lowercase().endsWith(ext) }
            if (hit != null) return hit
        }
        return null
    }

    fun parseReleasesJson(json: String): List<ReleaseInfo> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return emptyList()
        val arr = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONArray().put(JSONObject(trimmed))
        val out = ArrayList<ReleaseInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val tag = obj.optString("tag_name", "").trim()
            if (tag.isEmpty()) continue
            val title = obj.optString("name", "").trim().ifEmpty { tag }
            val body = obj.optString("body", "").trim()
            val prerelease = obj.optBoolean("prerelease", false)
            val draft = obj.optBoolean("draft", false)
            val assetsArr = obj.optJSONArray("assets")
            val assets = ArrayList<AssetInfo>()
            if (assetsArr != null) {
                for (j in 0 until assetsArr.length()) {
                    val ao = assetsArr.optJSONObject(j) ?: continue
                    val name = ao.optString("name", "").trim()
                    val url = ao.optString("browser_download_url", "").trim()
                    val size = ao.optLong("size", 0L)
                    if (name.isNotEmpty() && url.isNotEmpty()) {
                        assets.add(AssetInfo(name, url, size))
                    }
                }
            }
            out.add(ReleaseInfo(tag, title, body, prerelease, draft, assets))
        }
        return out
    }

    fun evaluateReleases(
        installedVersion: String,
        releases: List<ReleaseInfo>,
        assetPicker: (List<AssetInfo>) -> AssetInfo? = ::pickBestApkAsset,
    ): UpdateResult {
        val useForm = installedVersion.trim().startsWith("FORM ")
        val local = parseVersion(installedVersion) ?: return UpdateResult.Failed("現在のバージョン形式を解析できませんでした")
        val published = releases.filterNot { it.draft }
        if (published.isEmpty()) return UpdateResult.NoReleases

        var malformed = false
        var bestVer: ParsedVersion? = null
        var bestRel: ReleaseInfo? = null
        for (rel in published) {
            val remote = parseVersion(rel.tag, isTag = true)
            if (remote == null || (useForm && remote.parts.size != 3) || rel.prerelease != remote.channel.isNotEmpty()) {
                malformed = true
                continue
            }
            if (remote.maturity < local.maturity) continue
            if (bestVer == null || remote > bestVer || (remote.compareTo(bestVer) == 0 && rel.tag.startsWith("FORM-"))) {
                bestVer = remote
                bestRel = rel
            }
        }
        val latestVer = bestVer ?: return if (malformed) UpdateResult.Failed("リリースタグの形式が不正です") else UpdateResult.NoReleases
        val latestRel = bestRel ?: return UpdateResult.NoReleases
        if (latestVer <= local) {
            return UpdateResult.UpToDate(local.display(useForm), latestVer.display(useForm))
        }
        val asset = assetPicker(latestRel.assets)
        val safeTag = java.net.URLEncoder.encode(latestRel.tag, "UTF-8").replace("+", "%20")
        return UpdateResult.Available(
            version = latestVer.display(useForm),
            tag = latestRel.tag,
            title = latestRel.title,
            notes = latestRel.body,
            htmlUrl = "https://github.com/$REPOSITORY/releases/tag/$safeTag",
            apkUrl = asset?.downloadUrl,
            apkName = asset?.name,
            apkSizeBytes = asset?.sizeBytes ?: 0L,
        )
    }

    fun mapHttpFailure(code: Int, remaining: String?, retryAfter: String?): UpdateResult = when {
        code == 404 -> UpdateResult.NoReleases
        code == 429 || (code == 403 && (remaining == "0" || retryAfter != null)) -> UpdateResult.RateLimited
        else -> UpdateResult.Failed("HTTP $code")
    }

    /** Returns true when an automatic startup check is allowed and the cooldown window has elapsed. */
    fun shouldAutoCheck(
        enabled: Boolean,
        lastCheckedMs: Long,
        nowMs: Long,
        intervalMs: Long = AUTO_CHECK_INTERVAL_MS,
    ): Boolean {
        if (!enabled) return false
        if (lastCheckedMs <= 0L) return true
        val elapsed = nowMs - lastCheckedMs
        return elapsed < 0L || elapsed >= intervalMs
    }

    /** Filters an automatic check result, returning the update only when it is available and not user-skipped. */
    fun shouldNotifyAutoUpdate(result: UpdateResult, skippedTag: String): UpdateResult.Available? =
        (result as? UpdateResult.Available)?.takeIf { it.tag.isNotEmpty() && it.tag != skippedTag }

    /** Avoid stamping cooldown on transient offline/network failures so the next launch retries cleanly. */
    fun shouldRecordCheckTimestamp(result: UpdateResult): Boolean = result !is UpdateResult.Failed

    /** Blocking network check. Call from a background thread (SonivaRuntime.io). */
    fun checkForUpdate(
        installedVersion: String,
        userAgent: String = "Soniva/$installedVersion",
        assetPicker: (List<AssetInfo>) -> AssetInfo? = ::pickBestApkAsset,
    ): UpdateResult = try {
        val req = Request.Builder()
            .url(API_RELEASES_URL)
            .header("User-Agent", userAgent)
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache")
            .build()
        Http.client.newCall(req).execute().use { resp ->
            val code = resp.code()
            if (code != 200) {
                return mapHttpFailure(code, resp.header("X-RateLimit-Remaining"), resp.header("Retry-After"))
            }
            val bodyBytes = resp.body()?.bytes() ?: return UpdateResult.Failed("空のレスポンス")
            if (bodyBytes.size > MAX_JSON_BYTES) return UpdateResult.Failed("レスポンスが大きすぎます")
            val releases = parseReleasesJson(String(bodyBytes, Charsets.UTF_8))
            evaluateReleases(installedVersion, releases, assetPicker)
        }
    } catch (t: Throwable) {
        UpdateResult.Failed(t.message ?: "ネットワークエラー")
    }

    /** Blocking trusted release asset download to [destDir] with progress callback & cancellation. */
    fun downloadAsset(
        destDir: File,
        assetUrl: String,
        fileName: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean,
    ): File {
        if (!isTrustedDownloadUrl(assetUrl)) throw IOException("許可されていないダウンロード URL です")
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        destDir.mkdirs()
        destDir.listFiles()?.forEach { f -> if (f.isFile) f.delete() }
        val tmp = File(destDir, "$safeName.part")
        val outFile = File(destDir, safeName)
        val req = Request.Builder()
            .url(assetUrl)
            .header("User-Agent", "Soniva")
            .header("Accept", "application/octet-stream")
            .build()
        Http.streamClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("ダウンロードに失敗しました (HTTP ${resp.code()})")
            val body = resp.body() ?: throw IOException("空のファイルです")
            val total = body.contentLength()
            var done = 0L
            body.byteStream().use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (isCancelled()) throw IOException("キャンセルされました")
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                    output.flush()
                }
            }
        }
        if (outFile.exists()) outFile.delete()
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
        return outFile
    }
}

/**
 * Lightweight zero-dependency Markdown parser for GitHub Release notes.
 * Pure Kotlin so it is shared cleanly across Android & Desktop and unit-tested on JVM.
 */
object ReleaseNotesMarkdown {
    data class Span(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val linkUrl: String? = null,
    )

    sealed class Block {
        data class Heading(val level: Int, val spans: List<Span>) : Block()
        data class Paragraph(val spans: List<Span>) : Block()
        data class Bullet(val indent: Int, val spans: List<Span>) : Block()
        data class Numbered(val number: String, val indent: Int, val spans: List<Span>) : Block()
        data class CodeBlock(val code: String) : Block()
        object Divider : Block()
    }

    data class ParsedNotes(
        val blocks: List<Block>,
        val truncated: Boolean,
    )

    private val detailsRegex = Regex("""(?is)<details\b[^>]*>.*?</details>""")
    private val brRegex = Regex("""(?i)<br\s*/?>""")
    private val htmlTagRegex = Regex("""</?[a-zA-Z][^>]*>""")
    private val headingRegex = Regex("""^(#{1,3})\s+(.+?)\s*#*$""")
    private val dividerRegex = Regex("""^\s*(?:-{3,}|\*{3,}|_{3,})\s*$""")
    private val bulletRegex = Regex("""^(\s*)[-*•]\s+(.+)$""")
    private val numberedRegex = Regex("""^(\s*)([0-9]{1,3})\.\s+(.+)$""")

    fun parse(raw: String, maxBlocks: Int = 40): ParsedNotes {
        if (raw.isBlank()) return ParsedNotes(emptyList(), false)
        val cleaned = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(detailsRegex, "")
            .replace(brRegex, "\n")
            .replace(htmlTagRegex, "")
            .trim()
        if (cleaned.isEmpty()) return ParsedNotes(emptyList(), false)

        val blocks = ArrayList<Block>()
        var truncated = false
        val paraLines = ArrayList<String>()
        var inCodeFence = false
        val codeLines = ArrayList<String>()

        fun pushBlock(b: Block): Boolean {
            if (blocks.size >= maxBlocks) {
                truncated = true
                return false
            }
            blocks.add(b)
            return true
        }

        fun flushParagraph(): Boolean {
            if (paraLines.isEmpty()) return true
            val text = paraLines.joinToString("\n").trim()
            paraLines.clear()
            if (text.isEmpty()) return true
            return pushBlock(Block.Paragraph(parseInline(text)))
        }

        for (line in cleaned.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                if (!flushParagraph()) break
                if (inCodeFence) {
                    inCodeFence = false
                    val code = codeLines.joinToString("\n").trim()
                    codeLines.clear()
                    if (code.isNotEmpty() && !pushBlock(Block.CodeBlock(code))) break
                } else {
                    inCodeFence = true
                    codeLines.clear()
                }
                continue
            }
            if (inCodeFence) {
                codeLines.add(line)
                continue
            }
            if (trimmed.isEmpty()) {
                if (!flushParagraph()) break
                continue
            }
            if (dividerRegex.matches(trimmed)) {
                if (!flushParagraph()) break
                if (!pushBlock(Block.Divider)) break
                continue
            }
            val hm = headingRegex.matchEntire(trimmed)
            if (hm != null) {
                if (!flushParagraph()) break
                if (!pushBlock(Block.Heading(hm.groupValues[1].length, parseInline(hm.groupValues[2].trim())))) break
                continue
            }
            val bm = bulletRegex.matchEntire(line)
            if (bm != null) {
                if (!flushParagraph()) break
                val indent = if (bm.groupValues[1].length >= 2) 1 else 0
                if (!pushBlock(Block.Bullet(indent, parseInline(bm.groupValues[2].trim())))) break
                continue
            }
            val nm = numberedRegex.matchEntire(line)
            if (nm != null) {
                if (!flushParagraph()) break
                val indent = if (nm.groupValues[1].length >= 2) 1 else 0
                if (!pushBlock(Block.Numbered(nm.groupValues[2], indent, parseInline(nm.groupValues[3].trim())))) break
                continue
            }
            paraLines.add(trimmed)
        }
        if (!truncated) {
            if (inCodeFence && codeLines.isNotEmpty()) {
                val code = codeLines.joinToString("\n").trim()
                if (code.isNotEmpty()) pushBlock(Block.CodeBlock(code))
            } else {
                flushParagraph()
            }
        }
        return ParsedNotes(blocks, truncated)
    }

    fun parseInline(text: String, bold: Boolean = false, italic: Boolean = false): List<Span> {
        val out = ArrayList<Span>()
        val plain = StringBuilder()
        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out.add(Span(plain.toString(), bold = bold, italic = italic))
                plain.setLength(0)
            }
        }
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            // 1) Inline code `...`
            if (ch == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flushPlain()
                    out.add(Span(text.substring(i + 1, end), bold = bold, italic = italic, code = true))
                    i = end + 1
                    continue
                }
            }
            // 2) Markdown link [label](https://...)
            if (ch == '[') {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        val url = text.substring(closeBracket + 2, closeParen).trim()
                        if (url.startsWith("https://") || url.startsWith("http://")) {
                            flushPlain()
                            out.add(Span(label, bold = bold, italic = italic, linkUrl = url))
                            i = closeParen + 1
                            continue
                        }
                    }
                }
            }
            // 3) Bold **...** or __...__
            if (!bold && i + 1 < n && ((ch == '*' && text[i + 1] == '*') || (ch == '_' && text[i + 1] == '_'))) {
                val marker = text.substring(i, i + 2)
                val end = text.indexOf(marker, i + 2)
                if (end > i + 2) {
                    flushPlain()
                    out.addAll(parseInline(text.substring(i + 2, end), bold = true, italic = italic))
                    i = end + 2
                    continue
                }
            }
            // 4) Italic *...* (single asterisk without adjacent spaces)
            if (!italic && ch == '*' && (i + 1 < n && text[i + 1] != '*' && text[i + 1] != ' ')) {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && text[end - 1] != ' ') {
                    flushPlain()
                    out.addAll(parseInline(text.substring(i + 1, end), bold = bold, italic = true))
                    i = end + 1
                    continue
                }
            }
            plain.append(ch)
            i++
        }
        flushPlain()
        return out
    }
}
