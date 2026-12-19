package com.admute.tv.core

import android.media.AudioManager

/**
 * The few audio-stream operations [AudioMuteController] needs, always on the music stream.
 * Extracted so the controller's restore / override logic can be unit-tested on the JVM.
 */
interface AudioBackend {
    fun isMuted(): Boolean
    fun volume(): Int
    fun maxVolume(): Int
    fun setVolume(volume: Int)

    /** `adjustStreamVolume(STREAM_MUSIC, ADJUST_MUTE, 0)`. */
    fun mute()

    /** `adjustStreamVolume(STREAM_MUSIC, ADJUST_UNMUTE, 0)`. */
    fun unmute()

    /**
     * True when the device uses fixed volume (e.g. HDMI-CEC passthrough to an AV receiver or
     * soundbar): Android then ignores volume and mute changes from apps.
     */
    fun isVolumeFixed(): Boolean

    /**
     * `AudioManager.isMusicActive()`: some app is playing on the music stream. Stays true while
     * AdMute has the stream muted or at volume 0 (the player keeps writing frames), so it is a
     * reliable "something is playing" signal for the Playback-Only Guard.
     */
    fun isMusicActive(): Boolean
}

/** [AudioBackend] over the real [AudioManager]. */
class SystemAudioBackend(private val audioManager: AudioManager) : AudioBackend {
    override fun isMuted(): Boolean = audioManager.isStreamMute(STREAM)
    override fun volume(): Int = audioManager.getStreamVolume(STREAM)
    override fun maxVolume(): Int = audioManager.getStreamMaxVolume(STREAM)
    override fun setVolume(volume: Int) = audioManager.setStreamVolume(STREAM, volume, 0)
    override fun mute() = audioManager.adjustStreamVolume(STREAM, AudioManager.ADJUST_MUTE, 0)
    override fun unmute() = audioManager.adjustStreamVolume(STREAM, AudioManager.ADJUST_UNMUTE, 0)
    override fun isVolumeFixed(): Boolean = audioManager.isVolumeFixed
    override fun isMusicActive(): Boolean = audioManager.isMusicActive

    private companion object {
        const val STREAM = AudioManager.STREAM_MUSIC
    }
}

/** What AdMute changed, persisted so a restarted process can put the audio back (see [MuteRecoveryStore]). */
data class MuteRecoveryState(
    val mode: MuteMode,
    val savedVolume: Int,
    val appliedVolume: Int,
    val muteConfirmed: Boolean
)

/**
 * Durable copy of the mute AdMute is currently holding. Written when a mute is applied and
 * cleared when it is released, so a mute left behind by a killed process can be undone.
 */
interface MuteRecoveryStore {
    fun save(state: MuteRecoveryState)
    fun load(): MuteRecoveryState?
    fun clear()

    /** No persistence (tests, or callers that do not need crash recovery). */
    object None : MuteRecoveryStore {
        override fun save(state: MuteRecoveryState) = Unit
        override fun load(): MuteRecoveryState? = null
        override fun clear() = Unit
    }
}
