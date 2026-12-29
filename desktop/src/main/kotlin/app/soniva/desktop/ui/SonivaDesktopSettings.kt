package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.AppTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.SpectrumParams
import app.soniva.auth.AccountService
import app.soniva.auth.Accounts
import app.soniva.auth.UnifiedAccountEntry
import app.soniva.desktop.DesktopAudioOutputs
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopDiscordIpc
import app.soniva.desktop.DesktopLogin
import app.soniva.desktop.DesktopWinWmControl
import app.soniva.desktop.FfmpegLocator
import app.soniva.desktop.WinMediaFoundationLocator
import app.soniva.discord.DiscordRpc
import app.soniva.model.Ref
import app.soniva.model.Song
import app.soniva.net.GitHubUpdater
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsProvider
import app.soniva.net.YtmChannel
import app.soniva.player.CustomEqStore
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.Player
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.HomeLayoutStore
import app.soniva.ui.Ic
import app.soniva.ui.Scheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

enum class DesktopSettingsCat(val label: String) {
    ACCOUNTS("アカウント"),
    DISCORD("Discord 連携"),
    APPEARANCE("外観とテーマ"),
    HOME_LAYOUT("ホームのレイアウト"),
    PLAYBACK("再生と動作"),
    EQUALIZER("イコライザー"),
    OTHER("Soniva について"),
}

private val SETTINGS_BOTTOM_CLEARANCE = 112.dp
private val SETTINGS_TOP_CLEARANCE = (SONIVA_TITLEBAR_HEIGHT_DP + 12).dp

private enum class InlineLoginMethod { NONE, GOOGLE_QR, YTM_COOKIE, SOUNDCLOUD }

/**
 * Complete Categorized Settings Screen ported from Mobile's SettingsScreen.kt:
 *  - Account Login uses 100% smooth inline drop-down accordions (`expandVertically`) — ZERO popups!
 *  - Appearance embeds simultaneous live Home + Now Playing mini-replicas with `PreviewFocus` camera zoom & bokeh blur,
 *    `"タブのテキストを表示"` toggle, Windows `"ウィンドウマネージャーの影響を受ける"` toggle (default OFF), and clean Speed Dial rows.
 *  - Equalizer features smooth 230ms curve morphing, `"1本ずつ"` (with wheel ±0.5dB) vs `"曲線描き"` (with skipped-band
 *    linear interpolation), magnetic `0 dB` detent, active column & dashed dB guide, floating `"1k Hz +4.5 dB"` pill,
 *    and a `SonivaBottomSheet` custom EQ creator/editor seeding from the currently selected curve!
 *  - `"Soniva について"` triggers the 120 Hz sub-stepped SUPERNOVA Easter Egg when holding the hero logo!
 */
@Composable
fun DesktopSettingsScreen(
    playerUi: SonivaPlayerUiState,
    stageGeo: DesktopStageGeometry,
    snack: SonivaSnackController,
    updater: DesktopUpdateController,
    requestedCategory: DesktopSettingsCat? = null,
    onConsumeRequestedCategory: () -> Unit = {},
    onSyncedChanged: () -> Unit,
    onReopenSetupWizard: () -> Unit = {},
    supernovaActive: Boolean = false,
    onStartSupernova: () -> Unit = {},
    onReleaseSupernovaHold: () -> Unit = {},
) {
    val catStack = remember { mutableStateListOf<DesktopSettingsCat>() }
    LaunchedEffect(requestedCategory) {
        if (requestedCategory != null) {
            catStack.clear()
            catStack.add(requestedCategory)
            onConsumeRequestedCategory()
        }
    }

    // Smooth bottom-sheet text input (used only for Discord custom strings)
    var sheetInputTitle by remember { mutableStateOf<String?>(null) }
    var sheetInputDesc by remember { mutableStateOf<String?>(null) }
    var sheetInputHint by remember { mutableStateOf("") }
    var sheetInputValue by remember { mutableStateOf("") }
    var sheetInputConfirm by remember { mutableStateOf<(String) -> Unit>({}) }

    fun openSheetInput(title: String, hint: String, initial: String, desc: String? = null, onSave: (String) -> Unit) {
        sheetInputTitle = title
        sheetInputDesc = desc
        sheetInputHint = hint
        sheetInputValue = initial
        sheetInputConfirm = onSave
    }

    val currentCat = catStack.lastOrNull()

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = currentCat to catStack.size,
            transitionSpec = {
                val pushing = targetState.second >= initialState.second
                val dir = if (pushing) 1 else -1
                (slideInHorizontally(M3.spatialDefault()) { dir * (it / 14) } + fadeIn(tween(180)))
                    .togetherWith(slideOutHorizontally(M3.spatialFast()) { -dir * (it / 20) } + fadeOut(tween(120)))
            },
            label = "settingsNav",
        ) { (cat, _) ->
            when (cat) {
                null -> SettingsHubPage(
                    playerUi = playerUi,
                    snack = snack,
                    onPushCat = { catStack.add(it) },
                    onSyncedChanged = onSyncedChanged,
                )
                DesktopSettingsCat.APPEARANCE -> AppearanceSplitScaffold(
                    playerUi = playerUi,
                    snack = snack,
                    onBack = { if (catStack.isNotEmpty()) catStack.removeAt(catStack.lastIndex) },
                    onOpenHomeLayout = { catStack.add(DesktopSettingsCat.HOME_LAYOUT) },
                )
                else -> SettingsSubPageScaffold(
                    cat = cat,
                    onBack = { if (catStack.isNotEmpty()) catStack.removeAt(catStack.lastIndex) },
                ) {
                    when (cat) {
                        DesktopSettingsCat.ACCOUNTS -> AccountsSettingsPage(
                            playerUi = playerUi,
                            snack = snack,
                            onSyncedChanged = onSyncedChanged,
                        )
                        DesktopSettingsCat.DISCORD -> DiscordSettingsPage(
                            playerUi = playerUi,
                            onOpenInput = ::openSheetInput,
                            snack = snack,
                        )
                        DesktopSettingsCat.HOME_LAYOUT -> HomeLayoutSettingsPage(snack = snack)
                        DesktopSettingsCat.PLAYBACK -> PlaybackSettingsPage(
                            playerUi = playerUi,
                            onOpenEqualizer = { catStack.add(DesktopSettingsCat.EQUALIZER) },
                            onSyncedChanged = onSyncedChanged,
                            snack = snack,
                        )
                        DesktopSettingsCat.EQUALIZER -> EqualizerSettingsPage(snack = snack)
                        DesktopSettingsCat.OTHER -> AboutSonivaPage(
                            stageGeo = stageGeo,
                            snack = snack,
                            updater = updater,
                            supernovaActive = supernovaActive,
                            onReopenSetupWizard = onReopenSetupWizard,
                            onStartSupernova = onStartSupernova,
                            onReleaseSupernovaHold = onReleaseSupernovaHold,
                        )
                        DesktopSettingsCat.APPEARANCE -> {}
                    }
                }
            }
        }

        // Smooth Bottom Sheet for Discord Text Input (zero pop-in modals!)
        val cs = MaterialTheme.colorScheme
        SonivaBottomSheet(
            visible = sheetInputTitle != null,
            onDismiss = { sheetInputTitle = null },
            maxWidth = 480.dp,
        ) {
            Text(sheetInputTitle.orEmpty(), style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
            sheetInputDesc?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cs.surfaceContainerHighest)
                    .padding(14.dp),
            ) {
                if (sheetInputValue.isEmpty()) {
                    Text(sheetInputHint, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant.copy(alpha = 0.6f))
                }
                BasicTextField(
                    value = sheetInputValue,
                    onValueChange = { sheetInputValue = it },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                SonivaPillButton("キャンセル", primary = false, tonal = true) { sheetInputTitle = null }
                SonivaPillButton("保存", primary = true) {
                    val v = sheetInputValue
                    sheetInputTitle = null
                    sheetInputConfirm(v)
                }
            }
        }
    }
}

/**
 * Reusable Inline Drop-Down Account Login Accordion (NO modal popups!):
 *  - Clicking `"アカウントを追加"` smoothly drops down the 3 service rows inline.
 *  - Clicking any service row smoothly drops down its live QR / code / paste form inline right underneath!
 */
