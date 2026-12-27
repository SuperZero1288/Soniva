package app.soniva.desktop

import app.soniva.Prefs
import app.soniva.SonivaRuntime
import app.soniva.discord.DiscordRpc
import app.soniva.player.AudioDeck
import app.soniva.player.LocalAudioSource
import app.soniva.player.Player
import app.soniva.player.PlayerHost
import java.io.File

/**
 * Desktop implementation of :core [PlayerHost]:
 *  - Routes every deck through [DesktopMasterMixer.shared] for true dual-deck crossfade, MixEQ & unified DSEE/EQ
 *  - Bridges local files via [DesktopLocalLibrary], outro/BPM/waveform analysis via [DesktopMediaProbe]
 *  - Drives both tokenless local [DesktopDiscordIpc] and optional Gateway [DiscordRpc]
 *  - Notifies Desktop theme listeners when Subeana monochrome adaptive mode toggles
 */
class DesktopPlayerHost(
    private val mixer: DesktopMasterMixer = DesktopMasterMixer.shared,
    private val onMonochromeChanged: ((Boolean) -> Unit)? = null,
) : PlayerHost {
    override fun createDeck(): AudioDeck = JvmPcmDseeDeck(mixer = mixer)

    override fun supportsLinearMakeupBoost(deck: AudioDeck): Boolean = true
    override fun supportsDirectProgressive(): Boolean = false
    override fun supportsTempoMatch(): Boolean = true
    override fun preferAdtsByDefault(): Boolean = false
    override fun allowAdtsErrorFallback(): Boolean = false

    override fun resolveLocalSource(videoId: String): LocalAudioSource? {
        val f = DesktopLocalLibrary.resolveFile(videoId) ?: return null
        return LocalAudioSource(file = f, uriString = f.toURI().toString(), platformUri = null)
    }

    override fun applyPreferredRoute(deck: AudioDeck, preferredDeviceId: Int?, preferredDeviceName: String?): Boolean {
        return mixer.setPreferredOutputName(preferredDeviceName)
    }

    override fun onNotifyState() {
        DesktopDiscordIpc.onPlayback(forceRefresh = false)
        if (Prefs.discordRpc && Prefs.discordToken.isNotEmpty()) {
            DiscordRpc.onPlayback()
        }
    }

    override fun onMonochromeAdaptive(active: Boolean) {
        onMonochromeChanged?.invoke(active)
    }

    override fun analyzeOutroSilence(file: File, durMs: Long): Long? =
        DesktopMediaProbe.analyzeOutroSilence(file, durMs)

    override fun estimateHardwareSinkLatencyMs(deck: AudioDeck): Long =
        deck.estimatedEffectApplyMs()

    override fun onCommandStop() {
        Player.stop()
        DesktopDiscordIpc.disconnect()
    }
}
