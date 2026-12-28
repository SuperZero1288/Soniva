package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.auth.Accounts
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopDiscordIpc
import app.soniva.desktop.DesktopLogin
import app.soniva.desktop.DesktopWinWmControl
import app.soniva.net.GitHubUpdater
import app.soniva.player.DseeMode
import app.soniva.player.Player
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import java.awt.Desktop
import java.io.File
import java.net.URI
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class LaunchOverlayMode {
    NONE,
    INITIAL_SETUP,
    UPDATE_COMPLETE,
}

/**
 * Pure-Kotlin launch gating & version badge splitter (`SetupActivity.kt` + `MainActivity.kt` port).
 */
object DesktopOnboardingGate {
    const val CURRENT_FORM_VERSION = "FORM $SONIVA_DESKTOP_VERSION"

    fun resolveLaunchOverlay(
        setupDone: Boolean,
        lastAppVersion: String,
        currentFormVersion: String = CURRENT_FORM_VERSION,
    ): LaunchOverlayMode = when {
        !setupDone -> LaunchOverlayMode.INITIAL_SETUP
        lastAppVersion.isNotBlank() && lastAppVersion.trim() != currentFormVersion.trim() -> LaunchOverlayMode.UPDATE_COMPLETE
        else -> LaunchOverlayMode.NONE
    }

    fun splitTransitionBadges(
        previousVersion: String,
        currentFormVersion: String = CURRENT_FORM_VERSION,
    ): Pair<GitHubUpdater.VersionBadge, GitHubUpdater.VersionBadge> {
        val prev = GitHubUpdater.splitDisplay(previousVersion.ifBlank { currentFormVersion }, compact = false)
        val curr = GitHubUpdater.splitDisplay(currentFormVersion, compact = true)
        return prev to curr
    }

    fun buildActiveConfigSummary(): String {
        val parts = ArrayList<String>(5)
        parts.add(
            when (Prefs.serviceMode) {
                ServicePolicy.MODE_SWITCH -> "モード切替"
                ServicePolicy.MODE_SINGLE -> if (Prefs.singleService == 1) "SoundCloud 専用" else "YouTube Music 専用"
                else -> "すべて混ぜる"
            },
        )
        if (ServicePolicy.ytmEnabled()) parts.add("YouTube Music")
        if (ServicePolicy.scEnabled()) parts.add("SoundCloud")
        if (Prefs.localMediaEnabled) parts.add("ローカル音楽")
        if (Prefs.dseeEnabled) parts.add("DSEE ${DseeMode.label(Prefs.dseeMode)}")
        if (Prefs.discordRpc) parts.add("Discord RPC")
        return parts.joinToString(" • ")
    }
}

/**
 * Latest Mobile Update Check Controller (`AndroidUpdater.kt` + `SettingsScreen.kt:2890-3038` port):
 *  - Supports 6-hour throttled silent background auto-check (`runAutoCheckIfDue`) respecting `Prefs.autoUpdateCheck`
 *    and `Prefs.skippedUpdateTag`.
 *  - Supports rich manual check (`runManualCheck`) displaying themed modal feedback for `Available`, `UpToDate`,
 *    `NoReleases`, `RateLimited`, and `Failed` (with Retry).
 *  - Downloads platform desktop installers with live MB/% progress & cancellation.
 */
class DesktopUpdateController {
    var checkingManual by mutableStateOf(false)
        private set
    var dialogResult by mutableStateOf<GitHubUpdater.UpdateResult?>(null)
        private set
    var isAutoPrompt by mutableStateOf(false)
        private set
    var latestAvailable by mutableStateOf<GitHubUpdater.UpdateResult.Available?>(null)
        private set
    var statusSubtitle by mutableStateOf("クリックして最新リリースを確認")
        private set

    var downloading by mutableStateOf(false)
        private set
    var downloadedBytes by mutableStateOf(0L)
        private set
    var totalBytes by mutableStateOf(0L)
        private set
    var downloadError by mutableStateOf<String?>(null)
        private set

    @Volatile private var cancelDownloadFlag = false
    @Volatile private var autoCheckStarted = false

    fun dismissDialog() {
        if (downloading) return
        dialogResult = null
    }

    fun skipCurrentAvailable(tag: String) {
        if (tag.isNotBlank()) {
            Prefs.skippedUpdateTag = tag
            DesktopBootstrap.flushPrefs()
        }
        dialogResult = null
    }

    fun cancelDownload() {
        cancelDownloadFlag = true
    }

