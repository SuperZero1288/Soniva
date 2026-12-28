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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.AppTheme
import app.soniva.PlayerTheme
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
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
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

private val SETTINGS_BOTTOM_CLEARANCE = 108.dp

/**
 * Complete Categorized Settings Screen ported from Mobile's SettingsScreen.kt:
 *  - Hub: Unified expandable Account Card + 2x2 Category Grid (Discord, 外観とテーマ, 再生と動作, イコライザー)
 *    + full-width "Soniva について" tile with mobile brand icon.
 *  - Sub-pages: ACCOUNTS, DISCORD (live dark preview), APPEARANCE (live theme/spectrum preview + HOME_LAYOUT),
 *    PLAYBACK, EQUALIZER (12 preset curve cards + Custom 10-band curve editor), OTHER (Hero card, Updater, Cache, Sources).
 */
@Composable
fun DesktopSettingsScreen(
    playerUi: SonivaPlayerUiState,
    requestedCategory: DesktopSettingsCat? = null,
    onConsumeRequestedCategory: () -> Unit = {},
    onSyncedChanged: () -> Unit,
    onToast: (String) -> Unit,
) {
    val catStack = remember { mutableStateListOf<DesktopSettingsCat>() }
    LaunchedEffect(requestedCategory) {
        if (requestedCategory != null) {
            catStack.clear()
            catStack.add(requestedCategory)
            onConsumeRequestedCategory()
        }
    }

    // Shared Account / Input Modals
    var showAddServiceModal by remember { mutableStateOf(false) }
    var showTvAuth by remember { mutableStateOf(false) }
    var tvCode by remember { mutableStateOf("") }
    var tvUrl by remember { mutableStateOf("") }
    var tvStatus by remember { mutableStateOf("") }
    var tvHandle by remember { mutableStateOf<DesktopLogin.CancelHandle?>(null) }

    var inputModalTitle by remember { mutableStateOf<String?>(null) }
    var inputModalDesc by remember { mutableStateOf<String?>(null) }
    var inputModalHint by remember { mutableStateOf("") }
    var inputModalValue by remember { mutableStateOf("") }
    var inputModalConfirm by remember { mutableStateOf<(String) -> Unit>({}) }

    var brandChannels by remember { mutableStateOf<List<YtmChannel>?>(null) }
    var deleteConfirmAccount by remember { mutableStateOf<UnifiedAccountEntry?>(null) }

    fun openTextInput(title: String, hint: String, initial: String, desc: String? = null, onSave: (String) -> Unit) {
        inputModalTitle = title
        inputModalDesc = desc
        inputModalHint = hint
        inputModalValue = initial
        inputModalConfirm = onSave
    }

    fun startGoogleTvLogin() {
        showTvAuth = true
        tvCode = ""; tvUrl = ""; tvStatus = "認証コードを取得しています…"
        tvHandle = DesktopLogin.startGoogleBrowserLogin(
            onCodeReady = { code, url ->
                tvCode = code; tvUrl = url
                tvStatus = "コードをクリップボードにコピーしました。ブラウザまたは QR から承認してください。"
            },
            onComplete = { res ->
                res.onSuccess { name ->
                    DesktopBootstrap.flushPrefs()
                    showTvAuth = false
                    onSyncedChanged()
                    onToast("YouTube Music ログイン完了: $name")
                }.onFailure { tvStatus = "失敗: ${it.message}" }
            },
        )
    }

    fun startCookieLogin() {
        openTextInput(
            title = "YouTube Music Cookie 連携",
            hint = "music.youtube.com の Cookie ヘッダーを貼り付け",
            initial = "",
            desc = "ブラウザの DevTools (Network > Request Headers > cookie) から SAPISID を含む Cookie を貼り付けてください。",
        ) { c ->
            Accounts.applyCookie(c) { r ->
                r.onSuccess { n -> DesktopBootstrap.flushPrefs(); onSyncedChanged(); onToast("ログイン完了: $n") }
                    .onFailure { onToast("エラー: ${it.message}") }
            }
        }
    }

    fun startSoundCloudLogin() {
        openTextInput(
            title = "SoundCloud OAuth トークン連携",
            hint = "oauth_token を貼り付け",
            initial = "",
            desc = "soundcloud.com の Cookie 内の oauth_token 値を貼り付けると「いいね」やプレイリストを同期できます。",
        ) { t ->
            Accounts.applySoundCloudToken(t) { r ->
                r.onSuccess { n -> DesktopBootstrap.flushPrefs(); onSyncedChanged(); onToast("SoundCloud 連携: $n") }
                    .onFailure { onToast("エラー: ${it.message}") }
            }
        }
    }

    fun probeBrandChannels() {
        onToast("チャンネル一覧を取得中…")
        Accounts.probeActiveChannels { r ->
            r.onSuccess { chs ->
                if (chs.isNotEmpty()) brandChannels = chs else onToast("切替可能なチャンネルがありません")
            }.onFailure { onToast("取得失敗: ${it.message}") }
        }
    }

    val currentCat = catStack.lastOrNull()

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = currentCat,
            transitionSpec = {
                (fadeIn(M3.effectsDefault()) + scaleIn(M3.spatialFast(), initialScale = 0.975f))
                    .togetherWith(fadeOut(tween(140)))
            },
            label = "settingsNav",
        ) { cat ->
            if (cat == null) {
                SettingsHubPage(
                    playerUi = playerUi,
                    onPushCat = { catStack.add(it) },
                    onAddAccount = { showAddServiceModal = true },
                    onSyncedChanged = onSyncedChanged,
                )
            } else {
                SettingsSubPageScaffold(
                    cat = cat,
                    onBack = { if (catStack.isNotEmpty()) catStack.removeAt(catStack.lastIndex) },
                ) {
                    when (cat) {
                        DesktopSettingsCat.ACCOUNTS -> AccountsSettingsPage(
                            playerUi = playerUi,
                            onAddAccount = { showAddServiceModal = true },
                            onProbeChannels = ::probeBrandChannels,
                            onDeleteAccount = { deleteConfirmAccount = it },
                            onSyncedChanged = onSyncedChanged,
                        )
                        DesktopSettingsCat.DISCORD -> DiscordSettingsPage(
                            playerUi = playerUi,
                            onOpenInput = ::openTextInput,
                            onToast = onToast,
                        )
                        DesktopSettingsCat.APPEARANCE -> AppearanceSettingsPage(
                            playerUi = playerUi,
                            onOpenHomeLayout = { catStack.add(DesktopSettingsCat.HOME_LAYOUT) },
                            onToast = onToast,
                        )
                        DesktopSettingsCat.HOME_LAYOUT -> HomeLayoutSettingsPage(onToast = onToast)
                        DesktopSettingsCat.PLAYBACK -> PlaybackSettingsPage(
                            playerUi = playerUi,
                            onOpenEqualizer = { catStack.add(DesktopSettingsCat.EQUALIZER) },
                            onSyncedChanged = onSyncedChanged,
                            onToast = onToast,
                        )
                        DesktopSettingsCat.EQUALIZER -> EqualizerSettingsPage(
                            onOpenInput = ::openTextInput,
                            onToast = onToast,
                        )
                        DesktopSettingsCat.OTHER -> AboutSonivaPage(onToast = onToast)
                    }
                }
            }
        }

        // Modals
        if (showAddServiceModal) {
            val cs = MaterialTheme.colorScheme
            SonivaModalDialog(onDismiss = { showAddServiceModal = false }, width = 420.dp) {
                Text("アカウントを追加", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModalChoiceRow(Ic.GOOGLE_G, "YouTube Music（ブラウザ & QR ログイン）", "Google 公式デバイスコードで安全に連携") {
                        showAddServiceModal = false; startGoogleTvLogin()
                    }
                    ModalChoiceRow(Ic.PASTE, "YouTube Music（Cookie を貼り付け）", "ブラウザのログイン済みセッションを使用") {
                        showAddServiceModal = false; startCookieLogin()
                    }
                    ModalChoiceRow(Ic.CLOUD, "SoundCloud（OAuth トークン）", "いいね・プレイリストを同期") {
                        showAddServiceModal = false; startSoundCloudLogin()
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SonivaPillButton("閉じる", primary = false, tonal = true) { showAddServiceModal = false }
                }
            }
        }

        if (showTvAuth) {
            val cs = MaterialTheme.colorScheme
            SonivaModalDialog(onDismiss = { tvHandle?.cancel(); showTvAuth = false }, width = 430.dp) {
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("YouTube Music ログイン", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Spacer(Modifier.height(8.dp))
                    Text(tvStatus, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    if (tvCode.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(tvCode, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = SonivaFonts.mono), color = cs.primary)
                    }
                    if (tvUrl.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        SonivaQrCodeBox(tvUrl, 172.dp)
                    }
                    Spacer(Modifier.height(16.dp))
                    SonivaPillButton("キャンセル", primary = false, tonal = true) { tvHandle?.cancel(); showTvAuth = false }
                }
            }
        }

        inputModalTitle?.let { title ->
            val cs = MaterialTheme.colorScheme
            SonivaModalDialog(onDismiss = { inputModalTitle = null }, width = 440.dp) {
                Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                inputModalDesc?.let {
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
                    if (inputModalValue.isEmpty()) {
                        Text(inputModalHint, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant.copy(alpha = 0.6f))
                    }
                    BasicTextField(
                        value = inputModalValue,
                        onValueChange = { inputModalValue = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(18.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    SonivaPillButton("キャンセル", primary = false, tonal = true) { inputModalTitle = null }
                    SonivaPillButton("保存", primary = true) {
                        val v = inputModalValue
                        inputModalTitle = null
                        inputModalConfirm(v)
                    }
                }
            }
        }

        brandChannels?.let { chs ->
            val cs = MaterialTheme.colorScheme
            SonivaModalDialog(onDismiss = { brandChannels = null }, width = 440.dp) {
                Text("YouTube チャンネルを選択", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    chs.forEach { ch ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(cs.surfaceContainer)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable {
                                    val name = Accounts.commitChannelsForActive(chs, ch)
                                    DesktopBootstrap.flushPrefs()
                                    brandChannels = null
                                    onSyncedChanged()
                                    onToast("チャンネル切替: $name")
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SonivaArtwork(url = ch.photo, modifier = Modifier.size(38.dp), circle = true, placeholderIcon = Ic.ACCOUNT)
                            Column {
                                Text(ch.name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                                if (ch.handle.isNotBlank()) Text(ch.handle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SonivaPillButton("キャンセル", primary = false, tonal = true) { brandChannels = null }
                }
            }
        }

        deleteConfirmAccount?.let { acc ->
            val cs = MaterialTheme.colorScheme
            SonivaModalDialog(onDismiss = { deleteConfirmAccount = null }, width = 400.dp) {
                Text("アカウントを削除", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(8.dp))
                Text("「${acc.name}」(${acc.service.label}) の連携を解除しますか？", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(18.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                    SonivaPillButton("キャンセル", primary = false, tonal = true) { deleteConfirmAccount = null }
                    SonivaPillButton("削除", Ic.DELETE, primary = true) {
                        if (acc.service == AccountService.YT) Accounts.removeSaved(acc.id)
                        else Accounts.removeSavedSc(acc.id)
                        DesktopBootstrap.flushPrefs()
                        deleteConfirmAccount = null
                        onSyncedChanged()
                        onToast("アカウントを削除しました")
                    }
                }
            }
        }
    }
}

@Composable
private fun ModalChoiceRow(icon: String, title: String, sub: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cs.surfaceContainer)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            SonivaIcon(icon, modifier = Modifier.size(20.dp), tint = cs.onPrimaryContainer)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        SonivaIcon(Ic.CHEVRON_RIGHT, modifier = Modifier.size(18.dp), tint = cs.onSurfaceVariant)
    }
}

/**
 * Settings Hub Page matching Mobile's landscape/portrait layout:
 *  - Wide window (>= 920dp): Left 45% Unified Account Card | Right 55% Category Grid + Soniva について
 *  - Narrower window: Vertical stack centered up to 720dp.
 */
@Composable
private fun SettingsHubPage(
    playerUi: SonivaPlayerUiState,
    onPushCat: (DesktopSettingsCat) -> Unit,
    onAddAccount: () -> Unit,
    onSyncedChanged: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var accExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 920.dp
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 18.dp, bottom = SETTINGS_BOTTOM_CLEARANCE),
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
                                    expanded = accExpanded,
                                    onToggleExpand = { accExpanded = !accExpanded },
                                    onAddAccount = onAddAccount,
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
                            expanded = accExpanded,
                            onToggleExpand = { accExpanded = !accExpanded },
                            onAddAccount = onAddAccount,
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
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onAddAccount: () -> Unit,
    onManageAccounts: () -> Unit,
    onSyncedChanged: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val entries = remember(playerUi.ytmLoggedIn, playerUi.scLoggedIn, DesktopMaterialThemeState.prefsRev) {
        Accounts.unifiedAccounts()
    }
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
        else -> "未ログイン • クリックしてログイン"
    }
    val chevronRot by animateFloatAsState(if (expanded) 180f else 0f, M3.spatialFast(), label = "accChev")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(M3.XL))
            .background(cs.surfaceContainer)
            .padding(vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = if (entries.isEmpty()) onAddAccount else onToggleExpand)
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
                        onDelete = null,
                    )
                }
                SettingsClickRow(Ic.ADD, "アカウントを追加", "YouTube Music / SoundCloud を連携", onClick = onAddAccount)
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
        // Full-width "Soniva について" tile with ported mobile SonivaAppIcon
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
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else if (hovered) 1.015f else 1f, M3.spatialFast(), label = "tileSc")
    val bg by animateColorAsState(if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer, tween(150), label = "tileBg")

    Column(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(M3.XL))
            .background(bg)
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
    val maxW = if (cat == DesktopSettingsCat.OTHER || cat == DesktopSettingsCat.EQUALIZER) 840.dp else 700.dp

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 16.dp, bottom = SETTINGS_BOTTOM_CLEARANCE),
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
// 1) ACCOUNTS SUB-PAGE
// ============================================================================
@Composable
private fun AccountsSettingsPage(
    playerUi: SonivaPlayerUiState,
    onAddAccount: () -> Unit,
    onProbeChannels: () -> Unit,
    onDeleteAccount: (UnifiedAccountEntry) -> Unit,
    onSyncedChanged: () -> Unit,
) {
    val entries = remember(playerUi.ytmLoggedIn, playerUi.scLoggedIn, DesktopMaterialThemeState.prefsRev) {
        Accounts.unifiedAccounts()
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        M3SettingsGroup("Sonivaに登録済みのアカウント") {
            if (entries.isEmpty()) {
                Text(
                    text = "登録されているアカウントはありません。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            }
                        },
                        onDelete = { onDeleteAccount(entry) },
                    )
                }
            }
            SettingsClickRow(Ic.ADD, "アカウントを追加", "YouTube Music / SoundCloud を新しく連携", onClick = onAddAccount)
            if (Prefs.loggedIn) {
                SettingsClickRow(Ic.SWAP, "YouTube チャンネルを分ける・追加", "同じ Google アカウント内のブランドチャンネルを取得", onClick = onProbeChannels)
            }
        }
    }
}

