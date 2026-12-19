package com.admute.tv.core

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/**
 * Mutes / unmutes or lowers the music stream on behalf of AdMute TV.
 *
 * It only restores audio that *it* silenced: if the user had already muted the TV (stream muted or
 * volume 0) when an ad was detected, nothing is changed and nothing is "unmuted" later. In
 * [MuteMode.REDUCE] (including 0%, "lower to 0") the previous volume is restored only if the
 * volume is still the level we set, so a volume change made by the user during the ad is respected.
 *
 * [userOverrode] reports when the user has turned the sound back up (volume up / unmute) during
 * an ad we silenced, so the coordinator can treat it like "Skip Mute".
 *
 * Every mute we apply is mirrored into [store] and cleared again when released, so
 * [recoverFromPreviousProcess] can restore audio left silenced by a process that was killed.
 *
 * Status toasts are rate-limited: at most one every [MIN_TOAST_GAP_MS], so a flapping ad break
 * can't stack up "Silenced" / "Sound restored" pop-ups.
 *
 * All public methods are thread-safe.
 */
class AudioMuteController(
    private val backend: AudioBackend,
    private val store: MuteRecoveryStore = MuteRecoveryStore.None,
    private val notify: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L }
) {

    private val lock = Any()

    /** Mode we are currently applying, or null when we have not silenced anything. */
    private var activeMode: MuteMode? = null
    private var savedVolume: Int = 0

    /** Volume we set (REDUCE), or -1 when unknown / not applicable. */
    private var appliedVolume: Int = -1

    /**
     * MUTE mode: whether the stream reported muted right after we muted it. Some TV ROMs never
     * report a muted stream, so when this is false we cannot trust `isStreamMute()` at all.
     */
    private var muteConfirmed = false

    /** When the last status toast was shown ([clock] time), or null if none yet. */
    private var lastToastMs: Long? = null

    /** The mode currently applied by us, or null. */
    val currentMode: MuteMode?
        get() = synchronized(lock) { activeMode }

    /**
     * True when the device reports fixed volume (typically HDMI-CEC passthrough to a receiver or
     * soundbar). Android then ignores volume / mute changes from apps, so AdMute cannot silence ads.
     */
    val isVolumeFixed: Boolean
        get() = try {
            backend.isVolumeFixed()
        } catch (e: RuntimeException) {
            false
        }

    /** True while some app is playing on the music stream (false if the query fails). */
    fun isMusicActive(): Boolean = try {
        backend.isMusicActive()
    } catch (e: RuntimeException) {
        false
    }

    /** Returns true if audio was actually changed (and will be restored by [unmute]). */
    fun mute(mode: MuteMode, reducePercent: Int = VolumeMath.DEFAULT_REDUCE_PERCENT, showToast: Boolean = false): Boolean {
        var applied = false
        synchronized(lock) {
            if (activeMode != null) return false // already holding a mute we created

            try {
                if (isUserMuted()) return false // user muted manually: leave it alone, and never undo it

                when (mode) {
                    MuteMode.MUTE -> {
                        backend.mute()
                        muteConfirmed = backend.isMuted()
                        appliedVolume = -1
                        applied = true
                    }
                    MuteMode.REDUCE -> {
                        val current = backend.volume()
                        val max = backend.maxVolume()
                        val target = VolumeMath.calculateReducedVolume(current, max, reducePercent)
                        // 0% lowers all the way to 0 (CEC soundbars that ignore mute).
                        if (target in 0 until current) {
                            savedVolume = current
                            backend.setVolume(target)
                            appliedVolume = backend.volume()
                            applied = true
                        }
                        // Above 0%, volume 1 can't get quieter without silencing it: leave it.
                    }
                }
                if (applied) {
                    activeMode = mode
                    persistLocked(mode)
                } else {
                    clearLocked()
                }
            } catch (e: SecurityException) {
                warn("Not allowed to change volume", e)
                applied = false
            } catch (e: RuntimeException) {
                warn("Failed to mute", e)
                applied = false
            }
        }
        if (applied && showToast) toast(if (mode == MuteMode.REDUCE) MSG_LOWERED else MSG_SILENCED)
        return applied
    }

    fun unmute(showToast: Boolean = false) {
        var restored = false
        synchronized(lock) {
            val mode = activeMode ?: return // nothing of ours to undo
            restored = restoreLocked(mode)
        }
        if (restored && showToast) toast(MSG_RESTORED)
    }

    /**
     * Restores audio silenced by an earlier process of this app that died while holding a mute
     * (crash, low-memory kill, force-stop). Uses the same rules as [unmute]: a user change made
     * since then is respected. Returns true if a leftover mute was found (and released).
     */
    fun recoverFromPreviousProcess(): Boolean {
        synchronized(lock) {
            if (activeMode != null) return false // this process already holds a mute
            val leftover = try {
                store.load()
            } catch (e: RuntimeException) {
                warn("Failed to read mute recovery state", e)
                null
            } ?: return false
            savedVolume = leftover.savedVolume
            appliedVolume = leftover.appliedVolume
            muteConfirmed = leftover.muteConfirmed
            restoreLocked(leftover.mode)
            return true
        }
    }

    /**
     * True if the user turned the sound back up during an ad we silenced: the stream was unmuted
     * (MUTE) or the volume is now above the level we set (REDUCE). When true, our hold is
     * dropped without touching the volume again, since the user is in control now.
     */
    fun userOverrode(): Boolean {
        synchronized(lock) {
            val mode = activeMode ?: return false
            val overrode = try {
                when (mode) {
                    // Only trust isStreamMute if it reported our mute in the first place
                    // (some TV ROMs never report a muted stream).
                    MuteMode.MUTE -> muteConfirmed && !backend.isMuted()
                    MuteMode.REDUCE ->
                        VolumeMath.isUserVolumeUp(appliedVolume, backend.volume())
                }
            } catch (e: RuntimeException) {
                warn("Failed to read volume", e)
                false
            }
            if (overrode) {
                activeMode = null
                clearLocked()
            }
            return overrode
        }
    }

    /** Undoes [mode] (call with [lock] held). Always drops our hold and the persisted state. */
    private fun restoreLocked(mode: MuteMode): Boolean {
        activeMode = null
        var restored = false
        try {
            when (mode) {
                MuteMode.MUTE -> {
                    // Unmute unless the stream reliably reports that the user already unmuted it.
                    // If our mute was never confirmed (ROMs where isStreamMute() is always false),
                    // always send ADJUST_UNMUTE, or the TV could stay muted forever.
                    if (!muteConfirmed || backend.isMuted()) backend.unmute()
                    restored = true
                }
                MuteMode.REDUCE -> {
                    // Restore only if still at the volume we set; otherwise the user changed it.
                    val now = backend.volume()
                    if (now == appliedVolume && savedVolume > now) {
                        backend.setVolume(savedVolume)
                        restored = true
                    }
                }
            }
        } catch (e: SecurityException) {
            warn("Not allowed to change volume", e)
        } catch (e: RuntimeException) {
            warn("Failed to unmute", e)
        } finally {
            clearLocked()
        }
        return restored
    }

    private fun persistLocked(mode: MuteMode) {
        try {
            store.save(MuteRecoveryState(mode, savedVolume, appliedVolume, muteConfirmed))
        } catch (e: RuntimeException) {
            warn("Failed to persist mute recovery state", e)
        }
    }

    private fun clearLocked() {
        savedVolume = 0
        appliedVolume = -1
        muteConfirmed = false
        try {
            store.clear()
        } catch (e: RuntimeException) {
            warn("Failed to clear mute recovery state", e)
        }
    }

    /** Shows [message] unless another status toast was shown less than [MIN_TOAST_GAP_MS] ago. */
    private fun toast(message: String) {
        val now = clock()
        synchronized(lock) {
            val last = lastToastMs
            if (last != null && now - last < MIN_TOAST_GAP_MS) return
            lastToastMs = now
        }
        notify(message)
    }

    private fun isUserMuted(): Boolean = backend.isMuted() || backend.volume() == 0

    private fun warn(message: String, e: Throwable) {
        try {
            Log.w(TAG, message, e)
        } catch (_: RuntimeException) {
            // android.util.Log is a stub in plain JVM unit tests.
        }
    }

    companion object {
        private const val TAG = "AudioMuteController"

        /** Minimum gap between two status toasts. */
        const val MIN_TOAST_GAP_MS = 5_000L

        // Status toasts never say "ad": the Accessibility detector must never read them as an ad label.
        const val MSG_SILENCED = "Silenced"
        const val MSG_LOWERED = "Volume lowered"
        const val MSG_RESTORED = "Sound restored"

        /** Controller over the device's real [AudioManager], toasting on the main thread. */
        fun create(context: Context, store: MuteRecoveryStore): AudioMuteController {
            val app = context.applicationContext ?: context
            val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val mainHandler = Handler(Looper.getMainLooper())
            return AudioMuteController(SystemAudioBackend(audioManager), store, notify = { message ->
                mainHandler.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
            })
        }
    }
}
