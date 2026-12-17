package com.admute.tv.core

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/**
 * Mutes / unmutes, ducks to zero, or reduces the music stream on behalf of AdMute TV.
 *
 * It only restores audio that *it* silenced: if the user had already muted the TV (stream muted or
 * volume 0) when an ad was detected, nothing is changed and nothing is "unmuted" later. In
 * [MuteMode.DUCK] and [MuteMode.REDUCE] the previous volume is restored only if the volume is
 * still the level we set, so a volume change made by the user during the ad is respected.
 *
 * [userOverrode] reports when the user has turned the sound back up (volume up / unmute) during
 * an ad we silenced, so the coordinator can treat it like "Skip Mute".
 *
 * All public methods are thread-safe.
 */
class AudioMuteController(context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val audioManager: AudioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    /** Mode we are currently applying, or null when we have not silenced anything. */
    private var activeMode: MuteMode? = null
    private var savedVolume: Int = 0

    /** Volume we set (DUCK / REDUCE), or -1 when unknown / not applicable. */
    private var appliedVolume: Int = -1

    /** MUTE mode: whether the stream reported muted right after we muted it. */
    private var muteConfirmed = false

    /** The mode currently applied by us, or null. */
    val currentMode: MuteMode?
        get() = synchronized(lock) { activeMode }

    /** Returns true if audio was actually changed (and will be restored by [unmute]). */
    fun mute(mode: MuteMode, reducePercent: Int = VolumeMath.DEFAULT_REDUCE_PERCENT, showToast: Boolean = false): Boolean {
        var applied = false
        synchronized(lock) {
            if (activeMode != null) return false // already holding a mute we created

            if (isUserMuted()) return false // user muted manually: leave it alone, and never undo it

            try {
                when (mode) {
                    MuteMode.MUTE -> {
                        audioManager.adjustStreamVolume(STREAM, AudioManager.ADJUST_MUTE, 0)
                        muteConfirmed = audioManager.isStreamMute(STREAM)
                        appliedVolume = -1
                        applied = true
                    }
                    MuteMode.DUCK -> {
                        savedVolume = audioManager.getStreamVolume(STREAM)
                        audioManager.setStreamVolume(STREAM, 0, 0)
                        appliedVolume = audioManager.getStreamVolume(STREAM)
                        applied = true
                    }
                    MuteMode.REDUCE -> {
                        val current = audioManager.getStreamVolume(STREAM)
                        val max = audioManager.getStreamMaxVolume(STREAM)
                        val target = VolumeMath.calculateReducedVolume(current, max, reducePercent)
                        if (target in 1 until current) {
                            savedVolume = current
                            audioManager.setStreamVolume(STREAM, target, 0)
                            appliedVolume = audioManager.getStreamVolume(STREAM)
                            applied = true
                        }
                        // Volume 1: nothing quieter than "faint" is possible without muting; leave it.
                    }
                }
                if (applied) activeMode = mode
            } catch (e: SecurityException) {
                Log.w(TAG, "Not allowed to change volume", e)
                applied = false
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to mute", e)
                applied = false
            }
        }
        if (applied && showToast) {
            toast(if (mode == MuteMode.REDUCE) "AdMute: ad detected, volume reduced" else "AdMute: ad detected, audio muted")
        }
        return applied
    }

    fun unmute(showToast: Boolean = false) {
        var restored = false
        synchronized(lock) {
            val mode = activeMode ?: return // nothing of ours to undo
            activeMode = null

            try {
                when (mode) {
                    MuteMode.MUTE -> {
                        // If the user already unmuted (or re-muted and unmuted) there is nothing to do.
                        if (audioManager.isStreamMute(STREAM)) {
                            audioManager.adjustStreamVolume(STREAM, AudioManager.ADJUST_UNMUTE, 0)
                        }
                        restored = true
                    }
                    MuteMode.DUCK, MuteMode.REDUCE -> {
                        // Restore only if still at the volume we set; otherwise the user changed it.
                        val now = audioManager.getStreamVolume(STREAM)
                        if (now == appliedVolume && savedVolume > now) {
                            audioManager.setStreamVolume(STREAM, savedVolume, 0)
                            restored = true
                        }
                    }
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Not allowed to change volume", e)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to unmute", e)
            } finally {
                clearLocked()
            }
        }
        if (restored && showToast) toast("AdMute: ad over, audio restored")
    }

    /**
     * True if the user turned the sound back up during an ad we silenced: the stream was unmuted
     * (MUTE) or the volume is now above the level we set (DUCK / REDUCE). When true, our hold is
     * dropped without touching the volume again, since the user is in control now.
     */
    fun userOverrode(): Boolean {
        synchronized(lock) {
            val mode = activeMode ?: return false
            val overrode = try {
                when (mode) {
                    // Only trust isStreamMute if it reported our mute in the first place
                    // (some TV ROMs never report a muted stream).
                    MuteMode.MUTE -> muteConfirmed && !audioManager.isStreamMute(STREAM)
                    MuteMode.DUCK, MuteMode.REDUCE ->
                        VolumeMath.isUserVolumeUp(appliedVolume, audioManager.getStreamVolume(STREAM))
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to read volume", e)
                false
            }
            if (overrode) {
                activeMode = null
                clearLocked()
            }
            return overrode
        }
    }

    private fun clearLocked() {
        savedVolume = 0
        appliedVolume = -1
        muteConfirmed = false
    }

    private fun isUserMuted(): Boolean =
        audioManager.isStreamMute(STREAM) || audioManager.getStreamVolume(STREAM) == 0

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show() }
    }

    private companion object {
        const val TAG = "AudioMuteController"
        const val STREAM = AudioManager.STREAM_MUSIC
    }
}
