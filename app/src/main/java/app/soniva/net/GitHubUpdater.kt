package app.soniva.net

import android.annotation.TargetApi
import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.soniva.App
import app.soniva.AppTheme
import app.soniva.MainActivity
import app.soniva.Prefs
import app.soniva.ui.ColorMath
import app.soniva.ui.Fonts
import app.soniva.ui.Ic
import app.soniva.ui.M3Dialog
import app.soniva.ui.MATCH
import app.soniva.ui.Shape
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.WRAP
import app.soniva.ui.bgd
import app.soniva.ui.dp
import app.soniva.ui.dpf
import app.soniva.ui.flp
import app.soniva.ui.hbox
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.text
import app.soniva.ui.vbox
import app.soniva.ui.versionChannelChip
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Checks GitHub Releases for SuperZero1288/Soniva and downloads/launches attached release APKs.
 * Pure-Kotlin version comparison, JSON parsing, and asset selection are directly JVM-testable.
 */
object GitHubUpdater {
    const val REPOSITORY = "SuperZero1288/Soniva"
    const val RELEASES_PAGE_URL = "https://github.com/$REPOSITORY/releases"
    private const val API_RELEASES_URL = "https://api.github.com/repos/$REPOSITORY/releases?per_page=15"
    private const val TRUSTED_DOWNLOAD_PREFIX = "https://github.com/$REPOSITORY/releases/download/"
    private const val MAX_JSON_BYTES = 512 * 1024
    internal const val AUTHORITY = "app.soniva.apkprovider"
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

    fun evaluateReleases(installedVersion: String, releases: List<ReleaseInfo>): UpdateResult {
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
        val apk = pickBestApkAsset(latestRel.assets)
        val safeTag = java.net.URLEncoder.encode(latestRel.tag, "UTF-8").replace("+", "%20")
        return UpdateResult.Available(
            version = latestVer.display(useForm),
            tag = latestRel.tag,
            title = latestRel.title,
            notes = latestRel.body,
            htmlUrl = "https://github.com/$REPOSITORY/releases/tag/$safeTag",
            apkUrl = apk?.downloadUrl,
            apkName = apk?.name,
            apkSizeBytes = apk?.sizeBytes ?: 0L,
        )
    }

    internal fun mapHttpFailure(code: Int, remaining: String?, retryAfter: String?): UpdateResult = when {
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

    /** Blocking network check. Call from a background thread (App.io). */
    fun checkForUpdate(installedVersion: String): UpdateResult = try {
        val req = Request.Builder()
            .url(API_RELEASES_URL)
            .header("User-Agent", "Soniva-Android/$installedVersion")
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
            evaluateReleases(installedVersion, releases)
        }
    } catch (t: Throwable) {
        UpdateResult.Failed(t.message ?: "ネットワークエラー")
    }

    /** Blocking APK download to cacheDir/updates with progress callback & cancellation. */
    fun downloadApk(
        ctx: Context,
        apkUrl: String,
        apkName: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean,
    ): File {
        if (!isTrustedDownloadUrl(apkUrl)) throw IOException("許可されていないダウンロード URL です")
        val safeName = apkName.replace(Regex("[^A-Za-z0-9._-]"), "_").let {
            if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk"
        }
        val dir = updatesDir(ctx)
        dir.listFiles()?.forEach { f -> if (f.isFile) f.delete() }
        val tmp = File(dir, "$safeName.part")
        val outFile = File(dir, safeName)
        val req = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "Soniva-Android")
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

    /**
     * Launches Android's system package installer for [apkFile].
     * Returns false if Android 8+ "Install unknown apps" permission needs to be granted first (opens system settings).
     */
    fun launchInstaller(act: Activity, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !Api26InstallPerm.canInstall(act)) {
            Api26InstallPerm.openSettings(act)
            return false
        }
        val uri: Uri = if (Build.VERSION.SDK_INT >= 24) {
            Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(apkFile.name)
                .build()
        } else {
            // Legacy API 14–23 package installer requires a world-readable file URI in external cache when available.
            val extDir = act.externalCacheDir
            val target = if (extDir != null) {
                val copy = File(extDir, apkFile.name)
                try {
                    apkFile.copyTo(copy, overwrite = true)
                    copy.setReadable(true, false)
                    copy
                } catch (_: Throwable) {
                    apkFile.setReadable(true, false)
                    apkFile
                }
            } else {
                apkFile.setReadable(true, false)
                apkFile
            }
            Uri.fromFile(target)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        act.startActivity(intent)
        return true
    }