@Composable
private fun AccountEntryRow(
    entry: UnifiedAccountEntry,
    onSelect: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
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
        if (onDelete != null) {
            SonivaIconBtn(Ic.DELETE, size = 34.dp, iconSize = 18.dp, contentColor = cs.onSurfaceVariant, onClick = onDelete)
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
// 2) DISCORD SUB-PAGE (Live Dark Discord Card Preview + All Customization Groups)
// ============================================================================
@Composable
private fun DiscordSettingsPage(
    playerUi: SonivaPlayerUiState,
    onOpenInput: (String, String, String, String?, (String) -> Unit) -> Unit,
    onToast: (String) -> Unit,
) {
    var previewSrc by remember { mutableStateOf(0) } // 0 YTM, 1 SC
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
        title = "夜の踊り子",
        artists = listOf(Ref("サカナクション", null)),
        album = Ref("sakanaction", null),
        durationSec = 303,
        thumb = null,
    )
    val previewSong = if (playerUi.current != null && ((previewSrc == 1) == (sampleSong.videoId.startsWith("sc:")))) {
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

        // Authentic Discord Dark Rich Presence Preview Card (0xFF1E1F22, stroke 0xFF2E3035)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF1E1F22))
                .border(1.dp, Color(0xFF2E3035), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "${resolvedActName}を再生中",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFB5BAC1),
            )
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
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF313338)),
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
                DesktopDiscordIpc.onPlayback(true); playerUi.syncFromPlayer(); onToast("Discord IPC を再同期しました")
            }
            SettingsSwitchRow(Ic.GAME, "リッチプレゼンスを表示", "再生中の曲を「リスニング中」として表示", rpcOn) {
                rpcOn = it; Prefs.discordRpc = it; syncRpc()
            }
        }

        M3SettingsGroup("アクティビティ名") {
            SettingsSegmentBlock(
                caption = "ステータスの表示名",
                options = listOf("Soniva・YTM/SC", "作曲者・曲名", "カスタム"),
                selectedIndex = actMode,
            ) { actMode = it; Prefs.discordActivityMode = it; syncRpc() }
            AnimatedVisibility(visible = actMode == DiscordRpc.ACT_MODE_CUSTOM) {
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
            AnimatedVisibility(visible = btnSoniva) {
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
                    appId = v.trim(); Prefs.discordAppId = appId; syncRpc(); onToast("Application ID を更新しました")
                }
            }
        }
    }
}

