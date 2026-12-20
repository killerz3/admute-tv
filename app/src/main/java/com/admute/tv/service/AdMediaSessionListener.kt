package com.admute.tv.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.TextUtils
import android.util.Log
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.DetectionSource
import com.admute.tv.core.MediaSessionAdDetector
import com.admute.tv.core.MediaSessionSnapshot
import com.admute.tv.core.MediaSessionVerdict

/**
 * Zero-CPU ad detector: watches the active `MediaSession`s (YouTube TV and other players) and lets
 * [MediaSessionAdDetector] decide from their playback state when an ad is playing.
 *
 * It is a [NotificationListenerService] only because Notification access is what Android requires
 * for `MediaSessionManager.getActiveSessions()`; notifications themselves are ignored. Nothing is
 * polled: work happens only when a session's playback state or metadata changes, plus a 1 s
 * timer while a mute, an ad-pod hold or a pod tombstone (torn-down ad session) is pending, so a
 * tombstone still expires on time when no further callbacks arrive.
 *
 * Sessions of apps switched off in Monitored Apps (see `Prefs.isIgnoredPackage`) are dropped from
 * the detector on every update, so excluding an app stops MediaSession muting there too.
 */
class AdMediaSessionListener : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private val detector = MediaSessionAdDetector { AdMuteCoordinator.getMatcher(this) }
    private var sessionManager: MediaSessionManager? = null
    /** Watched sessions by token (`MediaSession.Token` implements equals / hashCode). */
    private val callbacks = HashMap<MediaSession.Token, Registered>()
    private var connected = false

    private class Registered(val key: String, val controller: MediaController, val callback: MediaController.Callback)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        handler.post { syncSessions(controllers.orEmpty()) }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!connected) return
            try {
                report(detector.tick(SystemClock.elapsedRealtime()))
                AdMuteCoordinator.checkTimeout(this@AdMediaSessionListener)
            } catch (t: Throwable) {
                Log.w(TAG, "MediaSession tick failed", t)
            }
            scheduleTickIfNeeded()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        detector.clear()
        AdMuteCoordinator.setServiceActive(this, DetectionSource.MEDIA_SESSION, true)
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        sessionManager = manager
        val component = ComponentName(this, AdMediaSessionListener::class.java)
        try {
            manager?.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
            syncSessions(manager?.getActiveSessions(component).orEmpty())
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification access not granted; MediaSession detector idle", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not watch media sessions", e)
        }
    }

    override fun onListenerDisconnected() {
        stopWork()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        stopWork()
        super.onDestroy()
    }

    private fun stopWork() {
        handler.removeCallbacksAndMessages(null)
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: RuntimeException) {
        }
        unregisterAll()
        detector.clear()
        lastLogged = null
        if (connected) {
            connected = false
            AdMuteCoordinator.setServiceActive(this, DetectionSource.MEDIA_SESSION, false)
        }
    }

    /** Registers a callback on every new controller and drops the ones that went away. */
    private fun syncSessions(controllers: List<MediaController>) {
        if (!connected) return
        val wanted = HashMap<MediaSession.Token, MediaController>()
        for (c in controllers) wanted[c.sessionToken] = c

        val gone = callbacks.keys.filter { it !in wanted }
        for (token in gone) {
            callbacks.remove(token)?.let { unregister(it) }
        }
        for ((token, controller) in wanted) {
            if (token in callbacks) continue
            val key = "${controller.packageName}#${Integer.toHexString(token.hashCode())}"
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = onUpdate(key, controller)
                override fun onMetadataChanged(metadata: MediaMetadata?) = onUpdate(key, controller)
                override fun onSessionDestroyed() {
                    callbacks.remove(token)?.let { unregister(it) }
                    report(detector.onSessionRemoved(key, SystemClock.elapsedRealtime()))
                }
            }
            try {
                controller.registerCallback(callback, handler)
                callbacks[token] = Registered(key, controller, callback)
                onUpdate(key, controller)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not watch ${controller.packageName}", e)
            }
        }
        report(detector.retainSessions(callbacks.values.map { it.key }.toSet(), SystemClock.elapsedRealtime()))
    }

    private fun onUpdate(key: String, controller: MediaController) {
        if (!connected) return
        try {
            if (AdMuteCoordinator.getPrefs(this).isIgnoredPackage(controller.packageName)) {
                // Excluded (or system) app: forget the session so it can never hold an ad state.
                report(detector.onSessionRemoved(key, SystemClock.elapsedRealtime(), keepPodHold = false))
                return
            }
            report(detector.onSnapshot(snapshotOf(key, controller)))
        } catch (t: Throwable) {
            Log.w(TAG, "MediaSession update failed", t)
        }
    }

    private fun snapshotOf(key: String, controller: MediaController): MediaSessionSnapshot {
        val state = controller.playbackState
        val metadata = controller.metadata
        return MediaSessionSnapshot(
            sessionKey = key,
            packageName = controller.packageName.orEmpty(),
            playbackState = state?.state ?: PlaybackState.STATE_NONE,
            actions = state?.actions ?: 0L,
            durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
            title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            subtitle = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
            timestampMs = SystemClock.elapsedRealtime()
        )
    }

    private fun report(verdict: MediaSessionVerdict) {
        logTransitions(verdict)
        AdMuteCoordinator.reportMediaSession(this, verdict)
        scheduleTickIfNeeded()
    }

    /**
     * Transition-only diagnostics for hardware QA (`adb logcat -s AdMute`; kept in R8 release builds):
     * a line when the verdict's ad state, package, reason or pod hold changes, on every content resume,
     * and for each pod tombstone event. Nothing is logged while the verdict stays the same.
     */
    private fun logTransitions(v: MediaSessionVerdict) {
        for (e in detector.drainEvents()) Log.i(LOG_TAG, "MediaSession $e")
        val key = LoggedState(v.inAd, v.packageName.takeIf { v.inAd }, v.reason, v.podHold)
        if (key == lastLogged && !v.contentResumed) return
        lastLogged = key
        Log.i(
            LOG_TAG,
            "MediaSession verdict inAd=${v.inAd} contentResumed=${v.contentResumed} playing=${v.isPlaying} " +
                "pkg=${v.packageName} reason=${v.reason} actions=${v.actions} durationMs=${v.durationMs} podHold=${v.podHold}"
        )
    }

    private data class LoggedState(val inAd: Boolean, val packageName: String?, val reason: String?, val podHold: Boolean)

    private var lastLogged: LoggedState? = null

    /** Ticks only while something time-based is pending (ad hold, mute hold); idle otherwise. */
    private fun scheduleTickIfNeeded() {
        handler.removeCallbacks(tick)
        if (!connected) return
        val status = AdMuteCoordinator.status.value
        if (detector.hasPendingTimers || status.currentlyMuted || status.skipActive) {
            handler.postDelayed(tick, TICK_MS)
        }
    }

    private fun unregister(r: Registered) {
        try {
            r.controller.unregisterCallback(r.callback)
        } catch (_: RuntimeException) {
        }
    }

    private fun unregisterAll() {
        for (r in callbacks.values) unregister(r)
        callbacks.clear()
    }

    companion object {
        private const val TAG = "AdMediaSessionListener"
        private const val TICK_MS = 1000L
        /** Shared, release-visible QA log tag: `adb logcat -s AdMute`. */
        const val LOG_TAG = "AdMute"

        /** True if this listener is listed in Settings.Secure `enabled_notification_listeners`. */
        fun isEnabledInSettings(context: Context): Boolean {
            val enabled = try {
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            } catch (t: Throwable) {
                null
            }
            if (enabled.isNullOrEmpty()) return false
            val self = ComponentName(context.packageName, AdMediaSessionListener::class.java.name)
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component != null && component == self) return true
            }
            return false
        }
    }
}