    fun runAutoCheckIfDue() {
        if (autoCheckStarted) return
        autoCheckStarted = true
        val now = System.currentTimeMillis()
        if (!GitHubUpdater.shouldAutoCheck(Prefs.autoUpdateCheck, Prefs.lastAutoUpdateCheckMs, now)) return

        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            GitHubUpdater.checkForUpdate(
                installedVersion = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                assetPicker = { GitHubUpdater.pickBestDesktopAsset(it) },
            )
        }) { r ->
            val res = r.getOrNull() ?: return@bg
            if (GitHubUpdater.shouldRecordCheckTimestamp(res)) {
                Prefs.lastAutoUpdateCheckMs = System.currentTimeMillis()
                DesktopBootstrap.flushPrefs()
            }
            if (res is GitHubUpdater.UpdateResult.Available) {
                latestAvailable = res
                statusSubtitle = "新しいバージョン利用可能: ${GitHubUpdater.formatCompact(res.version)}"
            } else if (res is GitHubUpdater.UpdateResult.UpToDate) {
                statusSubtitle = "最新バージョンです"
            }
            val notify = GitHubUpdater.shouldNotifyAutoUpdate(res, Prefs.skippedUpdateTag)
            if (notify != null && dialogResult == null) {
                isAutoPrompt = true
                downloadError = null
                dialogResult = notify
            }
        }
    }

    fun runManualCheck() {
        if (checkingManual || downloading) return
        checkingManual = true
        downloadError = null
        statusSubtitle = "GitHub Releases を確認中…"
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            GitHubUpdater.checkForUpdate(
                installedVersion = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                assetPicker = { GitHubUpdater.pickBestDesktopAsset(it) },
            )
        }) { r ->
            checkingManual = false
            val res = r.getOrNull() ?: GitHubUpdater.UpdateResult.Failed("通信に失敗しました")
            if (GitHubUpdater.shouldRecordCheckTimestamp(res)) {
                Prefs.lastAutoUpdateCheckMs = System.currentTimeMillis()
                DesktopBootstrap.flushPrefs()
            }
            when (res) {
                is GitHubUpdater.UpdateResult.Available -> {
                    latestAvailable = res
                    statusSubtitle = "新バージョン利用可能: ${GitHubUpdater.formatCompact(res.version)}"
                }
                is GitHubUpdater.UpdateResult.UpToDate -> {
                    latestAvailable = null
                    statusSubtitle = "最新バージョンです"
                }
                is GitHubUpdater.UpdateResult.NoReleases -> statusSubtitle = "公開リリースはまだありません"
                is GitHubUpdater.UpdateResult.RateLimited -> statusSubtitle = "API レート制限中（しばらく待って再試行）"
                is GitHubUpdater.UpdateResult.Failed -> statusSubtitle = "確認失敗: ${res.reason}"
            }
            isAutoPrompt = false
            dialogResult = res
        }
    }

    fun startDownloadAndInstall(avail: GitHubUpdater.UpdateResult.Available, snack: SonivaSnackController) {
        val url = avail.apkUrl
        val name = avail.apkName
        if (url.isNullOrBlank() || name.isNullOrBlank()) {
            openBrowserUrl(avail.htmlUrl, snack)
            return
        }
        if (downloading) return
        downloading = true
        downloadedBytes = 0L
        totalBytes = avail.apkSizeBytes
        downloadError = null
        cancelDownloadFlag = false

        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            GitHubUpdater.downloadAsset(
                destDir = File(SonivaRuntime.cacheDir, "updates"),
                assetUrl = url,
                fileName = name,
                onProgress = { done, total ->
                    SonivaRuntime.ui {
                        downloadedBytes = done
                        if (total > 0L) totalBytes = total
                    }
                },
                isCancelled = { cancelDownloadFlag },
            )
        }) { dr ->
            downloading = false
            dr.onSuccess { file ->
                dialogResult = null
                val low = file.name.lowercase()
                if (low.endsWith(".exe")) {
                    try {
                        ProcessBuilder(file.absolutePath, "/silent", "/relaunch").start()
                        DesktopBootstrap.flushPrefs()
                        try { Player.stop() } catch (_: Throwable) { }
                        kotlin.system.exitProcess(0)
                    } catch (t: Throwable) {
                        snack.show("インストーラーを起動できませんでした: ${t.message}")
                    }
                } else {
                    try {
                        Desktop.getDesktop().open(file)
                        snack.show("ダウンロード完了: ${file.name}")
                    } catch (_: Throwable) {
                        try { Desktop.getDesktop().open(file.parentFile) } catch (_: Throwable) { }
                    }
                }
            }.onFailure { err ->
                if (!cancelDownloadFlag) {
                    downloadError = err.message ?: "ダウンロードに失敗しました"
                }
            }
        }
    }

    fun openBrowserUrl(url: String, snack: SonivaSnackController) {
        try {
            Desktop.getDesktop().browse(URI(url))
        } catch (_: Throwable) {
            snack.show("ブラウザを開けませんでした")
        }
    }
}

/**
 * Latest Mobile Update Check Modal (`UpdateUi` in `AndroidUpdater.kt:125-305` port):
 * Renders `SonivaVersionBadgeRow` channel chips, release notes, live download progress bar, and skip/retry actions!
 */
