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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.sp
import app.soniva.Prefs
import app.soniva.ServicePolicy
import app.soniva.SonivaRuntime
import app.soniva.auth.AccountService
import app.soniva.auth.Accounts
import app.soniva.desktop.DesktopAudioOutputs
import app.soniva.desktop.DesktopBootstrap
import app.soniva.desktop.DesktopDiscordIpc
import app.soniva.desktop.DesktopLocalLibrary
import app.soniva.desktop.DesktopLogin
import app.soniva.desktop.FfmpegLocator
import app.soniva.discord.DiscordRpc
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
import app.soniva.net.BpmResult
import app.soniva.net.GitHubUpdater
import app.soniva.net.LyricsResult
import app.soniva.net.SoundCloud
import app.soniva.net.YTM
import app.soniva.net.YtmChannel
import app.soniva.player.DseeMode
import app.soniva.player.History
import app.soniva.player.PState
import app.soniva.player.Player
import app.soniva.player.Repeat
import app.soniva.ui.Ic
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import java.util.Calendar
import javax.swing.JFileChooser
import kotlin.math.roundToInt

const val SONIVA_DESKTOP_VERSION = "00.01.000-beta.1"

enum class DesktopTab { HOME, SEARCH, LIBRARY, SETTINGS }

data class BrowseRoute(val browseId: String, val params: String?, val title: String, val thumb: String?)

/** Reactive bridge between :core [Player] and Compose Desktop UI. */
class SonivaPlayerUiState {
    var current by mutableStateOf<Song?>(Player.current)
    var state by mutableStateOf(Player.state)
    var isPlaying by mutableStateOf(Player.isPlaying)
    var positionMs by mutableStateOf(Player.position)
    var durationMs by mutableStateOf(Player.duration)
    var bufferedFraction by mutableStateOf(Player.bufferedFraction)
    var shuffle by mutableStateOf(Player.shuffle)
    var repeat by mutableStateOf(Player.repeat)
    var currentBpm by mutableStateOf<BpmResult?>(Player.currentBpm)
    var currentLyrics by mutableStateOf<LyricsResult?>(Player.currentLyrics)
    var lyricsResolved by mutableStateOf(Player.lyricsResolved)
    var errorMsg by mutableStateOf<String?>(Player.error)
    var masterVolume by mutableStateOf(Player.masterVolume)
    var outputName by mutableStateOf<String?>(Player.preferredOutputName)
    var queue = mutableStateListOf<Song>()
    var queueIndex by mutableStateOf(Player.index)
    var likedIds by mutableStateOf<Set<String>>(Player.likedIds.toSet())
    var ytmLoggedIn by mutableStateOf(Prefs.loggedIn)
    var scLoggedIn by mutableStateOf(Prefs.scLoggedIn)
    var discordStatus by mutableStateOf(DesktopDiscordIpc.status)

    fun syncFromPlayer() {
        current = Player.current
        state = Player.state
        isPlaying = Player.isPlaying
        positionMs = Player.position
        durationMs = Player.duration
        bufferedFraction = Player.bufferedFraction
        shuffle = Player.shuffle
        repeat = Player.repeat
        currentBpm = Player.currentBpm
        currentLyrics = Player.currentLyrics
        lyricsResolved = Player.lyricsResolved
        errorMsg = Player.error
        masterVolume = Player.masterVolume
        outputName = Player.preferredOutputName
        queueIndex = Player.index
        likedIds = Player.likedIds.toSet()
        ytmLoggedIn = Prefs.loggedIn
        scLoggedIn = Prefs.scLoggedIn
        discordStatus = DesktopDiscordIpc.status
        queue.clear()
        queue.addAll(Player.queue)
    }

    fun tickProgress() {
        positionMs = Player.position
        durationMs = Player.duration
        bufferedFraction = Player.bufferedFraction
        if (DesktopDiscordIpc.status != discordStatus) discordStatus = DesktopDiscordIpc.status
    }
}

