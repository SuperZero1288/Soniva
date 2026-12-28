package app.soniva.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.desktop.DesktopLocalLibrary
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.BrowsePage
import app.soniva.model.HomePage
import app.soniva.model.Item
import app.soniva.model.Playlist
import app.soniva.model.Shelf
import app.soniva.model.Song
import app.soniva.model.TrackSource
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.player.History
import app.soniva.player.Player
import app.soniva.ui.HomeCategoryBg
import app.soniva.ui.HomeLayoutStore
import app.soniva.ui.Ic
import app.soniva.ui.SeasonStyle
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Calendar
import javax.swing.JFileChooser

private val FLOATING_BOTTOM_CLEARANCE = 104.dp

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
            .width(166.dp)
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
        Box(modifier = Modifier.size(146.dp)) {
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
            modifier = Modifier.size(46.dp),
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

/**
 * Home Screen respecting mobile ServicePolicy, Speed Dial settings (speedDialRows / speedDialPaged / speedDialSquarePage),
 * HomeLayoutStore ordering & hidden flags, HomeCategoryBg card backgrounds, and SeasonStyle seasonal palettes.
 */
@Composable
fun DesktopHomeScreen(
    playerUi: SonivaPlayerUiState,
    refreshKey: Int,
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

    // Build and sync Home sections with HomeLayoutStore so Appearance > ホームの並び替え・非表示 works live!
    val rawSections = remember(homePage, scShelves, localSongs, rev) {
        val list = ArrayList<Triple<String, String, Shelf?>>()
        val quickSongs = buildList {
            addAll(History.list().take(16))
            homePage?.shelves?.forEach { sh -> addAll(sh.items.filterIsInstance<Song>()) }
            scShelves.forEach { sh -> addAll(sh.items.filterIsInstance<Song>()) }
        }.distinctBy { it.videoId }.take(16)
        if (quickSongs.isNotEmpty()) {
            list.add(Triple(HomeLayoutStore.ID_SPEED_DIAL, "スピードダイヤル", Shelf("スピードダイヤル", quickSongs)))
        }
        homePage?.shelves?.filter { it.items.isNotEmpty() }?.forEach { sh ->
            val title = sh.title.ifBlank { "おすすめ" }
            list.add(Triple(HomeLayoutStore.shelfId("ytm:$title"), "YTM", sh))
        }
        scShelves.filter { it.items.isNotEmpty() }?.forEach { sh ->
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 18.dp, bottom = FLOATING_BOTTOM_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            items(rawSections, key = { it.first }) { (secId, shelf) ->
                val bgOverride = HomeLayoutStore.bgOverrideFor(secId)
                val effBgMode = HomeCategoryBg.resolveEffective(bgOverride, Prefs.homeCategoryBg)
                val season = SeasonStyle.detectSeason(shelf.title)
                val seasonPal = season?.let { SeasonStyle.palette(it, coreScheme.dark) }
                val fillArgb = HomeCategoryBg.cardFillColor(effBgMode, coreScheme)

                val cardMod = when {
                    seasonPal != null -> Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(M3.XL))
                        .background(Brush.linearGradient(listOf(Color(seasonPal.bgStart), Color(seasonPal.bgEnd))))
                        .padding(20.dp)
                    fillArgb != 0 -> Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(M3.XL))
                        .background(Color(fillArgb))
                        .padding(20.dp)
                    else -> Modifier.fillMaxWidth()
                }
                val titleCol = if (seasonPal != null) Color(seasonPal.titleColor) else cs.onSurface

                Column(modifier = cardMod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (secId == HomeLayoutStore.ID_SPEED_DIAL) {
                        val quickSongs = shelf.items.filterIsInstance<Song>()
                        val rows = Prefs.speedDialRows.coerceIn(1, 4)
                        val cols = if (Prefs.speedDialPaged && Prefs.speedDialSquarePage) rows.coerceAtLeast(2) else 4
                        val visibleSongs = quickSongs.take(rows * cols)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("スピードダイヤル", style = MaterialTheme.typography.titleLarge, color = titleCol)
                            SonivaPillButton("おまかせ再生", Ic.SHUFFLE, primary = false, tonal = true) {
                                if (quickSongs.isNotEmpty()) Player.playQueue(quickSongs.shuffled(), 0, "スピードダイヤル")
                            }
                        }
                        visibleSongs.chunked(cols).forEach { rowSongs ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                rowSongs.forEach { sg ->
                                    QuickPlayTile(
                                        song = sg,
                                        isCurrent = playerUi.current?.videoId == sg.videoId,
                                        modifier = Modifier.weight(1f),
                                        onClick = { Player.playQueue(quickSongs, quickSongs.indexOf(sg), "スピードダイヤル") },
                                    )
                                }
                                repeat(cols - rowSongs.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    } else {
                        val shelfSongs = shelf.items.filterIsInstance<Song>()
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
                        if (shelf.listStyle && shelf.isSongList) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                shelfSongs.take(6).forEachIndexed { i, sg ->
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
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(shelf.items.take(20)) { item ->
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

@Composable
private fun QuickPlayTile(song: Song, isCurrent: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        targetValue = when {
            isCurrent -> cs.primaryContainer.copy(alpha = 0.60f)
            hovered -> cs.surfaceContainerHighest
            else -> cs.surfaceContainer
        },
        animationSpec = tween(150),
        label = "qpBg",
    )
    Row(
        modifier = modifier
            .height(60.dp)
            .clip(RoundedCornerShape(M3.L))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SonivaArtwork(url = song.thumb, modifier = Modifier.size(60.dp), cornerRadius = M3.M, fetchSizePx = 140)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (isCurrent) cs.primary else cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artistText,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) cs.secondaryContainer else cs.surfaceContainerHigh, tween(150), label = "pillBg")
    val fg by animateColorAsState(if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant, tween(150), label = "pillFg")
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

/** Modern Search Screen (YouTube Music + SoundCloud + Local). */
@Composable
fun DesktopSearchScreen(
    playerUi: SonivaPlayerUiState,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(0) } // 0 All, 1 YTM, 2 SoundCloud, 3 Local
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Shelf>>(emptyList()) }
    var searchedQuery by remember { mutableStateOf("") }

    fun executeSearch(q: String = query.trim()) {
        if (q.isEmpty()) return
        searchedQuery = q
        loading = true
        SonivaRuntime.bg({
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

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 18.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(cs.surfaceContainerHigh)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.40f), RoundedCornerShape(99.dp))
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SonivaIcon(Ic.SEARCH, modifier = Modifier.size(20.dp), tint = cs.onSurfaceVariant)
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text("曲名・アーティスト・アルバムを検索 (Enter)", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant.copy(alpha = 0.7f))
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary),
                    modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                            executeSearch()
                            true
                        } else false
                    },
                )
            }
            if (query.isNotEmpty()) {
                SonivaIconBtn(Ic.CLOSE, size = 30.dp, iconSize = 16.dp) { query = ""; results = emptyList(); searchedQuery = "" }
            }
            SonivaPillButton("検索", primary = true) { executeSearch() }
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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = FLOATING_BOTTOM_CLEARANCE),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (loading) {
                item { Text("「$searchedQuery」を検索中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant) }
            } else if (results.isEmpty() && searchedQuery.isNotEmpty()) {
                item { Text("一致する結果が見つかりませんでした", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant) }
            } else {
                items(results) { sh ->
                    if (sh.items.isEmpty()) return@items
                    val songs = sh.items.filterIsInstance<Song>()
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
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(sh.items) { it -> DesktopMediaCard(it, songs, onBrowse) }
                            }
                        }
                    }
                }
            }
        }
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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 16.dp, bottom = FLOATING_BOTTOM_CLEARANCE),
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
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(sh.items) { it -> DesktopMediaCard(it, songs, onBrowse) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Library Screen: YouTube Music / SoundCloud / Local Files & Folders / Listening History. */
@Composable
fun DesktopLibraryScreen(
    playerUi: SonivaPlayerUiState,
    onBrowse: (BrowseRoute) -> Unit,
    onOpenSettings: () -> Unit,
    onToast: (String) -> Unit,
) {
    val _rev = DesktopMaterialThemeState.prefsRev
    val cs = MaterialTheme.colorScheme
    var tab by remember { mutableStateOf(0) } // 0 YTM, 1 SC, 2 Local, 3 History
    var ytmItems by remember { mutableStateOf<List<Item>>(emptyList()) }
    var scLikes by remember { mutableStateOf<List<Song>>(emptyList()) }
    var scPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var localTick by remember { mutableStateOf(0) }

    LaunchedEffect(tab, playerUi.ytmLoggedIn, playerUi.scLoggedIn, localTick) {
        when (tab) {
            0 -> if (Prefs.loggedIn) {
                loading = true
                SonivaRuntime.bg({ YTM.library("FEmusic_liked_playlists").first }) {
                    ytmItems = it.getOrNull().orEmpty(); loading = false
                }
            }
            1 -> if (Prefs.scLoggedIn) {
                loading = true
                SonivaRuntime.bg({
                    val likes = try { SoundCloud.likedTracks() } catch (_: Throwable) { emptyList() }
                    val pls = try { SoundCloud.userPlaylists() } catch (_: Throwable) { emptyList() }
                    likes to pls
                }) {
                    val (l, p) = it.getOrNull() ?: (emptyList<Song>() to emptyList<Playlist>())
                    scLikes = l; scPlaylists = p; loading = false
                }
            }
            2 -> { localSongs = DesktopLocalLibrary.scanAll() }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 18.dp)) {
        Text("ライブラリ", style = MaterialTheme.typography.displaySmall, color = cs.onSurface)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "YouTube Music", 1 to "SoundCloud", 2 to "ローカル音楽", 3 to "再生履歴").forEach { (id, lbl) ->
                FilterPill(lbl, tab == id) { tab = id }
            }
        }
        Spacer(Modifier.height(18.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = FLOATING_BOTTOM_CLEARANCE),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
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
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(scPlaylists) { DesktopMediaCard(it, emptyList(), onBrowse) }
                                }
                            }
                        }
                        itemsIndexed(scLikes) { idx, sg ->
                            DesktopTrackRow(sg, idx, playerUi.current?.videoId,
                                onPlay = { Player.playQueue(scLikes, idx, "SoundCloud いいね") },
                                onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                            )
                        }
                    }
                }
                2 -> {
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
                        DesktopTrackRow(sg, idx, playerUi.current?.videoId,
                            onPlay = { Player.playQueue(localSongs, idx, "ローカル音楽") },
                            onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                        )
                    }
                }
                3 -> {
                    val hist = History.list()
                    if (hist.isEmpty()) item { Text("再生履歴がありません", color = cs.onSurfaceVariant) }
                    else itemsIndexed(hist) { idx, sg ->
                        DesktopTrackRow(sg, idx, playerUi.current?.videoId,
                            onPlay = { Player.playQueue(hist, idx, "再生履歴") },
                            onQueueNext = { Player.playNext(sg); onToast("次に再生へ追加") },
                        )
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