@Composable
private fun InlineAddAccountAccordion(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onSyncedChanged: () -> Unit,
    snack: SonivaSnackController,
) {
    val cs = MaterialTheme.colorScheme
    var activeMethod by remember { mutableStateOf(InlineLoginMethod.NONE) }
    var tvCode by remember { mutableStateOf("") }
    var tvUrl by remember { mutableStateOf("") }
    var tvStatus by remember { mutableStateOf("") }
    var tvHandle by remember { mutableStateOf<DesktopLogin.CancelHandle?>(null) }
    var pasteText by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose { tvHandle?.cancel() }
    }

    LaunchedEffect(expanded) {
        if (!expanded) {
            tvHandle?.cancel()
            tvHandle = null
            activeMethod = InlineLoginMethod.NONE
            pasteText = ""
        }
    }

    fun selectMethod(target: InlineLoginMethod) {
        if (activeMethod == target) {
            tvHandle?.cancel()
            tvHandle = null
            activeMethod = InlineLoginMethod.NONE
            return
        }
        tvHandle?.cancel()
        tvHandle = null
        pasteText = ""
        activeMethod = target
        if (target == InlineLoginMethod.GOOGLE_QR) {
            tvCode = ""; tvUrl = ""; tvStatus = "認証コードを取得しています…"
            tvHandle = DesktopLogin.startGoogleBrowserLogin(
                onCodeReady = { code, url ->
                    tvCode = code; tvUrl = url
                    tvStatus = "コードをクリップボードにコピーしました。開いたブラウザまたは QR から承認してください。"
                },
                onComplete = { res ->
                    res.onSuccess { name ->
                        DesktopBootstrap.flushPrefs()
                        activeMethod = InlineLoginMethod.NONE
                        onToggleExpanded()
                        onSyncedChanged()
                        snack.show("YouTube Music ログイン完了: $name")
                    }.onFailure { tvStatus = "失敗: ${it.message}" }
                },
            )
        }
    }

    val chevronRot by animateFloatAsState(if (expanded) 45f else 0f, M3.spatialFast(), label = "addAccRot")

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onToggleExpanded)
                .padding(horizontal = 18.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SonivaIcon(
                pathData = Ic.ADD,
                modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = chevronRot },
                tint = cs.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text("アカウントを追加", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = cs.onSurface)
                Text("YouTube Music / SoundCloud をリスト内で連携", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            val arrowRot by animateFloatAsState(if (expanded) 180f else 0f, M3.spatialFast(), label = "addAccArrow")
            SonivaIcon(Ic.DOWN, modifier = Modifier.size(19.dp).graphicsLayer { rotationZ = arrowRot }, tint = cs.onSurfaceVariant)
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
            exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                    .clip(RoundedCornerShape(M3.LI))
                    .background(cs.surfaceContainerHigh.copy(alpha = 0.65f))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Method 1: Google Browser + QR Login
                InlineMethodHeaderRow(
                    icon = Ic.GOOGLE_G,
                    title = "YouTube Music（ブラウザ & QR ログイン）",
                    sub = "Google 公式デバイスコードで安全に連携",
                    expanded = activeMethod == InlineLoginMethod.GOOGLE_QR,
                    onClick = { selectMethod(InlineLoginMethod.GOOGLE_QR) },
                )
                AnimatedVisibility(
                    visible = activeMethod == InlineLoginMethod.GOOGLE_QR,
                    enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(cs.surfaceContainer)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(tvStatus, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                        if (tvCode.isNotEmpty()) {
                            Text(
                                text = tvCode,
                                style = MaterialTheme.typography.headlineMedium.copy(fontFamily = SonivaFonts.mono, fontWeight = FontWeight.Bold),
                                color = cs.primary,
                            )
                        }
                        if (tvUrl.isNotEmpty()) {
                            SonivaQrCodeBox(tvUrl, 156.dp)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (tvUrl.isNotEmpty()) {
                                SonivaPillButton("ブラウザを再度開く", Ic.SHARE, primary = false, tonal = true) {
                                    try { Desktop.getDesktop().browse(URI(tvUrl)) } catch (_: Throwable) { }
                                }
                            }
                            SonivaPillButton("キャンセル", primary = false, tonal = false) {
                                selectMethod(InlineLoginMethod.GOOGLE_QR)
                            }
                        }
                    }
                }

                // Method 2: YouTube Music Cookie Paste
                InlineMethodHeaderRow(
                    icon = Ic.PASTE,
                    title = "YouTube Music（Cookie を貼り付け）",
                    sub = "ブラウザのログイン済みセッションを使用",
                    expanded = activeMethod == InlineLoginMethod.YTM_COOKIE,
                    onClick = { selectMethod(InlineLoginMethod.YTM_COOKIE) },
                )
                AnimatedVisibility(
                    visible = activeMethod == InlineLoginMethod.YTM_COOKIE,
                    enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                ) {
                    InlineTokenPastePanel(
                        desc = "ブラウザの DevTools (Network > Request Headers > cookie) から SAPISID を含む Cookie を貼り付けてください。",
                        hint = "music.youtube.com の Cookie ヘッダーを貼り付け",
                        value = pasteText,
                        onValueChange = { pasteText = it },
                        onCancel = { selectMethod(InlineLoginMethod.YTM_COOKIE) },
                        onConfirm = {
                            val c = pasteText.trim()
                            if (c.isEmpty()) return@InlineTokenPastePanel
                            Accounts.applyCookie(c) { r ->
                                r.onSuccess { n ->
                                    DesktopBootstrap.flushPrefs()
                                    activeMethod = InlineLoginMethod.NONE
                                    pasteText = ""
                                    onToggleExpanded()
                                    onSyncedChanged()
                                    snack.show("ログイン完了: $n")
                                }.onFailure { snack.show("エラー: ${it.message}") }
                            }
                        },
                    )
                }

                // Method 3: SoundCloud OAuth Token Paste
                InlineMethodHeaderRow(
                    icon = Ic.CLOUD,
                    title = "SoundCloud（OAuth トークン）",
                    sub = "いいね・プレイリストを同期",
                    expanded = activeMethod == InlineLoginMethod.SOUNDCLOUD,
                    onClick = { selectMethod(InlineLoginMethod.SOUNDCLOUD) },
                )
                AnimatedVisibility(
                    visible = activeMethod == InlineLoginMethod.SOUNDCLOUD,
                    enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                ) {
                    InlineTokenPastePanel(
                        desc = "soundcloud.com の Cookie 内の oauth_token 値を貼り付けると「いいね」やプレイリストを同期できます。",
                        hint = "oauth_token を貼り付け",
                        value = pasteText,
                        onValueChange = { pasteText = it },
                        onCancel = { selectMethod(InlineLoginMethod.SOUNDCLOUD) },
                        onConfirm = {
                            val t = pasteText.trim()
                            if (t.isEmpty()) return@InlineTokenPastePanel
                            Accounts.applySoundCloudToken(t) { r ->
                                r.onSuccess { n ->
                                    DesktopBootstrap.flushPrefs()
                                    activeMethod = InlineLoginMethod.NONE
                                    pasteText = ""
                                    onToggleExpanded()
                                    onSyncedChanged()
                                    snack.show("SoundCloud 連携完了: $n")
                                }.onFailure { snack.show("エラー: ${it.message}") }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineMethodHeaderRow(
    icon: String,
    title: String,
    sub: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val rot by animateFloatAsState(if (expanded) 180f else 0f, M3.spatialFast(), label = "mthRot")
    val bg by animateColorAsState(
        when {
            expanded -> cs.primaryContainer.copy(alpha = 0.45f)
            hovered -> cs.surfaceContainerHighest
            else -> cs.surfaceContainer
        },
        tween(150),
        label = "mthBg",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            SonivaIcon(icon, modifier = Modifier.size(18.dp), tint = cs.onPrimaryContainer)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        SonivaIcon(Ic.DOWN, modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rot }, tint = cs.onSurfaceVariant)
    }
}

@Composable
private fun InlineTokenPastePanel(
    desc: String,
    hint: String,
    value: String,
    onValueChange: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(cs.surfaceContainer)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(desc, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(cs.surfaceContainerHighest)
                .padding(12.dp),
        ) {
            if (value.isEmpty()) {
                Text(hint, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant.copy(alpha = 0.6f))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            SonivaPillButton("閉じる", primary = false, tonal = true, onClick = onCancel)
            SonivaPillButton("連携する", Ic.CHECK, primary = true, onClick = onConfirm)
        }
    }
}

// ============================================================================
// HUB PAGE
// ============================================================================
@Composable
private fun SettingsHubPage(
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    onPushCat: (DesktopSettingsCat) -> Unit,
    onSyncedChanged: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var accExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 920.dp
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .mouseDragScroll(listState, Orientation.Vertical)
                .lazyListVerticalFadeMask(
                    state = listState,
                    topMaskOffset = SONIVA_TITLEBAR_HEIGHT_DP.dp,
                    topFade = 28.dp,
                    bottomFade = 52.dp,
                    persistentBottomFade = 34.dp,
                ),
            contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = SETTINGS_TOP_CLEARANCE, bottom = SETTINGS_BOTTOM_CLEARANCE),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = if (wide) 1040.dp else 720.dp)) {
                    Text("設定", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
                    Spacer(Modifier.height(18.dp))

                    if (wide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(modifier = Modifier.weight(0.46f)) {
                                UnifiedAccountHubCard(
                                    playerUi = playerUi,
                                    snack = snack,
                                    expanded = accExpanded,
                                    onToggleExpand = { accExpanded = !accExpanded },
                                    onManageAccounts = { onPushCat(DesktopSettingsCat.ACCOUNTS) },
                                    onSyncedChanged = onSyncedChanged,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(0.54f),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CategoryTilesGrid(onPushCat = onPushCat)
                            }
                        }
                    } else {
                        UnifiedAccountHubCard(
                            playerUi = playerUi,
                            snack = snack,
                            expanded = accExpanded,
                            onToggleExpand = { accExpanded = !accExpanded },
                            onManageAccounts = { onPushCat(DesktopSettingsCat.ACCOUNTS) },
                            onSyncedChanged = onSyncedChanged,
                        )
                        Spacer(Modifier.height(14.dp))
                        CategoryTilesGrid(onPushCat = onPushCat)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedAccountHubCard(
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onManageAccounts: () -> Unit,
    onSyncedChanged: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val entries = remember(playerUi.ytmLoggedIn, playerUi.scLoggedIn, DesktopMaterialThemeState.prefsRev) {
        Accounts.unifiedAccounts()
    }
    var addInlineOpen by remember { mutableStateOf(false) }

    val ytActive = entries.firstOrNull { it.service == AccountService.YT && it.active }
    val scActive = entries.firstOrNull { it.service == AccountService.SC && it.active }
    val bothActive = ytActive != null && scActive != null

    val title = when {
        bothActive -> "${ytActive!!.name} / ${scActive!!.name}"
        ytActive != null -> ytActive.name
        scActive != null -> scActive.name
        else -> "アカウント未連携"
    }
    val subtitle = when {
        bothActive -> "YouTube Music・SoundCloud 連携中"
        ytActive != null -> ytActive.subtitle.ifBlank { "YouTube Music 連携中" }
        scActive != null -> scActive.subtitle.ifBlank { "SoundCloud 連携中" }
        else -> "未ログイン • クリックしてリストを展開"
    }
    val chevronRot by animateFloatAsState(if (expanded) 180f else 0f, M3.spatialFast(), label = "accChev")

    val tw = LocalAppThemeWeights.current
    val hubShape = RoundedCornerShape(tw.cardRadiusDp.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(hubShape)
            .background(cs.surfaceContainer)
            .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, hubShape) else Modifier)
            .padding(vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable {
                    onToggleExpand()
                    if (!expanded && entries.isEmpty()) addInlineOpen = true
                }
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(modifier = Modifier.size(48.dp)) {
                SonivaArtwork(
                    url = ytActive?.photo ?: scActive?.photo,
                    modifier = Modifier.size(48.dp),
                    circle = true,
                    placeholderIcon = Ic.ACCOUNT,
                )
                if (bothActive) {
                    SonivaArtwork(
                        url = scActive?.photo,
                        modifier = Modifier.size(22.dp).align(Alignment.BottomEnd).border(2.dp, cs.surfaceContainer, CircleShape),
                        circle = true,
                        placeholderIcon = Ic.CLOUD,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (ytActive != null) ServiceChipPill("YTM", cs.primaryContainer, cs.onPrimaryContainer)
                    if (scActive != null) ServiceChipPill("SC", cs.tertiaryContainer, cs.onTertiaryContainer)
                }
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(
                modifier = Modifier.size(34.dp).clip(CircleShape).background(cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                SonivaIcon(Ic.DOWN, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevronRot }, tint = cs.onSurfaceVariant)
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
            exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f), modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp))
                entries.forEach { entry ->
                    AccountEntryRow(
                        entry = entry,
                        onSelect = {
                            if (!entry.active) {
                                if (entry.service == AccountService.YT && entry.yt != null) Accounts.switchTo(entry.yt!!)
                                else if (entry.service == AccountService.SC && entry.sc != null) Accounts.switchToSc(entry.sc!!)
                                DesktopBootstrap.flushPrefs()
                                onSyncedChanged()
                            }
                        },
                        onDeleteConfirmed = null,
                    )
                }
                InlineAddAccountAccordion(
                    expanded = addInlineOpen,
                    onToggleExpanded = { addInlineOpen = !addInlineOpen },
                    onSyncedChanged = onSyncedChanged,
                    snack = snack,
                )
                SettingsClickRow(Ic.SETTINGS, "Sonivaに登録済みのアカウントを管理", null, showChevron = true, onClick = onManageAccounts)
            }
        }
    }
}

@Composable
private fun CategoryTilesGrid(onPushCat: (DesktopSettingsCat) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val gridItems = remember {
        listOf(
            DesktopSettingsCat.DISCORD to Ic.DISCORD,
            DesktopSettingsCat.APPEARANCE to Ic.PALETTE,
            DesktopSettingsCat.PLAYBACK to Ic.NOTE,
            DesktopSettingsCat.EQUALIZER to Ic.EQUALIZER,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        gridItems.chunked(2).forEachIndexed { rIdx, pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { cIdx, (cat, icon) ->
                    val idx = rIdx * 2 + cIdx
                    val (badgeBg, badgeFg) = when (idx % 3) {
                        0 -> cs.primaryContainer to cs.onPrimaryContainer
                        1 -> cs.tertiaryContainer to cs.onTertiaryContainer
                        else -> cs.secondaryContainer to cs.onSecondaryContainer
                    }
                    CategoryHubTile(
                        title = cat.label,
                        badgeBg = badgeBg,
                        iconContent = { SonivaIcon(icon, modifier = Modifier.size(22.dp), tint = badgeFg) },
                        modifier = Modifier.weight(1f).height(114.dp),
                        onClick = { onPushCat(cat) },
                    )
                }
            }
        }
        CategoryHubTile(
            title = DesktopSettingsCat.OTHER.label,
            badgeBg = Color.Transparent,
            iconContent = { SonivaAppIcon(size = 44.dp) },
            modifier = Modifier.fillMaxWidth().height(104.dp),
            onClick = { onPushCat(DesktopSettingsCat.OTHER) },
        )
    }
}

@Composable
private fun CategoryHubTile(
    title: String,
    badgeBg: Color,
    iconContent: @Composable () -> Unit,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else if (hovered) 1.015f else 1f, M3.spatialFast(), label = "tileSc")
    val bg by animateColorAsState(if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer, tween(150), label = "tileBg")
    val tileShape = RoundedCornerShape(tw.cardRadiusDp.dp)

    Column(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(tileShape)
            .background(bg)
            .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, tileShape) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(M3.M)).background(badgeBg),
                contentAlignment = Alignment.Center,
            ) {
                iconContent()
            }
            SonivaIcon(Ic.CHEVRON_RIGHT, modifier = Modifier.size(20.dp), tint = cs.onSurfaceVariant.copy(alpha = 0.72f))
        }
        Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = cs.onSurface)
    }
}

@Composable
private fun SettingsSubPageScaffold(
    cat: DesktopSettingsCat,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val maxW = if (cat == DesktopSettingsCat.EQUALIZER) 980.dp else if (cat == DesktopSettingsCat.OTHER) 860.dp else 720.dp
    val listState = rememberLazyListState()

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .mouseDragScroll(listState, Orientation.Vertical)
            .lazyListVerticalFadeMask(
                state = listState,
                topMaskOffset = SONIVA_TITLEBAR_HEIGHT_DP.dp,
                topFade = 28.dp,
                bottomFade = 52.dp,
                persistentBottomFade = 34.dp,
            ),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = SETTINGS_TOP_CLEARANCE, bottom = SETTINGS_BOTTOM_CLEARANCE),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = maxW)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SonivaIconBtn(Ic.BACK, size = 38.dp, iconSize = 20.dp, containerColor = cs.surfaceContainerHigh, onClick = onBack)
                    if (cat == DesktopSettingsCat.OTHER) {
                        Text(cat.label, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    }
                }
                if (cat != DesktopSettingsCat.OTHER) {
                    Spacer(Modifier.height(14.dp))
                    Text(cat.label, style = MaterialTheme.typography.displaySmall, color = cs.onSurface, modifier = Modifier.padding(start = 4.dp))
                }
                Spacer(Modifier.height(18.dp))
                content()
            }
        }
    }
}