    internal fun updatesDir(ctx: Context): File = File(ctx.cacheDir, "updates").apply { mkdirs() }
}

/** Lightweight zero-dependency Markdown parser for GitHub Release notes (JVM unit-tested). */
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
            if (ch == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flushPlain()
                    out.add(Span(text.substring(i + 1, end), bold = bold, italic = italic, code = true))
                    i = end + 1
                    continue
                }
            }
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

@TargetApi(26)
private object Api26InstallPerm {
    fun canInstall(act: Activity): Boolean = act.packageManager.canRequestPackageInstalls()
    fun openSettings(act: Activity) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${act.packageName}")
        }
        act.startActivity(intent)
    }
}

@TargetApi(17)
private object Api17Destroyed {
    fun isDestroyed(act: Activity): Boolean = act.isDestroyed
}

/** Shared Android update UI (automatic startup check, update-available dialog, APK download & installer launch). */
object UpdateUi {
    @Volatile private var autoCheckedThisProcess = false
    @Volatile private var updateDialogOpen = false
    @Volatile var latestAvailable: GitHubUpdater.UpdateResult.Available? = null

    private fun isAlive(act: Activity): Boolean =
        !act.isFinishing && (Build.VERSION.SDK_INT < 17 || !Api17Destroyed.isDestroyed(act))

    fun openUrlExternal(act: MainActivity, url: String) {
        try {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            act.snack("ブラウザを開けませんでした")
        }
    }

    /** Silently checks GitHub Releases once per launch when auto-check is enabled and the cooldown has elapsed. */
    fun runAutoCheckIfDue(act: MainActivity) {
        if (autoCheckedThisProcess || !isAlive(act)) return
        val now = System.currentTimeMillis()
        if (!GitHubUpdater.shouldAutoCheck(Prefs.autoUpdateCheck, Prefs.lastAutoUpdateCheckMs, now)) return
        autoCheckedThisProcess = true
        val installedRaw = App.versionName(act)
        val installedDisplay = GitHubUpdater.formatDisplay(installedRaw)
        val actRef = WeakReference(act)
        App.bg({ GitHubUpdater.checkForUpdate(installedRaw) }) { res ->
            val u = res.getOrNull() ?: return@bg
            if (GitHubUpdater.shouldRecordCheckTimestamp(u)) {
                Prefs.lastAutoUpdateCheckMs = System.currentTimeMillis()
            }
            when (u) {
                is GitHubUpdater.UpdateResult.Available -> latestAvailable = u
                is GitHubUpdater.UpdateResult.UpToDate -> latestAvailable = null
                else -> {}
            }
            val notify = GitHubUpdater.shouldNotifyAutoUpdate(u, Prefs.skippedUpdateTag) ?: return@bg
            val host = actRef.get() ?: return@bg
            if (!isAlive(host) || host.supernovaOverlay != null || !Prefs.autoUpdateCheck) return@bg
            showAvailableDialog(host, notify, installedDisplay, allowSkip = true)
        }
    }