@Composable
fun SonivaUpdateDialogOverlay(
    controller: DesktopUpdateController,
    snack: SonivaSnackController,
) {
    val res = controller.dialogResult
    val open = res != null
    DesktopModalDepthState.TrackOpen(open)

    val scrimA by animateFloatAsState(if (open) 0.58f else 0f, M3.effectsDefault(), label = "updScrim")
    val cardSc by animateFloatAsState(if (open) 1f else 0.92f, M3.spatialFast(), label = "updScale")
    val cardA by animateFloatAsState(if (open) 1f else 0f, tween(150), label = "updAlpha")
    if (!open && scrimA <= 0.005f) return
    val active = res ?: return

    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val cardShape = RoundedCornerShape(tw.cardRadiusDp.coerceAtLeast(18f).dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = scrimA))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { controller.dismissDialog() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 500.dp)
                .fillMaxWidth(0.90f)
                .graphicsLayer {
                    alpha = cardA
                    scaleX = cardSc
                    scaleY = cardSc
                }
                .shadow(22.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.45f))
                .clip(cardShape)
                .background(cs.surfaceContainerHigh)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.65f), cardShape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (active) {
                is GitHubUpdater.UpdateResult.Available -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier.size(38.dp).clip(CircleShape).background(cs.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                SonivaIcon(Ic.SPARKLE, modifier = Modifier.size(19.dp), tint = cs.onPrimaryContainer)
                            }
                            Column {
                                Text("新しいバージョンがあります", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                                if (active.apkSizeBytes > 0L) {
                                    val mb = active.apkSizeBytes / (1024.0 * 1024.0)
                                    Text(
                                        text = "${active.apkName ?: "インストーラー"} • %.1f MB".format(mb),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (!controller.downloading) {
                            SonivaIconBtn(Ic.CLOSE, size = 32.dp, iconSize = 16.dp) { controller.dismissDialog() }
                        }
                    }

                    // Version transition pill with Mobile channel chips (現在 -> 最新)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(if (tw.graphite > 0.5f) 11.dp else 99.dp))
                            .background(cs.surfaceContainer)
                            .border(1.dp, cs.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(if (tw.graphite > 0.5f) 11.dp else 99.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SonivaVersionBadgeRow(
                            version = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                            compact = false,
                            fontSize = 12.sp,
                            color = cs.onSurfaceVariant,
                        )
                        Text("→", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                        SonivaVersionBadgeRow(
                            version = active.version,
                            compact = true,
                            emphasizedChip = true,
                            fontSize = 12.5.sp,
                            color = cs.onSurface,
                        )
                    }

                    if (active.notes.isNotBlank()) {
                        val notesScroll = rememberScrollState()
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp, max = 180.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(cs.surfaceContainer)
                                .padding(14.dp)
                                .verticalScroll(notesScroll),
                        ) {
                            Text(
                                text = active.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }

                    controller.downloadError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = cs.error)
                    }

                    if (controller.downloading) {
                        val tot = controller.totalBytes
                        val done = controller.downloadedBytes
                        val frac = if (tot > 0L) (done.toFloat() / tot.toFloat()).coerceIn(0f, 1f) else 0f
                        val pct = (frac * 100f).roundToInt()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("アップデートをダウンロード中…", style = MaterialTheme.typography.labelMedium, color = cs.onSurface)
                                Text(
                                    text = if (tot > 0L) "%.1f / %.1f MB (%d%%)".format(done / 1048576.0, tot / 1048576.0, pct)
                                    else "%.1f MB".format(done / 1048576.0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.primary,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(CircleShape)
                                    .background(cs.surfaceContainerHighest),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(frac.coerceAtLeast(0.03f))
                                        .height(7.dp)
                                        .clip(CircleShape)
                                        .background(cs.primary),
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                SonivaPillButton("キャンセル", primary = false, tonal = true) { controller.cancelDownload() }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (controller.isAutoPrompt) {
                                SonivaPillButton("スキップ", primary = false, tonal = false) {
                                    controller.skipCurrentAvailable(active.tag)
                                }
                            } else {
                                SonivaPillButton("GitHub", Ic.SHARE, primary = false, tonal = false) {
                                    controller.openBrowserUrl(active.htmlUrl, snack)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SonivaPillButton("あとで", primary = false, tonal = true) { controller.dismissDialog() }
                                SonivaPillButton(
                                    text = if (active.apkUrl != null) "更新する" else "リリースを開く",
                                    iconPath = Ic.SPARKLE,
                                    primary = true,
                                ) {
                                    controller.startDownloadAndInstall(active, snack)
                                }
                            }
                        }
                    }
                }

                is GitHubUpdater.UpdateResult.UpToDate -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(CircleShape).background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            SonivaIcon(Ic.CHECK, modifier = Modifier.size(20.dp), tint = cs.onPrimaryContainer)
                        }
                        Column {
                            Text("最新バージョンです", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                            Spacer(Modifier.height(2.dp))
                            SonivaVersionBadgeRow(version = active.currentVersion, fontSize = 12.5.sp, color = cs.onSurfaceVariant)
                        }
                    }
                    Text(
                        text = "現在お使いの Soniva は最新の公開ビルドです。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SonivaPillButton("GitHub Releases", Ic.SHARE, primary = false, tonal = true) {
                            controller.openBrowserUrl(GitHubUpdater.RELEASES_PAGE_URL, snack)
                        }
                        SonivaPillButton("OK", primary = true) { controller.dismissDialog() }
                    }
                }

                is GitHubUpdater.UpdateResult.NoReleases -> {
                    Text("公開リリースはまだありません", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Text(
                        text = "GitHub 上に公開済みのリリースが見つかりませんでした。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SonivaPillButton("GitHub を開く", Ic.SHARE, primary = false, tonal = true) {
                            controller.openBrowserUrl(GitHubUpdater.RELEASES_PAGE_URL, snack)
                        }
                        SonivaPillButton("閉じる", primary = true) { controller.dismissDialog() }
                    }
                }

                is GitHubUpdater.UpdateResult.RateLimited -> {
                    Text("GitHub API の制限に達しました", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Text(
                        text = "しばらく時間をおいてから再試行するか、ブラウザから直接リリースページを確認してください。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SonivaPillButton("GitHub を開く", Ic.SHARE, primary = false, tonal = true) {
                            controller.openBrowserUrl(GitHubUpdater.RELEASES_PAGE_URL, snack)
                        }
                        SonivaPillButton("閉じる", primary = true) { controller.dismissDialog() }
                    }
                }

                is GitHubUpdater.UpdateResult.Failed -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SonivaIcon(Ic.WARNING, modifier = Modifier.size(22.dp), tint = cs.error)
                        Text("更新を確認できませんでした", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    }
                    Text(active.reason, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SonivaPillButton("閉じる", primary = false, tonal = true) { controller.dismissDialog() }
                        SonivaPillButton("再試行", Ic.REFRESH, primary = true) {
                            controller.dismissDialog()
                            controller.runManualCheck()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Rotating Monochrome 10-Lobe `MorphBlob` + Logo-Only Mark (`SetupActivity.kt` + PC Monochrome Edition):
 *  - Organic 10-scallop rotating silhouette rendered in cool brushed dark-monochrome Graphite tones
 *    with the centered monochrome Soniva logo mark (`logoOnly = true`).
 */
@Composable
fun SonivaMonochromeMorphBlob(
    blobSize: Dp = 276.dp,
    logoSize: Dp = 112.dp,
    modifier: Modifier = Modifier,
) {
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastNs = System.nanoTime()
        while (true) {
            withFrameNanos { nowNs ->
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
                lastNs = nowNs
                phase = (phase + dt * 0.34f) % (20f * PI.toFloat())
            }
        }
    }

    Box(
        modifier = modifier.size(blobSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val baseR = min(size.width, size.height) * 0.435f

            // Subtle monochrome ambient halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF2C2C36).copy(alpha = 0.36f), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = baseR * 1.24f,
                ),
                radius = baseR * 1.24f,
                center = Offset(cx, cy),
            )

            val path = Path()
            val steps = 160
            for (i in 0..steps) {
                val a = (i.toFloat() / steps) * (2.0 * PI).toFloat()
                val rotA = a - phase
                val wave = 0.082f * cos(10f * rotA) + 0.022f * sin(5f * rotA + phase * 2.1f)
                val r = baseR * (1f + wave)
                val px = cx + r * cos(a)
                val py = cy + r * sin(a)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()

            drawPath(
                path = path,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF34343E),
                        Color(0xFF222228),
                        Color(0xFF151519),
                    ),
                    start = Offset(cx - baseR, cy - baseR),
                    end = Offset(cx + baseR, cy + baseR),
                ),
            )
            drawPath(
                path = path,
                color = Color(0xFF565664).copy(alpha = 0.58f),
                style = Stroke(width = 1.4.dp.toPx()),
            )
        }

        SonivaAppIcon(size = logoSize, logoOnly = true)
    }
}