// ============================================================================
// 3) APPEARANCE SUB-PAGE (Live Theme & Spectrum Preview + All Mobile Groups)
// ============================================================================
@Composable
private fun AppearanceSettingsPage(
    playerUi: SonivaPlayerUiState,
    onOpenHomeLayout: () -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var appThemePicker by remember { mutableStateOf(AppTheme.pickerIndex(Prefs.appTheme)) }
    var tabStyle by remember { mutableStateOf(Prefs.tabBarStyle) }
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
    var sdPaged by remember { mutableStateOf(Prefs.speedDialPaged) }
    var sdSquare by remember { mutableStateOf(Prefs.speedDialSquarePage) }

    var themeModeUi by remember {
        mutableStateOf(when (Prefs.themeMode) { 1 -> 0; 2 -> 1; else -> 2 })
    }
    var dynColor by remember { mutableStateOf(Prefs.dynamicPlayer) }
    var seedCol by remember { mutableStateOf(Prefs.seedColor) }
    var blurOn by remember { mutableStateOf(Prefs.blur) }

    fun applyAppearance() {
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs()
    }

    val homeEntries = remember(DesktopMaterialThemeState.prefsRev) { HomeLayoutStore.list() }
    val hiddenCount = homeEntries.count { it.hidden }
    val homeLayoutSub = when {
        homeEntries.isEmpty() -> "カテゴリの並び替えと非表示を設定"
        hiddenCount > 0 -> "${homeEntries.size}カテゴリ • ${hiddenCount}件非表示"
        else -> "${homeEntries.size}カテゴリ • クリックして並び替え"
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Live Mini Now-Playing Theme & Spectrum Preview Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .clip(RoundedCornerShape(M3.XL))
                .background(lerp(cs.surfaceContainer, cs.primaryContainer, 0.34f))
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(M3.XL)),
        ) {
            if (specOn) {
                PlayerBackdropSpectrum(
                    accentColor = cs.primary,
                    isPlaying = true,
                    syntheticPreview = !playerUi.isPlaying,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(92.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                val previewRad = when {
                    PlayerTheme.isLeanArt(artTheme) -> 4.dp
                    PlayerTheme.isEverythingArt(artTheme) -> 10.dp
                    else -> 20.dp
                }
                SonivaArtwork(
                    url = playerUi.current?.thumb,
                    modifier = Modifier.size(96.dp),
                    cornerRadius = previewRad,
                    placeholderIcon = Ic.ALBUM,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = playerUi.current?.title ?: "Soniva Material Preview",
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${AppTheme.label(Prefs.appTheme)} • ${PlayerTheme.summary(artTheme, ctrlTheme)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    SonivaWavySeekBar(
                        positionMs = 74_000L,
                        durationMs = 180_000L,
                        bufferedFraction = 0.65f,
                        isPlaying = true,
                        waveform = FloatArray(42) { i -> 0.25f + 0.65f * kotlin.math.abs(kotlin.math.sin(i * 0.28f)) },
                        showWaveform = seekWave,
                        waveformPos = seekWavePos,
                        onSeekMs = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        M3SettingsGroup("アプリ全体のテーマ") {
            SettingsSegmentBlock(
                caption = "デザインスタイル",
                options = listOf("Material", "Solid", "Graphite", "Everything"),
                icons = listOf(Ic.PALETTE, Ic.FULLSCREEN, Ic.SQUARE, Ic.DOT_GRID),
                selectedIndex = appThemePicker,
            ) { idx ->
                appThemePicker = idx
                Prefs.appTheme = AppTheme.fromPickerIndex(idx)
                applyAppearance()
            }
            SettingsSegmentBlock(
                caption = "タブのデザイン",
                options = listOf("デフォルト", "フローティング"),
                selectedIndex = tabStyle,
            ) { idx ->
                tabStyle = idx; Prefs.tabBarStyle = idx; applyAppearance()
            }
        }

        M3SettingsGroup("再生画面のテーマ") {
            SettingsSegmentBlock(
                caption = "ジャケット表示",
                options = listOf("Material", "Solid", "Lean", "Everything"),
                icons = listOf(Ic.ALBUM, Ic.FULLSCREEN, Ic.SQUARE, Ic.DOT_GRID),
                selectedIndex = artTheme,
            ) { artTheme = it; Prefs.playerArtTheme = it; applyAppearance() }
            SettingsSegmentBlock(
                caption = "コントロール",
                options = listOf("Material", "Solid", "Lean", "Everything"),
                icons = listOf(Ic.NOTE, Ic.PLAY, Ic.CIRCLE_PLAY, Ic.DOT_GRID),
                selectedIndex = ctrlTheme,
            ) { ctrlTheme = it; Prefs.playerCtrlTheme = it; applyAppearance() }

            SettingsSwitchRow(Ic.WAVEFORM, "シークバーに音量波形を表示", "どのテーマでも曲の音量に合わせた波形を表示", seekWave) {
                seekWave = it; Prefs.seekWaveform = it; applyAppearance()
            }
            AnimatedVisibility(visible = seekWave) {
                SettingsSegmentBlock("波形の表示位置", listOf("上側のみ", "下側のみ", "両方"), seekWavePos) {
                    seekWavePos = it; Prefs.seekWaveformPos = it; applyAppearance()
                }
            }

            SettingsSwitchRow(Ic.EQUALIZER, "オーディオスペクトラム", "再生画面の背景に音の周波数に合わせて動くバーを表示", specOn) {
                specOn = it; Prefs.spectrumEnabled = it; applyAppearance()
            }
            AnimatedVisibility(visible = specOn) {
                Column {
                    SettingsSegmentBlock("周波数の並び", listOf("低音→高音", "中央音圧", "左右対称"), specLayout) {
                        specLayout = it; Prefs.spectrumLayout = it; applyAppearance()
                    }
                    SettingsSwitchRow(Ic.BLUR, "モーションブラー", "バーの動きになめらかな残像を加える", specBlur) {
                        specBlur = it; Prefs.spectrumMotionBlur = it; applyAppearance()
                    }
                    SettingsSwitchRow(Ic.CURVE, "高度なカスタム", "スライダーで密度・間隔・高さ・透明度・なめらかさを細かく調整", specAdv) {
                        specAdv = it; Prefs.spectrumAdvanced = it; applyAppearance()
                    }
                    if (!specAdv) {
                        SettingsSegmentBlock("バーの密度", listOf("少なめ", "標準", "多め"), SpectrumParams.nearestPresetIndex(specDensity, SpectrumParams.DENSITY_PRESETS)) {
                            specDensity = SpectrumParams.DENSITY_PRESETS[it]; Prefs.spectrumDensity = specDensity; applyAppearance()
                        }
                        SettingsSegmentBlock("バー同士の間隔", listOf("狭い", "標準", "広い"), SpectrumParams.nearestPresetIndex(specGap, SpectrumParams.GAP_PRESETS)) {
                            specGap = SpectrumParams.GAP_PRESETS[it]; Prefs.spectrumGap = specGap; applyAppearance()
                        }
                        SettingsSegmentBlock("バーの高さ", listOf("低め", "標準", "高め"), SpectrumParams.nearestPresetIndex(specHeight, SpectrumParams.HEIGHT_PRESETS)) {
                            specHeight = SpectrumParams.HEIGHT_PRESETS[it]; Prefs.spectrumHeight = specHeight; applyAppearance()
                        }
                        SettingsSegmentBlock("バーの透明度", listOf("うすめ", "標準", "濃いめ"), SpectrumParams.nearestPresetIndex(specOpacity, SpectrumParams.OPACITY_PRESETS)) {
                            specOpacity = SpectrumParams.OPACITY_PRESETS[it]; Prefs.spectrumOpacity = specOpacity; applyAppearance()
                        }
                        SettingsSegmentBlock("動きのなめらかさ", listOf("キビキビ", "標準", "なめらか"), SpectrumParams.nearestPresetIndex(specSmooth, SpectrumParams.SMOOTH_PRESETS)) {
                            specSmooth = SpectrumParams.SMOOTH_PRESETS[it]; Prefs.spectrumSmoothPct = specSmooth; applyAppearance()
                        }
                    } else {
                        SettingsSliderRow("バーの密度", "$specDensity 本", specDensity.toFloat(), 16f..96f) {
                            specDensity = ((it / 2f).roundToInt() * 2).coerceIn(16, 96); Prefs.spectrumDensity = specDensity; applyAppearance()
                        }
                        SettingsSliderRow("バー同士の間隔", "$specGap %", specGap.toFloat(), 10f..85f) {
                            specGap = ((it / 5f).roundToInt() * 5).coerceIn(10, 85); Prefs.spectrumGap = specGap; applyAppearance()
                        }
                        SettingsSliderRow("バーの高さ", "$specHeight %", specHeight.toFloat(), 25f..100f) {
                            specHeight = ((it / 5f).roundToInt() * 5).coerceIn(25, 100); Prefs.spectrumHeight = specHeight; applyAppearance()
                        }
                        SettingsSliderRow("バーの透明度", "$specOpacity %", specOpacity.toFloat(), 15f..100f) {
                            specOpacity = ((it / 5f).roundToInt() * 5).coerceIn(15, 100); Prefs.spectrumOpacity = specOpacity; applyAppearance()
                        }
                        SettingsSliderRow("動きのなめらかさ", "$specSmooth %", specSmooth.toFloat(), 0f..100f) {
                            specSmooth = ((it / 5f).roundToInt() * 5).coerceIn(0, 100); Prefs.spectrumSmoothPct = specSmooth; applyAppearance()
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
                            applyAppearance()
                            onToast("スペクトラム設定をリセットしました")
                        }
                    }
                }
            }
        }

        M3SettingsGroup("ホーム画面") {
            SettingsSegmentBlock("カテゴリの背景", listOf("なし", "アクセント", "グレー"), homeBg) {
                homeBg = it; Prefs.homeCategoryBg = it; applyAppearance()
            }
            SettingsClickRow(Ic.GRID, "ホームの並び替え・非表示", homeLayoutSub, showChevron = true, iconTint = cs.primary, onClick = onOpenHomeLayout)
        }

        M3SettingsGroup("スピードダイヤル") {
            SettingsSegmentBlock("縦の列数", listOf("1列", "2列", "3列", "4列"), (sdRows - 1).coerceIn(0, 3)) {
                sdRows = it + 1; Prefs.speedDialRows = sdRows; applyAppearance()
            }
            SettingsSwitchRow(Ic.DOT_GRID, "ページ方式にする", "オン時は指定列数のグリッド単位に整列します", sdPaged) {
                sdPaged = it; Prefs.speedDialPaged = it; applyAppearance()
            }
            AnimatedVisibility(visible = sdPaged) {
                SettingsSwitchRow(Ic.SQUARE, "縦横同じ数にする", "ページ内の横の列数を縦と同じ数（例: 2×2 / 3×3）にします", sdSquare) {
                    sdSquare = it; Prefs.speedDialSquarePage = it; applyAppearance()
                }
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
                applyAppearance()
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
                    dynColor = it; Prefs.dynamicPlayer = it; applyAppearance()
                }
                AnimatedVisibility(visible = !dynColor) {
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                        Text("アクセントカラー", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(DesktopMaterialThemeState.seedPalette.toList()) { argb ->
                                val sel = seedCol == argb
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .then(if (sel) Modifier.border(2.5.dp, cs.onSurface, CircleShape) else Modifier)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            seedCol = argb; Prefs.seedColor = argb; applyAppearance()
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
            SettingsSwitchRow(Ic.BLUR, "マテリアルブラー", "オフにすると負荷を抑えて軽快に描画します", blurOn) {
                blurOn = it; Prefs.blur = it; applyAppearance()
            }
        }
    }
}

// ============================================================================
// 4) HOME_LAYOUT SUB-PAGE
// ============================================================================
@Composable
private fun HomeLayoutSettingsPage(onToast: (String) -> Unit) {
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
                        SonivaIconBtn(
                            iconPath = Ic.UP,
                            size = 34.dp,
                            iconSize = 18.dp,
                            contentColor = cs.onSurfaceVariant.copy(alpha = if (idx > 0) 1f else 0.28f),
                        ) { if (idx > 0) sync(HomeLayoutStore.move(e.id, -1)) }
                        SonivaIconBtn(
                            iconPath = Ic.DOWN,
                            size = 34.dp,
                            iconSize = 18.dp,
                            contentColor = cs.onSurfaceVariant.copy(alpha = if (idx < entries.lastIndex) 1f else 0.28f),
                        ) { if (idx < entries.lastIndex) sync(HomeLayoutStore.move(e.id, 1)) }
                        SonivaIconBtn(
                            iconPath = if (e.hidden) Ic.EYE_OFF else Ic.EYE,
                            size = 34.dp,
                            iconSize = 18.dp,
                            contentColor = if (e.hidden) cs.onSurfaceVariant else cs.primary,
                        ) { sync(HomeLayoutStore.setHidden(e.id, !e.hidden)) }
                    }
                }
            }
        }

        SonivaPillButton("デフォルトの順番に戻す", Ic.REFRESH, primary = false, tonal = true) {
            HomeLayoutStore.reset()
            sync(emptyList())
            onToast("ホームの並び順をリセットしました")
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
    onToast: (String) -> Unit,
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
    var dataSaver by remember { mutableStateOf(Prefs.lowQuality) }
    var streamMode by remember { mutableStateOf(Prefs.streamMode) }
    val outputs = remember { DesktopAudioOutputs.listOutputNames() }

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
            AnimatedVisibility(visible = svcMode == ServicePolicy.MODE_SINGLE) {
                SettingsSegmentBlock(
                    caption = "使用するサービス（ソース表記は自動で非表示）",
                    options = listOf("YouTube Music", "SoundCloud"),
                    icons = listOf(Ic.PLAY, Ic.CLOUD),
                    selectedIndex = singleSvc.coerceIn(0, 1),
                ) { singleSvc = it; Prefs.singleService = it; saveAndNotify(); onSyncedChanged() }
            }
            AnimatedVisibility(visible = svcMode != ServicePolicy.MODE_SINGLE) {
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
                dseeOn = it; Prefs.dseeEnabled = it; Player.refreshAudioEffects(); saveAndNotify()
            }
            AnimatedVisibility(visible = dseeOn) {
                SettingsSegmentBlock("高音質補完モード", listOf(DseeMode.label(0), DseeMode.label(1), DseeMode.label(2)), dseeMode) {
                    dseeMode = it; Prefs.dseeMode = it; Player.refreshAudioEffects(); saveAndNotify()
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
                    onToast("まず曲を再生してから読み込んでください")
                } else {
                    val fd = FileDialog(null as Frame?, "ローカル歌詞を選択", FileDialog.LOAD).apply { isVisible = true }
                    if (fd.file != null && fd.directory != null) {
                        val saved = LocalLyricsStore.save(sg.videoId, File(fd.directory, fd.file).readBytes())
                        if (saved != null) {
                            Player.reloadCurrentLyrics(); playerUi.syncFromPlayer(); lrcTick++
                            onToast("ローカル歌詞を読み込みました")
                        } else onToast("歌詞ファイルを解析できませんでした")
                    }
                }
            }
            if (curHasLrc && curSong != null) {
                SettingsClickRow(Ic.DELETE, "現在の曲のローカル歌詞を削除", "オンライン歌詞の自動取得に戻します") {
                    LocalLyricsStore.delete(curSong.videoId)
                    LyricsProvider.invalidate(curSong.videoId)
                    Player.reloadCurrentLyrics()
                    playerUi.syncFromPlayer(); lrcTick++
                    onToast("ローカル歌詞を削除しました")
                }
            }
            if (totalLrcCount > 0) {
                SettingsClickRow(Ic.DELETE, "保存済みのローカル歌詞をすべて削除", "${totalLrcCount} 件の .lrc ファイルを削除") {
                    LocalLyricsStore.clearAll()
                    LyricsProvider.clearCache()
                    Player.reloadCurrentLyrics()
                    playerUi.syncFromPlayer(); lrcTick++
                    onToast("保存済みローカル歌詞をすべて削除しました")
                }
            }
        }

        M3SettingsGroup("ストリームと地域") {
            SettingsSegmentBlock("コンテンツの地域・言語", listOf("日本 (JP)", "米国 (US)", "端末設定"), region) {
                region = it; Prefs.contentRegion = it; saveAndNotify(); onSyncedChanged()
            }
            SettingsSwitchRow(Ic.QUALITY, "データセーバー", "低ビットレートで再生して通信量を節約", dataSaver) {
                dataSaver = it; Prefs.lowQuality = it; Player.clearStreamCache(); saveAndNotify()
            }
            SettingsSegmentBlock("ストリーム方式", listOf("自動", "高音質", "AAC"), streamMode) {
                streamMode = it; Prefs.streamMode = it; Player.clearStreamCache(); saveAndNotify()
            }
        }
    }
}

// ============================================================================
// 6) EQUALIZER SUB-PAGE (12 Preset Curve Cards + Custom 10-Band Curve Editor)
// ============================================================================
@Composable
private fun EqualizerSettingsPage(
    onOpenInput: (String, String, String, String?, (String) -> Unit) -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { CustomEqStore.initAndSyncActive() }

    var eqOn by remember { mutableStateOf(Prefs.eqEnabled) }
    var selectedId by remember { mutableStateOf(Prefs.eqPreset) }
    var customs by remember { mutableStateOf(CustomEqStore.list()) }
    var curveMode by remember { mutableStateOf(Prefs.eqCurveMode) }
    var bands by remember(selectedId) {
        mutableStateOf(EqPresets.uiBandsFor(selectedId).toList())
    }
    var showCreateCustomModal by remember { mutableStateOf(false) }
    var newCustomName by remember { mutableStateOf("") }
    var newCustomCol by remember { mutableStateOf(0) }

    fun notifyEq() {
        Player.refreshAudioEffects()
        DesktopBootstrap.flushPrefs()
        DesktopMaterialThemeState.syncFromPrefs()
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        M3SettingsGroup("イコライザー") {
            SettingsSwitchRow(Ic.EQUALIZER, "イコライザーを使用", "プリセットカードや保存したカスタムで10バンド音質を調整", eqOn) {
                eqOn = it; Prefs.eqEnabled = it; notifyEq()
            }
        }

        Text("プリセット", style = MaterialTheme.typography.titleSmall, color = cs.primary, modifier = Modifier.padding(start = 8.dp))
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
                                notifyEq()
                            },
                        )
                    }
                    repeat(3 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("カスタム", style = MaterialTheme.typography.titleSmall, color = cs.primary, modifier = Modifier.padding(start = 8.dp))
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f), modifier = Modifier.weight(1f))
        }

        val customItems = listOf<CustomEqStore.Entry?>(null) + customs
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            customItems.chunked(3).forEach { rowEntries ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    rowEntries.forEach { entry ->
                        if (entry == null) {
                            // "+ 新しいカスタム" card
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(86.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(cs.surfaceContainer)
                                    .border(1.2.dp, cs.primary.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable {
                                        newCustomName = "カスタム ${customs.size + 1}"
                                        newCustomCol = customs.size % EqPresets.CUSTOM_PALETTE.size
                                        showCreateCustomModal = true
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SonivaIcon(Ic.ADD, modifier = Modifier.size(18.dp), tint = cs.primary)
                                    Text("新しいカスタム", style = MaterialTheme.typography.titleSmall, color = cs.primary)
                                }
                            }
                        } else {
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
                                    notifyEq()
                                    onToast("カスタムイコライザーを削除しました")
                                },
                                onClick = {
                                    selectedId = entry.id
                                    eqOn = true
                                    Prefs.eqPreset = entry.id
                                    Prefs.eqCustomBands = entry.bandsRaw
                                    Prefs.eqEnabled = true
                                    bands = entryBands.toList()
                                    notifyEq()
                                },
                            )
                        }
                    }
                    repeat(3 - rowEntries.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        // 10-Band Interactive Graphic EQ Editor (visible when a custom card is active!)
        if (EqPresets.isCustomId(selectedId)) {
            val activeCustom = customs.firstOrNull { it.id == selectedId }
            val curveCol = Color(EqPresets.cardColorFor(selectedId))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(M3.XL))
                    .background(cs.surfaceContainer)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(curveCol))
                        Text(activeCustom?.name ?: "カスタム", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                        if (activeCustom != null) {
                            FilterPill("名前変更", false) {
                                onOpenInput("カスタムプリセット名", "カスタム", activeCustom.name, null) { n ->
                                    CustomEqStore.updateMeta(activeCustom.id, n, activeCustom.colorIdx)
                                    customs = CustomEqStore.list()
                                    DesktopBootstrap.flushPrefs()
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterPill(if (curveMode) "曲線描き" else "1本ずつ", curveMode) {
                            curveMode = !curveMode; Prefs.eqCurveMode = curveMode; DesktopBootstrap.flushPrefs()
                        }
                        FilterPill("0dB リセット", false) {
                            val flat = List(EqPresets.BAND_COUNT) { 0f }
                            bands = flat
                            val raw = EqPresets.serializeBands(flat.toFloatArray())
                            Prefs.eqCustomBands = raw
                            if (activeCustom != null) {
                                CustomEqStore.updateBands(activeCustom.id, raw)
                                customs = CustomEqStore.list()
                            }
                            notifyEq()
                        }
                    }
                }

                InteractiveTenBandEqCanvas(
                    bands = bands,
                    accent = curveCol,
                    curveDrawMode = curveMode,
                    onBandsChanged = { updated, finished ->
                        bands = updated
                        val raw = EqPresets.serializeBands(updated.toFloatArray())
                        Prefs.eqCustomBands = raw
                        if (activeCustom != null && finished) {
                            CustomEqStore.updateBands(activeCustom.id, raw)
                            customs = CustomEqStore.list()
                        }
                        Player.refreshAudioEffects()
                        if (finished) DesktopBootstrap.flushPrefs()
                    },
                )
            }
        }
    }

    if (showCreateCustomModal) {
        SonivaModalDialog(onDismiss = { showCreateCustomModal = false }, width = 420.dp) {
            Text("新しいカスタムイコライザー", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHighest).padding(14.dp),
            ) {
                BasicTextField(
                    value = newCustomName,
                    onValueChange = { newCustomName = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text("カードの色", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EqPresets.CUSTOM_PALETTE.forEachIndexed { idx, (_, argb) ->
                    val sel = newCustomCol == idx
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .then(if (sel) Modifier.border(2.5.dp, cs.onSurface, CircleShape) else Modifier)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { newCustomCol = idx },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (sel) SonivaIcon(Ic.CHECK, modifier = Modifier.size(16.dp), tint = Color.White)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                SonivaPillButton("キャンセル", primary = false, tonal = true) { showCreateCustomModal = false }
                SonivaPillButton("作成", primary = true) {
                    val created = CustomEqStore.create(newCustomName, newCustomCol, Prefs.eqCustomBands)
                    customs = CustomEqStore.list()
                    selectedId = created.id
                    eqOn = true
                    Prefs.eqPreset = created.id
                    Prefs.eqCustomBands = created.bandsRaw
                    Prefs.eqEnabled = true
                    bands = EqPresets.parseBands(created.bandsRaw).toList()
                    showCreateCustomModal = false
                    notifyEq()
                }
            }
        }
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
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = if (selected) {
        lerp(cs.surfaceContainerHigh, cardColor, if (eqEnabled) 0.26f else 0.14f)
    } else if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .then(if (selected) Modifier.border(1.4.dp, cardColor.copy(alpha = 0.8f), RoundedCornerShape(16.dp)) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 50dp EQ Frequency Curve Banner
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(cardColor.copy(alpha = 0.12f)),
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (onDelete != null && hovered) {
                SonivaIconBtn(Ic.DELETE, size = 24.dp, iconSize = 14.dp, contentColor = cs.onSurfaceVariant, onClick = onDelete)
            } else if (selected) {
                SonivaIcon(Ic.CHECK, modifier = Modifier.size(16.dp), tint = cardColor)
            }
        }
    }
}

@Composable
private fun InteractiveTenBandEqCanvas(
    bands: List<Float>,
    accent: Color,
    curveDrawMode: Boolean,
    onBandsChanged: (List<Float>, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var lockedBand by remember { mutableStateOf(-1) }
    var activeLabel by remember { mutableStateOf<String?>(null) }

    Column {
        if (activeLabel != null) {
            Text(activeLabel!!, style = MaterialTheme.typography.labelMedium.copy(fontFamily = SonivaFonts.mono), color = accent)
            Spacer(Modifier.height(4.dp))
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(cs.surfaceContainerLow)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(bands, curveDrawMode) {
                    fun updateAt(pos: Offset, lock: Boolean, finished: Boolean) {
                        val left = 36f
                        val right = (size.width - 20f).coerceAtLeast(left + 1f)
                        val top = 22f
                        val bot = (size.height - 32f).coerceAtLeast(top + 1f)
                        val stepX = (right - left) / (EqPresets.BAND_COUNT - 1)
                        val idx = if (lock && lockedBand in 0 until EqPresets.BAND_COUNT) {
                            lockedBand
                        } else {
                            (((pos.x - left) / stepX).roundToInt()).coerceIn(0, EqPresets.BAND_COUNT - 1).also { lockedBand = it }
                        }
                        val norm = 1f - ((pos.y - top) / (bot - top)).coerceIn(0f, 1f)
                        val rawDb = -12f + norm * 24f
                        val qDb = ((rawDb * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
                        val next = bands.toMutableList()
                        next[idx] = qDb
                        activeLabel = if (finished) null else "${EqPresets.FREQS_HZ[idx]} Hz   ${if (qDb >= 0f) "+$qDb" else "$qDb"} dB"
                        onBandsChanged(next, finished)
                    }
                    detectTapGestures { pos -> updateAt(pos, lock = false, finished = true) }
                }
                .pointerInput(bands, curveDrawMode) {
                    var curBands = bands.toMutableList()
                    fun applyPos(pos: Offset, lockSingle: Boolean, finished: Boolean) {
                        val left = 36f
                        val right = (size.width - 20f).coerceAtLeast(left + 1f)
                        val top = 22f
                        val bot = (size.height - 32f).coerceAtLeast(top + 1f)
                        val stepX = (right - left) / (EqPresets.BAND_COUNT - 1)
                        val idx = if (lockSingle && lockedBand in 0 until EqPresets.BAND_COUNT) {
                            lockedBand
                        } else {
                            (((pos.x - left) / stepX).roundToInt()).coerceIn(0, EqPresets.BAND_COUNT - 1).also { lockedBand = it }
                        }
                        val norm = 1f - ((pos.y - top) / (bot - top)).coerceIn(0f, 1f)
                        val qDb = (((-12f + norm * 24f) * 2f).roundToInt() / 2f).coerceIn(-12f, 12f)
                        curBands[idx] = qDb
                        activeLabel = if (finished) null else "${EqPresets.FREQS_HZ[idx]} Hz   ${if (qDb >= 0f) "+$qDb" else "$qDb"} dB"
                        onBandsChanged(curBands.toList(), finished)
                    }
                    detectDragGestures(
                        onDragStart = { pos ->
                            curBands = bands.toMutableList()
                            lockedBand = -1
                            applyPos(pos, lockSingle = false, finished = false)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            applyPos(change.position, lockSingle = !curveDrawMode, finished = false)
                        },
                        onDragEnd = {
                            activeLabel = null
                            onBandsChanged(curBands.toList(), true)
                            lockedBand = -1
                        },
                        onDragCancel = { activeLabel = null; lockedBand = -1 },
                    )
                },
        ) {
            val left = 36f
            val right = (size.width - 20f).coerceAtLeast(left + 1f)
            val top = 22f
            val bot = (size.height - 32f).coerceAtLeast(top + 1f)
            val midY = (top + bot) * 0.5f
            val stepX = (right - left) / (EqPresets.BAND_COUNT - 1)

            // Grid lines (-12, -6, 0, +6, +12 dB)
            listOf(-1f, -0.5f, 0f, 0.5f, 1f).forEach { f ->
                val y = midY - f * (bot - top) * 0.5f
                drawLine(
                    color = cs.outlineVariant.copy(alpha = if (f == 0f) 0.55f else 0.22f),
                    start = Offset(left, y),
                    end = Offset(right, y),
                    strokeWidth = if (f == 0f) 1.5f else 1f,
                )
            }

            val path = Path()
            for (i in 0 until EqPresets.BAND_COUNT) {
                val x = left + stepX * i
                val db = bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
                val y = midY - (db / 12f) * ((bot - top) * 0.5f)
                drawLine(cs.outlineVariant.copy(alpha = 0.25f), Offset(x, top), Offset(x, bot), strokeWidth = 1f)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = accent, style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round))

            for (i in 0 until EqPresets.BAND_COUNT) {
                val x = left + stepX * i
                val db = bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
                val y = midY - (db / 12f) * ((bot - top) * 0.5f)
                drawCircle(color = accent, radius = 6.5f, center = Offset(x, y))
                drawCircle(color = cs.surface, radius = 2.8f, center = Offset(x, y))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            EqPresets.LABELS.forEach { lbl ->
                Text(lbl, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
        }
    }
}

// ============================================================================
// 7) OTHER ("Soniva について") SUB-PAGE
// ============================================================================
@Composable
private fun AboutSonivaPage(onToast: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var updateSub by remember { mutableStateOf("タップして最新リリースを確認") }
    var cacheTick by remember { mutableStateOf(0) }
    val cacheMb = remember(cacheTick) {
        val bytes = dirBytes(SonivaRuntime.cacheDir)
        "%.1f MB • クリックして削除".format(bytes / (1024.0 * 1024.0))
    }
    val ff = remember { FfmpegLocator.find() }
    val wmf = remember { WinMediaFoundationLocator.find() }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Mobile Hero Card (Shape.XXL = 48dp, primaryContainer -> tertiaryContainer -> surfaceContainerHigh gradient)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(M3.XXL))
                .background(
                    Brush.linearGradient(
                        listOf(
                            lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.55f),
                            lerp(cs.surfaceContainerHigh, cs.tertiaryContainer, 0.42f),
                            cs.surfaceContainerHigh,
                        ),
                    ),
                )
                .padding(vertical = 32.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SonivaAppIcon(size = 86.dp)
            Spacer(Modifier.height(14.dp))
            Text("Soniva", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier.clip(CircleShape).background(cs.surface.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "FORM ${GitHubUpdater.formatDisplay(SONIVA_DESKTOP_VERSION)}  •  ${AppTheme.label(Prefs.appTheme)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                HeroStatItem("プラットフォーム", System.getProperty("os.name", "Desktop"))
                HeroStatItem("デコード", when {
                    ff != null -> "FFmpeg + 48kHz PCM"
                    wmf != null -> "Media Foundation"
                    else -> "WAV/AIFF 内蔵"
                })
                HeroStatItem("DSP", if (Prefs.dseeEnabled) "DSEE ${DseeMode.label(Prefs.dseeMode)}" else "32-bit Float")
            }
        }

        // 2-Tile Bento Row: 更新を確認 | キャッシュ容量
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BentoActionTile(
                icon = Ic.REFRESH,
                title = "更新を確認",
                sub = updateSub,
                modifier = Modifier.weight(1f),
            ) {
                updateSub = "GitHub Releases を確認中…"
                SonivaRuntime.bg({
                    GitHubUpdater.checkForUpdate(SONIVA_DESKTOP_VERSION, assetPicker = { GitHubUpdater.pickBestDesktopAsset(it) })
                }) { r ->
                    when (val res = r.getOrNull()) {
                        is GitHubUpdater.UpdateResult.UpToDate -> updateSub = "最新バージョンです (${res.currentVersion})"
                        is GitHubUpdater.UpdateResult.Available -> {
                            updateSub = "新バージョン利用可能: ${res.tag}"
                            val url = res.apkUrl; val name = res.apkName
                            if (url != null && name != null && name.endsWith(".exe", true)) {
                                updateSub = "ダウンロード中: $name…"
                                SonivaRuntime.bg({
                                    GitHubUpdater.downloadAsset(File(SonivaRuntime.cacheDir, "updates"), url, name, { _, _ -> }, { false })
                                }) { dr ->
                                    dr.onSuccess { exe ->
                                        ProcessBuilder(exe.absolutePath, "/silent", "/relaunch").start()
                                        DesktopBootstrap.flushPrefs(); Player.stop(); System.exit(0)
                                    }.onFailure { updateSub = "失敗: ${it.message}" }
                                }
                            } else {
                                try { Desktop.getDesktop().browse(URI(res.htmlUrl)) } catch (_: Throwable) { }
                            }
                        }
                        is GitHubUpdater.UpdateResult.NoReleases -> updateSub = "公開リリースなし"
                        is GitHubUpdater.UpdateResult.RateLimited -> updateSub = "レート制限中"
                        is GitHubUpdater.UpdateResult.Failed -> updateSub = "失敗: ${res.reason}"
                        null -> updateSub = "確認できませんでした"
                    }
                }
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
                onToast("キャッシュを削除しました")
            }
        }

        M3SettingsGroup("環境と仕様") {
            SettingsInfoRow("バージョン", "FORM $SONIVA_DESKTOP_VERSION")
            SettingsInfoRow("OS / アーキテクチャ", "${System.getProperty("os.name")} (${System.getProperty("os.arch")})")
            SettingsInfoRow("音声デコーダー", ff ?: if (wmf != null) "Windows Media Foundation（内蔵 AAC / MP3 / Opus / FLAC）" else "WAV/AIFF 内蔵（FFmpeg 未検出）")
            SettingsInfoRow("設定保存先", app.soniva.desktop.DesktopPaths.filesDir().absolutePath)
        }

        M3SettingsGroup("歌詞ソース") {
            val sources = listOf(
                "ローカル歌詞 (.lrc / .txt)" to "同期・非同期",
                "YouTube Music" to "同期・非同期",
                "LRCLIB" to "同期・非同期",
                "LyricsPlus" to "同期",
                "KuGou" to "同期",
                "NetEase Cloud Music" to "同期",
                "全て歌詞の所為です。" to "非同期",
                "VocaDB / UtaiteDB / TouhouDB" to "非同期",
                "SoundCloud / YouTube 概要欄" to "非同期",
            )
            sources.forEach { (name, kind) -> SettingsChipInfoRow(name, kind) }
        }

        M3SettingsGroup("BPM ソース") {
            listOf(
                "SoundCloud (メタデータ)" to "標準",
                "osu! (変動テンポ対応)" to "タイムライン",
                "音ゲー DB" to "高精度",
                "AcousticBrainz" to "調・BPM",
                "端末内解析" to "ローカル",
            ).forEach { (name, kind) -> SettingsChipInfoRow(name, kind) }
        }

        Text(
            text = "YouTube Music は Google LLC の商標です。Soniva は独立した非公式クライアントです。",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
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
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(M3.XL))
            .background(if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer)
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
// MOBILE M3 SETTINGS BUILDING BLOCKS (Shape.XL=28dp group cards, flush rows)
// ============================================================================
@Composable
private fun M3SettingsGroup(title: String, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = cs.primary,
            modifier = Modifier.padding(start = 14.dp, bottom = 8.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(M3.XL))
                .background(cs.surfaceContainer)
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
        Text(value, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
private fun SettingsChipInfoRow(name: String, chip: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
        ServiceChipPill(chip, cs.secondaryContainer, cs.onSecondaryContainer)
    }
}
