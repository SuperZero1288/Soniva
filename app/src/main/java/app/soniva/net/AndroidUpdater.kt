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
import android.provider.OpenableColumns
import android.provider.Settings
import java.io.File
import java.io.FileNotFoundException

/** Android APK download & package installer extensions over core [GitHubUpdater]. */
fun GitHubUpdater.downloadApk(
    ctx: Context,
    apkUrl: String,
    apkName: String,
    onProgress: (downloaded: Long, total: Long) -> Unit,
    isCancelled: () -> Boolean,
): File {
    val safeName = apkName.replace(Regex("[^A-Za-z0-9._-]"), "_").let {
        if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk"
    }
    return downloadAsset(updatesDir(ctx), apkUrl, safeName, onProgress, isCancelled)
}

/**
 * Launches Android's system package installer for [apkFile].
 * Returns false if Android 8+ "Install unknown apps" permission needs to be granted first (opens system settings).
 */
fun GitHubUpdater.launchInstaller(act: Activity, apkFile: File): Boolean {
    if (Build.VERSION.SDK_INT >= 26 && !Api26InstallPerm.canInstall(act)) {
        Api26InstallPerm.openSettings(act)
        return false
    }
    val uri: Uri = if (Build.VERSION.SDK_INT >= 24) {
        Uri.Builder()
            .scheme("content")
            .authority(GitHubUpdater.AUTHORITY)
            .appendPath(apkFile.name)
            .build()
    } else {
        // Legacy API 14-23 package installer requires a world-readable file URI in external cache when available.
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

internal fun GitHubUpdater.updatesDir(ctx: Context): File = File(ctx.cacheDir, "updates").apply { mkdirs() }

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