fun openItemAction(item: Item, contextSongs: List<Song>, title: String, onBrowse: (BrowseRoute) -> Unit) {
    when (item) {
        is Song -> {
            val list = contextSongs.ifEmpty { listOf(item) }
            val idx = list.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0)
            if (list.size <= 1 && !item.videoId.startsWith("local:")) Player.playRadio(item, title = title.ifEmpty { item.title })
            else Player.playQueue(list, idx, title.ifEmpty { item.title })
        }
        is Album -> onBrowse(BrowseRoute(item.browseId, null, item.title, item.thumb))
        is Playlist -> onBrowse(BrowseRoute(item.browseId, null, item.title, item.thumb))
        is Artist -> onBrowse(BrowseRoute(item.browseId, null, item.title, item.thumb))
        is Category -> onBrowse(BrowseRoute(item.browseId, item.params, item.title, null))
    }
}

/** Modern PC card with hover scale spring + floating Play button reveal. */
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
        targetValue = if (hovered) 1.025f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "cardScale",
    )
    val cardBg by animateColorAsState(
        targetValue = if (hovered) cs.surfaceContainerHigh else cs.surfaceContainerLow,
        animationSpec = tween(180),
        label = "cardBg",
    )
    val playAlpha by animateFloatAsState(if (hovered) 1f else 0f, tween(180), label = "playA")
    val playOffsetY by animateFloatAsState(if (hovered) 0f else 10f, spring(stiffness = Spring.StiffnessMedium), label = "playY")

    Column(
        modifier = Modifier
            .width(168.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(16.dp))
            .background(cardBg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null) {
                openItemAction(item, contextSongs, item.title, onBrowse)
            }
            .padding(10.dp),
    ) {
        Box(modifier = Modifier.size(148.dp)) {
            SonivaArtwork(
                url = item.thumb,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 12.dp,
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
        val sub = if (item is Song) {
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

/** Crisp PC track list row with hover highlight, active indicator, source badge & queue quick action. */
@Composable
fun DesktopTrackRow(
    song: Song,
    index: Int,
    currentVideoId: String?,
    onPlay: () -> Unit,
    onQueueNext: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isCurrent = currentVideoId == song.videoId
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val rowBg by animateColorAsState(
        targetValue = when {
            isCurrent -> cs.primaryContainer.copy(alpha = if (hovered) 0.55f else 0.38f)
            hovered -> cs.surfaceContainerHigh
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "rowBg",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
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
            modifier = Modifier.size(44.dp),
            cornerRadius = 8.dp,
            fetchSizePx = 120,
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
                text = song.subtitle.ifBlank { TrackSource.playerChipLabel(song) },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Compact source tag
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(cs.surfaceContainerHighest.copy(alpha = 0.75f))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            Text(TrackSource.listChipLabel(song), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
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

/** Modern PC Home Screen: Greeting, YTM/SC sync feed, quick-play grid & carousels. */
@Composable
fun DesktopHomeScreen(
    playerUi: SonivaPlayerUiState,
    refreshKey: Int,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var loading by remember { mutableStateOf(true) }
    var homePage by remember { mutableStateOf<HomePage?>(null) }
    var scShelves by remember { mutableStateOf<List<Shelf>>(emptyList()) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var sourceMode by remember { mutableStateOf(0) } // 0=Mix, 1=YTM, 2=SoundCloud
    var reloadNonce by remember { mutableStateOf(0) }

    LaunchedEffect(refreshKey, reloadNonce, sourceMode, playerUi.ytmLoggedIn, playerUi.scLoggedIn) {
        loading = true
        SonivaRuntime.bg({
            val ytm = if (sourceMode == 0 || sourceMode == 1) try { YTM.home(null) } catch (_: Throwable) { null } else null
            val sc = if (sourceMode == 0 || sourceMode == 2) try { SoundCloud.homeShelves(compact = sourceMode == 0) } catch (_: Throwable) { emptyList() } else emptyList()
            val loc = try { DesktopLocalLibrary.scanAll().take(20) } catch (_: Throwable) { emptyList() }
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 22.dp),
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
                    listOf(0 to "ミックス", 1 to "YouTube Music", 2 to "SoundCloud").forEach { (id, lbl) ->
                        FilterPill(lbl, sourceMode == id) { sourceMode = id }
                    }
                    SonivaIconBtn(Ic.REFRESH, size = 36.dp, iconSize = 18.dp) { reloadNonce++ }
                }
            }
        }

        if (loading) {
            item {
                Text("ホームを読み込み中…", style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
            }
        } else {
            // Quick-play recent / top songs strip (desktop 2-row x 4-col grid)
            val quickSongs = buildList {
                addAll(History.list().take(8))
                homePage?.shelves?.forEach { sh -> addAll(sh.items.filterIsInstance<Song>()) }
                scShelves.forEach { sh -> addAll(sh.items.filterIsInstance<Song>()) }
            }.distinctBy { it.videoId }.take(8)

            if (quickSongs.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("クイック再生", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                        quickSongs.chunked(4).forEach { rowSongs ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                rowSongs.forEach { sg ->
                                    QuickPlayTile(
                                        song = sg,
                                        isCurrent = playerUi.current?.videoId == sg.videoId,
                                        modifier = Modifier.weight(1f),
                                        onClick = { Player.playQueue(quickSongs, quickSongs.indexOf(sg), "クイック再生") },
                                    )
                                }
                                repeat(4 - rowSongs.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }

            val allShelves = buildList {
                homePage?.shelves?.filter { it.items.isNotEmpty() }?.forEach { add(it) }
                scShelves.filter { it.items.isNotEmpty() }.forEach { add(it) }
                if (localSongs.isNotEmpty()) add(Shelf("ローカル音楽", localSongs))
            }

            if (allShelves.isEmpty()) {
                item {
                    Text(
                        "おすすめを読み込めませんでした。検索タブまたはローカル音楽から再生してください。",
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                items(allShelves) { shelf ->
                    val shelfSongs = shelf.items.filterIsInstance<Song>()
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(shelf.title.ifBlank { "おすすめ" }, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                            shelf.more?.let { ep ->
                                Text(
                                    text = "すべて表示",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { onBrowse(BrowseRoute(ep.browseId, ep.params, shelf.title, shelf.thumb)) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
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
            isCurrent -> cs.primaryContainer.copy(alpha = 0.55f)
            hovered -> cs.surfaceContainerHighest
            else -> cs.surfaceContainer
        },
        animationSpec = tween(150),
        label = "qpBg",
    )
    Row(
        modifier = modifier
            .height(58.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SonivaArtwork(url = song.thumb, modifier = Modifier.size(58.dp), cornerRadius = 10.dp, fetchSizePx = 128)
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

/** Modern PC Search Screen (YouTube Music + SoundCloud + Local). */
@Composable
fun DesktopSearchScreen(
    playerUi: SonivaPlayerUiState,
    onBrowse: (BrowseRoute) -> Unit,
    onToast: (String) -> Unit,
) {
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
            if (filter == 0 || filter == 1) {
                try {
                    val res = YTM.search(q, null)
                    if (res.shelves.isNotEmpty()) out.addAll(res.shelves)
                    else if (res.items.isNotEmpty()) out.add(Shelf("YouTube Music", res.items))
                } catch (_: Throwable) { }
            }
            if (filter == 0 || filter == 2) {
                try {
                    val sc = SoundCloud.searchTracks(q, 24)
                    if (sc.isNotEmpty()) out.add(Shelf("SoundCloud", sc, listStyle = true))
                } catch (_: Throwable) { }
            }
            if (filter == 0 || filter == 3) {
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

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
        // Sleek modern search bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(cs.surfaceContainerHigh)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(99.dp))
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SonivaIcon(Ic.SEARCH, modifier = Modifier.size(19.dp), tint = cs.onSurfaceVariant)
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "すべて", 1 to "YouTube Music", 2 to "SoundCloud", 3 to "ローカル").forEach { (id, lbl) ->
                FilterPill(lbl, filter == id) {
                    filter = id
                    if (searchedQuery.isNotEmpty()) executeSearch(searchedQuery)
                }
            }
        }
        Spacer(Modifier.height(18.dp))

        LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SonivaIconBtn(Ic.BACK, size = 36.dp, iconSize = 20.dp, containerColor = cs.surfaceContainerHigh.copy(alpha = 0.7f), onClick = onBack)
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
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SonivaArtwork(
                                url = p.thumb ?: route.thumb,
                                modifier = Modifier.size(164.dp),
                                cornerRadius = 16.dp,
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

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
        Text("ライブラリ", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "YouTube Music", 1 to "SoundCloud", 2 to "ローカル音楽", 3 to "再生履歴").forEach { (id, lbl) ->
                FilterPill(lbl, tab == id) { tab = id }
            }
        }
        Spacer(Modifier.height(18.dp))

        LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (tab) {
                0 -> {
                    if (!Prefs.loggedIn) {
                        item {
                            SyncPromptCard("YouTube Music 未連携", "アカウント設定から Google ログインまたは Cookie で同期できます。", onOpenSettings)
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
                            items(ytmItems.chunked(4)) { row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    row.forEach { DesktopMediaCard(it, emptyList(), onBrowse) }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    if (!Prefs.scLoggedIn) {
                        item { SyncPromptCard("SoundCloud 未連携", "アカウント設定から SoundCloud OAuth トークンを連携できます。", onOpenSettings) }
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
                                    val song = DesktopLocalLibrary.registerFile(File(fd.directory, fd.file))
                                    Player.playQueue(listOf(song), 0, song.title)
                                    localTick++
                                }
                            }
                            SonivaPillButton("フォルダを追加", Ic.FOLDER, primary = false, tonal = true) {
                                val fc = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
                                if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                    fc.selectedFile?.let { DesktopLocalLibrary.addDirectory(it); localTick++ }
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
            .clip(RoundedCornerShape(16.dp))
            .background(cs.surfaceContainer)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text(desc, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        SonivaPillButton("同期・設定を開く", Ic.SETTINGS, primary = true, onClick = onOpen)
    }
}

/** Focused Settings & Sync Screen: Material Theme, YTM/SC Sync, Native Discord Rich Presence, Audio & Updater. */
@Composable
fun DesktopSettingsScreen(
    playerUi: SonivaPlayerUiState,
    onSyncedChanged: () -> Unit,
    onToast: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var showTvAuth by remember { mutableStateOf(false) }
    var tvCode by remember { mutableStateOf("") }
    var tvUrl by remember { mutableStateOf("") }
    var tvStatus by remember { mutableStateOf("") }
    var tvHandle by remember { mutableStateOf<DesktopLogin.CancelHandle?>(null) }

    var inputModalTitle by remember { mutableStateOf<String?>(null) }
    var inputModalHint by remember { mutableStateOf("") }
    var inputModalValue by remember { mutableStateOf("") }
    var inputModalConfirm by remember { mutableStateOf<(String) -> Unit>({}) }

    var brandChannels by remember { mutableStateOf<List<YtmChannel>?>(null) }
    var dseeOn by remember { mutableStateOf(Prefs.dseeEnabled) }
    var dseeMode by remember { mutableStateOf(Prefs.dseeMode) }
    var normOn by remember { mutableStateOf(Prefs.normalizeAudio) }
    var rpcOn by remember { mutableStateOf(Prefs.discordRpc) }
    var updateText by remember { mutableStateOf("FORM ${GitHubUpdater.formatDisplay(SONIVA_DESKTOP_VERSION)}") }
    val outputs = remember { DesktopAudioOutputs.listOutputNames() }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item { Text("設定・アカウント同期", style = MaterialTheme.typography.headlineMedium, color = cs.onSurface) }

            // 1) Material 3 Theme (Light/Dark/System + Seed Swatches + Dynamic Artwork Seed)
            item {
                SettingsGroupCard("Material テーマ") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "システム連動", 1 to "ライト", 2 to "ダーク").forEach { (m, l) ->
                            FilterPill(l, DesktopMaterialThemeState.themeMode == m) {
                                Prefs.themeMode = m
                                DesktopMaterialThemeState.themeMode = m
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("アクセントシードカラー", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DesktopMaterialThemeState.seedPalette.forEach { argb ->
                            val selected = DesktopMaterialThemeState.seedColor == argb
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .then(if (selected) Modifier.border(2.dp, cs.onSurface, CircleShape) else Modifier)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable {
                                        Prefs.seedColor = argb
                                        DesktopMaterialThemeState.seedColor = argb
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) SonivaIcon(Ic.CHECK, modifier = Modifier.size(16.dp), tint = Color.White)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    ToggleSettingRow("ダイナミックカラー（ジャケット連動）", "再生中のアートワークから Material パレットを自動抽出", DesktopMaterialThemeState.dynamicPlayer) { on ->
                        Prefs.dynamicPlayer = on
                        DesktopMaterialThemeState.dynamicPlayer = on
                    }
                }
            }

            // 2) YouTube Music & SoundCloud Sync
            item {
                SettingsGroupCard("YouTube Music / SoundCloud 同期") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SonivaPillButton("Google ログイン (ブラウザ & QR)", Ic.GOOGLE_G, primary = true) {
                            showTvAuth = true
                            tvCode = ""; tvUrl = ""; tvStatus = "認証コードを取得中…"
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
                        SonivaPillButton("YTM Cookie 貼付", Ic.PASTE, primary = false, tonal = true) {
                            inputModalTitle = "YouTube Music Cookie 連携"
                            inputModalHint = "music.youtube.com の Cookie ヘッダーを貼り付け"
                            inputModalValue = ""
                            inputModalConfirm = { c ->
                                Accounts.applyCookie(c) { r ->
                                    r.onSuccess { n -> DesktopBootstrap.flushPrefs(); onSyncedChanged(); onToast("ログイン完了: $n") }
                                        .onFailure { onToast("エラー: ${it.message}") }
                                }
                            }
                        }
                        SonivaPillButton("SoundCloud 連携", Ic.CLOUD, primary = false, tonal = true) {
                            inputModalTitle = "SoundCloud OAuth トークン連携"
                            inputModalHint = "SoundCloud oauth_token を貼り付け"
                            inputModalValue = ""
                            inputModalConfirm = { t ->
                                Accounts.applySoundCloudToken(t) { r ->
                                    r.onSuccess { n -> DesktopBootstrap.flushPrefs(); onSyncedChanged(); onToast("SoundCloud 連携: $n") }
                                        .onFailure { onToast("エラー: ${it.message}") }
                                }
                            }
                        }
                    }

                    if (Prefs.loggedIn) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHigh).padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text("YouTube Music: ${Prefs.ytName.ifBlank { "ログイン済み" }}", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                                Text(Prefs.ytHandle.ifBlank { Prefs.ytEmail }, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SonivaPillButton("ブランドチャンネル切替", Ic.SWAP, primary = false, tonal = true) {
                                    onToast("チャンネル一覧を取得中…")
                                    Accounts.probeActiveChannels { r ->
                                        r.onSuccess { chs -> if (chs.isNotEmpty()) brandChannels = chs else onToast("切替可能なチャンネルがありません") }
                                            .onFailure { onToast("取得失敗: ${it.message}") }
                                    }
                                }
                                SonivaPillButton("ログアウト", Ic.LOGOUT, primary = false) {
                                    Accounts.signOutGoogle(); DesktopBootstrap.flushPrefs(); onSyncedChanged()
                                }
                            }
                        }
                    }

                    val unified = Accounts.unifiedAccounts()
                    if (unified.size > 1) {
                        Spacer(Modifier.height(10.dp))
                        unified.forEach { acc ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("[${acc.service.chip}] ${acc.name}" + if (acc.active) " (使用中)" else "", style = MaterialTheme.typography.bodyMedium, color = if (acc.active) cs.primary else cs.onSurface)
                                if (!acc.active) {
                                    SonivaPillButton("切替", primary = false, tonal = true) {
                                        if (acc.service == AccountService.YT && acc.yt != null) Accounts.switchTo(acc.yt!!)
                                        else if (acc.service == AccountService.SC && acc.sc != null) Accounts.switchToSc(acc.sc!!)
                                        DesktopBootstrap.flushPrefs(); onSyncedChanged()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3) PC Native Discord Rich Presence (Local IPC, zero token)
            item {
                SettingsGroupCard("Discord Rich Presence (ローカル IPC)") {
                    Text(
                        text = "状態: ${playerUi.discordStatus}  •  App ID: ${DiscordRpc.effectiveAppId()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    ToggleSettingRow("Rich Presence を有効化", "PC 版 Discord 起動中ならトークン不要で再生中の曲を自動表示", rpcOn) { on ->
                        rpcOn = on; Prefs.discordRpc = on
                        if (on) DesktopDiscordIpc.onPlayback(true) else DesktopDiscordIpc.disconnect()
                        playerUi.syncFromPlayer()
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SonivaPillButton("再接続・同期", Ic.REFRESH, primary = false, tonal = true) {
                            DesktopDiscordIpc.onPlayback(true); playerUi.syncFromPlayer()
                        }
                        SonivaPillButton("Application ID 変更", primary = false) {
                            inputModalTitle = "Discord Application ID"
                            inputModalHint = "空欄で Soniva 標準 ID を使用"
                            inputModalValue = Prefs.discordAppId
                            inputModalConfirm = { id ->
                                Prefs.discordAppId = id.trim()
                                DesktopBootstrap.flushPrefs()
                                DesktopDiscordIpc.onPlayback(true)
                                onToast("Application ID を更新しました")
                            }
                        }
                    }
                }
            }

            // 4) Audio Engine & Updater
            item {
                SettingsGroupCard("オーディオ & アップデート") {
                    ToggleSettingRow("DSEE 高域補完", "圧縮音源の失われた超高域ハーモニクスをリアルタイム復元", dseeOn) { on ->
                        dseeOn = on; Prefs.dseeEnabled = on; Player.refreshAudioEffects()
                    }
                    if (dseeOn) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(DseeMode.NATURAL, DseeMode.CLEAR, DseeMode.DYNAMIC).forEach { m ->
                                FilterPill(DseeMode.label(m), dseeMode == m) {
                                    dseeMode = m; Prefs.dseeMode = m; Player.refreshAudioEffects()
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    ToggleSettingRow("音量ノーマライズ (ReplayGain)", "曲ごとの音量差を均一化", normOn) { on ->
                        normOn = on; Prefs.normalizeAudio = on; Player.refreshAudioEffects()
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("出力デバイス", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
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
                    Spacer(Modifier.height(10.dp))
                    val ff = FfmpegLocator.find()
                    Text(
                        text = if (ff != null) "FFmpeg: 検出済み ($ff)" else "FFmpeg: 未検出 (PATH または %APPDATA%\\Soniva\\bin\\ffmpeg.exe に配置してください)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ff != null) cs.onSurfaceVariant else cs.error,
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = cs.outlineVariant.copy(alpha = 0.35f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(updateText, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        SonivaPillButton("アップデートを確認", Ic.REFRESH, primary = false, tonal = true) {
                            updateText = "GitHub Releases を確認中…"
                            SonivaRuntime.bg({
                                GitHubUpdater.checkForUpdate(SONIVA_DESKTOP_VERSION, assetPicker = { GitHubUpdater.pickBestDesktopAsset(it) })
                            }) { r ->
                                when (val res = r.getOrNull()) {
                                    is GitHubUpdater.UpdateResult.UpToDate -> updateText = "最新バージョンです (${res.currentVersion})"
                                    is GitHubUpdater.UpdateResult.Available -> {
                                        updateText = "新バージョン利用可能: ${res.tag}"
                                        val url = res.apkUrl; val name = res.apkName
                                        if (url != null && name != null && name.endsWith(".exe", true)) {
                                            updateText = "ダウンロード中: $name…"
                                            SonivaRuntime.bg({
                                                GitHubUpdater.downloadAsset(File(SonivaRuntime.cacheDir, "updates"), url, name, { _, _ -> }, { false })
                                            }) { dr ->
                                                dr.onSuccess { exe ->
                                                    ProcessBuilder(exe.absolutePath, "/silent", "/relaunch").start()
                                                    DesktopBootstrap.flushPrefs(); Player.stop(); System.exit(0)
                                                }.onFailure { updateText = "ダウンロード失敗: ${it.message}" }
                                            }
                                        } else {
                                            try { Desktop.getDesktop().browse(URI(res.htmlUrl)) } catch (_: Throwable) { }
                                        }
                                    }
                                    is GitHubUpdater.UpdateResult.NoReleases -> updateText = "リリース情報なし"
                                    is GitHubUpdater.UpdateResult.RateLimited -> updateText = "API レート制限中"
                                    is GitHubUpdater.UpdateResult.Failed -> updateText = "失敗: ${res.reason}"
                                    null -> updateText = "確認に失敗しました"
                                }
                            }
                        }
                    }
                }
            }
        }

        // Modern In-App Modals (zero ugly Swing JOptionPane!)
        if (showTvAuth) {
            ModalOverlay(onDismiss = { tvHandle?.cancel(); showTvAuth = false }) {
                Text("Google / YouTube Music ログイン", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(8.dp))
                Text(tvStatus, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                if (tvCode.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(tvCode, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = SonivaFonts.mono), color = cs.primary)
                }
                if (tvUrl.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    SonivaQrCodeBox(tvUrl, 176.dp)
                }
                Spacer(Modifier.height(16.dp))
                SonivaPillButton("キャンセル", primary = false) { tvHandle?.cancel(); showTvAuth = false }
            }
        }

        inputModalTitle?.let { title ->
            ModalOverlay(onDismiss = { inputModalTitle = null }) {
                Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(cs.surfaceContainerHighest)
                        .padding(14.dp),
                ) {
                    if (inputModalValue.isEmpty()) Text(inputModalHint, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant.copy(alpha = 0.6f))
                    BasicTextField(
                        value = inputModalValue,
                        onValueChange = { inputModalValue = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SonivaPillButton("キャンセル", primary = false) { inputModalTitle = null }
                    SonivaPillButton("適用", primary = true) {
                        val v = inputModalValue
                        inputModalTitle = null
                        inputModalConfirm(v)
                    }
                }
            }
        }

        brandChannels?.let { chs ->
            ModalOverlay(onDismiss = { brandChannels = null }) {
                Text("YouTube チャンネルを選択", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                Spacer(Modifier.height(12.dp))
                chs.forEach { ch ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cs.surfaceContainerHigh)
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
                    ) {
                        Column {
                            Text(ch.name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                            if (ch.handle.isNotBlank()) Text(ch.handle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(title: String, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(cs.surfaceContainer)
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.28f), RoundedCornerShape(18.dp))
            .padding(20.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun ToggleSettingRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ModalOverlay(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(440.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cs.surfaceContainer)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .clickable(enabled = false, onClick = {})
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            content()
        }
    }
}
