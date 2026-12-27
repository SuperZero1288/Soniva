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

    private val channels = listOf("dev", "alpha", "beta", "rc", "")
    private val versionRegex = Regex(
        """([0-9]{1,9}(?:\.[0-9]{1,9}){1,3})(?:-(dev|alpha|beta|rc)\.([1-9][0-9]{0,8}))?""",
    )

    data class ParsedVersion(
        val parts: List<Int>,
        val channel: String,
        val revision: Int,
    ) : Comparable<ParsedVersion> {
        val maturity: Int get() = channels.indexOf(channel)
        val channelLabel: String get() = if (channel.isEmpty()) "STABLE" else channel.uppercase()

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

        /** Canonical SemVer 2.0.0 string without FORM prefix or leading zeroes (e.g. 1.4.2, 0.1.0-beta.1). */
        fun displayCanonical(): String {
            val core = parts.joinToString(".")
            return if (channel.isEmpty()) core else "$core-$channel.$revision"
        }

        /** User-facing FORM display string with 2/2/3 minimum digit widths (e.g. FORM 01.04.002-beta.1). */
        fun displayForm(includePrefix: Boolean = true): String {
            val widths = intArrayOf(2, 2, 3)
            val core = (0 until 3).joinToString(".") { i ->
                (parts.getOrNull(i) ?: 0).toString().padStart(widths[i], '0')
            }
            val body = if (channel.isEmpty()) core else "$core-$channel.$revision"
            return if (includePrefix) "FORM $body" else body
        }

        fun display(asForm: Boolean): String = if (asForm) displayForm() else displayCanonical()
    }

    /**
     * Parses either a FORM display string (`FORM 00.01.000-beta.1`), a padded FORM GitHub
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
