package app.soniva.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopLocalLibrary
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.BrowsePage
import app.soniva.model.Category
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.Playlist
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.History
import app.soniva.player.LocalTrackMeta
import app.soniva.player.Player
import app.soniva.ui.ColorMath
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.HomeLayoutStore
import app.soniva.ui.Ic
import app.soniva.ui.SeasonStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Calendar
import javax.swing.JFileChooser
import kotlin.math.abs

private val FLOATING_BOTTOM_CLEARANCE = 104.dp
private val TOP_CHROME_CLEARANCE = (SONIVA_TITLEBAR_HEIGHT_DP + 12).dp

/** Modern Material 3 card with hover scale spring + floating Play button reveal. */
@Composable
fun DesktopMediaCard(
    item: Item,
    contextSongs: List<Song>,
    onBrowse: (BrowseRoute) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = if (hovered) 1.022f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "cardScale",
    )
    val cardBg by animateColorAsState(
        targetValue = if (hovered) cs.surfaceContainerHigh else cs.surfaceContainerLow,
        animationSpec = tween(180),
        label = "cardBg",
    )
    val playAlpha by animateFloatAsState(if (hovered) 1f else 0f, tween(180), label = "playA")
    val playOffsetY by animateFloatAsState(if (hovered) 0f else 10f, M3.spatialFast(), label = "playY")

    Column(
        modifier = Modifier
            .width(174.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(M3.LI))
            .background(cardBg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null) {
                openItemAction(item, contextSongs, item.title, onBrowse)
            }
            .padding(10.dp),
    ) {
        Box(modifier = Modifier.size(154.dp)) {
            SonivaArtwork(
                url = item.thumb,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = M3.L,
                circle = item is Artist,
                fetchSizePx = 300,
                placeholderIcon = when (item) {
                    is Artist -> Ic.ARTIST
                    is Album -> Ic.ALBUM
                    is Playlist -> Ic.QUEUE
                    else -> Ic.NOTE
                },
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .graphicsLayer { alpha = playAlpha; translationY = playOffsetY }
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(cs.primary),
                contentAlignment = Alignment.Center,
            ) {
                SonivaIcon(Ic.PLAY, modifier = Modifier.size(20.dp), tint = cs.onPrimary)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        val sub = if (item is Song && ServicePolicy.shouldShowSourceChip()) {
            "[${TrackSource.listChipLabel(item)}] ${item.artistText}"
        } else item.subtitle
        Text(
            text = sub.ifBlank { " " },
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Crisp Material 3 track row with hover highlight, active indicator, optional source badge & play-next action. */
@Composable
fun DesktopTrackRow(
    song: Song,
    index: Int,
    currentVideoId: String?,
    onPlay: () -> Unit,
    onQueueNext: () -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val isCurrent = currentVideoId == song.videoId
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val rowBg by animateColorAsState(
        targetValue = when {
            isCurrent -> cs.primaryContainer.copy(alpha = if (hovered) 0.58f else 0.40f)
            hovered -> cs.surfaceContainerHigh
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "rowBg",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(M3.L))
            .background(rowBg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onPlay)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (index >= 0) {
            Box(modifier = Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                if (hovered && !isCurrent) {
                    SonivaIcon(Ic.PLAY, modifier = Modifier.size(16.dp), tint = cs.primary)
                } else {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isCurrent) cs.primary else cs.onSurfaceVariant,
                    )
                }
            }
        }
        SonivaArtwork(
            url = song.thumb,
            modifier = Modifier.size(48.dp),
            cornerRadius = 10.dp,
            fetchSizePx = 128,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium),
                color = if (isCurrent) cs.primary else cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.subtitle.ifBlank { song.artistText },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (ServicePolicy.shouldShowSourceChip()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(cs.surfaceContainerHighest.copy(alpha = 0.78f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(TrackSource.listChipLabel(song), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
        }
        if (hovered) {
            SonivaIconBtn(Ic.PLAY_NEXT, size = 30.dp, iconSize = 16.dp, onClick = onQueueNext)
        }
        if (song.durationSec > 0) {
            Text(
                text = fmtTimeMs(song.durationSec * 1000L),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.width(42.dp),
            )
        }
    }
}

/** Pure-Kotlin multi-column Song Mix layout calculator (`曲のミックスは、場合によっては2列以上並べる`). */
object DesktopSongMixColumnsMath {
    const val TRACKS_PER_COLUMN = 4

    fun columnsForWidthDp(widthDp: Float): Int = when {
        widthDp >= 1320f -> 3
        widthDp >= 820f -> 2
        else -> 1
    }

    fun tracksPerPage(widthDp: Float): Int = columnsForWidthDp(widthDp) * TRACKS_PER_COLUMN
}

/**
 * Home Screen respecting mobile ServicePolicy, Speed Dial settings, multi-column Song Mix,
 * mouse click-drag horizontal & vertical scrolling with inertia, and Supernova Act 3 Big Bang reassembly!
 */
@Composable
fun DesktopHomeScreen(
    playerUi: SonivaPlayerUiState,
    refreshKey: Int,
    reassembleProgress: Float = 1f,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
    val rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val coreScheme = DesktopMaterialThemeState.currentCoreScheme()
    var loading by remember { mutableStateOf(true) }
    var homePage by remember { mutableStateOf<HomePage?>(null) }
    var scShelves by remember { mutableStateOf<List<Shelf>>(emptyList()) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var activeServiceSwitch by remember { mutableStateOf(Prefs.activeService) }
    var reloadNonce by remember { mutableStateOf(0) }

    val effSvc = ServicePolicy.effectiveBrowseService(
        mode = Prefs.serviceMode,
        single = Prefs.singleService,
        active = activeServiceSwitch,
        localPref = Prefs.localMediaEnabled,
    )

    LaunchedEffect(refreshKey, reloadNonce, effSvc, playerUi.ytmLoggedIn, playerUi.scLoggedIn, Prefs.localMediaEnabled) {
        loading = true
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            val wantYtm = effSvc == -1 || effSvc == ServicePolicy.SVC_YTM
            val wantSc = effSvc == -1 || effSvc == ServicePolicy.SVC_SC
            val wantLoc = Prefs.localMediaEnabled && (effSvc == -1 || effSvc == ServicePolicy.SVC_LOCAL)
            val ytm = if (wantYtm) try { YTM.home(null) } catch (_: Throwable) { null } else null
            val sc = if (wantSc) try { SoundCloud.homeShelves(compact = effSvc == -1) } catch (_: Throwable) { emptyList() } else emptyList()
            val loc = if (wantLoc) try { DesktopLocalLibrary.scanAll().take(24) } catch (_: Throwable) { emptyList() } else emptyList()
            Triple(ytm, sc, loc)
        }) { r ->
            val (y, s, l) = r.getOrNull() ?: Triple(null, emptyList(), emptyList())
            homePage = y
            scShelves = s
            localSongs = l
            loading = false
        }
    }

    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..10 -> "おはようございます"
            in 11..17 -> "こんにちは"
            else -> "こんばんは"
        }
    }
    val userName = when {
        Prefs.loggedIn && Prefs.ytName.isNotBlank() -> Prefs.ytName
        Prefs.scLoggedIn && Prefs.scName.isNotBlank() -> Prefs.scName
        else -> "Soniva"
    }

    var speedDialMask by remember { mutableStateOf(Prefs.speedDialMask) }

    fun isNativeSpeedDialShelf(sh: Shelf): Boolean {
        val t = sh.title.lowercase()
        return t.contains("スピードダイヤル") || t.contains("クイック") || t.contains("quick picks") || t.contains("speed dial")
    }

    fun matchesSpeedDialMask(item: Item, mask: Int): Boolean {
        val vid = (item as? Song)?.videoId.orEmpty()
        val bit = when {
            LocalTrackMeta.isLocal(vid) -> 4
            SoundCloud.isTrack(vid) || (item is Playlist && SoundCloud.isPlaylist(item.browseId)) -> 2
            else -> 1
        }
        return (mask and bit) != 0
    }

    // Build and sync Home sections with HomeLayoutStore:
    //  - Speed Dial holds up to 23 items + 1 trailing animated 5-pip DiceTile = 24 cells (exact mobile count!).
    val rawSections = remember(homePage, scShelves, localSongs, speedDialMask, rev) {
        val list = ArrayList<Triple<String, String, Shelf?>>()
        val ytmAll = homePage?.shelves.orEmpty()
        val nativeSd = ytmAll.filter { isNativeSpeedDialShelf(it) }
        val nonSdYtm = ytmAll.filterNot { isNativeSpeedDialShelf(it) }

        val effectiveMask = speedDialMask.let { m -> if (m and 7 == 0) 7 else m }
        val sdPool = ArrayList<Item>(32)
        val seenKeys = HashSet<String>()
        fun tryAdd(it: Item) {
            if (sdPool.size >= 23) return
            if (!matchesSpeedDialMask(it, effectiveMask)) return
            val key = when (it) {
                is Song -> "s:${it.videoId}"
                is Album -> "al:${it.browseId}"
                is Playlist -> "pl:${it.browseId}"
                is Artist -> "ar:${it.browseId}"
                else -> "${it.title}:${it.subtitle}"
            }
            if (seenKeys.add(key)) sdPool.add(it)
        }
        nativeSd.forEach { sh -> sh.items.forEach(::tryAdd) }
        History.list().take(24).forEach(::tryAdd)
        nonSdYtm.filter { it.title.contains("ミックス") || it.title.contains("Mix", ignoreCase = true) }
            .forEach { sh -> sh.items.forEach(::tryAdd) }
        nonSdYtm.forEach { sh -> sh.items.forEach(::tryAdd) }
        scShelves.forEach { sh -> sh.items.forEach(::tryAdd) }
        localSongs.forEach(::tryAdd)

        if (sdPool.isNotEmpty()) {
            list.add(Triple(HomeLayoutStore.ID_SPEED_DIAL, "スピードダイヤル", Shelf("スピードダイヤル", sdPool)))
        }
        nonSdYtm.filter { it.items.isNotEmpty() }.forEach { sh ->
            val title = sh.title.ifBlank { "おすすめ" }
            list.add(Triple(HomeLayoutStore.shelfId("ytm:$title"), "YTM", sh))
        }
        scShelves.filter { it.items.isNotEmpty() }.forEach { sh ->
            val title = sh.title.ifBlank { "SoundCloud" }
            list.add(Triple(HomeLayoutStore.shelfId("sc:$title"), "SC", sh))
        }
        if (localSongs.isNotEmpty()) {
            list.add(Triple(HomeLayoutStore.shelfId("local"), "ローカル", Shelf("ローカル音楽", localSongs)))
        }
        if (list.isNotEmpty()) {
            HomeLayoutStore.syncDiscovered(
                list.map { (id, src, sh) -> HomeLayoutStore.Entry(id = id, title = sh?.title.orEmpty(), source = src) },
            )
        }
        HomeLayoutStore.applyOrder(list.map { it.first to it.third!! }, HomeLayoutStore.list())
    }

    val homeListState = rememberLazyListState()
    val reassembleT = reassembleProgress.coerceIn(0f, 1f)

    /** Wraps each Home section so during Supernova Act 3 (`reassembleT < 1f`) scattered parts physically fly home from the Big Bang center! */
    fun Modifier.homeSectionReassembly(sectionIdx: Int): Modifier {
        if (reassembleT >= 0.999f) return this
        val stagger = (sectionIdx * 0.085f).coerceAtMost(0.42f)
        val localT = ((reassembleT - stagger) / (1f - stagger).coerceAtLeast(0.15f)).coerceIn(0f, 1f)
        val eased = 1f - (1f - localT) * (1f - localT) * (1f - localT)
        val inv = 1f - eased
        val dirX = if (sectionIdx % 2 == 0) -1f else 1f
        val dirY = when (sectionIdx) {
            0 -> 260f
            1 -> 120f
            else -> -180f - sectionIdx * 55f
        }
        return this.graphicsLayer {
            alpha = (localT * 1.35f).coerceIn(0f, 1f)
            translationX = dirX * (220f + sectionIdx * 45f) * inv
            translationY = dirY * inv
            val sc = 0.28f + 0.72f * eased
            scaleX = sc
            scaleY = sc
            rotationZ = dirX * 14f * inv
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val homeAvailWidthDp = (maxWidth - 64.dp).value.coerceAtLeast(320f)
        val mixColsPerPage = DesktopSongMixColumnsMath.columnsForWidthDp(homeAvailWidthDp)
        val mixSongsPerPage = mixColsPerPage * DesktopSongMixColumnsMath.TRACKS_PER_COLUMN

    LazyColumn(
        state = homeListState,
        modifier = Modifier
            .fillMaxSize()
            .mouseDragScroll(homeListState, Orientation.Vertical)
            .lazyListVerticalFadeMask(
                state = homeListState,
                topMaskOffset = SONIVA_TITLEBAR_HEIGHT_DP.dp,
                topFade = 28.dp,
                bottomFade = 52.dp,
                persistentBottomFade = 34.dp,
            ),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = TOP_CHROME_CLEARANCE, bottom = FLOATING_BOTTOM_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().homeSectionReassembly(0),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column {
                    Text(greeting, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(2.dp))
                    Text(userName, style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (Prefs.serviceMode == ServicePolicy.MODE_SWITCH) {
                        val tabs = buildList {
                            add(ServicePolicy.SVC_YTM to "YouTube Music")
                            add(ServicePolicy.SVC_SC to "SoundCloud")
                            if (Prefs.localMediaEnabled) add(ServicePolicy.SVC_LOCAL to "ローカル")
                        }
                        tabs.forEach { (id, lbl) ->
                            FilterPill(lbl, activeServiceSwitch == id) {
                                activeServiceSwitch = id
                                Prefs.activeService = id
                            }
                        }
                    }
                    SonivaIconBtn(Ic.REFRESH, size = 38.dp, iconSize = 19.dp) { reloadNonce++ }
                }
            }
        }

        // Home chips (moods / genres from YTM)
        val chips = homePage?.chips.orEmpty()
        if (chips.isNotEmpty()) {
            item {
                val chipRowState = rememberLazyListState()
                LazyRow(
                    state = chipRowState,
                    modifier = Modifier
                        .homeSectionReassembly(1)
                        .mouseDragScroll(chipRowState, Orientation.Horizontal)
                        .lazyRowHorizontalFadeMask(chipRowState, edgeFade = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(chips) { ch ->
                        FilterPill(ch.title, false) {
                            onBrowse(BrowseRoute(ch.browseId, ch.params, ch.title, null))
                        }
                    }
                }
            }
        }

        if (loading) {
            item { Text("ホームを読み込み中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant) }
        } else if (rawSections.isEmpty()) {
            item {
                Text(
                    "おすすめを読み込めませんでした。検索タブまたはライブラリから再生してください。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = cs.onSurfaceVariant,
                )
            }
        } else {
            itemsIndexed(rawSections, key = { _, pair -> pair.first }) { secIdx, (secId, shelf) ->
                val bgOverride = HomeLayoutStore.bgOverrideFor(secId)
                val effBgMode = HomeCategoryBg.resolveEffective(bgOverride, Prefs.homeCategoryBg)
                val season = SeasonStyle.detectSeason(shelf.title)
                val seasonPal = season?.let { SeasonStyle.palette(it, coreScheme.dark) }
                val fillArgb = HomeCategoryBg.cardFillColor(effBgMode, coreScheme)

                val cardMod = when {
                    seasonPal != null -> Modifier
                        .fillMaxWidth()
                        .homeSectionReassembly(secIdx + 2)
                        .clip(RoundedCornerShape(M3.XL))
                        .background(Brush.linearGradient(listOf(Color(seasonPal.bgStart), Color(seasonPal.bgEnd))))
                        .padding(20.dp)
                    fillArgb != 0 -> Modifier
                        .fillMaxWidth()
                        .homeSectionReassembly(secIdx + 2)
                        .clip(RoundedCornerShape(M3.XL))
                        .background(Color(fillArgb))
                        .padding(20.dp)
                    else -> Modifier.fillMaxWidth().homeSectionReassembly(secIdx + 2)
                }
                val titleCol = if (seasonPal != null) Color(seasonPal.titleColor) else cs.onSurface

                Column(modifier = cardMod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (secId == HomeLayoutStore.ID_SPEED_DIAL) {
                        MobileSpeedDialSection(
                            items = shelf.items,
                            rows = Prefs.speedDialRows.coerceIn(1, 4),
                            mask = speedDialMask,
                            currentVideoId = playerUi.current?.videoId,
                            titleCol = titleCol,
                            onToggleMaskBit = { bit ->
                                val cur = if (speedDialMask and 7 == 0) 7 else speedDialMask
                                val toggled = cur xor bit
                                val next = if (toggled and 7 == 0) cur else toggled
                                speedDialMask = next
                                Prefs.speedDialMask = next
                                DesktopBootstrap.flushPrefs()
                            },
                            onBrowse = onBrowse,
                        )
                    } else {
                        val shelfSongs = shelf.items.filterIsInstance<Song>()
                        val isPagedSongMix = shelf.listStyle && shelf.isSongList && shelfSongs.size > 2
                        val mixPages = remember(shelfSongs, mixSongsPerPage) {
                            if (isPagedSongMix) shelfSongs.chunked(mixSongsPerPage) else emptyList()
                        }
                        val pagerState = rememberPagerState(pageCount = { mixPages.size.coerceAtLeast(1) })
                        val scope = rememberCoroutineScope()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(shelf.title.ifBlank { "おすすめ" }, style = MaterialTheme.typography.titleLarge, color = titleCol)
                                if (seasonPal != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(seasonPal.chipBg))
                                            .padding(horizontal = 9.dp, vertical = 2.dp),
                                    ) {
                                        Text(seasonPal.season.jaLabel, style = MaterialTheme.typography.labelSmall, color = Color(seasonPal.chipFg))
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (isPagedSongMix && mixPages.size > 1) {
                                    SonivaIconBtn(
                                        iconPath = Ic.BACK,
                                        size = 30.dp,
                                        iconSize = 15.dp,
                                        containerColor = cs.surfaceContainerHigh,
                                        contentColor = cs.onSurface.copy(alpha = if (pagerState.currentPage > 0) 0.9f else 0.3f),
                                    ) {
                                        if (pagerState.currentPage > 0) {
                                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1, animationSpec = M3.spatialDefault()) }
                                        }
                                    }
                                    SonivaIconBtn(
                                        iconPath = Ic.CHEVRON_RIGHT,
                                        size = 30.dp,
                                        iconSize = 16.dp,
                                        containerColor = cs.surfaceContainerHigh,
                                        contentColor = cs.onSurface.copy(alpha = if (pagerState.currentPage < mixPages.lastIndex) 0.9f else 0.3f),
                                    ) {
                                        if (pagerState.currentPage < mixPages.lastIndex) {
                                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1, animationSpec = M3.spatialDefault()) }
                                        }
                                    }
                                }
                                shelf.more?.let { ep ->
                                    Text(
                                        text = "すべて表示",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (seasonPal != null) Color(seasonPal.accent) else cs.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { onBrowse(BrowseRoute(ep.browseId, ep.params, shelf.title, shelf.thumb)) }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                        if (isPagedSongMix) {
                            PagedSongMixShelf(
                                pages = mixPages,
                                columnsPerPage = mixColsPerPage,
                                allSongs = shelfSongs,
                                shelfTitle = shelf.title,
                                pagerState = pagerState,
                                currentVideoId = playerUi.current?.videoId,
                                accentColor = if (seasonPal != null) Color(seasonPal.accent) else cs.primary,
                                onToast = onToast,
                            )
                        } else if (shelf.listStyle && shelf.isSongList) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                shelfSongs.forEachIndexed { i, sg ->
                                    DesktopTrackRow(
                                        song = sg,
                                        index = i,
                                        currentVideoId = playerUi.current?.videoId,
                                        onPlay = { Player.playQueue(shelfSongs, i, shelf.title) },
                                        onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                                    )
                                }
                            }
                        } else {
                            val rowState = rememberLazyListState()
                            val rowScope = rememberCoroutineScope()
                            @OptIn(ExperimentalComposeUiApi::class)
                            LazyRow(
                                state = rowState,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .mouseDragScroll(rowState, Orientation.Horizontal)
                                    .lazyRowHorizontalFadeMask(rowState, edgeFade = 24.dp)
                                    .onPointerEvent(PointerEventType.Scroll) { ev ->
                                        val d = ev.changes.firstOrNull()?.scrollDelta ?: Offset.Zero
                                        val delta = if (abs(d.x) > abs(d.y)) d.x else d.y
                                        if (abs(delta) > 0.01f) rowScope.launch { rowState.scrollBy(delta * 68f) }
                                    },
                            ) {
                                items(shelf.items.take(24)) { item ->
                                    DesktopMediaCard(item, shelfSongs, onBrowse)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * Mobile Speed Dial Section (`Screens.kt:398-646`):
 *  - Up to 23 items + 1 trailing animated 5-pip `SpeedDialDiceTile` = 24 cells!
 *  - Multi-select source filter pills (`YT(M)` / `SC` / `ローカル`) when multiple services are enabled.
 *  - Vertical columns of `rows` (`1..4`) square 1:1 tiles scrolling horizontally (with mouse-wheel support).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun MobileSpeedDialSection(
    items: List<Item>,
    rows: Int,
    mask: Int,
    currentVideoId: String?,
    titleCol: Color,
    onToggleMaskBit: (Int) -> Unit,
    onBrowse: (BrowseRoute) -> Unit,
) {
    val capped = remember(items) { items.take(23) }
    val poolSongs = remember(capped) { capped.filterIsInstance<Song>() }
    // Sentinel null at the end represents the 24th trailing 5-pip DiceTile!
    val cells = remember(capped) { capped.map<Item, Item?> { it } + listOf(null) }
    val columns = remember(cells, rows) { cells.chunked(rows.coerceIn(1, 4)) }
    val tileSide = when (rows) {
        1 -> 152.dp
        2 -> 124.dp
        3 -> 108.dp
        else -> 96.dp
    }
    val rowState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val sourceFilterChoices = buildList {
        if (ServicePolicy.ytmEnabled()) add(1 to "YT(M)")
        if (ServicePolicy.scEnabled()) add(2 to "SC")
        if (Prefs.localMediaEnabled) add(4 to "ローカル")
    }
    val effMask = if (mask and 7 == 0) 7 else mask

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("スピードダイヤル", style = MaterialTheme.typography.titleLarge, color = titleCol)
        if (sourceFilterChoices.size >= 2 && Prefs.serviceMode == ServicePolicy.MODE_MIX) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                sourceFilterChoices.forEach { (bit, lbl) ->
                    FilterPill(lbl, (effMask and bit) != 0) { onToggleMaskBit(bit) }
                }
            }
        }
    }

    LazyRow(
        state = rowState,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .mouseDragScroll(rowState, Orientation.Horizontal)
            .lazyRowHorizontalFadeMask(rowState, edgeFade = 24.dp)
            .onPointerEvent(PointerEventType.Scroll) { ev ->
                val d = ev.changes.firstOrNull()?.scrollDelta ?: Offset.Zero
                val delta = if (abs(d.x) > abs(d.y)) d.x else d.y
                if (abs(delta) > 0.01f) scope.launch { rowState.scrollBy(delta * 72f) }
            },
    ) {
        items(columns) { col ->
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                col.forEach { cell ->
                    if (cell != null) {
                        MobileSpeedDialSquareTile(
                            item = cell,
                            side = tileSide,
                            isCurrent = cell is Song && cell.videoId == currentVideoId,
                            onClick = { openItemAction(cell, poolSongs, "スピードダイヤル", onBrowse) },
                        )
                    } else {
                        SpeedDialDiceTile(
                            side = tileSide,
                            onRoll = {
                                if (poolSongs.isNotEmpty()) {
                                    val pick = poolSongs.random()
                                    if (!LocalTrackMeta.isLocal(pick.videoId) && poolSongs.size == 1) {
                                        Player.playRadio(pick, title = "スピードダイヤル")
                                    } else {
                                        Player.playQueue(poolSongs.shuffled(), 0, "スピードダイヤル")
                                    }
                                } else {
                                    capped.randomOrNull()?.let { openItemAction(it, emptyList(), "スピードダイヤル", onBrowse) }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MobileSpeedDialSquareTile(
    item: Item,
    side: Dp,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.94f
            hovered -> 1.03f
            else -> 1f
        },
        animationSpec = M3.spatialFast(),
        label = "sdTileSc",
    )

    Box(
        modifier = Modifier
            .size(side)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(M3.M))
            .background(cs.surfaceContainerHigh)
            .then(if (isCurrent) Modifier.border(2.dp, cs.primary, RoundedCornerShape(M3.M)) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        SonivaArtwork(
            url = item.thumb,
            modifier = Modifier.fillMaxSize(),
            cornerRadius = M3.M,
            fetchSizePx = 280,
            placeholderIcon = when (item) {
                is Artist -> Ic.ARTIST
                is Album -> Ic.ALBUM
                is Playlist -> Ic.QUEUE
                else -> Ic.NOTE
            },
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(side * 0.54f)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f)),
                    ),
                ),
        )
        Text(
            text = item.title,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            color = if (isCurrent) cs.primary else Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 9.dp, vertical = 8.dp),
        )
    }
}

/** Mobile trailing 5-pip animated DiceTile (`Screens.kt:853-918`). */
@Composable
private fun SpeedDialDiceTile(
    side: Dp,
    onRoll: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val core = DesktopMaterialThemeState.currentCoreScheme()
    val tileFill = Color(ColorMath.blend(core.surfaceContainerHighest, core.primaryContainer, 0.50f))
    val pipCol = cs.primary

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var rollCount by remember { mutableStateOf(0) }
    val spinDeg by animateFloatAsState(
        targetValue = rollCount * 360f,
        animationSpec = M3.spatialDefault(),
        label = "diceSpin",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else if (hovered) 1.03f else 1f,
        animationSpec = M3.spatialFast(),
        label = "diceSc",
    )

    Box(
        modifier = Modifier
            .size(side)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                rotationZ = spinDeg % 360f
            }
            .clip(RoundedCornerShape(M3.M))
            .background(tileFill)
            .then(
                if (LocalAppThemeWeights.current.everything > 0.4f) Modifier.border(1.dp, pipCol.copy(alpha = 0.35f), RoundedCornerShape(M3.M))
                else Modifier,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null) {
                rollCount++
                onRoll()
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = minOf(size.width, size.height) * 0.072f
            val coords = listOf(
                0.28f to 0.28f,
                0.72f to 0.28f,
                0.50f to 0.50f,
                0.28f to 0.72f,
                0.72f to 0.72f,
            )
            coords.forEach { (fx, fy) ->
                drawCircle(color = pipCol, radius = r, center = Offset(size.width * fx, size.height * fy))
            }
        }
    }
}

/**
 * Multi-Column Paginated & Mouse-Draggable `"曲のミックス"` / Song Mix Shelf (`Rows.kt:412-565` + PC multi-column):
 *  - Displays 1, 2, or 3 side-by-side columns of 4 tracks per page depending on window width!
 *  - Supports mouse click-drag horizontal swipe + inertia, horizontal wheel scroll, header prev/next buttons, and [ShelfPageDots]!
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun PagedSongMixShelf(
    pages: List<List<Song>>,
    columnsPerPage: Int,
    allSongs: List<Song>,
    shelfTitle: String,
    pagerState: androidx.compose.foundation.pager.PagerState,
    currentVideoId: String?,
    accentColor: Color,
    onToast: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var lastWheelFlipMs by remember { mutableStateOf(0L) }
    val songsPerPage = columnsPerPage.coerceAtLeast(1) * DesktopSongMixColumnsMath.TRACKS_PER_COLUMN

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalPager(
            state = pagerState,
            pageSpacing = 16.dp,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(pagerState, pages.size) {
                    var dragAccum = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dragAccum = 0f },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragAccum += dragAmount
                            scope.launch { pagerState.scrollBy(-dragAmount) }
                        },
                        onDragEnd = {
                            val threshold = (size.width * 0.14f).coerceAtLeast(56f)
                            val target = when {
                                dragAccum < -threshold -> (pagerState.currentPage + 1).coerceAtMost(pages.lastIndex)
                                dragAccum > threshold -> (pagerState.currentPage - 1).coerceAtLeast(0)
                                else -> pagerState.currentPage
                            }
                            scope.launch { pagerState.animateScrollToPage(target, animationSpec = M3.spatialDefault()) }
                        },
                        onDragCancel = {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage, animationSpec = M3.spatialDefault()) }
                        },
                    )
                }
                .onPointerEvent(PointerEventType.Scroll) { ev ->
                    val d = ev.changes.firstOrNull()?.scrollDelta ?: Offset.Zero
                    if (abs(d.x) > 0.15f && abs(d.x) > abs(d.y)) {
                        val now = System.currentTimeMillis()
                        if (now - lastWheelFlipMs > 240L) {
                            lastWheelFlipMs = now
                            val next = (pagerState.currentPage + if (d.x > 0f) 1 else -1).coerceIn(0, pages.lastIndex)
                            if (next != pagerState.currentPage) {
                                scope.launch { pagerState.animateScrollToPage(next, animationSpec = M3.spatialDefault()) }
                            }
                        }
                    }
                },
        ) { pageIdx ->
            val pageSongs = pages.getOrElse(pageIdx) { emptyList() }
            val pageBaseIdx = pageIdx * songsPerPage
            val cols = pageSongs.chunked(DesktopSongMixColumnsMath.TRACKS_PER_COLUMN)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                for (cIdx in 0 until columnsPerPage.coerceAtLeast(1)) {
                    val colSongs = cols.getOrNull(cIdx).orEmpty()
                    val colBaseIdx = pageBaseIdx + cIdx * DesktopSongMixColumnsMath.TRACKS_PER_COLUMN
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        colSongs.forEachIndexed { localIdx, sg ->
                            val absIdx = colBaseIdx + localIdx
                            DesktopTrackRow(
                                song = sg,
                                index = absIdx,
                                currentVideoId = currentVideoId,
                                onPlay = { Player.playQueue(allSongs, absIdx, shelfTitle) },
                                onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                            )
                        }
                    }
                }
            }
        }

        if (pages.size > 1) {
            ShelfPageDots(
                pageCount = pages.size,
                currentPage = pagerState.currentPage,
                accentColor = accentColor,
                onSelectPage = { target ->
                    scope.launch { pagerState.animateScrollToPage(target, animationSpec = M3.spatialDefault()) }
                },
            )
        }
    }
}

@Composable
private fun ShelfPageDots(
    pageCount: Int,
    currentPage: Int,
    accentColor: Color,
    onSelectPage: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until pageCount) {
            val active = i == currentPage
            val w by animateDpAsState(if (active) 18.dp else 6.dp, M3.spatialDefault(), label = "dotW")
            val col by animateColorAsState(
                if (active) accentColor else cs.onSurfaceVariant.copy(alpha = 0.30f),
                tween(180),
                label = "dotCol",
            )
            Box(
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .width(w)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(col)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onSelectPage(i) },
            )
        }
    }
}

@Composable
fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.94f
            selected -> 1.02f
            hovered -> 1.01f
            else -> 1f
        },
        animationSpec = M3.spatialFast(),
        label = "pillSc",
    )
    val bg by animateColorAsState(
        targetValue = when {
            selected && tw.everything > 0.5f -> cs.inverseSurface
            selected -> cs.secondaryContainer
            hovered -> cs.surfaceContainerHighest
            else -> cs.surfaceContainerHigh
        },
        animationSpec = tween(150),
        label = "pillBg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            selected && tw.everything > 0.5f -> cs.inverseOnSurface
            selected && tw.graphite > 0.5f -> cs.primary
            selected -> cs.onSecondaryContainer
            hovered -> cs.onSurface
            else -> cs.onSurfaceVariant
        },
        animationSpec = tween(150),
        label = "pillFg",
    )
    val shape = RoundedCornerShape(if (tw.graphite > 0.5f) 11.dp else 99.dp)
    Box(
        modifier = Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .sonivaFrostedSurface(bg, if (tw.graphite > 0.5f) 11.dp else 99.dp, blurRadius = 12.dp, frostedAlpha = 0.80f)
            .then(
                if (tw.everything > 0.5f) {
                    Modifier.border(width = 1.dp, color = cs.outlineVariant.copy(alpha = 0.6f), shape = shape)
                } else Modifier,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            color = fg,
        )
    }
}

/** Mobile `Reveal.cascade` staggered item entrance (`Kit.kt` / `SearchScreen.kt` port). */
@Composable
private fun SonivaCascadeItem(
    cascadeKey: Any,
    index: Int,
    content: @Composable () -> Unit,
) {
    val progress = remember(cascadeKey) { Animatable(0f) }
    LaunchedEffect(cascadeKey) {
        progress.snapTo(0f)
        val staggerMs = (index.coerceIn(0, 10) * 22L)
        if (staggerMs > 0L) delay(staggerMs)
        progress.animateTo(1f, M3.spatialDefault())
    }
    val p = progress.value.coerceIn(0f, 1f)
    Box(
        modifier = Modifier.graphicsLayer {
            alpha = p
            translationY = (1f - p) * 20f
            val sc = 0.982f + 0.018f * p
            scaleX = sc
            scaleY = sc
        },
    ) {
        content()
    }
}

private object DesktopSearchHistoryStore {
    private const val MAX_ITEMS = 10

    fun load(): List<String> = try {
        val arr = JSONArray(Prefs.searchHistory.ifBlank { "[]" })
        buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty() && s !in this) add(s)
            }
        }
    } catch (_: Throwable) { emptyList() }

    fun push(query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return load()
        val next = (listOf(q) + load().filterNot { it.equals(q, ignoreCase = true) }).take(MAX_ITEMS)
        save(next)
        return next
    }

    fun remove(query: String): List<String> {
        val next = load().filterNot { it == query }
        save(next)
        return next
    }

    fun clear(): List<String> {
        save(emptyList())
        return emptyList()
    }

    private fun save(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        Prefs.searchHistory = arr.toString()
        DesktopBootstrap.flushPrefs()
    }
}

/**
 * Animated Modern Search Screen (`SearchScreen.kt` port: YouTube Music + SoundCloud + Local):
 *  - Focus-reactive morphing search bar + animated clear (`×`) button.
 *  - Live debounced search suggestions (`YTM.suggestions` + local/history matches) dropping smoothly below the bar.
 *  - Empty-query landing page with removable Recent Searches & staggered YTM Mood/Genre grid (`SonivaCascadeItem`).
 *  - Staggered cascade reveal across search result shelves!
 */
@Composable
fun DesktopSearchScreen(
    playerUi: SonivaPlayerUiState,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(0) } // 0 All, 1 YTM, 2 SoundCloud, 3 Local
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Shelf>>(emptyList()) }
    var searchedQuery by remember { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(DesktopSearchHistoryStore.load()) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var suppressSuggestions by remember { mutableStateOf(false) }
    var moodCategories by remember { mutableStateOf<List<Category>>(emptyList()) }

    // Load Moods / Genres landing grid asynchronously once
    LaunchedEffect(Unit) {
        if (!ServicePolicy.ytmEnabled()) return@LaunchedEffect
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            val shelves = try { YTM.moods() } catch (_: Throwable) { emptyList() }
            val cats = shelves.flatMap { it.items.filterIsInstance<Category>() }
            if (cats.isNotEmpty()) cats.take(18)
            else try {
                YTM.home(null).chips.take(14).map { Category(it.title, it.browseId, it.params, 0) }
            } catch (_: Throwable) { emptyList() }
        }) { r ->
            moodCategories = r.getOrNull().orEmpty()
        }
    }

    // Live 220ms debounced autocomplete suggestions while typing
    LaunchedEffect(query, suppressSuggestions) {
        val q = query.trim()
        if (q.isEmpty() || suppressSuggestions) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(220L)
        val histMatches = history.filter { it.contains(q, ignoreCase = true) && !it.equals(q, ignoreCase = true) }.take(3)
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            val remote = if (ServicePolicy.ytmEnabled()) {
                try { YTM.suggestions(q) } catch (_: Throwable) { emptyList() }
            } else emptyList()
            (histMatches + remote).distinct().filterNot { it.equals(q, ignoreCase = true) }.take(7)
        }) { r ->
            if (query.trim() == q && !suppressSuggestions) {
                suggestions = r.getOrNull().orEmpty()
            }
        }
    }

    fun executeSearch(q: String = query.trim()) {
        if (q.isEmpty()) return
        query = q
        suppressSuggestions = true
        suggestions = emptyList()
        history = DesktopSearchHistoryStore.push(q)
        searchedQuery = q
        loading = true
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            val out = ArrayList<Shelf>()
            if ((filter == 0 || filter == 1) && ServicePolicy.ytmEnabled()) {
                try {
                    val res = YTM.search(q, null)
                    if (res.shelves.isNotEmpty()) out.addAll(res.shelves)
                    else if (res.items.isNotEmpty()) out.add(Shelf("YouTube Music", res.items))
                } catch (_: Throwable) { }
            }
            if ((filter == 0 || filter == 2) && ServicePolicy.scEnabled()) {
                try {
                    val sc = SoundCloud.searchTracks(q, 24)
                    if (sc.isNotEmpty()) out.add(Shelf("SoundCloud", sc, listStyle = true))
                } catch (_: Throwable) { }
            }
            if ((filter == 0 || filter == 3) && Prefs.localMediaEnabled) {
                val ql = q.lowercase()
                val loc = DesktopLocalLibrary.scanAll().filter {
                    it.title.lowercase().contains(ql) || it.artistText.lowercase().contains(ql)
                }
                if (loc.isNotEmpty()) out.add(Shelf("ローカル音楽", loc, listStyle = true))
            }
            out
        }) { r ->
            results = r.getOrNull().orEmpty()
            loading = false
        }
    }

    val barShape = RoundedCornerShape(if (tw.graphite > 0.5f) 16.dp else 99.dp)
    val barBg by animateColorAsState(
        targetValue = if (searchFocused) cs.surfaceContainerHighest else cs.surfaceContainerHigh,
        animationSpec = tween(180),
        label = "srchBarBg",
    )
    val barBorderCol by animateColorAsState(
        targetValue = if (searchFocused) cs.primary.copy(alpha = 0.78f) else cs.outlineVariant.copy(alpha = 0.45f),
        animationSpec = tween(180),
        label = "srchBarBd",
    )
    val barScale by animateFloatAsState(
        targetValue = if (searchFocused) 1.005f else 1f,
        animationSpec = M3.spatialFast(),
        label = "srchBarSc",
    )
    val searchIconTint by animateColorAsState(
        targetValue = if (searchFocused || query.isNotEmpty()) cs.primary else cs.onSurfaceVariant,
        animationSpec = tween(160),
        label = "srchIcCol",
    )

    Column(modifier = Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = TOP_CHROME_CLEARANCE, bottom = 18.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .graphicsLayer { scaleX = barScale; scaleY = barScale }
                .clip(barShape)
                .background(barBg)
                .then(
                    if (searchFocused || tw.everything > 0.4f) Modifier.border(if (searchFocused) 1.6.dp else 1.dp, barBorderCol, barShape)
                    else Modifier,
                )
                .padding(start = 18.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SonivaIcon(Ic.SEARCH, modifier = Modifier.size(20.dp), tint = searchIconTint)
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        text = "曲名・アーティスト・アルバムを検索 (Enter)",
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurfaceVariant.copy(alpha = 0.68f),
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        suppressSuggestions = false
                        if (it.isEmpty()) {
                            results = emptyList()
                            searchedQuery = ""
                        }
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { searchFocused = it.isFocused }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                                executeSearch()
                                true
                            } else false
                        },
                )
            }
            AnimatedVisibility(
                visible = query.isNotEmpty(),
                enter = scaleIn(M3.spatialFast(), initialScale = 0.7f) + fadeIn(tween(120)),
                exit = scaleOut(tween(100), targetScale = 0.7f) + fadeOut(tween(100)),
            ) {
                SonivaIconBtn(Ic.CLOSE, size = 32.dp, iconSize = 16.dp) {
                    query = ""
                    suggestions = emptyList()
                    results = emptyList()
                    searchedQuery = ""
                }
            }
            SonivaPillButton("検索", primary = true) { executeSearch() }
        }

        // Smooth inline autocomplete dropdown while typing
        val showSuggestions = suggestions.isNotEmpty() && (searchFocused || results.isEmpty())
        AnimatedVisibility(
            visible = showSuggestions,
            enter = expandVertically(M3.spatialDefault()) + fadeIn(M3.effectsDefault()),
            exit = shrinkVertically(M3.spatialFast()) + fadeOut(tween(110)),
        ) {
            val cardShape = RoundedCornerShape(tw.cardRadiusDp.coerceAtMost(20f).dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(cardShape)
                    .background(cs.surfaceContainer)
                    .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), cardShape) else Modifier)
                    .padding(vertical = 6.dp),
            ) {
                suggestions.forEach { sug ->
                    val inHist = history.any { it.equals(sug, ignoreCase = true) }
                    val rowInteraction = remember { MutableInteractionSource() }
                    val rowHovered by rowInteraction.collectIsHoveredAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (rowHovered) cs.surfaceContainerHigh else Color.Transparent)
                            .hoverable(rowInteraction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = rowInteraction, indication = null) {
                                executeSearch(sug)
                            }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SonivaIcon(
                            pathData = if (inHist) Ic.HISTORY else Ic.SEARCH,
                            modifier = Modifier.size(16.dp),
                            tint = if (rowHovered) cs.primary else cs.onSurfaceVariant,
                        )
                        Text(
                            text = sug,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (rowHovered) FontWeight.SemiBold else FontWeight.Normal),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        val filters = buildList {
            add(0 to "すべて")
            if (ServicePolicy.ytmEnabled()) add(1 to "YouTube Music")
            if (ServicePolicy.scEnabled()) add(2 to "SoundCloud")
            if (Prefs.localMediaEnabled) add(3 to "ローカル")
        }
        if (filters.size > 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                filters.forEach { (id, lbl) ->
                    FilterPill(lbl, filter == id) {
                        filter = id
                        if (searchedQuery.isNotEmpty()) executeSearch(searchedQuery)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        } else {
            Spacer(Modifier.height(8.dp))
        }

        val searchListState = rememberLazyListState()
        LazyColumn(
            state = searchListState,
            modifier = Modifier
                .fillMaxSize()
                .mouseDragScroll(searchListState, Orientation.Vertical)
                .lazyListVerticalFadeMask(
                    state = searchListState,
                    topFade = 24.dp,
                    bottomFade = 52.dp,
                    persistentBottomFade = 34.dp,
                ),
            contentPadding = PaddingValues(bottom = FLOATING_BOTTOM_CLEARANCE),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (loading) {
                item {
                    SonivaCascadeItem(cascadeKey = "loading:$searchedQuery", index = 0) {
                        Text("「$searchedQuery」を検索中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                    }
                }
            } else if (searchedQuery.isEmpty() && results.isEmpty()) {
                // Empty Search Landing: Recent Searches + Staggered Mood & Genre Grid
                if (history.isNotEmpty()) {
                    item {
                        SonivaCascadeItem(cascadeKey = "hist", index = 0) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("最近の検索", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                    Text(
                                        text = "すべて消去",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable { history = DesktopSearchHistoryStore.clear() }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                val histRowState = rememberLazyListState()
                                LazyRow(
                                    state = histRowState,
                                    modifier = Modifier.mouseDragScroll(histRowState, Orientation.Horizontal),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(history, key = { it }) { item ->
                                        val pillShape = RoundedCornerShape(if (tw.graphite > 0.5f) 11.dp else 99.dp)
                                        Row(
                                            modifier = Modifier
                                                .clip(pillShape)
                                                .background(cs.surfaceContainerHigh)
                                                .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), pillShape) else Modifier)
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable { executeSearch(item) }
                                                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            SonivaIcon(Ic.HISTORY, modifier = Modifier.size(14.dp), tint = cs.primary)
                                            Text(item, style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                                            SonivaIconBtn(Ic.CLOSE, size = 20.dp, iconSize = 12.dp) {
                                                history = DesktopSearchHistoryStore.remove(item)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (moodCategories.isNotEmpty()) {
                    item {
                        SonivaCascadeItem(cascadeKey = "moodHdr", index = 1) {
                            Text("ムードとジャンル", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                        }
                    }
                    itemsIndexed(moodCategories.chunked(3)) { rowIdx, rowCats ->
                        SonivaCascadeItem(cascadeKey = "moodRow:$rowIdx", index = rowIdx + 2) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                rowCats.forEach { cat ->
                                    SearchMoodCard(
                                        category = cat,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onBrowse(BrowseRoute(cat.browseId, cat.params, cat.title, null)) },
                                    )
                                }
                                repeat((3 - rowCats.size).coerceAtLeast(0)) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            } else if (results.isEmpty() && searchedQuery.isNotEmpty()) {
                item {
                    SonivaCascadeItem(cascadeKey = "empty:$searchedQuery", index = 0) {
                        Text("一致する結果が見つかりませんでした", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
                    }
                }
            } else {
                itemsIndexed(results) { shIdx, sh ->
                    if (sh.items.isEmpty()) return@itemsIndexed
                    val songs = sh.items.filterIsInstance<Song>()
                    SonivaCascadeItem(cascadeKey = "$searchedQuery:$filter:$shIdx", index = shIdx) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(sh.title.ifBlank { "検索結果" }, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                            if (sh.isSongList) {
                                songs.forEachIndexed { idx, sg ->
                                    DesktopTrackRow(
                                        song = sg,
                                        index = idx,
                                        currentVideoId = playerUi.current?.videoId,
                                        onPlay = { Player.playQueue(songs, idx, "検索: $searchedQuery") },
                                        onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                                    )
                                }
                            } else {
                                val resRowState = rememberLazyListState()
                                LazyRow(
                                    state = resRowState,
                                    modifier = Modifier.mouseDragScroll(resRowState, Orientation.Horizontal),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(sh.items) { it -> DesktopMediaCard(it, songs, onBrowse) }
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
private fun SearchMoodCard(
    category: Category,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.96f
            hovered -> 1.022f
            else -> 1f
        },
        animationSpec = M3.spatialFast(),
        label = "moodSc",
    )
    val stripeColor = if (category.color != 0) Color(category.color or (0xFF shl 24)) else cs.primary
    val shape = RoundedCornerShape(tw.cardRadiusDp.coerceAtMost(18f).dp)
    Row(
        modifier = modifier
            .height(58.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (hovered) cs.surfaceContainerHigh else cs.surfaceContainer)
            .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant.copy(alpha = 0.48f), shape) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(5.dp)
                .height(58.dp)
                .background(stripeColor),
        )
        Text(
            text = category.title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }
}

/** Artist / Album / Playlist Browse Screen with GPU-blurred ambient header backdrop. */
@Composable
fun DesktopBrowseScreen(
    route: BrowseRoute,
    playerUi: SonivaPlayerUiState,
    onBack: () -> Unit,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var page by remember(route) { mutableStateOf<BrowsePage?>(null) }
    var loading by remember(route) { mutableStateOf(true) }
    var blurBg by remember(route) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(route) {
        loading = true
        DesktopArtCache.loadBlurredBackdropAsync(route.thumb) { blurBg = it }
        SonivaRuntime.bg({
            DesktopBootstrap.awaitServicesReady()
            if (SoundCloud.isPlaylist(route.browseId)) SoundCloud.playlist(SoundCloud.playlistId(route.browseId))
            else YTM.browse(route.browseId, route.params)
        }) { r ->
            page = r.getOrNull()
            loading = false
            page?.thumb?.let { t -> DesktopArtCache.loadBlurredBackdropAsync(t) { blurBg = it } }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (DesktopMaterialThemeState.blurEnabled) {
            blurBg?.let { bmp ->
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(290.dp).graphicsLayer { alpha = 0.42f },
                )
                Box(
                    modifier = Modifier.fillMaxWidth().height(290.dp).background(
                        Brush.verticalGradient(listOf(Color.Transparent, cs.surface.copy(alpha = 0.85f), cs.surface)),
                    ),
                )
            }
        }

        val browseListState = rememberLazyListState()
        LazyColumn(
            state = browseListState,
            modifier = Modifier
                .fillMaxSize()
                .mouseDragScroll(browseListState, Orientation.Vertical)
                .lazyListVerticalFadeMask(
                    state = browseListState,
                    topMaskOffset = SONIVA_TITLEBAR_HEIGHT_DP.dp,
                    topFade = 28.dp,
                    bottomFade = 52.dp,
                    persistentBottomFade = 34.dp,
                ),
            contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = TOP_CHROME_CLEARANCE, bottom = FLOATING_BOTTOM_CLEARANCE),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SonivaIconBtn(Ic.BACK, size = 38.dp, iconSize = 20.dp, containerColor = cs.surfaceContainerHigh.copy(alpha = 0.8f), onClick = onBack)
                    Text(route.title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                }
            }
            if (loading) {
                item { Text("読み込み中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant) }
            } else {
                val p = page
                if (p == null) {
                    item { Text("ページを開けませんでした", color = cs.error) }
                } else {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SonivaArtwork(
                                url = p.thumb ?: route.thumb,
                                modifier = Modifier.size(168.dp),
                                cornerRadius = M3.LI,
                                circle = p.isArtist,
                                fetchSizePx = 360,
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(p.title.ifBlank { route.title }, style = MaterialTheme.typography.displaySmall, color = cs.onSurface, maxLines = 2)
                                val sub = listOf(p.subtitle, p.secondSubtitle).filter { it.isNotBlank() }.joinToString(" • ")
                                if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (p.songs.isNotEmpty() || !p.playlistId.isNullOrEmpty()) {
                                        SonivaPillButton("再生", Ic.PLAY, primary = true) {
                                            if (p.songs.isNotEmpty()) Player.playQueue(p.songs, 0, p.title)
                                            else p.playlistId?.let { Player.playPlaylistId(it, title = p.title) }
                                        }
                                        SonivaPillButton("シャッフル", Ic.SHUFFLE, primary = false, tonal = true) {
                                            if (p.songs.isNotEmpty()) Player.playQueue(p.songs.shuffled(), 0, p.title)
                                            else p.shufflePlaylistId?.let { Player.playPlaylistId(it, title = p.title) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (p.songs.isNotEmpty()) {
                        itemsIndexed(p.songs) { idx, sg ->
                            DesktopTrackRow(
                                song = sg,
                                index = idx,
                                currentVideoId = playerUi.current?.videoId,
                                onPlay = { Player.playQueue(p.songs, idx, p.title) },
                                onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                            )
                        }
                    }
                    items(p.shelves.filter { it.items.isNotEmpty() }) { sh ->
                        val songs = sh.items.filterIsInstance<Song>()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(sh.title, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                            val brRowState = rememberLazyListState()
                            LazyRow(
                                state = brRowState,
                                modifier = Modifier.mouseDragScroll(brRowState, Orientation.Horizontal),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(sh.items) { it -> DesktopMediaCard(it, songs, onBrowse) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Library Screen: YouTube Music / SoundCloud / (Local Files & Folders when enabled!) / Listening History. */
@Composable
fun DesktopLibraryScreen(
    playerUi: SonivaPlayerUiState,
    onBrowse: (BrowseRoute) -> Unit,
    onOpenSettings: () -> Unit,
    onToast: (String) -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    val tw = LocalAppThemeWeights.current
    val localEnabled = Prefs.localMediaEnabled
    val libTabs = remember(localEnabled, Prefs.serviceMode, Prefs.singleService, _rev) {
        buildList {
            if (ServicePolicy.ytmEnabled()) add(0 to "YouTube Music")
            if (ServicePolicy.scEnabled()) add(1 to "SoundCloud")
            if (localEnabled) add(2 to "ローカル音楽")
            add(3 to "再生履歴")
        }
    }
    var tab by remember { mutableStateOf(libTabs.firstOrNull()?.first ?: 0) }
    LaunchedEffect(libTabs) {
        if (libTabs.none { it.first == tab }) {
            tab = libTabs.firstOrNull()?.first ?: 0
        }
    }

    var ytmItems by remember { mutableStateOf<List<Item>>(emptyList()) }
    var scLikes by remember { mutableStateOf<List<Song>>(emptyList()) }
    var scPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var localTick by remember { mutableStateOf(0) }

    LaunchedEffect(tab, playerUi.ytmLoggedIn, playerUi.scLoggedIn, localTick, localEnabled) {
        when (tab) {
            0 -> if (Prefs.loggedIn) {
                loading = true
                SonivaRuntime.bg({
                    DesktopBootstrap.awaitServicesReady()
                    YTM.library("FEmusic_liked_playlists").first
                }) {
                    ytmItems = it.getOrNull().orEmpty(); loading = false
                }
            }
            1 -> if (Prefs.scLoggedIn) {
                loading = true
                SonivaRuntime.bg({
                    DesktopBootstrap.awaitServicesReady()
                    val likes = try { SoundCloud.likedTracks() } catch (_: Throwable) { emptyList() }
                    val pls = try { SoundCloud.userPlaylists() } catch (_: Throwable) { emptyList() }
                    likes to pls
                }) {
                    val (l, p) = it.getOrNull() ?: (emptyList<Song>() to emptyList<Playlist>())
                    scLikes = l; scPlaylists = p; loading = false
                }
            }
            2 -> if (localEnabled) { localSongs = DesktopLocalLibrary.scanAll() } else { localSongs = emptyList() }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = TOP_CHROME_CLEARANCE, bottom = 18.dp)) {
        Text("ライブラリ", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
        Spacer(Modifier.height(14.dp))

        // Animated Sliding Pill Sub-Tab Rail (`ライブラリのタブを移動させる時のアニメーションも追加`)
        val selIdx = libTabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)
        var prevSelIdx by remember { mutableStateOf(selIdx) }
        val movingRight = selIdx >= prevSelIdx
        if (selIdx != prevSelIdx) prevSelIdx = selIdx
        val slotW = 138.dp
        val railPad = 4.dp
        val railCorner = if (tw.graphite > 0.5f) 14.dp else 99.dp
        val thumbCorner = if (tw.graphite > 0.5f) 11.dp else 99.dp
        val targetLeft = railPad + slotW * selIdx
        val targetRight = targetLeft + slotW
        val animLeft by animateDpAsState(targetLeft, if (movingRight) M3.liquidSoft() else M3.spatialFast(), label = "libTabL")
        val animRight by animateDpAsState(targetRight, if (movingRight) M3.spatialFast() else M3.liquidSoft(), label = "libTabR")

        Box(
            modifier = Modifier
                .width(slotW * libTabs.size + railPad * 2)
                .height(42.dp)
                .clip(RoundedCornerShape(railCorner))
                .sonivaFrostedSurface(cs.surfaceContainerHigh, railCorner, blurRadius = 14.dp)
                .then(if (tw.everything > 0.4f) Modifier.border(1.dp, cs.outlineVariant, RoundedCornerShape(railCorner)) else Modifier),
        ) {
            val pillW = (animRight - animLeft).coerceAtLeast(28.dp)
            Box(
                modifier = Modifier
                    .offset(x = animLeft)
                    .align(Alignment.CenterStart)
                    .width(pillW)
                    .height(34.dp)
                    .clip(RoundedCornerShape(thumbCorner))
                    .background(
                        when {
                            tw.everything > 0.5f -> cs.inverseSurface
                            tw.graphite > 0.5f -> lerp(cs.surfaceContainerHighest, cs.primary, 0.24f)
                            else -> cs.secondaryContainer
                        },
                    ),
            )
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = railPad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                libTabs.forEachIndexed { idx, (id, lbl) ->
                    val selected = idx == selIdx
                    val fg by animateColorAsState(
                        targetValue = when {
                            selected && tw.everything > 0.5f -> cs.inverseOnSurface
                            selected && tw.graphite > 0.5f -> cs.primary
                            selected -> cs.onSecondaryContainer
                            else -> cs.onSurfaceVariant
                        },
                        animationSpec = tween(140),
                        label = "libTabFg",
                    )
                    Box(
                        modifier = Modifier
                            .width(slotW)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(thumbCorner))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { tab = id },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = lbl,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                            color = fg,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))

        // Directional slide + fade animation when switching Library tabs!
        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                val oldPos = libTabs.indexOfFirst { it.first == initialState }
                val newPos = libTabs.indexOfFirst { it.first == targetState }
                val dir = if (newPos >= oldPos) 1 else -1
                (slideInHorizontally(M3.spatialDefault()) { dir * (it / 16) } + fadeIn(tween(160)))
                    .togetherWith(slideOutHorizontally(M3.spatialFast()) { -dir * (it / 22) } + fadeOut(tween(110)))
            },
            modifier = Modifier.fillMaxSize(),
            label = "libraryTabContent",
        ) { currentTab ->
            val libListState = rememberLazyListState()
            LazyColumn(
                state = libListState,
                modifier = Modifier
                    .fillMaxSize()
                    .mouseDragScroll(libListState, Orientation.Vertical)
                    .lazyListVerticalFadeMask(
                        state = libListState,
                        topFade = 24.dp,
                        bottomFade = 52.dp,
                        persistentBottomFade = 34.dp,
                    ),
                contentPadding = PaddingValues(bottom = FLOATING_BOTTOM_CLEARANCE),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (currentTab) {
                    0 -> {
                        if (!Prefs.loggedIn) {
                            item {
                                SyncPromptCard("YouTube Music 未連携", "設定の「アカウント」から Google ログインまたは Cookie で同期できます。", onOpenSettings)
                            }
                        } else {
                            item {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    SonivaPillButton("高く評価した曲", Ic.FAV, primary = false, tonal = true) {
                                        onBrowse(BrowseRoute("FEmusic_liked_videos", null, "高く評価した曲", null))
                                    }
                                }
                            }
                            if (loading) item { Text("読み込み中…", color = cs.onSurfaceVariant) }
                            else {
                                items(ytmItems.chunked(5)) { row ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        row.forEach { DesktopMediaCard(it, emptyList(), onBrowse) }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        if (!Prefs.scLoggedIn) {
                            item { SyncPromptCard("SoundCloud 未連携", "設定の「アカウント」から SoundCloud OAuth トークンを連携できます。", onOpenSettings) }
                        } else if (loading) {
                            item { Text("読み込み中…", color = cs.onSurfaceVariant) }
                        } else {
                            if (scPlaylists.isNotEmpty()) {
                                item {
                                    val scPlRowState = rememberLazyListState()
                                    LazyRow(
                                        state = scPlRowState,
                                        modifier = Modifier.mouseDragScroll(scPlRowState, Orientation.Horizontal),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        items(scPlaylists) { DesktopMediaCard(it, emptyList(), onBrowse) }
                                    }
                                }
                            }
                            itemsIndexed(scLikes) { idx, sg ->
                                DesktopTrackRow(
                                    sg, idx, playerUi.current?.videoId,
                                    onPlay = { Player.playQueue(scLikes, idx, "SoundCloud いいね") },
                                    onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                                )
                            }
                        }
                    }
                    2 -> if (localEnabled) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                SonivaPillButton("ファイルを開く", Ic.NOTE, primary = true) {
                                    val fd = FileDialog(null as Frame?, "音声ファイルを選択", FileDialog.LOAD).apply { isVisible = true }
                                    if (fd.file != null && fd.directory != null) {
                                        Prefs.localMediaEnabled = true
                                        DesktopMaterialThemeState.syncFromPrefs()
                                        val song = DesktopLocalLibrary.registerFile(File(fd.directory, fd.file))
                                        Player.playQueue(listOf(song), 0, song.title)
                                        localTick++
                                    }
                                }
                                SonivaPillButton("フォルダを追加", Ic.FOLDER, primary = false, tonal = true) {
                                    val fc = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
                                    if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                        fc.selectedFile?.let {
                                            Prefs.localMediaEnabled = true
                                            DesktopMaterialThemeState.syncFromPrefs()
                                            DesktopLocalLibrary.addDirectory(it)
                                            localTick++
                                        }
                                    }
                                }
                            }
                        }
                        itemsIndexed(localSongs) { idx, sg ->
                            DesktopTrackRow(
                                sg, idx, playerUi.current?.videoId,
                                onPlay = { Player.playQueue(localSongs, idx, "ローカル音楽") },
                                onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                            )
                        }
                    }
                    3 -> {
                        val hist = History.list()
                        if (hist.isEmpty()) item { Text("再生履歴がありません", color = cs.onSurfaceVariant) }
                        else itemsIndexed(hist) { idx, sg ->
                            DesktopTrackRow(
                                sg, idx, playerUi.current?.videoId,
                                onPlay = { Player.playQueue(hist, idx, "再生履歴") },
                                onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncPromptCard(title: String, desc: String, onOpen: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(M3.XL))
            .background(cs.surfaceContainer)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text(desc, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        SonivaPillButton("設定を開く", Ic.SETTINGS, primary = true, onClick = onOpen)
    }
}
