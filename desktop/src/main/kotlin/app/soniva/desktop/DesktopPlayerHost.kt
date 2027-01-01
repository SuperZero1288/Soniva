package app.soniva.desktop

import app.soniva.player.AudioDeck
import app.soniva.player.LocalAudioSource
import app.soniva.player.Player
import app.soniva.player.PlayerHost
import java.io.File

/**
 * Desktop implementation of :core [PlayerHost]:
 *  - Routes every deck through [DesktopMasterMixer.shared] for true dual-deck crossfade, MixEQ & unified DSEE/EQ
 *  - Bridges local files via [DesktopLocalLibrary], outro/BPM/waveform analysis via [DesktopMediaProbe]
 *  - Drives native Desktop Discord Rich Presence via [DesktopDiscordIpc] (local IPC, zero user token)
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
    // On macOS without FFmpeg, route YTM through native CoreAudio ADTS AAC (itag 141/140) -> 32-bit float soniva-mac-dec.
    override fun supportsWebmAudio(): Boolean = FfmpegLocator.find() != null || !MacCoreAudioLocator.isMacHost()
    override fun preferAdtsByDefault(): Boolean = FfmpegLocator.find() == null && MacCoreAudioLocator.isMacHost()
    override fun allowAdtsErrorFallback(): Boolean = FfmpegLocator.find() == null && MacCoreAudioLocator.isMacHost()

    override fun resolveLocalSource(videoId: String): LocalAudioSource? {
        val f = DesktopLocalLibrary.resolveFile(videoId) ?: return null
        return LocalAudioSource(file = f, uriString = f.toURI().toString(), platformUri = null)
    }

    override fun applyPreferredRoute(deck: AudioDeck, preferredDeviceId: Int?, preferredDeviceName: String?): Boolean {
        return mixer.setPreferredOutputName(preferredDeviceName)
    }

    override fun onNotifyState() {
        DesktopDiscordIpc.onPlayback(forceRefresh = false)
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