// ============================================================================
// 1) ACCOUNTS SUB-PAGE (100% Inline Drop-Down Accordion — ZERO Popups!)
// ============================================================================
@Composable
private fun AccountsSettingsPage(
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    onSyncedChanged: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val entries = remember(playerUi.ytmLoggedIn, playerUi.scLoggedIn, DesktopMaterialThemeState.prefsRev) {
        Accounts.unifiedAccounts()
    }
    var addOpen by remember { mutableStateOf(entries.isEmpty()) }
    var channelsOpen by remember { mutableStateOf(false) }
    var loadingChannels by remember { mutableStateOf(false) }
    var brandChannels by remember { mutableStateOf<List<YtmChannel>>(emptyList()) }

    fun toggleBrandChannels() {
        if (channelsOpen) {
            channelsOpen = false
            return
        }
        channelsOpen = true
        loadingChannels = true
        Accounts.probeActiveChannels { r ->
            loadingChannels = false
            r.onSuccess { chs ->
                brandChannels = chs
                if (chs.isEmpty()) snack.show("切替可能なチャンネルがありません")
            }.onFailure {
                channelsOpen = false
                snack.show("取得失敗: ${it.message}")
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        M3SettingsGroup("Sonivaに登録済みのアカウント") {
            if (entries.isEmpty()) {
                Text(
                    text = "登録されているアカウントはありません。下のリストから追加してください。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            } else {
                entries.forEach { entry ->
                    AccountEntryRow(
                        entry = entry,
                        onSelect = {
                            if (!entry.active) {
                                if (entry.service == AccountService.YT && entry.yt != null) Accounts.switchTo(entry.yt!!)
                                else if (entry.service == AccountService.SC && entry.sc != null) Accounts.switchToSc(entry.sc!!)
                                DesktopBootstrap.flushPrefs()
                                onSyncedChanged()
                                snack.show("${entry.name} に切り替えました")
                            }
                        },
                        onDeleteConfirmed = {
                            if (entry.service == AccountService.YT) Accounts.removeSaved(entry.id)
                            else Accounts.removeSavedSc(entry.id)
                            DesktopBootstrap.flushPrefs()
                            onSyncedChanged()
                            snack.show("アカウントを削除しました")
                        },
                    )
                }
            }

            InlineAddAccountAccordion(
                expanded = addOpen,
                onToggleExpanded = { addOpen = !addOpen },
                onSyncedChanged = onSyncedChanged,
                snack = snack,
            )

            if (Prefs.loggedIn) {
                SettingsClickRow(
                    icon = Ic.SWAP,
                    title = "YouTube チャンネルを分ける・追加",
                    sub = "同じ Google アカウント内のブランドチャンネルを取得",
                    showChevron = true,
                    onClick = ::toggleBrandChannels,
                )
                AnimatedVisibility(
                    visible = channelsOpen,
                    enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(cs.surfaceContainerHigh.copy(alpha = 0.65f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (loadingChannels) {
                            Text("チャンネル一覧を取得中…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(8.dp))
                        } else {
                            brandChannels.forEach { ch ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(cs.surfaceContainer)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            val name = Accounts.commitChannelsForActive(brandChannels, ch)
                                            DesktopBootstrap.flushPrefs()
                                            channelsOpen = false
                                            onSyncedChanged()
                                            snack.show("チャンネル切替: $name")
                                        }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    SonivaArtwork(url = ch.photo, modifier = Modifier.size(36.dp), circle = true, placeholderIcon = Ic.ACCOUNT)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(ch.name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                                        if (ch.handle.isNotBlank()) Text(ch.handle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                    }
                                    SonivaIcon(Ic.CHEVRON_RIGHT, modifier = Modifier.size(17.dp), tint = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountEntryRow(
    entry: UnifiedAccountEntry,
    onSelect: () -> Unit,
    onDeleteConfirmed: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    var confirmDeleteInline by remember(entry.id) { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onSelect)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SonivaArtwork(url = entry.photo, modifier = Modifier.size(40.dp), circle = true, placeholderIcon = Ic.ACCOUNT)
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val isYt = entry.service == AccountService.YT
                    ServiceChipPill(
                        entry.service.chip,
                        if (isYt) cs.primaryContainer else cs.tertiaryContainer,
                        if (isYt) cs.onPrimaryContainer else cs.onTertiaryContainer,
                    )
                    Text(entry.name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (entry.active) {
                        Text("• 使用中", style = MaterialTheme.typography.labelMedium, color = cs.primary)
                    }
                }
                if (entry.subtitle.isNotBlank()) {
                    Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (entry.active) {
                SonivaIcon(Ic.CHECK, modifier = Modifier.size(18.dp), tint = cs.primary)
            }
            if (onDeleteConfirmed != null) {
                SonivaIconBtn(
                    iconPath = if (confirmDeleteInline) Ic.CLOSE else Ic.DELETE,
                    size = 34.dp,
                    iconSize = 18.dp,
                    contentColor = if (confirmDeleteInline) cs.error else cs.onSurfaceVariant,
                ) { confirmDeleteInline = !confirmDeleteInline }
            }
        }

        if (onDeleteConfirmed != null) {
            AnimatedVisibility(
                visible = confirmDeleteInline,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, bottom = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(cs.errorContainer.copy(alpha = 0.32f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "「${entry.name}」の連携を解除しますか？",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SonivaPillButton("キャンセル", primary = false, tonal = true) { confirmDeleteInline = false }
                        SonivaPillButton("解除", Ic.DELETE, primary = true) {
                            confirmDeleteInline = false
                            onDeleteConfirmed()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServiceChipPill(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier.clip(CircleShape).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall.copy(fontFamily = SonivaFonts.sans, fontWeight = FontWeight.Bold), color = fg)
    }
}

// ============================================================================
// 2) DISCORD SUB-PAGE
// ============================================================================
@Composable
private fun DiscordSettingsPage(
    playerUi: SonivaPlayerUiState,
    onOpenInput: (String, String, String, String?, (String) -> Unit) -> Unit,
    snack: SonivaSnackController,
) {
    var previewSrc by remember { mutableStateOf(0) }
    var rpcOn by remember { mutableStateOf(Prefs.discordRpc) }
    var actMode by remember { mutableStateOf(Prefs.discordActivityMode) }
    var actName by remember { mutableStateOf(Prefs.discordActivityName) }
    var showArt by remember { mutableStateOf(Prefs.discordShowArt) }
    var showTitle by remember { mutableStateOf(Prefs.discordShowTitle) }
    var showArtist by remember { mutableStateOf(Prefs.discordShowArtist) }
    var showAlbum by remember { mutableStateOf(Prefs.discordShowAlbum) }
    var showTs by remember { mutableStateOf(Prefs.discordShowTimestamps) }
    var btnYtm by remember { mutableStateOf(Prefs.discordBtnYtm) }
    var btnSc by remember { mutableStateOf(Prefs.discordBtnSc) }
    var btnSoniva by remember { mutableStateOf(Prefs.discordBtnSoniva) }
    var btnSonivaMode by remember { mutableStateOf(Prefs.discordBtnSonivaMode) }
    var sonivaUrl by remember { mutableStateOf(Prefs.discordSonivaUrl) }
    var appId by remember { mutableStateOf(Prefs.discordAppId) }

    fun syncRpc() {
        DesktopBootstrap.flushPrefs()
        if (Prefs.discordRpc) DesktopDiscordIpc.onPlayback(true) else DesktopDiscordIpc.disconnect()
        playerUi.syncFromPlayer()
    }

    val sampleSong = playerUi.current ?: Song(
        videoId = if (previewSrc == 1) "sc:1000" else "dQw4w9WgXcQ",
        title = "新宝島",
        artists = listOf(Ref("サカナクション", null)),
        album = Ref("834.194", null),
        durationSec = 305,
        thumb = null,
    )
    val previewSong = if (playerUi.current != null && ((previewSrc == 1) == sampleSong.videoId.startsWith("sc:"))) {
        sampleSong
    } else {
        sampleSong.copy(videoId = if (previewSrc == 1) "sc:preview" else "ytm_preview")
    }
    val resolvedActName = DiscordRpc.resolveActivityName(previewSong, actMode, actName)
    val resolvedBtns = DiscordRpc.resolveButtons(previewSong, btnYtm, btnSc, btnSoniva, btnSonivaMode, sonivaUrl)

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        M3ConnectedGroup(
            options = listOf("YouTube Music", "SoundCloud"),
            icons = listOf(Ic.PLAY, Ic.CLOUD),
            selectedIndex = previewSrc,
            onSelect = { previewSrc = it },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF1E1F22))
                .border(1.dp, Color(0xFF2E3035), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("${resolvedActName}を再生中", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFB5BAC1))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showArt) {
                    SonivaArtwork(url = playerUi.current?.thumb, modifier = Modifier.size(68.dp), cornerRadius = 10.dp, placeholderIcon = Ic.ALBUM)
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (showTitle) Text(previewSong.title, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = Color(0xFFF2F3F5), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (showArtist) Text(previewSong.artistText, fontSize = 13.sp, color = Color(0xFFDBDEE1), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (showAlbum) Text(previewSong.album?.name ?: previewSong.title, fontSize = 12.5.sp, color = Color(0xFFB5BAC1), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (showTs) {
                        Spacer(Modifier.height(4.dp))
                        val frac = if (playerUi.durationMs > 0L) (playerUi.positionMs.toFloat() / playerUi.durationMs).coerceIn(0f, 1f) else 0.36f
                        Box(modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0xFF4E5058))) {
                            Box(modifier = Modifier.fillMaxWidth(frac).height(4.dp).clip(CircleShape).background(Color(0xFFF2F3F5)))
                        }
                    }
                }
            }
            if (resolvedBtns.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    resolvedBtns.forEach { (lbl, _) ->
                        Box(
                            modifier = Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF313338)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(lbl, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF2F3F5), maxLines = 1)
                        }
                    }
                }
            }
        }

        M3SettingsGroup("Discord Rich Presence（PC ローカル連携）") {
            SettingsClickRow(Ic.DISCORD, "接続状態", "${playerUi.discordStatus}（トークン不要・自動接続）") {
                DesktopDiscordIpc.onPlayback(true); playerUi.syncFromPlayer(); snack.show("Discord IPC を再同期しました")
            }
            SettingsSwitchRow(Ic.GAME, "リッチプレゼンスを表示", "再生中の曲を「リスニング中」として表示", rpcOn) {
                rpcOn = it; Prefs.discordRpc = it; syncRpc()
            }
        }

        M3SettingsGroup("アクティビティ名") {
            SettingsSegmentBlock("ステータスの表示名", listOf("Soniva・YTM/SC", "作曲者・曲名", "カスタム"), actMode) {
                actMode = it; Prefs.discordActivityMode = it; syncRpc()
            }
            AnimatedVisibility(
                visible = actMode == DiscordRpc.ACT_MODE_CUSTOM,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                SettingsClickRow(Ic.SPARKLE, "カスタムアクティビティ名", actName.ifBlank { "Soniva" }) {
                    onOpenInput("カスタムアクティビティ名", "Soniva", actName, null) { v ->
                        actName = v.trim().ifEmpty { "Soniva" }
                        Prefs.discordActivityName = actName
                        syncRpc()
                    }
                }
            }
        }

        M3SettingsGroup("表示項目のカスタマイズ") {
            SettingsSwitchRow(Ic.ALBUM, "ジャケット画像", "曲のアートワークを表示", showArt) { showArt = it; Prefs.discordShowArt = it; syncRpc() }
            SettingsSwitchRow(Ic.NOTE, "曲名", "1行目に曲タイトルを表示", showTitle) { showTitle = it; Prefs.discordShowTitle = it; syncRpc() }
            SettingsSwitchRow(Ic.ARTIST, "アーティスト名", "2行目にアーティストを表示", showArtist) { showArtist = it; Prefs.discordShowArtist = it; syncRpc() }
            SettingsSwitchRow(Ic.LIBRARY, "アルバム名", "3行目にアルバム名を表示", showAlbum) { showAlbum = it; Prefs.discordShowAlbum = it; syncRpc() }
            SettingsSwitchRow(Ic.HISTORY, "再生バー・経過時間", "曲の進行バーと残り時間を表示", showTs) { showTs = it; Prefs.discordShowTimestamps = it; syncRpc() }
        }

        M3SettingsGroup("ボタン設定") {
            SettingsSwitchRow(Ic.PLAY, "「YouTube Musicで聴く」ボタン", "YouTube Music の曲再生時に表示", btnYtm) { btnYtm = it; Prefs.discordBtnYtm = it; syncRpc() }
            SettingsSwitchRow(Ic.CLOUD, "「SoundCloudで聴く」ボタン", "SoundCloud の曲再生時に表示", btnSc) { btnSc = it; Prefs.discordBtnSc = it; syncRpc() }
            SettingsSwitchRow(Ic.SPARKLE, "Soniva ボタン（将来用）", "2つ目のボタンとして Soniva の案内リンクを表示", btnSoniva) { btnSoniva = it; Prefs.discordBtnSoniva = it; syncRpc() }
            AnimatedVisibility(
                visible = btnSoniva,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                Column {
                    SettingsSegmentBlock("ボタンのラベル", listOf("Sonivaで聴く", "Sonivaをインストール"), btnSonivaMode) {
                        btnSonivaMode = it; Prefs.discordBtnSonivaMode = it; syncRpc()
                    }
                    SettingsClickRow(Ic.SHARE, "Soniva ボタンのリンク URL", sonivaUrl.ifBlank { "未設定（https://〜 を設定すると Discord に表示）" }) {
                        onOpenInput("Soniva ボタンのリンク URL", "https://...", sonivaUrl, "公開ページや配布 URL を設定すると Discord のボタンに反映されます。") { v ->
                            sonivaUrl = v.trim(); Prefs.discordSonivaUrl = sonivaUrl; syncRpc()
                        }
                    }
                }
            }
        }

        M3SettingsGroup("詳細設定") {
            SettingsClickRow(Ic.ALBUM, "Application ID（カスタム設定）", appId.ifBlank { "自動（ジャケット表示対応済み）" }) {
                onOpenInput(
                    "Application ID",
                    "空欄で自動設定",
                    appId,
                    "空欄のままでも再生中ジャケットが表示されます。独自の Discord Application ID を使いたい場合のみ入力してください。",
                ) { v ->
                    appId = v.trim(); Prefs.discordAppId = appId; syncRpc(); snack.show("Application ID を更新しました")
                }
            }
        }
    }
}

// ============================================================================
// 3) APPEARANCE SUB-PAGE (Pinned Dual Home + Player Live Preview + Focus Camera)
// ============================================================================
@Composable
private fun AppearanceSplitScaffold(
    playerUi: SonivaPlayerUiState,
    snack: SonivaSnackController,
    onBack: () -> Unit,
    onOpenHomeLayout: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var previewFocus by remember { mutableStateOf(PreviewFocus.FULL) }
    val scrollState = rememberLazyListState()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 940.dp
        if (wide) {
            // Mobile Landscape Split: Left 44% pinned Dual Live Preview | Right 56% scrollable settings with DstIn fade!
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 28.dp, end = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.44f)
                        .fillMaxHeight()
                        .padding(top = SETTINGS_TOP_CLEARANCE, bottom = SETTINGS_BOTTOM_CLEARANCE - 10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SonivaIconBtn(Ic.BACK, size = 38.dp, iconSize = 20.dp, containerColor = cs.surfaceContainerHigh, onClick = onBack)
                        Text(DesktopSettingsCat.APPEARANCE.label, style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                    }
                    Spacer(Modifier.height(16.dp))
                    AppearanceDualLivePreview(
                        playerUi = playerUi,
                        focus = previewFocus,
                        onResetFocus = { previewFocus = PreviewFocus.FULL },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }

                LazyColumn(
                    state = scrollState,
                    modifier = Modifier
                        .weight(0.56f)
                        .fillMaxHeight()
                        .mouseDragScroll(scrollState, Orientation.Vertical)
                        .lazyListVerticalFadeMask(
                            state = scrollState,
                            topMaskOffset = SONIVA_TITLEBAR_HEIGHT_DP.dp,
                            topFade = 26.dp,
                            bottomFade = 52.dp,
                            persistentBottomFade = 34.dp,
                        ),
                    contentPadding = PaddingValues(top = SETTINGS_TOP_CLEARANCE, bottom = SETTINGS_BOTTOM_CLEARANCE),
                ) {
                    item {
                        AppearanceControlsColumn(
                            onFocus = { previewFocus = it },
                            onOpenHomeLayout = onOpenHomeLayout,
                            snack = snack,
                        )
                    }
                }
            }
        } else {
            // Portrait / Narrow Split: Pinned Dual Live Preview on top + Scrollable settings below!
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(SETTINGS_TOP_CLEARANCE))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SonivaIconBtn(Ic.BACK, size = 38.dp, iconSize = 20.dp, containerColor = cs.surfaceContainerHigh, onClick = onBack)
                    Text(DesktopSettingsCat.APPEARANCE.label, style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
                }
                Spacer(Modifier.height(12.dp))
                AppearanceDualLivePreview(
                    playerUi = playerUi,
                    focus = previewFocus,
                    onResetFocus = { previewFocus = PreviewFocus.FULL },
                    modifier = Modifier.fillMaxWidth().height(232.dp),
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    state = scrollState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .mouseDragScroll(scrollState, Orientation.Vertical)
                        .lazyListVerticalFadeMask(
                            state = scrollState,
                            topFade = 20.dp,
                            bottomFade = 50.dp,
                            persistentBottomFade = 34.dp,
                        ),
                    contentPadding = PaddingValues(top = 6.dp, bottom = SETTINGS_BOTTOM_CLEARANCE),
                ) {
                    item {
                        AppearanceControlsColumn(
                            onFocus = { previewFocus = it },
                            onOpenHomeLayout = onOpenHomeLayout,
                            snack = snack,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppearanceControlsColumn(
    onFocus: (PreviewFocus) -> Unit,
    onOpenHomeLayout: (() -> Unit)?,
    snack: SonivaSnackController,
) {
    val cs = MaterialTheme.colorScheme
    var appThemePicker by remember { mutableStateOf(AppTheme.pickerIndex(Prefs.appTheme)) }
    var uiScaleIdx by remember { mutableStateOf(DesktopMaterialThemeState.uiScaleIndex) }
    var showTabText by remember { mutableStateOf(DesktopMaterialThemeState.showTabLabels) }
    var wmManaged by remember { mutableStateOf(DesktopMaterialThemeState.wmManaged) }
    var artTheme by remember { mutableStateOf(Prefs.playerArtTheme) }
    var ctrlTheme by remember { mutableStateOf(Prefs.playerCtrlTheme) }
    var seekWave by remember { mutableStateOf(Prefs.seekWaveform) }
    var seekWavePos by remember { mutableStateOf(Prefs.seekWaveformPos) }

    var specOn by remember { mutableStateOf(Prefs.spectrumEnabled) }
    var specLayout by remember { mutableStateOf(Prefs.spectrumLayout) }
    var specBlur by remember { mutableStateOf(Prefs.spectrumMotionBlur) }
    var specAdv by remember { mutableStateOf(Prefs.spectrumAdvanced) }
    var specDensity by remember { mutableStateOf(Prefs.spectrumDensity) }
    var specGap by remember { mutableStateOf(Prefs.spectrumGap) }
    var specHeight by remember { mutableStateOf(Prefs.spectrumHeight) }
    var specOpacity by remember { mutableStateOf(Prefs.spectrumOpacity) }
    var specSmooth by remember { mutableStateOf(Prefs.spectrumSmoothPct) }

    var homeBg by remember { mutableStateOf(Prefs.homeCategoryBg) }
    var sdRows by remember { mutableStateOf(Prefs.speedDialRows) }

    var themeModeUi by remember {
        mutableStateOf(when (Prefs.themeMode) { 1 -> 0; 2 -> 1; else -> 2 })
    }
    var dynColor by remember { mutableStateOf(Prefs.dynamicPlayer) }
    var seedCol by remember { mutableStateOf(Prefs.seedColor) }
    var blurOn by remember { mutableStateOf(Prefs.blur) }

    fun applyAppearance(focus: PreviewFocus, pulse: Boolean = false) {
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs(triggerThemePulse = pulse)
        onFocus(focus)
    }

    val homeEntries = remember(DesktopMaterialThemeState.prefsRev) { HomeLayoutStore.list() }
    val hiddenCount = homeEntries.count { it.hidden }
    val homeLayoutSub = when {
        homeEntries.isEmpty() -> "カテゴリの並び替えと非表示を設定"
        hiddenCount > 0 -> "${homeEntries.size}カテゴリ • ${hiddenCount}件非表示"
        else -> "${homeEntries.size}カテゴリ • クリックして並び替え"
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        M3SettingsGroup("アプリ全体のテーマ") {
            SettingsSegmentBlock(
                caption = "デザインスタイル",
                options = listOf("Material", "Solid", "Graphite", "Everything"),
                icons = listOf(Ic.PALETTE, Ic.FULLSCREEN, Ic.SQUARE, Ic.DOT_GRID),
                selectedIndex = appThemePicker,
            ) { idx ->
                appThemePicker = idx
                Prefs.appTheme = AppTheme.fromPickerIndex(idx)
                applyAppearance(PreviewFocus.FULL, pulse = true)
            }
            SettingsSegmentBlock(
                caption = "UIスケール（FHDモニター最適化）",
                options = listOf("コンパクト (100%)", "標準 (116%)", "大きめ (128%)"),
                selectedIndex = uiScaleIdx,
            ) { idx ->
                uiScaleIdx = idx
                DesktopMaterialThemeState.setUiScaleIndexPref(idx)
                DesktopBootstrap.flushPrefs()
                onFocus(PreviewFocus.FULL)
            }
            SettingsSwitchRow(
                icon = Ic.HOME,
                title = "タブのテキストを表示",
                sub = "オフにすると下部タブバーをアイコンのみのコンパクト表示にします",
                checked = showTabText,
            ) { on ->
                showTabText = on
                DesktopMaterialThemeState.setShowTabLabelsPref(on)
                DesktopBootstrap.flushPrefs()
                onFocus(PreviewFocus.FULL)
            }
            if (DesktopWinWmControl.isWindows) {
                SettingsSwitchRow(
                    icon = Ic.FULLSCREEN,
                    title = "ウィンドウマネージャーの影響を受ける",
                    sub = "オフ（推奨）時は起動時の強制フルサイズ化やタイル配置を防ぎます",
                    checked = wmManaged,
                ) { on ->
                    wmManaged = on
                    DesktopMaterialThemeState.setWmManagedPref(on)
                    DesktopBootstrap.flushPrefs()
                    snack.show(if (on) "ウィンドウマネージャー連携をオンにしました" else "ウィンドウマネージャーの影響をオフにしました")
                }
            }
        }

        M3SettingsGroup("再生画面のテーマ") {
            SettingsSegmentBlock(
                caption = "ジャケット表示",
                options = listOf("Material", "Solid", "Lean", "Everything"),
                icons = listOf(Ic.ALBUM, Ic.FULLSCREEN, Ic.SQUARE, Ic.DOT_GRID),
                selectedIndex = artTheme,
            ) { artTheme = it; Prefs.playerArtTheme = it; applyAppearance(PreviewFocus.ARTWORK) }

            SettingsSegmentBlock(
                caption = "コントロール",
                options = listOf("Material", "Solid", "Lean", "Everything"),
                icons = listOf(Ic.NOTE, Ic.PLAY, Ic.CIRCLE_PLAY, Ic.DOT_GRID),
                selectedIndex = ctrlTheme,
            ) { ctrlTheme = it; Prefs.playerCtrlTheme = it; applyAppearance(PreviewFocus.CONTROLS) }

            SettingsSwitchRow(Ic.WAVEFORM, "シークバーに音量波形を表示", "どのテーマでも曲の音量に合わせた波形を表示", seekWave) {
                seekWave = it; Prefs.seekWaveform = it; applyAppearance(PreviewFocus.CONTROLS)
            }
            AnimatedVisibility(
                visible = seekWave,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                SettingsSegmentBlock("波形の表示位置", listOf("上側のみ", "下側のみ", "両方"), seekWavePos) {
                    seekWavePos = it; Prefs.seekWaveformPos = it; applyAppearance(PreviewFocus.CONTROLS)
                }
            }

            SettingsSwitchRow(Ic.EQUALIZER, "オーディオスペクトラム", "再生画面の背景に音の周波数に合わせて動くバーを表示", specOn) {
                specOn = it; Prefs.spectrumEnabled = it; applyAppearance(PreviewFocus.SPECTRUM)
            }
            AnimatedVisibility(
                visible = specOn,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                Column {
                    SettingsSegmentBlock("周波数の並び", listOf("低音→高音", "中央音圧", "左右対称"), specLayout) {
                        specLayout = it; Prefs.spectrumLayout = it; applyAppearance(PreviewFocus.SPECTRUM)
                    }
                    SettingsSwitchRow(Ic.BLUR, "モーションブラー", "バーの動きになめらかな残像を加える", specBlur) {
                        specBlur = it; Prefs.spectrumMotionBlur = it; applyAppearance(PreviewFocus.SPECTRUM)
                    }
                    SettingsSwitchRow(Ic.CURVE, "高度なカスタム", "スライダーで密度・間隔・高さ・透明度・なめらかさを細かく調整", specAdv) {
                        specAdv = it; Prefs.spectrumAdvanced = it; applyAppearance(PreviewFocus.SPECTRUM)
                    }
                    if (!specAdv) {
                        SettingsSegmentBlock("バーの密度", listOf("少なめ", "標準", "多め"), SpectrumParams.nearestPresetIndex(specDensity, SpectrumParams.DENSITY_PRESETS)) {
                            specDensity = SpectrumParams.DENSITY_PRESETS[it]; Prefs.spectrumDensity = specDensity; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSegmentBlock("バー同士の間隔", listOf("狭い", "標準", "広い"), SpectrumParams.nearestPresetIndex(specGap, SpectrumParams.GAP_PRESETS)) {
                            specGap = SpectrumParams.GAP_PRESETS[it]; Prefs.spectrumGap = specGap; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSegmentBlock("バーの高さ", listOf("低め", "標準", "高め"), SpectrumParams.nearestPresetIndex(specHeight, SpectrumParams.HEIGHT_PRESETS)) {
                            specHeight = SpectrumParams.HEIGHT_PRESETS[it]; Prefs.spectrumHeight = specHeight; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSegmentBlock("バーの透明度", listOf("うすめ", "標準", "濃いめ"), SpectrumParams.nearestPresetIndex(specOpacity, SpectrumParams.OPACITY_PRESETS)) {
                            specOpacity = SpectrumParams.OPACITY_PRESETS[it]; Prefs.spectrumOpacity = specOpacity; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSegmentBlock("動きのなめらかさ", listOf("キビキビ", "標準", "なめらか"), SpectrumParams.nearestPresetIndex(specSmooth, SpectrumParams.SMOOTH_PRESETS)) {
                            specSmooth = SpectrumParams.SMOOTH_PRESETS[it]; Prefs.spectrumSmoothPct = specSmooth; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                    } else {
                        SettingsSliderRow("バーの密度", "$specDensity 本", specDensity.toFloat(), 16f..96f) {
                            specDensity = ((it / 2f).roundToInt() * 2).coerceIn(16, 96); Prefs.spectrumDensity = specDensity; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSliderRow("バー同士の間隔", "$specGap %", specGap.toFloat(), 10f..85f) {
                            specGap = ((it / 5f).roundToInt() * 5).coerceIn(10, 85); Prefs.spectrumGap = specGap; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSliderRow("バーの高さ", "$specHeight %", specHeight.toFloat(), 25f..100f) {
                            specHeight = ((it / 5f).roundToInt() * 5).coerceIn(25, 100); Prefs.spectrumHeight = specHeight; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSliderRow("バーの透明度", "$specOpacity %", specOpacity.toFloat(), 15f..100f) {
                            specOpacity = ((it / 5f).roundToInt() * 5).coerceIn(15, 100); Prefs.spectrumOpacity = specOpacity; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                        SettingsSliderRow("動きのなめらかさ", "$specSmooth %", specSmooth.toFloat(), 0f..100f) {
                            specSmooth = ((it / 5f).roundToInt() * 5).coerceIn(0, 100); Prefs.spectrumSmoothPct = specSmooth; applyAppearance(PreviewFocus.SPECTRUM)
                        }
                    }
                    Row(modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                        SonivaPillButton("設定をリセット", Ic.REFRESH, primary = false, tonal = true) {
                            SpectrumParams.resetDefaults()
                            specLayout = Prefs.spectrumLayout
                            specBlur = Prefs.spectrumMotionBlur
                            specDensity = Prefs.spectrumDensity
                            specGap = Prefs.spectrumGap
                            specHeight = Prefs.spectrumHeight
                            specOpacity = Prefs.spectrumOpacity
                            specSmooth = Prefs.spectrumSmoothPct
                            applyAppearance(PreviewFocus.SPECTRUM)
                            snack.show("スペクトラム設定をリセットしました")
                        }
                    }
                }
            }
        }

        M3SettingsGroup("ホーム画面") {
            SettingsSegmentBlock("カテゴリの背景", listOf("なし", "アクセント", "グレー"), homeBg) {
                homeBg = it; Prefs.homeCategoryBg = it; applyAppearance(PreviewFocus.FULL)
            }
            if (onOpenHomeLayout != null) {
                SettingsClickRow(Ic.GRID, "ホームの並び替え・非表示", homeLayoutSub, showChevron = true, iconTint = cs.primary, onClick = onOpenHomeLayout)
            }
        }

        // Speed Dial Settings: ONLY row count (1..4), no paging toggle!
        M3SettingsGroup("スピードダイヤル") {
            SettingsSegmentBlock("縦の列数", listOf("1列", "2列", "3列", "4列"), (sdRows - 1).coerceIn(0, 3)) {
                sdRows = it + 1; Prefs.speedDialRows = sdRows; applyAppearance(PreviewFocus.SPEED_DIAL)
            }
        }

        M3SettingsGroup("カラーとテーマ") {
            SettingsSegmentBlock(
                caption = "テーマモード",
                options = listOf("ライト", "ダーク", "自動"),
                icons = listOf(Ic.LIGHT, Ic.DARK, Ic.AUTO),
                selectedIndex = themeModeUi,
            ) { idx ->
                themeModeUi = idx
                Prefs.themeMode = when (idx) { 0 -> 1; 1 -> 2; else -> 0 }
                applyAppearance(PreviewFocus.FULL, pulse = true)
            }

            if (AppTheme.isEverything(Prefs.appTheme)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(Scheme.NOTHING_RED).copy(alpha = 0.10f))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(modifier = Modifier.width(3.dp).height(34.dp).background(Color(Scheme.NOTHING_RED)))
                    Text(
                        text = "Everything テーマではアクセントカラーは無効です（モノクロ基準・最小限のシグナルレッド）",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                    )
                }
            } else {
                SettingsSwitchRow(Ic.SPARKLE, "アートワークの色を使う", "ジャケットの色でアプリ全体を自動配色", dynColor) {
                    dynColor = it; Prefs.dynamicPlayer = it; applyAppearance(PreviewFocus.FULL)
                }
                AnimatedVisibility(
                    visible = !dynColor,
                    enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                    exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                        Text("アクセントカラー", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(DesktopMaterialThemeState.seedPalette.toList()) { argb ->
                                val sel = seedCol == argb
                                val swCorner by animateFloatAsState(if (sel) 12f else 18f, M3.spatialFast(), label = "swC")
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(swCorner.dp))
                                        .background(Color(argb))
                                        .then(if (sel) Modifier.border(2.5.dp, cs.onSurface, RoundedCornerShape(swCorner.dp)) else Modifier)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            seedCol = argb; Prefs.seedColor = argb; applyAppearance(PreviewFocus.FULL, pulse = true)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (sel) SonivaIcon(Ic.CHECK, modifier = Modifier.size(18.dp), tint = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }

        M3SettingsGroup("エフェクト") {
            SettingsSwitchRow(Ic.BLUR, "マテリアルブラー", "タブや再生バー・ボタンなどのUIにすりガラス透過ブラーを適用", blurOn) {
                blurOn = it; Prefs.blur = it; applyAppearance(PreviewFocus.FULL)
            }
        }
    }
}

// ============================================================================
// 4) HOME_LAYOUT SUB-PAGE
// ============================================================================
@Composable
private fun HomeLayoutSettingsPage(snack: SonivaSnackController) {
    val cs = MaterialTheme.colorScheme
    var entries by remember { mutableStateOf(HomeLayoutStore.list()) }

    fun sync(next: List<HomeLayoutStore.Entry>) {
        entries = next
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs()
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            text = "上下ボタンでホームの順番を入れ替え、目のアイコンで非表示にできます。背景チップをクリックするとカテゴリごとの背景も個別に設定できます。",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
        )

        M3SettingsGroup("表示順とカテゴリ設定") {
            if (entries.isEmpty()) {
                Text(
                    text = "ホームタブを一度開くと、表示されているカテゴリがここに一覧表示されます。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(18.dp),
                )
            } else {
                entries.forEachIndexed { idx, e ->
                    if (idx > 0) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f), modifier = Modifier.padding(horizontal = 18.dp))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer { alpha = if (e.hidden) 0.48f else 1f }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(e.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (e.source.isNotBlank()) {
                                    ServiceChipPill(e.source, cs.secondaryContainer, cs.onSecondaryContainer)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(cs.surfaceContainerHighest)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { sync(HomeLayoutStore.cycleBgOverride(e.id)) }
                                        .padding(horizontal = 9.dp, vertical = 2.dp),
                                ) {
                                    Text("背景: ${HomeCategoryBg.label(e.bgOverride)}", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                }
                            }
                        }
                        SonivaIconBtn(Ic.UP, size = 34.dp, iconSize = 18.dp, contentColor = cs.onSurfaceVariant.copy(alpha = if (idx > 0) 1f else 0.28f)) {
                            if (idx > 0) sync(HomeLayoutStore.move(e.id, -1))
                        }
                        SonivaIconBtn(Ic.DOWN, size = 34.dp, iconSize = 18.dp, contentColor = cs.onSurfaceVariant.copy(alpha = if (idx < entries.lastIndex) 1f else 0.28f)) {
                            if (idx < entries.lastIndex) sync(HomeLayoutStore.move(e.id, 1))
                        }
                        SonivaIconBtn(if (e.hidden) Ic.EYE_OFF else Ic.EYE, size = 34.dp, iconSize = 18.dp, contentColor = if (e.hidden) cs.onSurfaceVariant else cs.primary) {
                            sync(HomeLayoutStore.setHidden(e.id, !e.hidden))
                        }
                    }
                }
            }
        }

        SonivaPillButton("デフォルトの順番に戻す", Ic.REFRESH, primary = false, tonal = true) {
            HomeLayoutStore.reset()
            sync(emptyList())
            snack.show("ホームの並び順をリセットしました")
        }
    }
}

// ============================================================================
// 5) PLAYBACK SUB-PAGE
// ============================================================================
@Composable
private fun PlaybackSettingsPage(
    playerUi: SonivaPlayerUiState,
    onOpenEqualizer: () -> Unit,
    onSyncedChanged: () -> Unit,
    snack: SonivaSnackController,
) {
    val cs = MaterialTheme.colorScheme
    var svcMode by remember { mutableStateOf(Prefs.serviceMode) }
    var singleSvc by remember { mutableStateOf(Prefs.singleService) }
    var showChip by remember { mutableStateOf(Prefs.showSourceChip) }
    var localOn by remember { mutableStateOf(Prefs.localMediaEnabled) }

    var dseeOn by remember { mutableStateOf(Prefs.dseeEnabled) }
    var dseeMode by remember { mutableStateOf(Prefs.dseeMode) }
    var normOn by remember { mutableStateOf(Prefs.normalizeAudio) }
    var skipSilence by remember { mutableStateOf(Prefs.skipOutroSilence) }
    var seekStep by remember { mutableStateOf(Prefs.seekStepSec) }
    var stopOnClose by remember { mutableStateOf(Prefs.stopOnTaskKill) }

    var lyrCenter by remember { mutableStateOf(Prefs.lyricsCenterAlign) }
    var lyrSize by remember { mutableStateOf(Prefs.lyricsFontSize) }
    var lrcTick by remember { mutableStateOf(0) }

    var region by remember { mutableStateOf(Prefs.contentRegion) }
    val outputs = remember { DesktopAudioOutputs.listOutputNames() }

    LaunchedEffect(Unit) {
        // PC edition always enforces highest stream quality & direct Opus/AAC stream mode
        if (Prefs.lowQuality || Prefs.streamMode != 1) {
            Prefs.lowQuality = false
            Prefs.streamMode = 1
            Player.clearStreamCache()
            DesktopBootstrap.flushPrefs()
        }
    }

    fun saveAndNotify() {
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs()
    }

    val curSong = playerUi.current
    val curHasLrc = remember(curSong?.videoId, lrcTick) { curSong != null && LocalLyricsStore.has(curSong.videoId) }
    val totalLrcCount = remember(lrcTick) { LocalLyricsStore.count() }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        M3SettingsGroup("音楽サービス") {
            SettingsSegmentBlock("表示モード", listOf("モード切替", "すべて混ぜる", "絞る"), svcMode) {
                svcMode = it; Prefs.serviceMode = it; saveAndNotify(); onSyncedChanged()
            }
            AnimatedVisibility(
                visible = svcMode == ServicePolicy.MODE_SINGLE,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                SettingsSegmentBlock(
                    caption = "使用するサービス（ソース表記は自動で非表示）",
                    options = listOf("YouTube Music", "SoundCloud"),
                    icons = listOf(Ic.PLAY, Ic.CLOUD),
                    selectedIndex = singleSvc.coerceIn(0, 1),
                ) { singleSvc = it; Prefs.singleService = it; saveAndNotify(); onSyncedChanged() }
            }
            AnimatedVisibility(
                visible = svcMode != ServicePolicy.MODE_SINGLE,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                SettingsSwitchRow(Ic.SPARKLE, "サービスのチップを表示", "再生画面や曲リストに YTM / SoundCloud を表示", showChip) {
                    showChip = it; Prefs.showSourceChip = it; saveAndNotify()
                }
            }
            SettingsSwitchRow(Ic.FOLDER, "ローカルメディアを使用", "オフにするとホームや検索からローカル曲を非表示にします", localOn) {
                localOn = it
                Prefs.localMediaEnabled = it
                if (!it && Prefs.activeService == ServicePolicy.SVC_LOCAL) Prefs.activeService = ServicePolicy.SVC_YTM
                saveAndNotify(); onSyncedChanged()
            }
        }

        M3SettingsGroup("オーディオと再生") {
            SettingsSwitchRow(Ic.SPARKLE, "DSEE 高音質補完", "圧縮音源で削られた高域の余韻と空気感をリアルタイム復元", dseeOn) {
                dseeOn = it; Prefs.dseeEnabled = it
                val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
                saveAndNotify()
                snack.showEffectApply("DSEE", delayMs)
            }
            AnimatedVisibility(
                visible = dseeOn,
                enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
                exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(120)),
            ) {
                SettingsSegmentBlock("高音質補完モード", listOf(DseeMode.label(0), DseeMode.label(1), DseeMode.label(2)), dseeMode) {
                    dseeMode = it; Prefs.dseeMode = it
                    val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
                    saveAndNotify()
                    snack.showEffectApply("DSEE", delayMs)
                }
            }
            SettingsClickRow(
                icon = Ic.EQUALIZER,
                title = "イコライザー",
                sub = EqPresets.statusSummary(Prefs.eqEnabled, Prefs.eqPreset),
                showChevron = true,
                onClick = onOpenEqualizer,
            )
            SettingsSwitchRow(Ic.WAVEFORM, "音量の平均化", "曲ごとの音量差を自動で均一化", normOn) {
                normOn = it; Prefs.normalizeAudio = it; Player.refreshAudioEffects(); saveAndNotify()
            }
            SettingsSwitchRow(Ic.FAST_FORWARD, "アウトロ後の空白をスキップ", "曲末の長い無音を自動検出して次の曲へ進みます", skipSilence) {
                skipSilence = it; Prefs.skipOutroSilence = it; Player.refreshAudioEffects(); saveAndNotify()
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SonivaIcon(Ic.HISTORY, modifier = Modifier.size(22.dp), tint = cs.onSurfaceVariant)
                Column(modifier = Modifier.weight(1f)) {
                    Text("スキップ秒数", style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
                    Text("ジャケット端ダブルクリック・左右キーの送り・戻し幅", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                M3StepCounter(value = seekStep, range = 1..60, suffix = "秒") {
                    seekStep = it; Prefs.seekStepSec = it; saveAndNotify()
                }
            }
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                Text("出力デバイス", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterPill("システム既定", playerUi.outputName == null) {
                            Player.setPreferredOutputName(null); playerUi.syncFromPlayer()
                        }
                    }
                    items(outputs) { dev ->
                        FilterPill(dev.take(28), playerUi.outputName == dev) {
                            Player.setPreferredOutputName(dev); playerUi.syncFromPlayer()
                        }
                    }
                }
            }
            SettingsSwitchRow(Ic.CLOSE, "ウィンドウ終了時に再生を停止", "アプリを閉じると音声出力をクリーンに停止します", stopOnClose) {
                stopOnClose = it; Prefs.stopOnTaskKill = it; saveAndNotify()
            }
        }

        M3SettingsGroup("歌詞") {
            SettingsSwitchRow(Ic.LYRICS, "歌詞を中央揃えにする", "再生画面の歌詞を中央寄せで表示します", lyrCenter) {
                lyrCenter = it; Prefs.lyricsCenterAlign = it; saveAndNotify()
            }
            SettingsSegmentBlock("歌詞の文字サイズ", listOf("小", "標準", "大", "特大"), lyrSize) {
                lyrSize = it; Prefs.lyricsFontSize = it; saveAndNotify()
            }
            SettingsClickRow(
                icon = Ic.LYRICS,
                title = "ローカル歌詞 (.lrc) を読み込む",
                sub = if (curSong != null) "再生中の「${curSong.title}」に .lrc / .txt を紐付け" else "まず曲を再生してから読み込んでください",
            ) {
                val sg = playerUi.current
                if (sg == null) {
                    snack.show("まず曲を再生してから読み込んでください")
                } else {
                    val fd = FileDialog(null as Frame?, "ローカル歌詞を選択", FileDialog.LOAD).apply { isVisible = true }
                    if (fd.file != null && fd.directory != null) {
                        val saved = LocalLyricsStore.save(sg.videoId, File(fd.directory, fd.file).readBytes())
                        if (saved != null) {
                            Player.reloadCurrentLyrics(); playerUi.syncFromPlayer(); lrcTick++
                            snack.show("ローカル歌詞を読み込みました")
                        } else snack.show("歌詞ファイルを解析できませんでした")
                    }
                }
            }
            if (curHasLrc && curSong != null) {
                SettingsClickRow(Ic.DELETE, "現在の曲のローカル歌詞を削除", "オンライン歌詞の自動取得に戻します") {
                    LocalLyricsStore.delete(curSong.videoId)
                    LyricsProvider.invalidate(curSong.videoId)
                    Player.reloadCurrentLyrics()
                    playerUi.syncFromPlayer(); lrcTick++
                    snack.show("ローカル歌詞を削除しました")
                }
            }
            if (totalLrcCount > 0) {
                SettingsClickRow(Ic.DELETE, "保存済みのローカル歌詞をすべて削除", "${totalLrcCount} 件の .lrc ファイルを削除") {
                    LocalLyricsStore.clearAll()
                    LyricsProvider.clearCache()
                    Player.reloadCurrentLyrics()
                    playerUi.syncFromPlayer(); lrcTick++
                    snack.show("ローカル歌詞をすべて削除しました")
                }
            }
        }

        M3SettingsGroup("ストリームと地域") {
            SettingsSegmentBlock("コンテンツの地域・言語", listOf("日本 (JP)", "米国 (US)", "端末設定"), region) {
                region = it; Prefs.contentRegion = it; saveAndNotify(); onSyncedChanged()
            }
            SettingsInfoRow("音質・ストリーム方式", "最高音質ダイレクト固定（32-bit Float / 高精度 Sinc SRC）")
        }
    }
}

// ============================================================================
// 6) EQUALIZER SUB-PAGE (Dedicated PC-Optimized Studio Equalizer — ZERO Modal Popups!)
// ============================================================================

/** Pure-Kotlin helper powering zero-friction PC Equalizer auto-forking & cloning. */
object DesktopEqStudioLogic {
    /**
     * Ensures an editable [CustomEqStore.Entry] is active when the user drags/scrolls any band:
     * if [selectedId] is already a custom preset, updates its bands in-place; if [selectedId] is a
     * built-in preset, automatically forks & activates `"${presetName} カスタム"` with zero popups!
     */
    fun ensureEditableCustomPreset(
        selectedId: Int,
        newBands: FloatArray,
        preferredColorIdx: Int,
    ): CustomEqStore.Entry {
        val raw = EqPresets.serializeBands(newBands)
        val existing = CustomEqStore.list().firstOrNull { it.id == selectedId }
        if (existing != null) {
            CustomEqStore.updateBands(existing.id, raw)
            Prefs.eqPreset = existing.id
            Prefs.eqCustomBands = raw
            Prefs.eqEnabled = true
            return CustomEqStore.list().first { it.id == existing.id }
        }
        val baseName = EqPresets.ALL.firstOrNull { it.id == selectedId }?.name ?: "フラット"
        val forkName = "$baseName カスタム"
        val created = CustomEqStore.create(forkName, preferredColorIdx, raw)
        Prefs.eqPreset = created.id
        Prefs.eqCustomBands = created.bandsRaw
        Prefs.eqEnabled = true
        return created
    }
}

@Composable
private fun EqualizerSettingsPage(snack: SonivaSnackController) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    LaunchedEffect(Unit) { CustomEqStore.initAndSyncActive() }

    var eqOn by remember { mutableStateOf(Prefs.eqEnabled) }
    var selectedId by remember { mutableStateOf(Prefs.eqPreset) }
    var customs by remember { mutableStateOf(CustomEqStore.list()) }
    var curveMode by remember { mutableStateOf(Prefs.eqCurveMode) }
    var bands by remember(selectedId) {
        mutableStateOf(EqPresets.uiBandsFor(selectedId).toList())
    }

    val activeCustom = customs.firstOrNull { it.id == selectedId }
    var draftName by remember(selectedId, activeCustom?.name) {
        mutableStateOf(activeCustom?.name ?: EqPresets.statusSummary(true, selectedId))
    }
    var nextColorIdx by remember(selectedId, activeCustom?.colorIdx) {
        mutableStateOf(activeCustom?.colorIdx ?: (customs.size % EqPresets.CUSTOM_PALETTE.size))
    }

    fun notifyEq(showChip: Boolean = true) {
        val delayMs = Player.refreshAudioEffectsAndEstimateDelayMs()
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs()
        if (showChip) snack.showEffectApply("イコライザ", delayMs)
    }

    fun createNewCustomFromCurrent(cloneCurrent: Boolean) {
        val seedArray = if (cloneCurrent) bands.toFloatArray() else FloatArray(EqPresets.BAND_COUNT) { 0f }
        val baseLabel = if (cloneCurrent) {
            (activeCustom?.name ?: EqPresets.ALL.firstOrNull { it.id == selectedId }?.name ?: "カスタム") + " のコピー"
        } else {
            "カスタム ${customs.size + 1}"
        }
        val colIdx = (customs.size) % EqPresets.CUSTOM_PALETTE.size
        val created = CustomEqStore.create(baseLabel, colIdx, EqPresets.serializeBands(seedArray))
        customs = CustomEqStore.list()
        selectedId = created.id
        eqOn = true
        Prefs.eqPreset = created.id
        Prefs.eqCustomBands = created.bandsRaw
        Prefs.eqEnabled = true
        bands = seedArray.toList()
        draftName = created.name
        nextColorIdx = created.colorIdx
        notifyEq(showChip = true)
    }

    val accentCol = if (activeCustom != null) {
        Color(EqPresets.customColor(activeCustom.colorIdx))
    } else {
        Color(EqPresets.cardColorFor(selectedId))
    }
    val rackShape = RoundedCornerShape(tw.cardRadiusDp.dp)

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        // 1) ALWAYS-VISIBLE PC STUDIO 10-BAND GRAPHIC & CURVE RACK (Zero Modal Popups!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(rackShape)
                .background(cs.surfaceContainer)
                .then(
                    if (eqOn) Modifier.border(1.dp, accentCol.copy(alpha = 0.48f), rackShape)
                    else if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), rackShape)
                    else Modifier,
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Studio Top Bar: Master Switch + Inline Editable Name + Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    M3Switch(
                        checked = eqOn,
                        onCheckedChange = {
                            eqOn = it
                            Prefs.eqEnabled = it
                            notifyEq(showChip = true)
                        },
                    )

                    if (activeCustom != null) {
                        // Direct Inline Editable Name Field for Active Custom Preset!
                        Row(
                            modifier = Modifier
                                .widthIn(min = 180.dp, max = 290.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(cs.surfaceContainerHigh)
                                .border(1.dp, accentCol.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(accentCol))
                            BasicTextField(
                                value = draftName,
                                onValueChange = { next ->
                                    draftName = next
                                    val trimmed = next.trim()
                                    if (trimmed.isNotEmpty()) {
                                        CustomEqStore.updateMeta(activeCustom.id, trimmed, activeCustom.colorIdx)
                                        customs = CustomEqStore.list()
                                        DesktopBootstrap.flushPrefs()
                                    }
                                },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.titleSmall.copy(
                                    color = cs.onSurface,
                                    fontWeight = FontWeight.Bold,
                                ),
                                cursorBrush = SolidColor(accentCol),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(modifier = Modifier.size(11.dp).clip(CircleShape).background(accentCol))
                                Text(
                                    text = EqPresets.statusSummary(true, selectedId),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = cs.onSurface,
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(cs.secondaryContainer)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text("内蔵プリセット", style = MaterialTheme.typography.labelSmall, color = cs.onSecondaryContainer)
                                }
                            }
                            Text(
                                text = "スライダーやホイールを動かすと自動でカスタム保存されます",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SonivaPillButton("新規作成", Ic.ADD, primary = false, tonal = true) {
                        createNewCustomFromCurrent(cloneCurrent = false)
                    }
                    SonivaPillButton("複製", Ic.CURVE, primary = false, tonal = true) {
                        createNewCustomFromCurrent(cloneCurrent = true)
                    }
                    FilterPill("0dB フラット", false) {
                        val flat = FloatArray(EqPresets.BAND_COUNT) { 0f }
                        val target = DesktopEqStudioLogic.ensureEditableCustomPreset(selectedId, flat, nextColorIdx)
                        customs = CustomEqStore.list()
                        selectedId = target.id
                        eqOn = true
                        bands = flat.toList()
                        notifyEq(showChip = true)
                    }
                }
            }

            // Studio Second Bar: Inline 8-Color Swatch Strip + "1本ずつ / 曲線描き" Mode Switch + PC Shortcuts Hint
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text("カラー", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    EqPresets.CUSTOM_PALETTE.forEachIndexed { idx, (_, argb) ->
                        val curIdx = activeCustom?.colorIdx ?: nextColorIdx
                        val sel = curIdx == idx
                        val swSize by animateFloatAsState(if (sel) 24f else 19f, M3.spatialFast(), label = "eqSwSz")
                        Box(
                            modifier = Modifier
                                .size(swSize.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .then(if (sel) Modifier.border(2.dp, cs.onSurface, CircleShape) else Modifier)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable {
                                    nextColorIdx = idx
                                    if (activeCustom != null) {
                                        val clean = draftName.trim().ifEmpty { activeCustom.name }
                                        CustomEqStore.updateMeta(activeCustom.id, clean, idx)
                                        customs = CustomEqStore.list()
                                        DesktopBootstrap.flushPrefs()
                                    } else {
                                        val forked = DesktopEqStudioLogic.ensureEditableCustomPreset(
                                            selectedId = selectedId,
                                            newBands = bands.toFloatArray(),
                                            preferredColorIdx = idx,
                                        )
                                        customs = CustomEqStore.list()
                                        selectedId = forked.id
                                        eqOn = true
                                        DesktopBootstrap.flushPrefs()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (sel) SonivaIcon(Ic.CHECK, modifier = Modifier.size(12.dp), tint = Color.White)
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "ホイール ±0.5dB • ダブルクリック 0dB",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                    Box(modifier = Modifier.width(204.dp)) {
                        M3ConnectedGroup(
                            options = listOf("1本ずつ", "曲線描き"),
                            selectedIndex = if (curveMode) 1 else 0,
                            onSelect = { i ->
                                curveMode = (i == 1)
                                Prefs.eqCurveMode = curveMode
                                DesktopBootstrap.flushPrefs()
                            },
                        )
                    }
                }
            }

            // Interactive 10-Band PC Studio Fader + Smooth Logarithmic Frequency Curve Deck!
            DesktopStudioEqRack(
                bands = bands,
                accent = accentCol,
                eqEnabled = eqOn,
                curveDrawMode = curveMode,
                onBandsChanged = { updated, finished ->
                    bands = updated
                    val arr = updated.toFloatArray()
                    val target = DesktopEqStudioLogic.ensureEditableCustomPreset(
                        selectedId = selectedId,
                        newBands = arr,
                        preferredColorIdx = nextColorIdx,
                    )
                    if (!eqOn) eqOn = true
                    if (selectedId != target.id || finished) {
                        selectedId = target.id
                        customs = CustomEqStore.list()
                    }
                    if (finished) notifyEq(showChip = true) else Player.refreshAudioEffects()
                },
            )
        }

        // 2) SAVED CUSTOM PRESETS GRID (Direct 1-Click Select / Delete — Zero Modals!)
        if (customs.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("マイカスタム (${customs.size})", style = MaterialTheme.typography.titleSmall, color = cs.primary, modifier = Modifier.padding(start = 6.dp))
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f), modifier = Modifier.weight(1f))
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                customs.chunked(3).forEach { rowEntries ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        rowEntries.forEach { entry ->
                            val entryBands = remember(entry.bandsRaw) { EqPresets.parseBands(entry.bandsRaw) }
                            EqPresetCard(
                                name = entry.name,
                                cardColor = Color(EqPresets.customColor(entry.colorIdx)),
                                bands = entryBands,
                                selected = selectedId == entry.id,
                                eqEnabled = eqOn,
                                modifier = Modifier.weight(1f),
                                onDelete = {
                                    CustomEqStore.delete(entry.id)
                                    customs = CustomEqStore.list()
                                    selectedId = Prefs.eqPreset
                                    bands = EqPresets.uiBandsFor(selectedId).toList()
                                    notifyEq(showChip = false)
                                    snack.show("「${entry.name}」を削除しました")
                                },
                                onClick = {
                                    selectedId = entry.id
                                    eqOn = true
                                    Prefs.eqPreset = entry.id
                                    Prefs.eqCustomBands = entry.bandsRaw
                                    Prefs.eqEnabled = true
                                    bands = entryBands.toList()
                                    notifyEq(showChip = true)
                                },
                            )
                        }
                        repeat(3 - rowEntries.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        // 3) BUILT-IN 12 PRESETS GRID
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("標準プリセット", style = MaterialTheme.typography.titleSmall, color = cs.primary, modifier = Modifier.padding(start = 6.dp))
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f), modifier = Modifier.weight(1f))
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EqPresets.ALL.chunked(3).forEach { rowPresets ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    rowPresets.forEach { preset ->
                        EqPresetCard(
                            name = preset.name,
                            cardColor = Color(preset.cardColor),
                            bands = preset.bands,
                            selected = selectedId == preset.id,
                            eqEnabled = eqOn,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedId = preset.id
                                eqOn = true
                                Prefs.eqPreset = preset.id
                                Prefs.eqEnabled = true
                                bands = preset.bands.toList()
                                notifyEq(showChip = true)
                            },
                        )
                    }
                    repeat(3 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun EqCurvePreviewBanner(
    bands: FloatArray,
    cardColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(cardColor.copy(alpha = 0.13f)),
    ) {
        val midY = size.height * 0.5f
        drawLine(cardColor.copy(alpha = 0.24f), Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1f)
        val steps = 36
        val minF = ln(31f)
        val maxF = ln(16000f)
        val p = Path()
        for (s in 0..steps) {
            val t = s.toFloat() / steps
            val hz = exp(minF + (maxF - minF) * t)
            val db = EqPresets.gainAtHz(bands, hz).coerceIn(-12f, 12f)
            val x = 6f + (size.width - 12f) * t
            val y = midY - (db / 14f) * (size.height * 0.44f)
            if (s == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        drawPath(p, color = cardColor, style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun EqPresetCard(
    name: String,
    cardColor: Color,
    bands: FloatArray,
    selected: Boolean,
    eqEnabled: Boolean,
    modifier: Modifier,
    onDelete: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (hovered) 1.015f else 1f, M3.spatialFast(), label = "eqCardSc")
    val bg = if (selected) {
        lerp(cs.surfaceContainerHigh, cardColor, if (eqEnabled) 0.24f else 0.13f)
    } else if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer
    val cardShape = RoundedCornerShape(if (tw.graphite > 0.5f || tw.everything > 0.5f) 12.dp else 16.dp)

    Column(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(cardShape)
            .background(bg)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) cardColor.copy(alpha = 0.88f) else cs.outlineVariant.copy(alpha = 0.35f),
                shape = cardShape,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EqCurvePreviewBanner(
            bands = bands,
            cardColor = cardColor,
            modifier = Modifier.fillMaxWidth().height(46.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (onDelete != null && hovered) {
                SonivaIconBtn(Ic.DELETE, size = 24.dp, iconSize = 14.dp, contentColor = cs.error, onClick = onDelete)
            } else if (selected) {
                SonivaIcon(Ic.CHECK, modifier = Modifier.size(16.dp), tint = cardColor)
            }
        }
    }
}

/**
 * PC-Optimized 10-Band Studio Graphic + Logarithmic Frequency Curve Equalizer Rack:
 *  - Left dB reference column (`+12`, `+6`, `0 dB`, `-6`, `-12`)
 *  - Smooth 96-point logarithmic frequency response curve (`EqPresets.gainAtHz`) + glowing fader rails & studio caps!
 *  - `"1本ずつ"` (locks grabbed band + mouse-wheel `±0.5 dB`) vs `"曲線描き"` (freehand curve painting across bands).
 *  - Double-click any band OR click its bottom dB readout to snap that band to `0.0 dB`!
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopStudioEqRack(
    bands: List<Float>,
    accent: Color,
    eqEnabled: Boolean,
    curveDrawMode: Boolean,
    onBandsChanged: (List<Float>, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var isDragging by remember { mutableStateOf(false) }
    var activeBand by remember { mutableStateOf(-1) }
    var hoveredBand by remember { mutableStateOf(-1) }
    var canvasWidthPx by remember { mutableStateOf(1f) }

    val animBands = List(EqPresets.BAND_COUNT) { idx ->
        val target = bands.getOrElse(idx) { 0f }.coerceIn(-12f, 12f)
        val anim by animateFloatAsState(
            targetValue = target,
            animationSpec = if (isDragging) tween(0) else tween(210),
            label = "eqBand$idx",
        )
        anim
    }
    val animBandsArray = FloatArray(EqPresets.BAND_COUNT) { animBands[it] }

    fun quantizeWithZeroDetent(rawDb: Float): Float {
        if (abs(rawDb) < 0.38f) return 0f
        return ((rawDb * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
    }

    fun bandAtX(x: Float, width: Float): Int {
        val left = 26f
        val right = (width - 26f).coerceAtLeast(left + 1f)
        val stepX = (right - left) / (EqPresets.BAND_COUNT - 1)
        return (((x - left) / stepX).roundToInt()).coerceIn(0, EqPresets.BAND_COUNT - 1)
    }

    val focusBand = if (activeBand in 0 until EqPresets.BAND_COUNT) activeBand else hoveredBand
    val effAccent = if (eqEnabled) accent else cs.onSurfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Left dB Reference Scale Column
            Column(
                modifier = Modifier.width(42.dp).height(256.dp).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                listOf("+12", "+6", "0 dB", "-6", "-12").forEach { lbl ->
                    Text(
                        text = lbl,
                        fontSize = 10.5.sp,
                        fontFamily = SonivaFonts.mono,
                        fontWeight = if (lbl == "0 dB") FontWeight.Bold else FontWeight.Normal,
                        color = if (lbl == "0 dB") cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                }
            }

            // Main Studio Fader & Smooth Frequency Response Curve Canvas
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(256.dp)
                    .onGloballyPositioned { canvasWidthPx = it.size.width.toFloat().coerceAtLeast(1f) }
                    .clip(RoundedCornerShape(16.dp))
                    .background(cs.surfaceContainerLow)
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .onPointerEvent(PointerEventType.Move) { ev ->
                        val pos = ev.changes.firstOrNull()?.position ?: return@onPointerEvent
                        if (!isDragging) hoveredBand = bandAtX(pos.x, canvasWidthPx)
                    }
                    .onPointerEvent(PointerEventType.Exit) {
                        if (!isDragging) hoveredBand = -1
                    }
                    .onPointerEvent(PointerEventType.Scroll) { ev ->
                        val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                        val dy = change.scrollDelta.y
                        if (abs(dy) > 0.01f) {
                            val b = bandAtX(change.position.x, canvasWidthPx)
                            hoveredBand = b
                            val cur = bands.getOrElse(b) { 0f }
                            val nextVal = (cur - dy.coerceIn(-1f, 1f) * 0.5f).let { ((it * 2f).roundToInt() / 2f).coerceIn(-12f, 12f) }
                            val updated = bands.toMutableList()
                            updated[b] = nextVal
                            onBandsChanged(updated, true)
                        }
                    }
                    .pointerInput(bands, curveDrawMode) {
                        detectTapGestures(
                            onDoubleTap = { pos ->
                                val b = bandAtX(pos.x, size.width.toFloat())
                                val next = bands.toMutableList()
                                next[b] = 0f
                                onBandsChanged(next, true)
                            },
                            onTap = { pos ->
                                val top = 22f
                                val bot = (size.height - 22f).coerceAtLeast(top + 1f)
                                val b = bandAtX(pos.x, size.width.toFloat())
                                val norm = 1f - ((pos.y - top) / (bot - top)).coerceIn(0f, 1f)
                                val qDb = quantizeWithZeroDetent(-12f + norm * 24f)
                                val next = bands.toMutableList()
                                next[b] = qDb
                                onBandsChanged(next, true)
                            },
                        )
                    }
                    .pointerInput(bands, curveDrawMode) {
                        var curBands = bands.toMutableList()
                        var prevBand = -1
                        var prevDb = 0f

                        fun applyAt(pos: Offset, initialDown: Boolean, finished: Boolean) {
                            val top = 22f
                            val bot = (size.height - 22f).coerceAtLeast(top + 1f)
                            val norm = 1f - ((pos.y - top) / (bot - top)).coerceIn(0f, 1f)
                            val qDb = quantizeWithZeroDetent(-12f + norm * 24f)

                            val idx = if (!initialDown && !curveDrawMode && activeBand in 0 until EqPresets.BAND_COUNT) {
                                activeBand
                            } else {
                                bandAtX(pos.x, size.width.toFloat())
                            }
                            activeBand = idx

                            if (curveDrawMode && !initialDown && prevBand in 0 until EqPresets.BAND_COUNT && abs(idx - prevBand) > 1) {
                                val stepDir = if (idx > prevBand) 1 else -1
                                val span = abs(idx - prevBand).toFloat()
                                var k = prevBand + stepDir
                                while (k != idx) {
                                    val frac = abs(k - prevBand) / span
                                    curBands[k] = quantizeWithZeroDetent(prevDb + (qDb - prevDb) * frac)
                                    k += stepDir
                                }
                            }
                            curBands[idx] = qDb
                            prevBand = idx
                            prevDb = qDb
                            onBandsChanged(curBands.toList(), finished)
                        }

                        detectDragGestures(
                            onDragStart = { pos ->
                                isDragging = true
                                curBands = bands.toMutableList()
                                prevBand = -1
                                applyAt(pos, initialDown = true, finished = false)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                applyAt(change.position, initialDown = false, finished = false)
                            },
                            onDragEnd = {
                                isDragging = false
                                onBandsChanged(curBands.toList(), true)
                                activeBand = -1
                                prevBand = -1
                            },
                            onDragCancel = {
                                isDragging = false
                                activeBand = -1
                                prevBand = -1
                            },
                        )
                    },
            ) {
                val left = 26f
                val right = (size.width - 26f).coerceAtLeast(left + 1f)
                val top = 22f
                val bot = (size.height - 22f).coerceAtLeast(top + 1f)
                val midY = (top + bot) * 0.5f
                val halfSpanY = (bot - top) * 0.5f
                val stepX = (right - left) / (EqPresets.BAND_COUNT - 1)

                // Active / hovered column highlight band
                if (focusBand in 0 until EqPresets.BAND_COUNT) {
                    val cx = left + stepX * focusBand
                    val colW = (stepX * 0.74f).coerceAtLeast(24f)
                    drawRoundRect(
                        color = effAccent.copy(alpha = if (isDragging) 0.14f else 0.07f),
                        topLeft = Offset(cx - colW * 0.5f, 8f),
                        size = Size(colW, size.height - 16f),
                        cornerRadius = CornerRadius(10f, 10f),
                    )
                }

                // Horizontal reference lines (-12, -6, 0, +6, +12 dB)
                listOf(-1f, -0.5f, 0f, 0.5f, 1f).forEach { f ->
                    val y = midY - f * halfSpanY
                    drawLine(
                        color = cs.outlineVariant.copy(alpha = if (f == 0f) 0.65f else 0.22f),
                        start = Offset(left - 14f, y),
                        end = Offset(right + 14f, y),
                        strokeWidth = if (f == 0f) 1.6f else 1f,
                    )
                }

                // Dashed horizontal guideline at focused band's dB level
                if (focusBand in 0 until EqPresets.BAND_COUNT) {
                    val activeDb = animBands[focusBand].coerceIn(-12f, 12f)
                    val activeY = midY - (activeDb / 12f) * halfSpanY
                    drawLine(
                        color = effAccent.copy(alpha = 0.52f),
                        start = Offset(left - 10f, activeY),
                        end = Offset(right + 10f, activeY),
                        strokeWidth = 1.2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f),
                    )
                }

                // Vertical Studio Fader Tracks + 0dB -> Current Gain Bars
                for (i in 0 until EqPresets.BAND_COUNT) {
                    val x = left + stepX * i
                    val db = animBands[i].coerceIn(-12f, 12f)
                    val y = midY - (db / 12f) * halfSpanY
                    drawRoundRect(
                        color = cs.onSurface.copy(alpha = 0.08f),
                        topLeft = Offset(x - 2f, top),
                        size = Size(4f, bot - top),
                        cornerRadius = CornerRadius(2f, 2f),
                    )
                    val barTop = minOf(midY, y)
                    val barH = abs(y - midY)
                    if (barH > 1.5f) {
                        drawRoundRect(
                            color = effAccent.copy(alpha = 0.42f),
                            topLeft = Offset(x - 2.2f, barTop),
                            size = Size(4.4f, barH),
                            cornerRadius = CornerRadius(2.2f, 2.2f),
                        )
                    }
                }

                // Smooth 96-Point Logarithmic Frequency Response Curve (`EqPresets.gainAtHz`)
                val samples = 96
                val minLn = ln(EqPresets.FREQS_HZ.first().toFloat())
                val maxLn = ln(EqPresets.FREQS_HZ.last().toFloat())
                val areaPath = Path()
                val strokePath = Path()
                for (s in 0..samples) {
                    val t = s.toFloat() / samples
                    val hz = exp(minLn + (maxLn - minLn) * t)
                    val db = EqPresets.gainAtHz(animBandsArray, hz).coerceIn(-12f, 12f)
                    val x = left + (right - left) * t
                    val y = midY - (db / 12f) * halfSpanY
                    if (s == 0) {
                        areaPath.moveTo(x, midY)
                        areaPath.lineTo(x, y)
                        strokePath.moveTo(x, y)
                    } else {
                        areaPath.lineTo(x, y)
                        strokePath.lineTo(x, y)
                    }
                    if (s == samples) {
                        areaPath.lineTo(x, midY)
                        areaPath.close()
                    }
                }
                drawPath(areaPath, color = effAccent.copy(alpha = 0.13f))
                drawPath(strokePath, color = effAccent, style = Stroke(width = 2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))

                // Studio Fader Thumb Caps
                for (i in 0 until EqPresets.BAND_COUNT) {
                    val x = left + stepX * i
                    val db = animBands[i].coerceIn(-12f, 12f)
                    val y = midY - (db / 12f) * halfSpanY
                    val isFocus = i == focusBand
                    if (isFocus) {
                        drawCircle(color = effAccent.copy(alpha = 0.24f), radius = 15f, center = Offset(x, y))
                    }
                    val capW = if (isFocus) 22f else 18f
                    val capH = if (isFocus) 11f else 9f
                    drawRoundRect(
                        color = effAccent,
                        topLeft = Offset(x - capW * 0.5f, y - capH * 0.5f),
                        size = Size(capW, capH),
                        cornerRadius = CornerRadius(capH * 0.5f, capH * 0.5f),
                    )
                    drawLine(
                        color = cs.surface,
                        start = Offset(x - capW * 0.25f, y),
                        end = Offset(x + capW * 0.25f, y),
                        strokeWidth = 1.6f,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }

        // Bottom Per-Band Interactive dB + Hz Readouts (Click any band readout to reset that band to 0.0 dB!)
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 54.dp, end = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            EqPresets.LABELS.forEachIndexed { idx, lbl ->
                val isFocus = idx == focusBand
                val db = bands.getOrElse(idx) { 0f }
                val dbTxt = when {
                    abs(db) < 0.05f -> "0.0"
                    db > 0f -> "+%.1f".format(db)
                    else -> "%.1f".format(db)
                }
                Column(
                    modifier = Modifier
                        .width(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isFocus) effAccent.copy(alpha = 0.14f) else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable {
                            if (abs(db) >= 0.05f) {
                                val next = bands.toMutableList()
                                next[idx] = 0f
                                onBandsChanged(next, true)
                            }
                        }
                        .padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = dbTxt,
                        fontSize = 11.sp,
                        fontFamily = SonivaFonts.mono,
                        fontWeight = if (isFocus || abs(db) > 0.05f) FontWeight.Bold else FontWeight.Normal,
                        color = if (isFocus) effAccent else if (abs(db) > 0.05f) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.65f),
                    )
                    Text(
                        text = "${lbl}Hz",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (isFocus) FontWeight.Bold else FontWeight.Normal),
                        color = if (isFocus) effAccent else cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ============================================================================
// 7) OTHER ("Soniva について") SUB-PAGE + SUPERNOVA HOLD TRIGGER
// ============================================================================
@Composable
private fun AboutSonivaPage(
    stageGeo: DesktopStageGeometry,
    snack: SonivaSnackController,
    updater: DesktopUpdateController,
    supernovaActive: Boolean,
    onReopenSetupWizard: () -> Unit,
    onStartSupernova: () -> Unit,
    onReleaseSupernovaHold: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val scope = rememberCoroutineScope()
    var autoUpdateOn by remember { mutableStateOf(Prefs.autoUpdateCheck) }
    var cacheTick by remember { mutableStateOf(0) }
    val cacheMb = remember(cacheTick) {
        val bytes = dirBytes(SonivaRuntime.cacheDir)
        "%.1f MB • クリックして削除".format(bytes / (1024.0 * 1024.0))
    }
    val ff = remember { FfmpegLocator.find() }
    val wmf = remember { WinMediaFoundationLocator.find() }
    var logoHolding by remember { mutableStateOf(false) }
    val logoPressScale by animateFloatAsState(if (logoHolding) 0.90f else 1f, M3.spatialFast(), label = "aboutLogoSc")
    val heroShape = RoundedCornerShape(tw.cardRadiusDp.coerceAtLeast(20f).dp)

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(heroShape)
                .background(
                    if (tw.graphite > 0.5f || tw.everything > 0.5f) {
                        Brush.linearGradient(
                            listOf(
                                lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.28f),
                                cs.surfaceContainer,
                                cs.surfaceContainerLow,
                            ),
                        )
                    } else {
                        Brush.linearGradient(
                            listOf(
                                lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.55f),
                                lerp(cs.surfaceContainerHigh, cs.tertiaryContainer, 0.42f),
                                cs.surfaceContainerHigh,
                            ),
                        )
                    },
                )
                .then(
                    if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, heroShape)
                    else Modifier,
                )
                .padding(vertical = 32.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 88dp Monochrome Hero Logo — Holding >= 220ms triggers the SUPERNOVA Easter Egg!
            // Hidden (`alpha = 0f`) while Supernova is active so the exact icon itself drops and glides to center!
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .onGloballyPositioned { stageGeo.aboutLogoRect = it.boundsInWindow() }
                    .graphicsLayer {
                        scaleX = logoPressScale
                        scaleY = logoPressScale
                        alpha = if (supernovaActive) 0f else 1f
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            logoHolding = true
                            var triggered = false
                            val gateJob: Job = scope.launch {
                                delay(220L)
                                triggered = true
                                onStartSupernova()
                            }
                            try {
                                // Pre-trigger 220ms gate: once triggered, SonivaSupernovaOverlay tracks physical AWT MOUSE_RELEASED directly
                                // so mounting the full-window overlay never synthetically cancels the user's active mouse hold!
                                do {
                                    val ev = awaitPointerEvent()
                                } while (!triggered && ev.changes.any { it.pressed })
                            } finally {
                                if (!triggered) {
                                    gateJob.cancel()
                                }
                                logoHolding = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                SonivaAppIcon(size = 86.dp)
            }

            Spacer(Modifier.height(14.dp))
            Text("Soniva", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
            Spacer(Modifier.height(8.dp))
            val badgeShape = RoundedCornerShape(if (tw.graphite > 0.5f) 11.dp else 99.dp)
            Row(
                modifier = Modifier
                    .clip(badgeShape)
                    .background(cs.surface.copy(alpha = 0.72f))
                    .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.55f), badgeShape) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SonivaVersionBadgeRow(
                    version = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                    compact = false,
                    emphasizedChip = true,
                    fontSize = 12.5.sp,
                )
                Text("• ${AppTheme.label(Prefs.appTheme)}", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            }
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth().widthIn(max = 540.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                HeroStatItem("プラットフォーム", System.getProperty("os.name", "Desktop"))
                HeroStatItem("デコード", when {
                    ff != null -> "FFmpeg 32-bit Float"
                    wmf != null -> "Media Foundation Float32"
                    else -> "WAV/AIFF 内蔵"
                })
                HeroStatItem("DSP", if (Prefs.dseeEnabled) "DSEE ${DseeMode.label(Prefs.dseeMode)}" else "64-bit Master + Sinc")
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val tileShape = RoundedCornerShape(tw.cardRadiusDp.dp)
            val updInteraction = remember { MutableInteractionSource() }
            val updHovered by updInteraction.collectIsHoveredAsState()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(tileShape)
                    .background(if (updHovered) cs.surfaceContainerHigh else cs.surfaceContainer)
                    .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, tileShape) else Modifier)
                    .hoverable(updInteraction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = updInteraction, indication = null) { updater.runManualCheck() }
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SonivaIcon(Ic.REFRESH, modifier = Modifier.size(22.dp), tint = cs.primary)
                    val avail = updater.latestAvailable
                    SonivaVersionBadgeRow(
                        version = avail?.version ?: DesktopOnboardingGate.CURRENT_FORM_VERSION,
                        compact = true,
                        emphasizedChip = avail != null,
                        fontSize = 11.5.sp,
                        color = if (avail != null) cs.primary else cs.onSurfaceVariant,
                    )
                }
                Text("更新を確認", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Text(
                    text = updater.statusSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updater.latestAvailable != null) cs.primary else cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            BentoActionTile(
                icon = Ic.DELETE,
                title = "キャッシュ容量",
                sub = cacheMb,
                modifier = Modifier.weight(1f),
            ) {
                DesktopArtCache.clearCache()
                Player.clearStreamCache()
                try {
                    SonivaRuntime.cacheDir.listFiles()?.forEach { f ->
                        if (f.name != "updates") f.deleteRecursively()
                    }
                } catch (_: Throwable) { }
                cacheTick++
                snack.show("キャッシュを削除しました")
            }
        }

        M3SettingsGroup("自動アップデート") {
            SettingsSwitchRow(
                icon = Ic.SPARKLE,
                title = "起動時に更新を自動確認",
                sub = "新しいリリースが公開されたときにお知らせします（6時間間隔）",
                checked = autoUpdateOn,
            ) { on ->
                autoUpdateOn = on
                Prefs.autoUpdateCheck = on
                if (!on) Prefs.skippedUpdateTag = ""
                DesktopBootstrap.flushPrefs()
            }
        }

        M3SettingsGroup("環境と仕様") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("バージョン", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                SonivaVersionBadgeRow(
                    version = DesktopOnboardingGate.CURRENT_FORM_VERSION,
                    compact = false,
                    fontSize = 13.sp,
                )
            }
            SettingsInfoRow("OS / アーキテクチャ", "${System.getProperty("os.name")} (${System.getProperty("os.arch")})")
            SettingsInfoRow("音声デコーダー", ff ?: if (wmf != null) "Windows Media Foundation（32-bit Float / Opus / AAC / MP3 / FLAC）" else "WAV/AIFF 内蔵（FFmpeg 未検出）")
            SettingsInfoRow("設定保存先", app.soniva.desktop.DesktopPaths.filesDir().absolutePath)
        }

        M3SettingsGroup("歌詞ソース") {
            listOf(
                "ローカル歌詞 (.lrc / .txt)" to "同期・非同期",
                "YouTube Music" to "同期・非同期",
                "LRCLIB" to "同期・非同期",
                "LyricsPlus" to "同期",
                "KuGou" to "同期",
                "NetEase Cloud Music" to "同期",
                "全て歌詞の所為です。" to "非同期",
                "VocaDB / UtaiteDB / TouhouDB" to "非同期",
                "SoundCloud / YouTube 概要欄" to "非同期",
            ).forEach { (name, kind) -> SettingsChipInfoRow(name, kind) }
        }

        M3SettingsGroup("BPM ソース") {
            listOf(
                "SoundCloud (メタデータ)" to "標準",
                "osu! (変動テンポ対応)" to "タイムライン",
                "音ゲー DB" to "高精度",
                "AcousticBrainz" to "調・BPM",
                "端末内解析（自動測定）" to "ローカル PCM",
            ).forEach { (name, kind) -> SettingsChipInfoRow(name, kind) }
        }

        // Exact Mobile About Bottom Layout (`SettingsScreen.kt:3152-3202`):
        // 1) Author Website & GitHub Links Card
        val bottomCardShape = RoundedCornerShape(tw.cardRadiusDp.dp)
        val linkIconCol = if (tw.everything > 0.5f) cs.onSurface else cs.primary
        fun openExternalLink(url: String) {
            try {
                Desktop.getDesktop().browse(URI(url))
            } catch (_: Throwable) {
                snack.show("ブラウザを開けませんでした")
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(bottomCardShape)
                .background(cs.surfaceContainer)
                .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, bottomCardShape) else Modifier)
                .padding(vertical = 4.dp),
        ) {
            SettingsClickRow(
                icon = Ic.LANGUAGE,
                title = "作者のウェブサイト",
                sub = "zerrrrro.vercel.app/g/",
                showChevron = true,
                iconTint = linkIconCol,
                onClick = { openExternalLink("https://zerrrrro.vercel.app/g/") },
            )
            HorizontalDivider(
                color = cs.outlineVariant.copy(alpha = 0.25f),
                modifier = Modifier.padding(start = 56.dp, end = 18.dp),
            )
            SettingsClickRow(
                icon = Ic.OPEN_IN_NEW,
                title = "作者のGithub",
                sub = "github.com/SuperZero1288",
                showChevron = true,
                iconTint = linkIconCol,
                onClick = { openExternalLink("https://github.com/SuperZero1288") },
            )
        }

        // 2) Initial Setup Wizard Card at the very bottom with Mobile's `Ic.REFRESH` icon!
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(bottomCardShape)
                .background(cs.surfaceContainer)
                .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, bottomCardShape) else Modifier)
                .padding(vertical = 4.dp),
        ) {
            SettingsClickRow(
                icon = Ic.REFRESH,
                title = "初期設定ウィザードを開く",
                sub = "完了画面へのスキップも利用できます",
                showChevron = true,
                iconTint = linkIconCol,
                onClick = onReopenSetupWizard,
            )
        }

        Text(
            text = "YouTube Music は Google LLC の商標です。Soniva は独立した非公式クライアントです。",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant.copy(alpha = 0.72f),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

private fun dirBytes(f: File?): Long {
    if (f == null || !f.exists()) return 0L
    if (f.isFile) return f.length()
    return f.listFiles()?.sumOf { dirBytes(it) } ?: 0L
}

@Composable
private fun HeroStatItem(label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
    }
}

@Composable
private fun BentoActionTile(icon: String, title: String, sub: String, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tileShape = RoundedCornerShape(tw.cardRadiusDp.dp)
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer)
            .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, tileShape) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(22.dp), tint = cs.primary)
        Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ============================================================================
// MOBILE M3 SETTINGS BUILDING BLOCKS
// ============================================================================
@Composable
private fun M3SettingsGroup(title: String, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val groupShape = RoundedCornerShape(tw.cardRadiusDp.dp)
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (tw.everything > 0.5f) cs.onSurface else cs.primary,
            modifier = Modifier.padding(start = 14.dp, bottom = 8.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(groupShape)
                .background(cs.surfaceContainer)
                .then(
                    if (tw.everything > 0.4f) {
                        Modifier.border(1.dp, cs.outlineVariant, groupShape)
                    } else Modifier,
                )
                .padding(vertical = 8.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: String,
    title: String,
    sub: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) cs.onSurface.copy(alpha = 0.04f) else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null) { onChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(22.dp), tint = cs.onSurfaceVariant)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
            if (!sub.isNullOrBlank()) {
                Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        M3Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SettingsClickRow(
    icon: String,
    title: String,
    sub: String?,
    showChevron: Boolean = false,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) cs.onSurface.copy(alpha = 0.05f) else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(22.dp), tint = iconTint)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = cs.onSurface)
            if (!sub.isNullOrBlank()) {
                Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (showChevron) {
            SonivaIcon(Ic.CHEVRON_RIGHT, modifier = Modifier.size(20.dp), tint = cs.onSurfaceVariant.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun SettingsSegmentBlock(
    caption: String,
    options: List<String>,
    selectedIndex: Int,
    icons: List<String?>? = null,
    onSelect: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Text(caption, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        M3ConnectedGroup(options = options, selectedIndex = selectedIndex, icons = icons, onSelect = onSelect)
    }
}

@Composable
private fun SettingsSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Text(valueText, style = MaterialTheme.typography.labelLarge.copy(fontFamily = SonivaFonts.mono), color = cs.primary)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = cs.primary, activeTrackColor = cs.primary),
            modifier = Modifier.fillMaxWidth().height(34.dp),
        )
    }
}

@Composable
private fun SettingsInfoRow(label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SettingsChipInfoRow(name: String, badge: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
        Box(
            modifier = Modifier.clip(CircleShape).background(cs.secondaryContainer).padding(horizontal = 10.dp, vertical = 3.dp),
        ) {
            Text(badge, style = MaterialTheme.typography.labelSmall, color = cs.onSecondaryContainer)
        }
    }
}
