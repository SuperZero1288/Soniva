package app.soniva.net

import android.annotation.TargetApi
import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.soniva.App
import app.soniva.MainActivity
import app.soniva.Prefs
import app.soniva.ui.ColorMath
import app.soniva.ui.Ic
import app.soniva.ui.M3Dialog
import app.soniva.ui.MATCH
import app.soniva.ui.Shape
import app.soniva.ui.Theme
import app.soniva.ui.Type
import app.soniva.ui.bgd
import app.soniva.ui.dp
import app.soniva.ui.flp
import app.soniva.ui.lp
import app.soniva.ui.shape
import app.soniva.ui.text
import app.soniva.ui.vbox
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
    ) : Comparable<ParsedVersion> {
        val maturity: Int get() = channels.indexOf(channel)
        val channelLabel: String get() = if (channel.isEmpty()) "STABLE" else channel.uppercase()
        val prereleaseChip: String? get() = when {
            channel.isEmpty() -> null
            revision > 0 -> "${channel.uppercase()} $revision"
            else -> channel.uppercase()
        }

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
            val core = displayCanonicalCore()
            return if (channel.isEmpty()) core else "$core-$channel.$revision"
        }

        /** User-facing FORM core string with 2/2/3 minimum digit widths and no prerelease suffix (e.g. FORM 01.04.002). */
        fun displayFormCore(includePrefix: Boolean = true): String {
            val widths = intArrayOf(2, 2, 3)
            val core = (0 until 3).joinToString(".") { i ->
                (parts.getOrNull(i) ?: 0).toString().padStart(widths[i], '0')
            }
            return if (includePrefix) "FORM $core" else core
        }

        /** User-facing FORM display string with 2/2/3 minimum digit widths (e.g. FORM 01.04.002-beta.1). */
        fun displayForm(includePrefix: Boolean = true): String {
            val core = displayFormCore(includePrefix = false)
            val body = if (channel.isEmpty()) core else "$core-$channel.$revision"
            return if (includePrefix) "FORM $body" else body
        }

        fun display(asForm: Boolean): String = if (asForm) displayForm() else displayCanonical()
    }

    /**
     * Parses either an Android FORM display string (`FORM 00.01.000-beta.1`), a padded FORM GitHub
     * tag (`FORM-00.01.000-beta.1`), or a canonical SemVer release tag (`0.1.0-beta.1`, `v0.1.0-beta.1`).
     * Enforces FORM 1.0 rules: 2+/2+/3+ widths with `FORM ` / `FORM-`, no leading zeroes in canonical
     * SemVer, and N >= 1 for prerelease identifiers (`dev.N`, `alpha.N`, `beta.N`, `rc.N`).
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
        return if (t.startsWith("FORM ") || t.startsWith("v", ignoreCase = true)) t else "v$t"
    }

    /** Compact version text for tight UI tiles (omits `FORM ` prefix when surrounding UI identifies FORM). */
    fun formatCompact(ver: String): String {
        val t = ver.trim()
        return if (t.startsWith("FORM ")) t.removePrefix("FORM ") else formatDisplay(t)
    }

    /**
     * Splits a version string into its clean base version (no inline `-beta.1` suffix) and an optional
     * prerelease chip label (e.g. `"BETA 1"`, `"ALPHA 2"`, `"DEV 12"`, `"RC 1"`). Stable builds return `chip = null`.
     */
    fun splitDisplay(ver: String, compact: Boolean = false, addVPrefix: Boolean = true): VersionBadge {
        val t = ver.trim()
        val isForm = t.startsWith("FORM ")
        val parsed = parseVersion(t)
        if (parsed != null) {
            val base = when {
                isForm -> parsed.displayFormCore(includePrefix = !compact)
                compact -> parsed.displayCanonicalCore()
                addVPrefix -> if (t.startsWith("v", ignoreCase = true)) "v${parsed.displayCanonicalCore()}" else "v${parsed.displayCanonicalCore()}"
                else -> if (t.startsWith("v", ignoreCase = true)) "v${parsed.displayCanonicalCore()}" else parsed.displayCanonicalCore()
            }
            return VersionBadge(base = base, chip = parsed.prereleaseChip, channel = parsed.channel)
        }
        val loose = loosePrereleaseRegex.matchEntire(t)
        if (loose != null) {
            val rawBase = loose.groupValues[1].trim()
            val ch = loose.groupValues[2].lowercase()
            val rev = loose.groupValues[3]
            val base = when {
                rawBase.startsWith("FORM ") -> if (compact) rawBase.removePrefix("FORM ") else rawBase
                compact -> rawBase.removePrefix("v").removePrefix("V")
                addVPrefix -> formatDisplay(rawBase)
                else -> rawBase
            }
            val chip = if (rev.isNotEmpty()) "${ch.uppercase()} $rev" else ch.uppercase()
            return VersionBadge(base = base, chip = chip, channel = ch)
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

    fun showAvailableDialog(
        act: MainActivity,
        avail: GitHubUpdater.UpdateResult.Available,
        installedDisplay: String,
        allowSkip: Boolean = false,
    ) {
        if (!isAlive(act) || updateDialogOpen) return
        updateDialogOpen = true
        val nextDisp = GitHubUpdater.formatDisplay(avail.version)
        val sizeNote = if (avail.apkSizeBytes > 0L) {
            String.format(Locale.US, "（APK: %.1f MB）", avail.apkSizeBytes / (1024.0 * 1024.0))
        } else ""
        val notesPreview = avail.notes.take(500).let { if (avail.notes.length > 500) "$it…" else it }
        val bodyMsg = buildString {
            append("新しいバージョン $nextDisp が公開されています$sizeNote\n現在: $installedDisplay")
            if (notesPreview.isNotEmpty()) append("\n\n").append(notesPreview)
        }
        val dlg = M3Dialog(act)
            .icon(Ic.REFRESH)
            .title("アップデートがあります")
            .message(bodyMsg)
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
