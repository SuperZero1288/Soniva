package app.soniva.player

import java.io.File

data class LocalAudioSource(
    val file: File?,
    val uriString: String,
    val platformUri: Any? = null,
)

/**
 * Thin platform host interface for the shared :core [Player] engine.
 * Implemented once by Android (AudioManager, WifiLock, PlaybackService, AudioDeviceInfo, Equalizer, MediaCodec OutroScan)
 * and once by Desktop (JvmPcmDseeDeck / DesktopMasterMixer, DesktopMediaProbe, DiscordRpc, DesktopTheme).
 */
interface PlayerHost {
    fun createDeck(): AudioDeck
    fun supportsLinearMakeupBoost(deck: AudioDeck): Boolean = true
    fun supportsDirectProgressive(): Boolean = true
    fun supportsTempoMatch(): Boolean = true
    fun supportsWebmAudio(): Boolean = true
    fun preferAdtsByDefault(): Boolean = false
    fun allowAdtsErrorFallback(): Boolean = false

    fun resolveLocalSource(videoId: String): LocalAudioSource? = null
    fun attachPlatformUri(deck: AudioDeck, platformUri: Any) {}

    fun applyPreferredRoute(deck: AudioDeck, preferredDeviceId: Int?, preferredDeviceName: String?): Boolean {
        return deck.setPreferredOutputName(preferredDeviceName)
    }

    fun isRouteDeviceAvailable(deviceId: Int): Boolean = true

    fun onNotifyState() {}
    fun onPlaybackStarted() {}
    fun onMonochromeAdaptive(active: Boolean) {}

    fun requestAudioFocus(): Boolean = true
    fun abandonAudioFocus() {}
    fun acquireNetworkLock() {}
    fun releaseNetworkLock() {}

    fun analyzeOutroSilence(file: File, durMs: Long): Long? = null

    fun createMixEq(deck: AudioDeck): Any? = deck
    fun applyMixEq(handle: Any?, lowLevel: Float, highLevel: Float) {
        (handle as? AudioDeck)?.setMixEqLevels(lowLevel, highLevel)
    }
    fun releaseMixEq(handle: Any?) {
        (handle as? AudioDeck)?.setMixEqLevels(1f, 1f)
    }

    fun estimateHardwareSinkLatencyMs(deck: AudioDeck): Long = 40L
    fun onCommandStop() { Player.stop() }
}
