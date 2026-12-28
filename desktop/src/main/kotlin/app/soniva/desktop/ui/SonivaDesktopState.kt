package app.soniva.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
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
import app.soniva.ui.Ic

const val SONIVA_DESKTOP_VERSION = "00.01.000-beta.1"

enum class DesktopTab { HOME, SEARCH, LIBRARY, SETTINGS }

data class BrowseRoute(val browseId: String, val params: String?, val title: String, val thumb: String?)

/** Mobile Notification Chip / Snackbar state (supports both standard messages & live DSP effect-apply progress). */
class SonivaSnackController {
    var visible by mutableStateOf(false)
    var message by mutableStateOf("")
    var iconPath by mutableStateOf(Ic.CHECK)
    var isError by mutableStateOf(false)
    var isEffectApply by mutableStateOf(false)
    var effectLabel by mutableStateOf("")
    var effectDelayMs by mutableStateOf(0L)
    var triggerToken by mutableStateOf(0)

    fun show(msg: String) {
        if (msg.isBlank()) return
        val (ic, err) = inferMobileSnackIcon(msg)
        message = msg
        iconPath = ic
        isError = err
        isEffectApply = false
        visible = true
        triggerToken++
    }

    fun showEffectApply(label: String, delayMs: Long) {
        effectLabel = label
        effectDelayMs = if (delayMs > 0L) delayMs.coerceIn(220L, 2600L) else 220L
        message = "${label}を適用中…"
        iconPath = Ic.CHECK
        isError = false
        isEffectApply = true
        visible = true
        triggerToken++
    }

    companion object {
        fun inferMobileSnackIcon(msg: String): Pair<String, Boolean> = when {
            msg.contains("失敗") || msg.contains("エラー") || msg.contains("できません") || msg.contains("ありません") ->
                Ic.WARNING to true
            msg.contains("高く評価しました") -> Ic.FAV to false
            msg.contains("評価を解除") || msg.contains("高評価を取り消し") -> Ic.FAV_O to false
            msg.contains("ピン留め") -> Ic.PIN to false
            msg.contains("削除") || msg.contains("消去") -> Ic.DELETE to false
            msg.contains("セットリスト") || msg.contains("Mix") || msg.contains("イコライザ") -> Ic.EQUALIZER to false
            msg.contains("DSEE") || msg.contains("補完") || msg.contains("アイコン") -> Ic.SPARKLE to false
            msg.contains("キュー") || msg.contains("次に再生") || msg.contains("プレイリスト") -> Ic.QUEUE to false
            else -> Ic.CHECK to false
        }
    }
}

/** Measured window-space bounds of the 7 shared `再生バー` parts, bottom dock, and hero logo for seamless morphs. */
class DesktopStageGeometry {
    var playBarRect by mutableStateOf(Rect.Zero)
    var playBarArtRect by mutableStateOf(Rect.Zero)
    var playBarTitleRect by mutableStateOf(Rect.Zero)
    var playBarArtistRect by mutableStateOf(Rect.Zero)
    var playBarProgressRect by mutableStateOf(Rect.Zero)
    var playBarPrevRect by mutableStateOf(Rect.Zero)
    var playBarPlayRect by mutableStateOf(Rect.Zero)
    var playBarNextRect by mutableStateOf(Rect.Zero)
    var tabBarRect by mutableStateOf(Rect.Zero)
    var aboutLogoRect by mutableStateOf(Rect.Zero)
}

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
        val pos = Player.position
        if (kotlin.math.abs(pos - positionMs) >= 32L || (pos == 0L && positionMs != 0L)) {
            positionMs = pos
        }
        val dur = Player.duration
        if (dur != durationMs) durationMs = dur
        val buf = Player.bufferedFraction
        if (kotlin.math.abs(buf - bufferedFraction) >= 0.004f) bufferedFraction = buf
        if (Player.currentBpm != currentBpm) currentBpm = Player.currentBpm
        if (Player.currentLyrics != currentLyrics) currentLyrics = Player.currentLyrics
        if (Player.lyricsResolved != lyricsResolved) lyricsResolved = Player.lyricsResolved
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
