package app.soniva.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.soniva.Prefs
import app.soniva.desktop.DesktopDiscordIpc
import app.soniva.model.Album
import app.soniva.model.Artist
import app.soniva.model.Category
import app.soniva.model.Item
import app.soniva.model.Playlist
import app.soniva.model.Song
import app.soniva.net.BpmResult
import app.soniva.net.LyricsResult
import app.soniva.player.Player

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
    var queueTitle by mutableStateOf(Player.queueTitle)
    var currentBpm by mutableStateOf<BpmResult?>(Player.currentBpm)
    var currentLyrics by mutableStateOf<LyricsResult?>(Player.currentLyrics)
    var lyricsResolved by mutableStateOf(Player.lyricsResolved)
    var currentWaveform by mutableStateOf<FloatArray?>(Player.currentWaveform)
    var currentRelatedId by mutableStateOf<String?>(Player.currentRelatedId)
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
        queueTitle = Player.queueTitle
        currentBpm = Player.currentBpm
        currentLyrics = Player.currentLyrics
        lyricsResolved = Player.lyricsResolved
        currentWaveform = Player.currentWaveform
        currentRelatedId = Player.currentRelatedId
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
        if (current == null) {
            DesktopMaterialThemeState.adaptiveSeed = null
            DesktopMaterialThemeState.monochromeAdaptive = false
        } else {
            DesktopMaterialThemeState.monochromeAdaptive = currentLyrics?.subeanaStyle == true
        }
    }

    fun tickProgress() {
        positionMs = Player.position
        durationMs = Player.duration
        bufferedFraction = Player.bufferedFraction
        if (Player.currentWaveform !== currentWaveform) currentWaveform = Player.currentWaveform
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