/**
 * In-App Initial Setup Wizard (`SetupActivity.kt` port) & Update Complete Screen (`updateMode = true`):
 *  - `INITIAL_SETUP`: 5-step smooth wizard (`ようこそ` -> `外観とテーマ` -> `サービスと再生` -> `アカウントとDiscord` -> `準備完了`)
 *    with animated dot-to-pill `SetupStepIndicator`, live horizontal dual preview, inline login, and rotating monochrome blob hero!
 *  - `UPDATE_COMPLETE`: Shown automatically after an app update (`Prefs.lastAppVersion != FORM ...`), displaying the
 *    `FORM ... [BETA 1] → ... [BETA 1]` version transition badge, rotating monochrome blob + logo, and `"音楽を聴く"` CTA!
 */
@Composable
fun SonivaDesktopSetupOverlay(
    mode: LaunchOverlayMode,
    previousVersion: String,
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    onCompleted: () -> Unit,
) {
    if (mode == LaunchOverlayMode.NONE) return
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val isUpdateComplete = mode == LaunchOverlayMode.UPDATE_COMPLETE

    var step by remember(mode) { mutableStateOf(0) }
    val totalSteps = 5

    fun finishOnboarding() {
        Prefs.setupDone = true
        Prefs.lastSetupStamp = System.currentTimeMillis()
        Prefs.lastAppVersion = DesktopOnboardingGate.CURRENT_FORM_VERSION
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs()
        playerUi.syncFromPlayer()
        onCompleted()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surface)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
    ) {
        if (tw.everything > 0.05f) {
            val dotBrush = rememberEverythingDotBrush(cs.onSurface.copy(alpha = 0.11f * tw.everything))
            Box(modifier = Modifier.fillMaxSize().background(dotBrush))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = (SONIVA_TITLEBAR_HEIGHT_DP + 6).dp, bottom = 24.dp, start = 36.dp, end = 36.dp),
        ) {
            if (!isUpdateComplete) {
                // Top Wizard Step Bar: [Back] — [Animated Dot-to-Pill StepIndicator] — [Skip to Finish]
                Box(
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                ) {
                    if (step > 0) {
                        SonivaPillButton(
                            text = "戻る",
                            iconPath = Ic.BACK,
                            primary = false,
                            tonal = true,
                            modifier = Modifier.align(Alignment.CenterStart),
                        ) { step = (step - 1).coerceAtLeast(0) }
                    }
                    SetupStepIndicator(
                        stepCount = totalSteps,
                        currentStep = step,
                        modifier = Modifier.align(Alignment.Center),
                        onSelectStep = { target -> if (target < step) step = target },
                    )
                    if (step < totalSteps - 1) {
                        Text(
                            text = "スキップして開始",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .clip(RoundedCornerShape(10.dp))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { finishOnboarding() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            if (isUpdateComplete) {
                UpdateCompleteHeroStage(
                    previousVersion = previousVersion,
                    onStartListening = ::finishOnboarding,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        val dir = if (targetState >= initialState) 1 else -1
                        (slideInHorizontally(M3.spatialDefault()) { dir * (it / 9) } + fadeIn(tween(190)))
                            .togetherWith(slideOutHorizontally(M3.spatialFast()) { -dir * (it / 12) } + fadeOut(tween(130)))
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    label = "setupWizardStep",
                ) { s ->
                    when (s) {
                        0 -> SetupWelcomeStage(onNext = { step = 1 })
                        1 -> SetupAppearanceStage(
                            playerUi = playerUi,
                            snack = snack,
                            onNext = { step = 2 },
                        )
                        2 -> SetupServicesAndAudioStage(
                            onNext = { step = 3 },
                        )
                        3 -> SetupAccountsAndDiscordStage(
                            playerUi = playerUi,
                            snack = snack,
                            onNext = { step = 4 },
                        )
                        else -> SetupFinishStage(
                            onFinish = ::finishOnboarding,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupStepIndicator(
    stepCount: Int,
    currentStep: Int,
    onSelectStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until stepCount) {
            val active = i == currentStep
            val passed = i < currentStep
            val w by animateDpAsState(if (active) 28.dp else 8.dp, M3.spatialDefault(), label = "stDotW")
            val col by animateColorAsState(
                targetValue = when {
                    active -> cs.primary
                    passed -> cs.primary.copy(alpha = 0.48f)
                    else -> cs.onSurfaceVariant.copy(alpha = 0.25f)
                },
                animationSpec = tween(180),
                label = "stDotCol",
            )
            Box(
                modifier = Modifier
                    .width(w)
                    .height(8.dp)
                    .clip(CircleShape)
                    .background(col)
                    .then(
                        if (passed) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable { onSelectStep(i) }
                        else Modifier,
                    ),
            )
        }
    }
}

/** Shape-morphing Material 3 Expressive Hero CTA button (`SetupActivity.kt` 68dp stadium -> rounded squircle on press). */
@Composable
private fun SetupMorphHeroButton(
    text: String,
    iconPath: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.96f
            hovered -> 1.025f
            else -> 1f
        },
        animationSpec = M3.spatialFast(),
        label = "heroBtnSc",
    )
    val baseCorner = if (tw.graphite > 0.5f) 20.dp else 34.dp
    val corner by animateDpAsState(
        targetValue = if (pressed) 14.dp else baseCorner,
        animationSpec = M3.spatialFast(),
        label = "heroBtnCr",
    )
    val bg = if (tw.everything > 0.5f) Color(Scheme.NOTHING_RED) else cs.primary
    val fg = if (tw.everything > 0.5f) Color.White else cs.onPrimary
    val shape = RoundedCornerShape(corner)

    Row(
        modifier = modifier
            .widthIn(min = 256.dp)
            .height(66.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(14.dp, shape, ambientColor = bg.copy(alpha = 0.35f))
            .clip(shape)
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 32.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SonivaIcon(iconPath, modifier = Modifier.size(22.dp), tint = fg)
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
        )
    }
}

@Composable
private fun UpdateCompleteHeroStage(
    previousVersion: String,
    onStartListening: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val (prevBadge, currBadge) = remember(previousVersion) {
        DesktopOnboardingGate.splitTransitionBadges(previousVersion)
    }
    val summary = remember { DesktopOnboardingGate.buildActiveConfigSummary() }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Box(
            modifier = Modifier.weight(0.46f).fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            SonivaMonochromeMorphBlob(blobSize = 292.dp, logoSize = 118.dp)
        }

        Column(
            modifier = Modifier.weight(0.54f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val pillShape = RoundedCornerShape(if (tw.graphite > 0.5f) 12.dp else 99.dp)
            Row(
                modifier = Modifier
                    .clip(pillShape)
                    .background(cs.surfaceContainerHigh)
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.65f), pillShape)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(prevBadge.base, fontSize = 12.5.sp, fontFamily = SonivaFonts.mono, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                prevBadge.chip?.let { SonivaVersionChannelChip(label = it, channel = prevBadge.channel, emphasized = false) }
                Text("→", fontSize = 12.5.sp, color = cs.onSurfaceVariant)
                Text(currBadge.base, fontSize = 13.sp, fontFamily = SonivaFonts.mono, fontWeight = FontWeight.Bold, color = cs.onSurface)
                currBadge.chip?.let { SonivaVersionChannelChip(label = it, channel = currBadge.channel, emphasized = true) }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("更新完了", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
                Text("さあ、音楽を楽しみましょう", style = MaterialTheme.typography.titleLarge, color = cs.onSurfaceVariant)
            }

            SetupMorphHeroButton(
                text = "音楽を聴く",
                iconPath = Ic.PLAY,
                onClick = onStartListening,
            )

            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SetupWelcomeStage(onNext: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Box(
            modifier = Modifier.weight(0.46f).fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            SonivaMonochromeMorphBlob(blobSize = 292.dp, logoSize = 118.dp)
        }

        Column(
            modifier = Modifier.weight(0.54f).widthIn(max = 520.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SonivaVersionBadgeRow(
                version = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                emphasizedChip = true,
                fontSize = 12.5.sp,
                color = cs.onSurfaceVariant,
            )
            Text(
                text = "Soniva へようこそ",
                style = MaterialTheme.typography.displaySmall,
                color = cs.onSurface,
            )
            Text(
                text = "YouTube Music・SoundCloud・ローカル音源をシームレスに統合。DSEE 高域補完・10バンドEQ・リアルタイム歌詞＆BPM同期を備えたデスクトップ音楽クライアントです。",
                style = MaterialTheme.typography.bodyLarge,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            SetupMorphHeroButton(
                text = "開始",
                iconPath = Ic.CHEVRON_RIGHT,
                onClick = onNext,
            )
        }
    }
}

@Composable
private fun SetupAppearanceStage(
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    onNext: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    var focus by remember { mutableStateOf(PreviewFocus.FULL) }
    var appThemeIdx by remember { mutableStateOf(AppTheme.pickerIndex(Prefs.appTheme)) }
    var scaleIdx by remember { mutableStateOf(DesktopMaterialThemeState.uiScaleIndex) }
    var modeUi by remember { mutableStateOf(when (Prefs.themeMode) { 1 -> 0; 2 -> 1; else -> 2 }) }
    var seedCol by remember { mutableStateOf(Prefs.seedColor) }
    var wmManaged by remember { mutableStateOf(DesktopMaterialThemeState.wmManaged) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 880.dp
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (wide) {
                Column(
                    modifier = Modifier.weight(0.46f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("外観とテーマ", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                    AppearanceDualLivePreview(
                        playerUi = playerUi,
                        focus = focus,
                        onResetFocus = { focus = PreviewFocus.FULL },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }

            val cardShape = RoundedCornerShape(tw.cardRadiusDp.dp)
            Column(
                modifier = Modifier.weight(if (wide) 0.54f else 1f).fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    if (!wide) {
                        item {
                            Text("外観とテーマ", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                        }
                    }
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(cardShape)
                                .background(cs.surfaceContainer)
                                .border(1.dp, cs.outlineVariant.copy(alpha = 0.55f), cardShape)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("デザインスタイル（PC既定: Graphite モノクローム）", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                            M3ConnectedGroup(
                                options = listOf("Material", "Solid", "Graphite", "Everything"),
                                icons = listOf(Ic.PALETTE, Ic.FULLSCREEN, Ic.SQUARE, Ic.DOT_GRID),
                                selectedIndex = appThemeIdx,
                                onSelect = { idx ->
                                    appThemeIdx = idx
                                    Prefs.appTheme = AppTheme.fromPickerIndex(idx)
                                    DesktopBootstrap.flushPrefs()
                                    DesktopMaterialThemeState.syncFromPrefs(triggerThemePulse = true)
                                },
                            )

                            Text("UIスケール（FHDモニター最適化）", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                            M3ConnectedGroup(
                                options = listOf("コンパクト", "標準 (推奨)", "大きめ"),
                                selectedIndex = scaleIdx,
                                onSelect = { idx ->
                                    scaleIdx = idx
                                    DesktopMaterialThemeState.setUiScaleIndexPref(idx)
                                    DesktopBootstrap.flushPrefs()
                                },
                            )

                            Text("テーマモード", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                            M3ConnectedGroup(
                                options = listOf("ライト", "ダーク", "自動"),
                                icons = listOf(Ic.LIGHT, Ic.DARK, Ic.AUTO),
                                selectedIndex = modeUi,
                                onSelect = { idx ->
                                    modeUi = idx
                                    Prefs.themeMode = when (idx) { 0 -> 1; 1 -> 2; else -> 0 }
                                    DesktopBootstrap.flushPrefs()
                                    DesktopMaterialThemeState.syncFromPrefs(triggerThemePulse = true)
                                },
                            )

                            if (!AppTheme.isEverything(Prefs.appTheme)) {
                                Text("アクセントカラー（既定: Soniva パープル）", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(DesktopMaterialThemeState.seedPalette.toList()) { argb ->
                                        val sel = seedCol == argb
                                        val swCorner by animateFloatAsState(if (sel) 11f else 18f, M3.spatialFast(), label = "setupSw")
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(RoundedCornerShape(swCorner.dp))
                                                .background(Color(argb))
                                                .then(if (sel) Modifier.border(2.5.dp, cs.onSurface, RoundedCornerShape(swCorner.dp)) else Modifier)
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable {
                                                    seedCol = argb
                                                    Prefs.seedColor = argb
                                                    DesktopBootstrap.flushPrefs()
                                                    DesktopMaterialThemeState.syncFromPrefs(triggerThemePulse = true)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (sel) SonivaIcon(Ic.CHECK, modifier = Modifier.size(17.dp), tint = Color.White)
                                        }
                                    }
                                }
                            }

                            if (DesktopWinWmControl.isWindows) {
                                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("ウィンドウマネージャーの影響を受ける", style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                                        Text("オフ（推奨）で起動時の強制フルサイズ化を防止", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                    }
                                    M3Switch(
                                        checked = wmManaged,
                                        onCheckedChange = { on ->
                                            wmManaged = on
                                            DesktopMaterialThemeState.setWmManagedPref(on)
                                            DesktopBootstrap.flushPrefs()
                                            snack.show(if (on) "WM連携をオンにしました" else "WMの影響をオフにしました")
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    SonivaPillButton("次へ", Ic.CHEVRON_RIGHT, primary = true, onClick = onNext)
                }
            }
        }
    }
}

@Composable
private fun SetupServicesAndAudioStage(onNext: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    var svcModeUi by remember {
        mutableStateOf(
            when (Prefs.serviceMode) {
                ServicePolicy.MODE_SWITCH -> 1
                ServicePolicy.MODE_SINGLE -> 2
                else -> 0
            },
        )
    }
    var singleSvc by remember { mutableStateOf(Prefs.singleService) }
    var localOn by remember { mutableStateOf(Prefs.localMediaEnabled) }
    var dseeOn by remember { mutableStateOf(Prefs.dseeEnabled) }
    var dseeMode by remember { mutableStateOf(Prefs.dseeMode) }
    var normOn by remember { mutableStateOf(Prefs.normalizeAudio) }
    val cardShape = RoundedCornerShape(tw.cardRadiusDp.dp)

    Column(
        modifier = Modifier.fillMaxSize().widthIn(max = 760.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text("サービスと再生設定", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                Spacer(Modifier.height(4.dp))
                Text("音楽ソースの統合方法と、高音質 DSP パイプラインを設定します。", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(cs.surfaceContainer)
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.55f), cardShape)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("サービスの使い方", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                    M3ConnectedGroup(
                        options = listOf("すべて混ぜる（推奨）", "モード切替", "単一サービス"),
                        selectedIndex = svcModeUi,
                        onSelect = { idx ->
                            svcModeUi = idx
                            Prefs.serviceMode = when (idx) {
                                1 -> ServicePolicy.MODE_SWITCH
                                2 -> ServicePolicy.MODE_SINGLE
                                else -> ServicePolicy.MODE_MIX
                            }
                            DesktopBootstrap.flushPrefs()
                            DesktopMaterialThemeState.syncFromPrefs()
                        },
                    )
                    AnimatedVisibility(
                        visible = svcModeUi == 2,
                        enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(110)),
                    ) {
                        M3ConnectedGroup(
                            options = listOf("YouTube Music のみ", "SoundCloud のみ"),
                            selectedIndex = singleSvc,
                            onSelect = { idx ->
                                singleSvc = idx
                                Prefs.singleService = idx
                                DesktopBootstrap.flushPrefs()
                                DesktopMaterialThemeState.syncFromPrefs()
                            },
                        )
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                    SetupToggleLine(
                        title = "PC内のローカル音楽を統合",
                        sub = "MP3 / FLAC / WAV / M4A / Ogg / Opus フォルダをライブラリに統合",
                        checked = localOn,
                    ) {
                        localOn = it; Prefs.localMediaEnabled = it
                        DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                    }
                }
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(cs.surfaceContainer)
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.55f), cardShape)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SetupToggleLine(
                        title = "DSEE 高音質補完",
                        sub = "圧縮音源で失われやすい高音域と倍音の空気感をリアルタイム復元",
                        checked = dseeOn,
                    ) {
                        dseeOn = it; Prefs.dseeEnabled = it
                        Player.refreshAudioEffectsAndEstimateDelayMs()
                        DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                    }
                    AnimatedVisibility(
                        visible = dseeOn,
                        enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(110)),
                    ) {
                        M3ConnectedGroup(
                            options = listOf("ナチュラル", "クリア", "ダイナミック"),
                            selectedIndex = dseeMode,
                            onSelect = { m ->
                                dseeMode = m; Prefs.dseeMode = m
                                Player.refreshAudioEffectsAndEstimateDelayMs()
                                DesktopBootstrap.flushPrefs()
                            },
                        )
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                    SetupToggleLine(
                        title = "音量の自動均一化（ノーマライズ）",
                        sub = "曲やサービスごとの音量差を自然に揃えます",
                        checked = normOn,
                    ) {
                        normOn = it; Prefs.normalizeAudio = it
                        DesktopBootstrap.flushPrefs()
                    }
                }
            }
        }

        Row(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            SonivaPillButton("次へ", Ic.CHEVRON_RIGHT, primary = true, onClick = onNext)
        }
    }
}

@Composable
private fun SetupAccountsAndDiscordStage(
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    onNext: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val cardShape = RoundedCornerShape(tw.cardRadiusDp.dp)

    var activeLogin by remember { mutableStateOf(0) } // 0 none, 1 Google QR, 2 Cookie, 3 SoundCloud
    var tvCode by remember { mutableStateOf("") }
    var tvUrl by remember { mutableStateOf("") }
    var tvStatus by remember { mutableStateOf("") }
    var tvHandle by remember { mutableStateOf<DesktopLogin.CancelHandle?>(null) }
    var pasteText by remember { mutableStateOf("") }
    var rpcOn by remember { mutableStateOf(Prefs.discordRpc) }

    DisposableEffect(Unit) {
        onDispose { tvHandle?.cancel() }
    }

    fun toggleLogin(method: Int) {
        tvHandle?.cancel()
        tvHandle = null
        pasteText = ""
        if (activeLogin == method) {
            activeLogin = 0
            return
        }
        activeLogin = method
        if (method == 1) {
            tvCode = ""; tvUrl = ""; tvStatus = "認証コードを取得しています…"
            tvHandle = DesktopLogin.startGoogleBrowserLogin(
                onCodeReady = { code, url ->
                    tvCode = code; tvUrl = url
                    tvStatus = "コードをクリップボードにコピーしました。開いたブラウザまたは QR から承認してください。"
                },
                onComplete = { res ->
                    res.onSuccess { name ->
                        DesktopBootstrap.flushPrefs()
                        playerUi.syncFromPlayer()
                        activeLogin = 0
                        snack.show("YouTube Music ログイン完了: $name")
                    }.onFailure { tvStatus = "失敗: ${it.message}" }
                },
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("アカウントと Discord 連携", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                Spacer(Modifier.height(4.dp))
                Text("あとから「設定」でもいつでも追加・切替できます。", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(cs.surfaceContainer)
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.55f), cardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val ytmSummary = if (playerUi.ytmLoggedIn) "連携済み (${Prefs.ytName.ifBlank { "YouTube Music" }})" else "未連携 • クリックして連携"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { toggleLogin(1) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SonivaIcon(Ic.GOOGLE_G, modifier = Modifier.size(20.dp), tint = cs.primary)
                            Column {
                                Text("YouTube Music（ブラウザ & QR ログイン）", style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                                Text(ytmSummary, style = MaterialTheme.typography.bodySmall, color = if (playerUi.ytmLoggedIn) cs.primary else cs.onSurfaceVariant)
                            }
                        }
                        SonivaIcon(if (playerUi.ytmLoggedIn) Ic.CHECK else Ic.DOWN, modifier = Modifier.size(18.dp), tint = if (playerUi.ytmLoggedIn) cs.primary else cs.onSurfaceVariant)
                    }

                    AnimatedVisibility(
                        visible = activeLogin == 1,
                        enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(110)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(cs.surfaceContainerHigh)
                                .padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(tvStatus, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                            if (tvCode.isNotEmpty()) {
                                Text(tvCode, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = SonivaFonts.mono, fontWeight = FontWeight.Bold), color = cs.primary)
                            }
                            if (tvUrl.isNotEmpty()) {
                                SonivaQrCodeBox(tvUrl, 144.dp)
                            }
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))

                    // Cookie Paste option
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { toggleLogin(2) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SonivaIcon(Ic.PASTE, modifier = Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                            Column {
                                Text("YouTube Music（Cookie 貼り付け）", style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                                Text("music.youtube.com の Cookie 文字列で連携", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                        }
                        SonivaIcon(Ic.DOWN, modifier = Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                    }
                    AnimatedVisibility(
                        visible = activeLogin == 2,
                        enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(110)),
                    ) {
                        SetupInlinePasteBox(
                            hint = "SAPISID=... を含む Cookie を貼り付け",
                            value = pasteText,
                            onValueChange = { pasteText = it },
                            onSubmit = {
                                val c = pasteText.trim()
                                if (c.isEmpty()) return@SetupInlinePasteBox
                                DesktopBootstrap.awaitServicesReady()
                                Accounts.applyCookie(c) { r ->
                                    r.onSuccess { name ->
                                        DesktopBootstrap.flushPrefs()
                                        playerUi.syncFromPlayer()
                                        activeLogin = 0
                                        pasteText = ""
                                        snack.show("YouTube Music 連携完了: $name")
                                    }.onFailure { snack.show("連携失敗: ${it.message}") }
                                }
                            },
                        )
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))

                    // SoundCloud OAuth option
                    val scSummary = if (playerUi.scLoggedIn) "連携済み (${Prefs.scName.ifBlank { "SoundCloud" }})" else "未連携 • OAuth トークンで連携"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { toggleLogin(3) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SonivaIcon(Ic.CLOUD, modifier = Modifier.size(20.dp), tint = cs.primary)
                            Column {
                                Text("SoundCloud", style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                                Text(scSummary, style = MaterialTheme.typography.bodySmall, color = if (playerUi.scLoggedIn) cs.primary else cs.onSurfaceVariant)
                            }
                        }
                        SonivaIcon(if (playerUi.scLoggedIn) Ic.CHECK else Ic.DOWN, modifier = Modifier.size(18.dp), tint = if (playerUi.scLoggedIn) cs.primary else cs.onSurfaceVariant)
                    }
                    AnimatedVisibility(
                        visible = activeLogin == 3,
                        enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                        exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(110)),
                    ) {
                        SetupInlinePasteBox(
                            hint = "soundcloud.com の oauth_token を貼り付け",
                            value = pasteText,
                            onValueChange = { pasteText = it },
                            onSubmit = {
                                val t = pasteText.trim()
                                if (t.isEmpty()) return@SetupInlinePasteBox
                                DesktopBootstrap.awaitServicesReady()
                                Accounts.applySoundCloudToken(t) { r ->
                                    r.onSuccess { name ->
                                        DesktopBootstrap.flushPrefs()
                                        playerUi.syncFromPlayer()
                                        activeLogin = 0
                                        pasteText = ""
                                        snack.show("SoundCloud 連携完了: $name")
                                    }.onFailure { snack.show("連携失敗: ${it.message}") }
                                }
                            },
                        )
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(cs.surfaceContainer)
                        .border(1.dp, cs.outlineVariant.copy(alpha = 0.55f), cardShape)
                        .padding(18.dp),
                ) {
                    SetupToggleLine(
                        title = "Discord Rich Presence（PC ローカル自動接続）",
                        sub = "トークン不要でデスクトップ版 Discord に再生中の曲とジャケットを表示",
                        checked = rpcOn,
                    ) {
                        rpcOn = it
                        Prefs.discordRpc = it
                        DesktopBootstrap.flushPrefs()
                        if (it) DesktopDiscordIpc.onPlayback(true) else DesktopDiscordIpc.disconnect()
                        playerUi.syncFromPlayer()
                    }
                }
            }
        }

        Row(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
        ) {
            if (!playerUi.ytmLoggedIn && !playerUi.scLoggedIn) {
                SonivaPillButton("あとで設定", primary = false, tonal = true, onClick = onNext)
            }
            SonivaPillButton("次へ", Ic.CHEVRON_RIGHT, primary = true, onClick = onNext)
        }
    }
}

@Composable
private fun SetupInlinePasteBox(
    hint: String,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant.copy(alpha = 0.65f))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SonivaPillButton("連携", primary = true) { if (value.isNotBlank()) onSubmit() }
    }
}

@Composable
private fun SetupToggleLine(
    title: String,
    sub: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(!checked) },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        M3Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SetupFinishStage(onFinish: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val summary = remember(DesktopMaterialThemeState.prefsRev) {
        DesktopOnboardingGate.buildActiveConfigSummary()
    }
    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Box(
            modifier = Modifier.weight(0.46f).fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            SonivaMonochromeMorphBlob(blobSize = 292.dp, logoSize = 118.dp)
        }

        Column(
            modifier = Modifier.weight(0.54f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SonivaVersionBadgeRow(
                    version = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                    emphasizedChip = true,
                    fontSize = 13.sp,
                )
                Text("• ${AppTheme.label(Prefs.appTheme)}", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("準備完了", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
                Text("さあ、音楽を楽しみましょう", style = MaterialTheme.typography.titleLarge, color = cs.onSurfaceVariant)
            }

            SetupMorphHeroButton(
                text = "音楽を聴く",
                iconPath = Ic.PLAY,
                onClick = onFinish,
            )

            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