    private fun buildSpannable(
        act: MainActivity,
        spans: List<ReleaseNotesMarkdown.Span>,
        sch: app.soniva.ui.Scheme,
    ): Pair<SpannableStringBuilder, Boolean> {
        val sb = SpannableStringBuilder()
        var hasLinks = false
        val codeBg = ColorMath.withAlpha(sch.onSurfaceVariant, if (sch.dark) 0.22f else 0.14f)
        val linkCol = if (AppTheme.isEverything()) sch.onSurface else sch.primary
        for (sp in spans) {
            val start = sb.length
            sb.append(if (sp.code) " ${sp.text} " else sp.text)
            val end = sb.length
            val style = when {
                sp.bold && sp.italic -> Typeface.BOLD_ITALIC
                sp.bold -> Typeface.BOLD
                sp.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (style != Typeface.NORMAL) {
                sb.setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (sp.bold && sp.linkUrl == null) {
                sb.setSpan(ForegroundColorSpan(sch.onSurface), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (sp.code) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(codeBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(sch.onSurface), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val url = sp.linkUrl
            if (url != null) {
                hasLinks = true
                sb.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) { openUrlExternal(act, url) }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = linkCol
                            ds.isUnderlineText = true
                        }
                    },
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        return sb to hasLinks
    }

    private fun buildMarkdownView(
        act: MainActivity,
        notes: String,
        htmlUrl: String,
        sch: app.soniva.ui.Scheme,
    ): View? {
        val parsed = ReleaseNotesMarkdown.parse(notes, maxBlocks = 40)
        if (parsed.blocks.isEmpty()) return null
        val isEv = AppTheme.isEverything()
        val headingCol = if (isEv) sch.onSurface else sch.primary
        val notesBg = ColorMath.withAlpha(sch.surfaceContainerLowest, if (sch.dark) 0.50f else 0.72f)

        fun styledText(spans: List<ReleaseNotesMarkdown.Span>, type: Type, color: Int, boldBase: Boolean = false): TextView {
            val (spanned, hasLinks) = buildSpannable(act, spans, sch)
            return act.text(spanned, type, color) {
                setLineSpacing(dpf(3f), 1f)
                if (boldBase) {
                    typeface = Fonts.weight(700)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                }
                if (hasLinks) {
                    movementMethod = LinkMovementMethod.getInstance()
                    highlightColor = Color.TRANSPARENT
                }
            }
        }

        return act.vbox {
            bgd = shape(notesBg, Shape.L)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            parsed.blocks.forEachIndexed { idx, block ->
                val topGap = if (idx == 0) 0 else when (block) {
                    is ReleaseNotesMarkdown.Block.Heading -> dp(12)
                    is ReleaseNotesMarkdown.Block.Divider -> dp(8)
                    is ReleaseNotesMarkdown.Block.Paragraph -> dp(8)
                    is ReleaseNotesMarkdown.Block.CodeBlock -> dp(8)
                    is ReleaseNotesMarkdown.Block.Bullet, is ReleaseNotesMarkdown.Block.Numbered -> dp(5)
                }
                when (block) {
                    is ReleaseNotesMarkdown.Block.Heading -> {
                        val tp = if (block.level <= 2) Type.TitleSmall else Type.LabelLarge
                        addView(styledText(block.spans, tp, headingCol, boldBase = true), lp(MATCH, WRAP, t = topGap))
                    }
                    is ReleaseNotesMarkdown.Block.Paragraph -> {
                        addView(styledText(block.spans, Type.BodySmall, sch.onSurfaceVariant), lp(MATCH, WRAP, t = topGap))
                    }
                    is ReleaseNotesMarkdown.Block.Bullet -> {
                        val marker = if (block.indent > 0) "◦" else "•"
                        val indentPx = dp(block.indent * 14)
                        val row = act.hbox(Gravity.TOP) {
                            addView(
                                act.text(marker, Type.BodySmall, headingCol) {
                                    typeface = Fonts.weight(700)
                                    setLineSpacing(dpf(3f), 1f)
                                },
                                lp(WRAP, WRAP, r = dp(7)),
                            )
                            addView(styledText(block.spans, Type.BodySmall, sch.onSurfaceVariant), lp(0, WRAP, 1f))
                        }
                        addView(row, lp(MATCH, WRAP, l = indentPx, t = topGap))
                    }
                    is ReleaseNotesMarkdown.Block.Numbered -> {
                        val indentPx = dp(block.indent * 14)
                        val row = act.hbox(Gravity.TOP) {
                            addView(
                                act.text("${block.number}.", Type.BodySmall, headingCol) {
                                    typeface = Fonts.weight(700)
                                    setLineSpacing(dpf(3f), 1f)
                                },
                                lp(WRAP, WRAP, r = dp(6)),
                            )
                            addView(styledText(block.spans, Type.BodySmall, sch.onSurfaceVariant), lp(0, WRAP, 1f))
                        }
                        addView(row, lp(MATCH, WRAP, l = indentPx, t = topGap))
                    }
                    is ReleaseNotesMarkdown.Block.CodeBlock -> {
                        val box = act.text(block.code, Type.BodySmall, sch.onSurface) {
                            typeface = Typeface.MONOSPACE
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            bgd = shape(ColorMath.withAlpha(sch.onSurfaceVariant, if (sch.dark) 0.16f else 0.10f), Shape.M)
                        }
                        addView(box, lp(MATCH, WRAP, t = topGap))
                    }
                    ReleaseNotesMarkdown.Block.Divider -> {
                        addView(
                            View(act).apply { setBackgroundColor(ColorMath.withAlpha(sch.outlineVariant, 0.35f)) },
                            lp(MATCH, 1, t = topGap, b = dp(4)),
                        )
                    }
                }
            }
            if (parsed.truncated) {
                val more = act.text("続きは GitHub で見る", Type.LabelMedium, headingCol) {
                    typeface = Fonts.weight(600)
                    setOnClickListener { openUrlExternal(act, htmlUrl) }
                }
                addView(more, lp(WRAP, WRAP, t = dp(10)))
            }
        }
    }

    fun showAvailableDialog(
        act: MainActivity,
        avail: GitHubUpdater.UpdateResult.Available,
        installedDisplay: String,
        allowSkip: Boolean = false,
    ) {
        if (!isAlive(act) || updateDialogOpen) return
        updateDialogOpen = true
        val sch = Theme.scheme
        val nextBadge = GitHubUpdater.splitDisplay(avail.version, compact = false)
        val sizeText = if (avail.apkSizeBytes > 0L) {
            String.format(Locale.US, "APK %.1f MB", avail.apkSizeBytes / (1024.0 * 1024.0))
        } else ""
        val metaLine = buildString {
            append("現在: $installedDisplay")
            if (sizeText.isNotEmpty()) append("  •  ").append(sizeText)
        }

        val headerBox = act.vbox(Gravity.CENTER_HORIZONTAL) {
            val verPill = act.hbox(Gravity.CENTER_VERTICAL) {
                setPadding(dp(12), dp(5), dp(12), dp(5))
                bgd = shape(ColorMath.withAlpha(sch.primaryContainer, 0.90f), Shape.FULL)
                addView(act.text(nextBadge.base, Type.LabelLarge, sch.onPrimaryContainer, 1) {
                    typeface = Fonts.weight(700)
                    if (App.sdk < 21) paint.isFakeBoldText = true
                })
                nextBadge.chip?.let { chip ->
                    addView(versionChannelChip(act, chip, nextBadge.channel, compact = true, onContainer = true), lp(WRAP, WRAP, l = dp(6)))
                }
            }
            addView(verPill, lp(WRAP, WRAP, b = dp(6)))
            addView(act.text(metaLine, Type.BodySmall, sch.onSurfaceVariant, 1) { gravity = Gravity.CENTER }, lp(MATCH, WRAP))
            buildMarkdownView(act, avail.notes, avail.htmlUrl, sch)?.let { md ->
                addView(md, lp(MATCH, WRAP, t = dp(14)))
            }
        }

        val dlg = M3Dialog(act)
            .icon(Ic.REFRESH)
            .title("アップデートがあります", centered = true, bold = true)
            .view(headerBox)
            .onDismiss { updateDialogOpen = false }

        if (allowSkip) {
            dlg.button("スキップ") { d ->
                Prefs.skippedUpdateTag = avail.tag
                d.dismiss()
            }
            dlg.button("あとで") { it.dismiss() }
        } else {
            dlg.button("閉じる") { it.dismiss() }
            if (avail.apkUrl != null) {
                dlg.button("GitHub") { d -> d.dismiss(); openUrlExternal(act, avail.htmlUrl) }
            }
        }

        if (avail.apkUrl != null) {
            dlg.button("更新する", primary = true) { d ->
                d.dismiss()
                startApkDownloadAndInstall(act, avail)
            }
        } else {
            dlg.button("GitHub で開く", primary = true) { d ->
                d.dismiss()
                openUrlExternal(act, avail.htmlUrl)
            }
        }
        try {
            dlg.show()
        } catch (_: Throwable) {
            updateDialogOpen = false
        }
    }

    fun startApkDownloadAndInstall(act: MainActivity, avail: GitHubUpdater.UpdateResult.Available) {
        val apkUrl = avail.apkUrl ?: run { openUrlExternal(act, avail.htmlUrl); return }
        val apkName = avail.apkName ?: "Soniva-${avail.tag}.apk"
        var cancelled = false
        val sch = Theme.scheme
        val pctTv = act.text("接続中…", Type.BodyMedium, sch.onSurfaceVariant)
        val barTrack = FrameLayout(act).apply {
            bgd = shape(ColorMath.withAlpha(sch.onSurfaceVariant, 0.20f), Shape.FULL)
        }
        val barFill = View(act).apply {
            bgd = shape(sch.primary, Shape.FULL)
        }
        barTrack.addView(barFill, flp(0, MATCH, Gravity.START))
        val contentBox = act.vbox {
            addView(pctTv, lp(b = dp(10)))
            addView(barTrack, lp(MATCH, dp(8)))
        }
        val dlDlg = M3Dialog(act)
            .icon(Ic.REFRESH)
            .title("${GitHubUpdater.formatDisplay(avail.version)} をダウンロード中")
            .view(contentBox)
            .button("キャンセル") { d ->
                cancelled = true
                d.dismiss()
            }
            .onDismiss { cancelled = true }
        dlDlg.show()

        val actRef = WeakReference(act)
        App.io.execute {
            var lastUiMs = 0L
            val result = runCatching {
                GitHubUpdater.downloadApk(
                    ctx = act.applicationContext,
                    apkUrl = apkUrl,
                    apkName = apkName,
                    onProgress = { done, total ->
                        val now = SystemClock.uptimeMillis()
                        if (now - lastUiMs < 80L && done < total) return@downloadApk
                        lastUiMs = now
                        App.main.post {
                            if (cancelled) return@post
                            val doneMb = done / (1024.0 * 1024.0)
                            if (total > 0L) {
                                val totMb = total / (1024.0 * 1024.0)
                                val frac = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                pctTv.text = String.format(Locale.US, "%.1f / %.1f MB (%d%%)", doneMb, totMb, (frac * 100f).toInt())
                                val tw = barTrack.width
                                if (tw > 0) {
                                    val fl = barFill.layoutParams
                                    fl.width = (tw * frac).toInt().coerceAtLeast(dp(4))
                                    barFill.layoutParams = fl
                                }
                            } else {
                                pctTv.text = String.format(Locale.US, "%.1f MB ダウンロード済み", doneMb)
                            }
                        }
                    },
                    isCancelled = { cancelled },
                )
            }
            App.main.post {
                if (cancelled) return@post
                dlDlg.dismiss()
                val host = actRef.get() ?: return@post
                if (!isAlive(host)) return@post
                result.onSuccess { file ->
                    try {
                        val started = GitHubUpdater.launchInstaller(host, file)
                        if (!started) {
                            host.snack("「不明なアプリのインストール」を許可してからもう一度お試しください")
                        }
                    } catch (_: Throwable) {
                        host.snack("インストーラーを起動できませんでした。GitHub からお試しください")
                        openUrlExternal(host, avail.htmlUrl)
                    }
                }.onFailure { err ->
                    M3Dialog(host)
                        .icon(Ic.INFO)
                        .title("ダウンロードに失敗しました")
                        .message(err.message ?: "ネットワークエラーが発生しました。")
                        .button("閉じる") { it.dismiss() }
                        .button("GitHub で開く", primary = true) { d ->
                            d.dismiss()
                            openUrlExternal(host, avail.htmlUrl)
                        }
                        .show()
                }
            }
        }
    }
}

/** Minimal zero-AndroidX read-only ContentProvider serving downloaded APK files strictly from cacheDir/updates. */
class ApkFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun resolveFile(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("No context")
        val name = uri.lastPathSegment ?: throw FileNotFoundException("Missing file name")
        if (name.contains('/') || name.contains('\\') || name.contains("..") || !name.endsWith(".apk", ignoreCase = true)) {
            throw FileNotFoundException("Invalid APK path")
        }
        val baseDir = GitHubUpdater.updatesDir(ctx).canonicalFile
        val file = File(baseDir, name).canonicalFile
        if (!file.path.startsWith(baseDir.path + File.separator) || !file.isFile) {
            throw FileNotFoundException("APK not found")
        }
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read-only provider")
        return ParcelFileDescriptor.open(resolveFile(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = resolveFile(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val outCols = ArrayList<String>(cols.size)
        val outVals = ArrayList<Any?>(cols.size)
        for (c in cols) {
            when (c) {
                OpenableColumns.DISPLAY_NAME -> { outCols.add(c); outVals.add(file.name) }
                OpenableColumns.SIZE -> { outCols.add(c); outVals.add(file.length()) }
            }
        }
        return MatrixCursor(outCols.toTypedArray(), 1).apply { addRow(outVals.toTypedArray()) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
