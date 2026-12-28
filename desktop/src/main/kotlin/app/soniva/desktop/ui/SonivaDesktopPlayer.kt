package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.PlayerTheme
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.SpectrumParams
import app.soniva.desktop.DesktopAudioOutputs
import app.soniva.desktop.DesktopBootstrap
import app.soniva.model.CamelotKey
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.BpmSource
import app.soniva.net.LocalLyricsStore
import app.soniva.net.LyricsProvider
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.DseeMode
import app.soniva.player.EqPresets
import app.soniva.player.LocalTrackMeta
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.Repeat
import app.soniva.player.SpectrumMath
import app.soniva.player.SpectrumTap
import app.soniva.ui.Ic
import kotlinx.coroutines.delay
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full Now Playing Screen modeled directly after Mobile's Landscape Material Player (PlayerView.kt):
 *  - State 1 (stageTab == 0, default): 2-column split — large Material 28dp rounded Artwork on left,
 *    Title/Artist + Actions + Output/Source/BPM Chips + Wavy/Waveform Seekbar + Transport + Tab Strip on right.
 *  - State 2 (stageTab != 0, Queue / Lyrics / Related toggled open): Left column glides into compact
 *    artwork + compact controls; Right column hosts the inline Queue / Synced Lyrics / Related stage.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MobileLandscapePlayerOverlay(
    playerUi: SonivaPlayerUiState,
    onCollapse: () -> Unit,
    onBrowseAndCollapse: (BrowseRoute) -> Unit,
    onOpenEqualizerSettings: () -> Unit,
    onToast: (String) -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    SonivaPlayerTheme {
        val cs = MaterialTheme.colorScheme
        val song = playerUi.current
        if (song == null) {
            LaunchedEffect(Unit) { onCollapse() }
            return@SonivaPlayerTheme
        }

        // 0 = closed (default: lyrics & queue NOT permanently visible), 1 = 次に再生, 2 = 歌詞, 3 = 関連
        var stageTab by remember { mutableStateOf(0) }
        var showBpmModal by remember { mutableStateOf(false) }
        var showOutputModal by remember { mutableStateOf(false) }
        var showQuickEqModal by remember { mutableStateOf(false) }
        var showLyricsOptsModal by remember { mutableStateOf(false) }
        var showMoreModal by remember { mutableStateOf(false) }
        var seekFlashText by remember { mutableStateOf<String?>(null) }

        var blurBmp by remember(song.thumb) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(song.thumb) {
            Player.ensureLyrics()
            DesktopArtCache.loadBlurredBackdropAsync(song.thumb) { blurBmp = it }
        }
        LaunchedEffect(seekFlashText) {
            if (seekFlashText != null) {
                delay(750L)
                seekFlashText = null
            }
        }

        val blurAlpha by animateFloatAsState(
            targetValue = if (blurBmp != null && DesktopMaterialThemeState.blurEnabled) 0.72f else 0f,
            animationSpec = tween(480),
            label = "plBlurA",
        )
        val pauseDim by animateFloatAsState(
            targetValue = if (playerUi.isPlaying) 0f else 0.24f,
            animationSpec = M3.effectsSlow(),
            label = "plPauseDim",
        )

        val artCorner = when {
            PlayerTheme.isLeanArt(Prefs.playerArtTheme) -> 4.dp
            PlayerTheme.isEverythingArt(Prefs.playerArtTheme) -> 12.dp
            else -> M3.XL // Material 28.dp
        }
        val liked = song.videoId in playerUi.likedIds

        fun importLrcForCurrent() {
            val fd = FileDialog(null as Frame?, "ローカル歌詞 (.lrc / .txt) を選択", FileDialog.LOAD).apply { isVisible = true }
            if (fd.file != null && fd.directory != null) {
                val saved = LocalLyricsStore.save(song.videoId, File(fd.directory, fd.file).readBytes())
                if (saved != null) {
                    Player.reloadCurrentLyrics()
                    playerUi.syncFromPlayer()
                    onToast("ローカル歌詞を適用しました")
                } else onToast("歌詞ファイルを読み込めませんでした")
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(lerp(cs.surface, cs.primaryContainer, 0.22f)),
        ) {
            // 1) Blurred Artwork Layer + Mobile 3-Stop Vertical Scrim Gradient + Pause Dim
            blurBmp?.let { bmp ->
                if (blurAlpha > 0.01f) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = blurAlpha },
                    )
                }
            }
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0.00f to lerp(cs.surface, cs.primaryContainer, 0.36f).copy(alpha = if (DesktopMaterialThemeState.blurEnabled) 0.50f else 0.96f),
                        0.52f to lerp(cs.surface, cs.primaryContainer, 0.24f).copy(alpha = if (DesktopMaterialThemeState.blurEnabled) 0.72f else 0.98f),
                        1.00f to lerp(cs.surfaceContainerLowest, cs.primaryContainer, 0.16f).copy(alpha = 0.95f),
                    ),
                ),
            )
            if (stageTab != 0) {
                Box(
                    modifier = Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0.28f to Color.Transparent,
                            0.72f to Color.Black.copy(alpha = 0.38f),
                            1.00f to Color.Black.copy(alpha = 0.68f),
                        ),
                    ),
                )
            }
            if (pauseDim > 0.005f) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = pauseDim)))
            }

            // 2) Live Real-time Audio Spectrum Backdrop (lower 58% of player when Prefs.spectrumEnabled)
            if (Prefs.spectrumEnabled) {
                PlayerBackdropSpectrum(
                    accentColor = cs.primary,
                    isPlaying = playerUi.isPlaying,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.58f),
                )
            }

            // 3) Foreground Landscape Player Layout
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp, vertical = 14.dp),
            ) {
                // Top Bar: Down (collapse) | Centered "再生中" + Queue Title | Equalizer/Lyrics-Settings + Volume + More
                Box(
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) {
                    Row(
                        modifier = Modifier.align(Alignment.CenterStart),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SonivaIconBtn(
                            iconPath = Ic.DOWN,
                            size = 42.dp,
                            iconSize = 26.dp,
                            contentColor = cs.onSurface,
                            onClick = onCollapse,
                        )
                    }

                    Column(
                        modifier = Modifier.align(Alignment.Center).widthIn(max = 420.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "再生中",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurface.copy(alpha = 0.76f),
                        )
                        if (playerUi.queueTitle.isNotBlank()) {
                            Text(
                                text = playerUi.queueTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Mobile behavior: swaps EQUALIZER <-> SETTINGS (lyrics quick options) when Lyrics stage is open
                        val eqOrLyrIcon = if (stageTab == 2) Ic.SETTINGS else Ic.EQUALIZER
                        SonivaIconBtn(
                            iconPath = eqOrLyrIcon,
                            size = 40.dp,
                            iconSize = 21.dp,
                            contentColor = if (stageTab != 2 && (Prefs.dseeEnabled || Prefs.eqEnabled)) cs.primary else cs.onSurface,
                        ) {
                            if (stageTab == 2) showLyricsOptsModal = true else showQuickEqModal = true
                        }
                        SonivaIconBtn(
                            iconPath = if (playerUi.outputName != null) Ic.HEADPHONES else Ic.SPEAKER,
                            size = 40.dp,
                            iconSize = 20.dp,
                            contentColor = cs.onSurface,
                        ) { showOutputModal = true }
                        SonivaIconBtn(
                            iconPath = Ic.MORE,
                            size = 40.dp,
                            iconSize = 21.dp,
                            contentColor = cs.onSurface,
                        ) { showMoreModal = true }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Main 2-Column Landscape Workspace
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val stageOpen = stageTab != 0
                    val leftWeight = if (stageOpen) 0.41f else 0.48f
                    val rightWeight = if (stageOpen) 0.59f else 0.52f
                    val pauseArtScale by animateFloatAsState(
                        targetValue = if (playerUi.isPlaying) 1f else 0.925f,
                        animationSpec = M3.spatialDefault(),
                        label = "artPauseScale",
                    )

                    // LEFT COLUMN
                    Column(
                        modifier = Modifier.weight(leftWeight).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        val maxArtDp = if (stageOpen) 224.dp else 388.dp
                        Box(
                            modifier = Modifier
                                .then(if (stageOpen) Modifier.size(maxArtDp) else Modifier.weight(1f, fill = false).widthIn(max = maxArtDp).aspectRatio(1f))
                                .graphicsLayer { scaleX = pauseArtScale; scaleY = pauseArtScale }
                                .pointerInput(song.videoId) {
                                    detectTapGestures(
                                        onDoubleTap = { pos ->
                                            val stepSec = Prefs.seekStepSec
                                            val stepMs = stepSec * 1000L
                                            when {
                                                pos.x < size.width * 0.35f -> {
                                                    Player.seekTo((Player.position - stepMs).coerceAtLeast(0L))
                                                    seekFlashText = "−${stepSec}秒"
                                                }
                                                pos.x > size.width * 0.65f -> {
                                                    Player.seekTo((Player.position + stepMs).coerceAtMost(Player.duration.coerceAtLeast(0L)))
                                                    seekFlashText = "+${stepSec}秒"
                                                }
                                            }
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            SonivaArtwork(
                                url = song.thumb,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = artCorner,
                                fetchSizePx = 640,
                                extractSeed = true,
                                onSeedExtracted = { seed -> DesktopMaterialThemeState.adaptiveSeed = seed },
                            )
                            androidx.compose.animation.AnimatedVisibility(
                                visible = seekFlashText != null,
                                enter = fadeIn(tween(120)) + scaleIn(tween(150), initialScale = 0.85f),
                                exit = fadeOut(tween(180)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.68f))
                                        .padding(horizontal = 18.dp, vertical = 9.dp),
                                ) {
                                    Text(seekFlashText.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Color.White)
                                }
                            }
                        }

                        // State 2 Compact Controls below Artwork in Left Column (exact mobile landscape State 2!)
                        AnimatedVisibility(visible = stageOpen) {
                            Column(
                                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp).padding(top = 18.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = song.title,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                                        )
                                        Text(
                                            text = song.artistText,
                                            fontSize = 12.5.sp,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    PlayerLikeButton(song = song, liked = liked, playerUi = playerUi, onToast = onToast, compact = true)
                                }
                                SonivaWavySeekBar(
                                    positionMs = playerUi.positionMs,
                                    durationMs = playerUi.durationMs,
                                    bufferedFraction = playerUi.bufferedFraction,
                                    isPlaying = playerUi.isPlaying,
                                    waveform = playerUi.currentWaveform,
                                    showWaveform = Prefs.seekWaveform,
                                    waveformPos = Prefs.seekWaveformPos,
                                    onSeekMs = { Player.seekTo(it) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(fmtTimeMs(playerUi.positionMs), fontSize = 11.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                                    Text(fmtTimeMs(playerUi.durationMs), fontSize = 11.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                                }
                                PlayerTransportRow(playerUi = playerUi, compact = true)
                            }
                        }
                    }

                    // RIGHT COLUMN: Full Controls (State 1) OR Inline Queue/Lyrics/Related Stage (State 2) + Bottom Tab Strip
                    Column(
                        modifier = Modifier.weight(rightWeight).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedContent(
                                targetState = stageTab,
                                transitionSpec = {
                                    (fadeIn(M3.effectsDefault()) + scaleIn(M3.liquid(), initialScale = 0.96f))
                                        .togetherWith(fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.97f))
                                },
                                label = "playerRightStage",
                            ) { mode ->
                                when (mode) {
                                    0 -> {
                                        // STATE 1: Full Mobile Landscape Controls Stack
                                        Column(
                                            modifier = Modifier.fillMaxWidth().widthIn(max = 510.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            // Title + Artist + Action Icons (Like, Add/Next, Share)
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = song.title,
                                                        fontSize = 23.sp,
                                                        lineHeight = 29.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = cs.onSurface,
                                                        maxLines = 1,
                                                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                                                    )
                                                    Spacer(Modifier.height(3.dp))
                                                    val firstArtistId = song.artists.firstOrNull()?.id
                                                    val subTxt = when {
                                                        playerUi.state == PState.ERROR -> playerUi.errorMsg ?: "再生エラー"
                                                        playerUi.state == PState.LOADING -> "読み込み中…"
                                                        else -> song.artistText
                                                    }
                                                    Text(
                                                        text = subTxt,
                                                        fontSize = 14.5.sp,
                                                        color = if (playerUi.state == PState.ERROR) cs.error else cs.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = if (!firstArtistId.isNullOrBlank()) {
                                                            Modifier
                                                                .pointerHoverIcon(PointerIcon.Hand)
                                                                .clickable {
                                                                    onBrowseAndCollapse(BrowseRoute(firstArtistId, null, song.artists.first().name, null))
                                                                }
                                                        } else Modifier,
                                                    )
                                                }

                                                PlayerLikeButton(song = song, liked = liked, playerUi = playerUi, onToast = onToast, compact = false)
                                                SonivaIconBtn(Ic.PLAYLIST_ADD, size = 38.dp, iconSize = 21.dp, contentColor = cs.onSurfaceVariant) {
                                                    Player.addToQueue(song)
                                                    onToast("キューの末尾に追加しました")
                                                }
                                                if (!LocalTrackMeta.isLocal(song.videoId)) {
                                                    SonivaIconBtn(Ic.SHARE, size = 38.dp, iconSize = 19.dp, contentColor = cs.onSurfaceVariant) {
                                                        val url = if (SoundCloud.isTrack(song.videoId)) {
                                                            song.extra.ifBlank { "https://soundcloud.com" }
                                                        } else "https://music.youtube.com/watch?v=${song.videoId}"
                                                        try {
                                                            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(url), null)
                                                        } catch (_: Throwable) { }
                                                        onToast("曲のリンクをコピーしました")
                                                    }
                                                }
                                            }

                                            // Mobile Chip Row: [Output Device] [Source Chip] --- [Rolling BPM Chip]
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                PlayerMetaChip(
                                                    icon = if (playerUi.outputName != null) Ic.HEADPHONES else Ic.SPEAKER,
                                                    iconTint = cs.primary,
                                                    label = (playerUi.outputName ?: "システム出力").take(20),
                                                    onClick = { showOutputModal = true },
                                                )
                                                if (ServicePolicy.shouldShowSourceChip()) {
                                                    val srcIc = when {
                                                        LocalTrackMeta.isLocal(song.videoId) -> Ic.FOLDER
                                                        SoundCloud.isTrack(song.videoId) -> Ic.CLOUD
                                                        else -> Ic.CIRCLE_PLAY
                                                    }
                                                    PlayerMetaChip(
                                                        icon = srcIc,
                                                        iconTint = cs.onSurfaceVariant,
                                                        label = TrackSource.playerChipLabel(song),
                                                        onClick = null,
                                                    )
                                                }
                                                Spacer(Modifier.weight(1f))
                                                playerUi.currentBpm?.let { bpm ->
                                                    RollingBpmPill(
                                                        bpmInt = bpm.bpmAt(playerUi.positionMs).roundToInt(),
                                                        isLocalEstimate = bpm.source.isLocal,
                                                        onClick = { showBpmModal = true },
                                                    )
                                                }
                                            }

                                            // Wavy / Loudness-Waveform Seekbar + Time Labels
                                            Column {
                                                SonivaWavySeekBar(
                                                    positionMs = playerUi.positionMs,
                                                    durationMs = playerUi.durationMs,
                                                    bufferedFraction = playerUi.bufferedFraction,
                                                    isPlaying = playerUi.isPlaying,
                                                    waveform = playerUi.currentWaveform,
                                                    showWaveform = Prefs.seekWaveform,
                                                    waveformPos = Prefs.seekWaveformPos,
                                                    onSeekMs = { Player.seekTo(it) },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Text(fmtTimeMs(playerUi.positionMs), fontSize = 11.5.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                                                    Text(fmtTimeMs(playerUi.durationMs), fontSize = 11.5.sp, fontFamily = SonivaFonts.mono, color = cs.onSurfaceVariant)
                                                }
                                            }

                                            // Full Mobile Landscape Transport Row
                                            PlayerTransportRow(playerUi = playerUi, compact = false)
                                        }
                                    }
                                    1 -> PlayerQueueStage(playerUi = playerUi)
                                    2 -> SyncedLyricsStage(
                                        playerUi = playerUi,
                                        onImportLrc = ::importLrcForCurrent,
                                    )
                                    3 -> PlayerRelatedStage(
                                        song = song,
                                        relatedBrowseId = playerUi.currentRelatedId,
                                        currentVideoId = song.videoId,
                                        onBrowse = onBrowseAndCollapse,
                                        onToast = onToast,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        // Mobile Bottom Tab Strip: [次に再生 | 歌詞 | 関連] (tapping active closes stage)
                        PlayerBottomTabStrip(
                            activeStage = stageTab,
                            onToggleStage = { target -> stageTab = if (stageTab == target) 0 else target },
                        )
                    }
                }
            }

            // Modals inside Full Player
            if (showBpmModal && playerUi.currentBpm != null) {
                val b = playerUi.currentBpm!!
                val liveBpm = b.bpmAt(playerUi.positionMs).roundToInt()
                val camelot = CamelotKey.toCamelot(b.key)
                SonivaModalDialog(onDismiss = { showBpmModal = false }, width = 390.dp) {
                    Text("テンポ・キー情報", style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "$liveBpm",
                            fontSize = 52.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = SonivaFonts.mono,
                            color = cs.primary,
                        )
                        Text("BPM", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    b.rangeSummary()?.let { rng ->
                        Spacer(Modifier.height(6.dp))
                        Box(
                            modifier = Modifier.clip(CircleShape).background(cs.secondaryContainer).padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text("BPM変化: $rng", style = MaterialTheme.typography.labelMedium, color = cs.onSecondaryContainer)
                        }
                    }
                    if (b.key.isNotBlank() || camelot.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (camelot.isNotBlank()) {
                                Box(
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(cs.primaryContainer).padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Text(camelot, style = MaterialTheme.typography.labelLarge.copy(fontFamily = SonivaFonts.mono), color = cs.onPrimaryContainer)
                                }
                            }
                            if (b.key.isNotBlank()) {
                                Text("調 (Key): ${b.key}", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("取得元: ${b.source.label}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    if (b.source.isLocal) {
                        Spacer(Modifier.height(4.dp))
                        Text(BpmSource.LOCAL_CAUTION_NOTE, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFC145))
                    }
                    if (b.source.license.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(b.source.license, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant.copy(alpha = 0.7f))
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SonivaPillButton("閉じる", primary = false, tonal = true) { showBpmModal = false }
                    }
                }
            }

            if (showOutputModal) {
                val outputs = remember { DesktopAudioOutputs.listOutputNames() }
                SonivaModalDialog(onDismiss = { showOutputModal = false }, width = 420.dp) {
                    Text("音量と出力デバイス", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SonivaIcon(Ic.SPEAKER, modifier = Modifier.size(20.dp), tint = cs.primary)
                        Slider(
                            value = playerUi.masterVolume,
                            onValueChange = { v -> Player.setMasterVolume(v); playerUi.masterVolume = v },
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(thumbColor = cs.primary, activeTrackColor = cs.primary),
                        )
                        Text("${(playerUi.masterVolume * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = cs.onSurface, modifier = Modifier.width(40.dp))
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("再生デバイス", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val allDevs = listOf<String?>(null) + outputs
                        allDevs.take(7).forEach { dev ->
                            val sel = playerUi.outputName == dev
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (sel) cs.primaryContainer else cs.surfaceContainer)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable {
                                        Player.setPreferredOutputName(dev)
                                        playerUi.syncFromPlayer()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(dev ?: "システム既定", style = MaterialTheme.typography.bodyMedium, color = if (sel) cs.onPrimaryContainer else cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (sel) SonivaIcon(Ic.CHECK, modifier = Modifier.size(18.dp), tint = cs.onPrimaryContainer)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SonivaPillButton("閉じる", primary = true) { showOutputModal = false }
                    }
                }
            }

            if (showQuickEqModal) {
                var dseeOn by remember { mutableStateOf(Prefs.dseeEnabled) }
                var dseeMode by remember { mutableStateOf(Prefs.dseeMode) }
                var eqOn by remember { mutableStateOf(Prefs.eqEnabled) }
                var eqPreset by remember { mutableStateOf(Prefs.eqPreset) }
                SonivaModalDialog(onDismiss = { showQuickEqModal = false }, width = 460.dp) {
                    Text("サウンドエフェクト", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("DSEE 高音質補完", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                            Text("圧縮音源の高域と空気感をリアルタイム復元", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        M3Switch(checked = dseeOn, onCheckedChange = {
                            dseeOn = it; Prefs.dseeEnabled = it; Player.refreshAudioEffects(); DesktopMaterialThemeState.syncFromPrefs()
                        })
                    }
                    if (dseeOn) {
                        Spacer(Modifier.height(10.dp))
                        M3ConnectedGroup(
                            options = listOf("ナチュラル", "クリア", "ダイナミック"),
                            selectedIndex = dseeMode,
                            onSelect = { m -> dseeMode = m; Prefs.dseeMode = m; Player.refreshAudioEffects() },
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 14.dp), color = cs.outlineVariant.copy(alpha = 0.35f))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("イコライザー", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                            Text(EqPresets.statusSummary(eqOn, eqPreset), style = MaterialTheme.typography.bodySmall, color = cs.primary)
                        }
                        M3Switch(checked = eqOn, onCheckedChange = {
                            eqOn = it; Prefs.eqEnabled = it; Player.refreshAudioEffects(); DesktopMaterialThemeState.syncFromPrefs()
                        })
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EqPresets.ALL.take(4).forEach { p ->
                            val sel = eqPreset == p.id && eqOn
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (sel) cs.primaryContainer else cs.surfaceContainer)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable {
                                        eqPreset = p.id; eqOn = true
                                        Prefs.eqPreset = p.id; Prefs.eqEnabled = true
                                        Player.refreshAudioEffects(); DesktopMaterialThemeState.syncFromPrefs()
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(p.name, style = MaterialTheme.typography.labelMedium, color = if (sel) cs.onPrimaryContainer else cs.onSurface, maxLines = 1)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SonivaPillButton("詳細イコライザー設定", Ic.EQUALIZER, primary = false, tonal = true) {
                            showQuickEqModal = false
                            onOpenEqualizerSettings()
                        }
                        SonivaPillButton("完了", primary = true) { showQuickEqModal = false }
                    }
                }
            }

            if (showLyricsOptsModal) {
                var centerAlign by remember { mutableStateOf(Prefs.lyricsCenterAlign) }
                var fontSizeIdx by remember { mutableStateOf(Prefs.lyricsFontSize) }
                SonivaModalDialog(onDismiss = { showLyricsOptsModal = false }, width = 420.dp) {
                    Text("歌詞の表示設定", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("歌詞を中央揃えにする", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                        M3Switch(checked = centerAlign, onCheckedChange = {
                            centerAlign = it; Prefs.lyricsCenterAlign = it; DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                        })
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("文字サイズ", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    M3ConnectedGroup(
                        options = listOf("小", "標準", "大", "特大"),
                        selectedIndex = fontSizeIdx,
                        onSelect = { idx ->
                            fontSizeIdx = idx; Prefs.lyricsFontSize = idx; DesktopBootstrap.flushPrefs(); DesktopMaterialThemeState.syncFromPrefs()
                        },
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SonivaPillButton("ローカル .lrc を読込", Ic.LYRICS, primary = false, tonal = true) {
                            showLyricsOptsModal = false
                            importLrcForCurrent()
                        }
                        SonivaPillButton("閉じる", primary = true) { showLyricsOptsModal = false }
                    }
                }
            }

            if (showMoreModal) {
                val firstArtist = song.artists.firstOrNull()
                val album = song.album
                SonivaModalDialog(onDismiss = { showMoreModal = false }, width = 380.dp) {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artistText, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (firstArtist != null && !firstArtist.id.isNullOrBlank()) {
                            PlayerMenuActionRow(Ic.ARTIST, "アーティスト「${firstArtist.name}」を表示") {
                                showMoreModal = false
                                onBrowseAndCollapse(BrowseRoute(firstArtist.id!!, null, firstArtist.name, null))
                            }
                        }
                        if (album != null && !album.id.isNullOrBlank()) {
                            PlayerMenuActionRow(Ic.ALBUM, "アルバム「${album.name}」を表示") {
                                showMoreModal = false
                                onBrowseAndCollapse(BrowseRoute(album.id!!, null, album.name, null))
                            }
                        }
                        PlayerMenuActionRow(Ic.LYRICS, "ローカル歌詞 (.lrc) を読み込む") {
                            showMoreModal = false
                            importLrcForCurrent()
                        }
                        if (LocalLyricsStore.has(song.videoId)) {
                            PlayerMenuActionRow(Ic.DELETE, "ローカル歌詞を解除して自動取得に戻す") {
                                LocalLyricsStore.delete(song.videoId)
                                LyricsProvider.invalidate(song.videoId)
                                Player.reloadCurrentLyrics()
                                playerUi.syncFromPlayer()
                                showMoreModal = false
                                onToast("ローカル歌詞を削除しました")
                            }
                        }
                        PlayerMenuActionRow(Ic.REFRESH, "歌詞を再取得") {
                            LyricsProvider.invalidate(song.videoId)
                            Player.reloadCurrentLyrics()
                            showMoreModal = false
                            onToast("歌詞を再取得しています…")
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SonivaPillButton("閉じる", primary = false, tonal = true) { showMoreModal = false }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerMenuActionRow(icon: String, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cs.surfaceContainer)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(19.dp), tint = cs.primary)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayerLikeButton(
    song: Song,
    liked: Boolean,
    playerUi: SonivaPlayerUiState,
    onToast: (String) -> Unit,
    compact: Boolean,
) {
    if (LocalTrackMeta.isLocal(song.videoId)) return
    val cs = MaterialTheme.colorScheme
    SonivaIconBtn(
        iconPath = if (liked) Ic.FAV else Ic.FAV_O,
        size = if (compact) 34.dp else 38.dp,
        iconSize = if (compact) 19.dp else 22.dp,
        contentColor = if (liked) cs.primary else cs.onSurfaceVariant,
    ) {
        SonivaRuntime.bg({
            if (SoundCloud.isTrack(song.videoId)) SoundCloud.like(SoundCloud.trackId(song.videoId), !liked)
            else YTM.like(song.videoId, !liked)
        }) { r ->
            if (r.isSuccess) {
                if (!liked) Player.likedIds.add(song.videoId) else Player.likedIds.remove(song.videoId)
                playerUi.syncFromPlayer()
                onToast(if (!liked) "高く評価しました" else "評価を解除しました")
            } else {
                onToast("ログインが必要です")
            }
        }
    }
}

@Composable
private fun PlayerMetaChip(
    icon: String,
    iconTint: Color,
    label: String,
    onClick: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(cs.onSurface.copy(alpha = 0.11f))
            .then(if (onClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SonivaIcon(icon, modifier = Modifier.size(14.dp), tint = iconTint)
        Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = cs.onSurface)
    }
}

/** Mobile Material Landscape Transport Row: Shuffle (edge) | Prev (tonal circle) | Play (filled circle) | Next (tonal circle) | Repeat (edge). */
@Composable
private fun PlayerTransportRow(playerUi: SonivaPlayerUiState, compact: Boolean) {
    val cs = MaterialTheme.colorScheme
    val playSize = if (compact) 46.dp else 62.dp
    val skipSize = if (compact) 36.dp else 46.dp
    val edgeSize = if (compact) 32.dp else 38.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SonivaIconBtn(
            iconPath = Ic.SHUFFLE,
            size = edgeSize,
            iconSize = if (compact) 17.dp else 20.dp,
            containerColor = if (playerUi.shuffle) cs.primary.copy(alpha = 0.18f) else Color.Transparent,
            contentColor = if (playerUi.shuffle) cs.primary else cs.onSurfaceVariant,
        ) { Player.toggleShuffle() }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
        ) {
            SonivaIconBtn(
                iconPath = Ic.PREV,
                size = skipSize,
                iconSize = if (compact) 19.dp else 24.dp,
                containerColor = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
            ) { Player.previous() }

            SonivaIconBtn(
                iconPath = if (playerUi.isPlaying) Ic.PAUSE else Ic.PLAY,
                size = playSize,
                iconSize = if (compact) 23.dp else 31.dp,
                containerColor = cs.primary,
                contentColor = cs.onPrimary,
            ) { Player.toggle() }

            SonivaIconBtn(
                iconPath = Ic.NEXT,
                size = skipSize,
                iconSize = if (compact) 19.dp else 24.dp,
                containerColor = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
            ) { Player.next() }
        }

        SonivaIconBtn(
            iconPath = if (playerUi.repeat == Repeat.ONE) Ic.REPEAT_ONE else Ic.REPEAT,
            size = edgeSize,
            iconSize = if (compact) 17.dp else 20.dp,
            containerColor = if (playerUi.repeat != Repeat.OFF) cs.primary.copy(alpha = 0.18f) else Color.Transparent,
            contentColor = if (playerUi.repeat != Repeat.OFF) cs.primary else cs.onSurfaceVariant,
        ) { Player.cycleRepeat() }
    }
}

/** Mobile Player Bottom Tab Strip: [次に再生 | 歌詞 | 関連] with stretchy primaryContainer sliding pill. */
@Composable
private fun PlayerBottomTabStrip(
    activeStage: Int,
    onToggleStage: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val items = remember {
        listOf(
            Triple(1, "次に再生", Ic.QUEUE),
            Triple(2, "歌詞", Ic.LYRICS),
            Triple(3, "関連", Ic.EXPLORE),
        )
    }
    val slotW = 114.dp
    val pad = 4.dp
    val selIdx = items.indexOfFirst { it.first == activeStage }
    val targetX = if (selIdx >= 0) pad + slotW * selIdx else pad
    val animX by animateDpAsState(targetX, M3.spatialFast(), label = "plTabX")
    val indAlpha by animateFloatAsState(if (selIdx >= 0) 1f else 0f, M3.effectsDefault(), label = "plTabA")

    Box(
        modifier = Modifier
            .width(slotW * items.size + pad * 2)
            .height(44.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = if (activeStage != 0) 0.10f else 0.14f)),
    ) {
        if (indAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .offset(x = animX)
                    .align(Alignment.CenterStart)
                    .width(slotW)
                    .height(36.dp)
                    .graphicsLayer { alpha = indAlpha }
                    .clip(CircleShape)
                    .background(cs.primaryContainer),
            )
        }
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = pad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { idx, (id, label, icon) ->
                val selected = selIdx == idx
                val fg by animateColorAsState(
                    targetValue = if (selected) cs.onPrimaryContainer else Color.White.copy(alpha = 0.88f),
                    animationSpec = tween(150),
                    label = "plTabFg",
                )
                Row(
                    modifier = Modifier
                        .width(slotW)
                        .height(36.dp)
                        .clip(CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onToggleStage(id) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SonivaIcon(icon, modifier = Modifier.size(17.dp), tint = fg)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = fg,
                    )
                }
            }
        }
    }
}

/** Inline Queue Stage (次に再生) matching Mobile PlayerView Queue rows. */
@Composable
private fun PlayerQueueStage(playerUi: SonivaPlayerUiState) {
    val cs = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    LaunchedEffect(playerUi.queueIndex) {
        if (playerUi.queueIndex in playerUi.queue.indices) {
            listState.scrollToItem((playerUi.queueIndex - 1).coerceAtLeast(0))
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(playerUi.queue) { idx, sg ->
            val isCur = idx == playerUi.queueIndex
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(M3.L))
                    .background(
                        when {
                            isCur -> Color.White.copy(alpha = 0.14f)
                            hovered -> Color.White.copy(alpha = 0.07f)
                            else -> Color.Transparent
                        },
                    )
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null) { Player.playAt(idx) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SonivaArtwork(url = sg.thumb, modifier = Modifier.size(48.dp), cornerRadius = 8.dp, fetchSizePx = 120)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = sg.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium),
                        color = if (isCur) cs.primary else cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = sg.artistText,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hovered && !isCur) {
                    SonivaIconBtn(Ic.CLOSE, size = 28.dp, iconSize = 15.dp) {
                        Player.removeAt(idx)
                        playerUi.syncFromPlayer()
                    }
                } else if (sg.durationSec > 0) {
                    Text(fmtTimeMs(sg.durationSec * 1000L), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * Inline Synced Lyrics Stage matching Mobile LyricsStyleMath:
 *  - Active line kept centered at 50% of the stage height
 *  - Active scale 1.0 white; past 0.26 alpha / future 0.44 alpha at scale 0.85
 *  - Respects Prefs.lyricsCenterAlign, Prefs.lyricsFontSize (0.84 / 1.0 / 1.16 / 1.32x), and Subeana GenZenGothicKai!
 */
@Composable
fun SyncedLyricsStage(
    playerUi: SonivaPlayerUiState,
    onImportLrc: () -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val lyr = playerUi.currentLyrics
    val resolved = playerUi.lyricsResolved

    if (!resolved && lyr == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("歌詞を検索中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
        }
        return
    }
    if (lyr == null || (lyr.lines.isEmpty() && lyr.plainText.isBlank())) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("この曲の歌詞は見つかりませんでした", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                SonivaPillButton("ローカル .lrc を読み込む", Ic.LYRICS, primary = false, tonal = true, onClick = onImportLrc)
            }
        }
        return
    }

    val activeIdx = remember(lyr, playerUi.positionMs) {
        if (!lyr.isSynced) -1
        else lyr.lines.indexOfLast { playerUi.positionMs + 90L >= it.startMs }
    }
    val listState = rememberLazyListState()
    val fontFam = if (lyr.subeanaStyle) SonivaFonts.genZen else SonivaFonts.sans
    val scaleFactor = when (Prefs.lyricsFontSize) {
        0 -> 0.84f
        2 -> 1.16f
        3 -> 1.32f
        else -> 1.00f
    }
    val centerAlign = Prefs.lyricsCenterAlign
    val textAlign = if (centerAlign) TextAlign.Center else TextAlign.Start
    val baseSp = (21.5f * scaleFactor).sp

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHalfPx = constraints.maxHeight / 2
        LaunchedEffect(activeIdx, lyr) {
            if (lyr.isSynced && activeIdx >= 0) {
                val targetItem = activeIdx + 1 // +1 for source header pill
                try {
                    listState.animateScrollToItem(targetItem, scrollOffset = -(viewportHalfPx - 44).coerceAtLeast(0))
                } catch (_: Throwable) { }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 28.dp, bottom = 140.dp, start = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = if (centerAlign) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            item {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.11f))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SonivaIcon(Ic.LYRICS, modifier = Modifier.size(14.dp), tint = cs.primary)
                    Text(lyr.formatLabel, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                }
            }

            if (lyr.isSynced) {
                itemsIndexed(lyr.lines) { idx, line ->
                    val isActive = idx == activeIdx
                    val dist = abs(idx - activeIdx)
                    val isPast = activeIdx >= 0 && idx < activeIdx
                    val targetAlpha = when {
                        isActive -> 1f
                        isPast -> if (dist == 1) 0.30f else 0.22f
                        else -> if (dist == 1) 0.48f else 0.34f
                    }
                    val alpha by animateFloatAsState(targetAlpha, tween(240), label = "lyrA")
                    val scale by animateFloatAsState(
                        targetValue = if (isActive) 1f else 0.85f,
                        animationSpec = M3.liquid(),
                        label = "lyrS",
                    )
                    Text(
                        text = line.text.ifBlank { "♪" },
                        fontFamily = fontFam,
                        fontSize = baseSp,
                        lineHeight = baseSp * 1.38f,
                        fontWeight = FontWeight.Bold,
                        textAlign = textAlign,
                        color = Color.White.copy(alpha = alpha),
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (centerAlign) 0.5f else 0f, 0.5f)
                            }
                            .clip(RoundedCornerShape(12.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { Player.seekTo(line.startMs) }
                            .padding(vertical = 4.dp, horizontal = 6.dp),
                    )
                }
            } else {
                items(lyr.plainText.lines()) { ln ->
                    Text(
                        text = ln.ifEmpty { " " },
                        fontFamily = fontFam,
                        fontSize = (16.5f * scaleFactor).sp,
                        lineHeight = (25f * scaleFactor).sp,
                        textAlign = textAlign,
                        color = Color.White.copy(alpha = 0.88f),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (lyr.footer.isNotBlank()) {
                item {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = Color.White.copy(alpha = 0.14f))
                    Spacer(Modifier.height(6.dp))
                    Text(lyr.footer, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant.copy(alpha = 0.7f))
                }
            }
        }
    }
}

/** Inline Related Tracks Stage (関連) inside Full Player. */
@Composable
private fun PlayerRelatedStage(
    song: Song,
    relatedBrowseId: String?,
    currentVideoId: String,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var loading by remember(song.videoId, relatedBrowseId) { mutableStateOf(true) }
    var shelves by remember(song.videoId, relatedBrowseId) { mutableStateOf<List<Shelf>>(emptyList()) }

    LaunchedEffect(song.videoId, relatedBrowseId) {
        loading = true
        SonivaRuntime.bg({
            when {
                LocalTrackMeta.isLocal(song.videoId) -> emptyList()
                SoundCloud.isTrack(song.videoId) -> {
                    val rel = SoundCloud.related(SoundCloud.trackId(song.videoId))
                    if (rel.isNotEmpty()) listOf(Shelf("関連トラック", rel, listStyle = true)) else emptyList()
                }
                !relatedBrowseId.isNullOrBlank() -> YTM.related(relatedBrowseId)
                else -> {
                    val wq = YTM.next(song.videoId)
                    val rid = wq.relatedId
                    if (!rid.isNullOrBlank()) YTM.related(rid)
                    else {
                        val songs = wq.songs.filter { it.videoId != song.videoId }
                        if (songs.isNotEmpty()) listOf(Shelf("おすすめの曲", songs, listStyle = true)) else emptyList()
                    }
                }
            }
        }) { r ->
            shelves = r.getOrNull().orEmpty().filter { it.items.isNotEmpty() }
            loading = false
        }
    }

    if (loading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("関連コンテンツを読み込み中…", color = cs.onSurfaceVariant)
        }
        return
    }
    if (shelves.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("関連コンテンツはありません", color = cs.onSurfaceVariant)
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(shelves) { sh ->
            val songs = sh.items.filterIsInstance<Song>()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(sh.title.ifBlank { "関連" }, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.padding(horizontal = 8.dp))
                if (songs.isNotEmpty()) {
                    songs.take(12).forEachIndexed { idx, sg ->
                        DesktopTrackRow(
                            song = sg,
                            index = -1,
                            currentVideoId = currentVideoId,
                            onPlay = { Player.playQueue(songs, idx, sh.title) },
                            onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                        )
                    }
                } else {
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(sh.items) { it -> DesktopMediaCard(it, emptyList(), onBrowse) }
                    }
                }
            }
        }
    }
}

/** Real-time 60fps GPU Audio Spectrum backdrop powered by :core [SpectrumTap] & [SpectrumMath]. */
@Composable
fun PlayerBackdropSpectrum(
    accentColor: Color,
    isPlaying: Boolean,
    syntheticPreview: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    var frameTick by remember { mutableStateOf(0L) }
    val pcmBuf = remember { FloatArray(SpectrumMath.FFT_SIZE) }
    val reBuf = remember { FloatArray(SpectrumMath.FFT_SIZE) }
    val imBuf = remember { FloatArray(SpectrumMath.FFT_SIZE) }
    val logBands = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val targetBands = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val liveBands = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val trail1 = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val trail2 = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val trail3 = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val scratch = remember { FloatArray(SpectrumMath.MAX_BANDS) }
    val agcRef = remember { floatArrayOf(0.08f) }

    DisposableEffect(syntheticPreview) {
        if (!syntheticPreview) SpectrumTap.activeReaders++
        onDispose {
            if (!syntheticPreview) SpectrumTap.activeReaders = (SpectrumTap.activeReaders - 1).coerceAtLeast(0)
        }
    }

    LaunchedEffect(isPlaying, syntheticPreview) {
        var lastNs = System.nanoTime()
        while (true) {
            withFrameNanos { nowNs ->
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.08f)
                lastNs = nowNs
                val n = Prefs.spectrumDensity.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS)
                if (syntheticPreview) {
                    SpectrumMath.syntheticLogBands(nowNs / 1_000_000_000f, 0.82f, logBands, n)
                } else {
                    val sr = if (isPlaying) SpectrumTap.readSpeakerWindow(pcmBuf, SpectrumMath.FFT_SIZE) else 0
                    if (sr > 0) SpectrumMath.fftLogBands(pcmBuf, sr, reBuf, imBuf, logBands, n, agcRef)
                    else logBands.fill(0f, 0, n)
                }
                SpectrumMath.arrangeLayout(logBands, Prefs.spectrumLayout, targetBands, n)
                SpectrumMath.smoothStep(liveBands, targetBands, dt, Prefs.spectrumSmoothPct, n, scratch)
                if (Prefs.spectrumMotionBlur) {
                    SpectrumMath.stepMotionTrails(liveBands, trail1, trail2, trail3, dt, n)
                }
                frameTick = nowNs
            }
        }
    }

    Canvas(modifier = modifier) {
        val _t = frameTick
        val n = Prefs.spectrumDensity.coerceIn(SpectrumParams.MIN_BARS, SpectrumParams.MAX_BARS)
        if (n <= 0 || size.width <= 1f || size.height <= 1f) return@Canvas
        val pitch = size.width / n
        val bw = (pitch * SpectrumParams.barWidthRatio(Prefs.spectrumGap)).coerceAtLeast(1.5f)
        val maxH = size.height * SpectrumParams.heightScale(Prefs.spectrumHeight)
        val baseAlpha = SpectrumParams.opacityScale(Prefs.spectrumOpacity)
        val motionBlur = Prefs.spectrumMotionBlur

        for (i in 0 until n) {
            val x = i * pitch + (pitch - bw) * 0.5f
            if (motionBlur) {
                val h3 = (trail3[i] * maxH).coerceAtLeast(0f)
                if (h3 > 2f) drawRoundRect(accentColor.copy(alpha = baseAlpha * 0.18f), Offset(x, size.height - h3), Size(bw, h3), CornerRadius(bw * 0.5f))
                val h2 = (trail2[i] * maxH).coerceAtLeast(0f)
                if (h2 > 2f) drawRoundRect(accentColor.copy(alpha = baseAlpha * 0.30f), Offset(x, size.height - h2), Size(bw, h2), CornerRadius(bw * 0.5f))
                val h1 = (trail1[i] * maxH).coerceAtLeast(0f)
                if (h1 > 2f) drawRoundRect(accentColor.copy(alpha = baseAlpha * 0.45f), Offset(x, size.height - h1), Size(bw, h1), CornerRadius(bw * 0.5f))
            }
            val h = (liveBands[i] * maxH).coerceAtLeast(2f)
            drawRoundRect(
                color = accentColor.copy(alpha = baseAlpha),
                topLeft = Offset(x, size.height - h),
                size = Size(bw, h),
                cornerRadius = CornerRadius(bw * 0.5f, bw * 0.5f),
            )
        }
    }
}
