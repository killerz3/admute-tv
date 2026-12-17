package com.admute.tv.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Snapshot of the whole app state, observed by the UI. */
data class AdMuteStatus(
    val masterEnabled: Boolean = true,
    val accessibilityActive: Boolean = false,
    val ocrActive: Boolean = false,
    val currentlyMuted: Boolean = false,
    val lastMatchedText: String? = null,
    val lastMatchSource: DetectionSource? = null,
    val lastMatchReason: String? = null,
    val adsMutedCount: Int = 0,
    /** The user skipped the current ad break: ads are still showing but are not muted. */
    val skipActive: Boolean = false,
    /** How audio is being silenced right now (null when AdMute is not holding the audio). */
    val audioMode: MuteMode? = null,
    /** Last "Never Mute" rule that blocked an ad match. */
    val lastIgnoredRule: String? = null,
    val skipOverlayEnabled: Boolean = false,
    val overlayPosition: OverlayPosition = OverlayPosition.DEFAULT
)

/**
 * Process-wide hub shared by the accessibility service, the OCR service and the UI.
 *
 * Detection services call [reportScan] with every scan result; the coordinator feeds the
 * [MuteStateMachine], applies the resulting action through [AudioMuteController] and publishes
 * an [AdMuteStatus] for the UI. All entry points are thread-safe.
 */
object AdMuteCoordinator {

    private val lock = Any()
    private val _status = MutableStateFlow(AdMuteStatus())
    val status: StateFlow<AdMuteStatus> = _status.asStateFlow()

    private val machine = MuteStateMachine()
    private var initialized = false
    private lateinit var prefs: Prefs
    private lateinit var matcher: AdMatcher
    private var scanConfig = ScanConfig()
    private var ignoreScope = IgnoreRules.Scope.DEFAULT
    private lateinit var audio: AudioMuteController
    private lateinit var appContext: Context

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** Last overlay state handed to [SkipOverlayHost]; only changes are posted to the main thread. */
    private var overlayState: OverlayState = OverlayState.HIDDEN

    /**
     * Shows / hides the optional Skip-Mute pill. Installed by the app (see
     * `com.admute.tv.service.SkipMuteOverlay`) so `core/` stays free of WindowManager code.
     * Always invoked on the main thread.
     */
    interface SkipOverlayHost {
        fun show(context: Context, mode: MuteMode, position: OverlayPosition)
        fun hide()
    }

    private var overlayHost: SkipOverlayHost? = null

    /** Installs the overlay implementation (idempotent) and applies the current state to it. */
    fun installOverlayHost(context: Context, host: SkipOverlayHost) {
        synchronized(lock) {
            ensureInitLocked(context)
            if (overlayHost === host) return
            overlayHost = host
            syncOverlayLocked(force = true)
        }
    }

    fun init(context: Context) {
        synchronized(lock) { ensureInitLocked(context) }
    }

    fun getPrefs(context: Context): Prefs = synchronized(lock) {
        ensureInitLocked(context)
        prefs
    }

    fun getMatcher(context: Context): AdMatcher = synchronized(lock) {
        ensureInitLocked(context)
        matcher
    }

    /** Current scan-zone settings (cached snapshot, refreshed by [reloadConfig]). */
    fun getScanConfig(context: Context): ScanConfig = synchronized(lock) {
        ensureInitLocked(context)
        scanConfig
    }

    /** "Never Mute" scope for detection passes (cached snapshot, refreshed by [reloadConfig]). */
    fun getIgnoreScope(context: Context): IgnoreRules.Scope = synchronized(lock) {
        ensureInitLocked(context)
        ignoreScope
    }

    /** Starts a detection pass with the current matcher and "Never Mute" scope. */
    fun newScanPass(context: Context): ScanPass = synchronized(lock) {
        ensureInitLocked(context)
        ScanPass(matcher, ignoreScope)
    }

    /** Re-read preferences (keywords, thresholds, master switch). Call after the user changes settings. */
    fun reloadConfig(context: Context) {
        synchronized(lock) {
            ensureInitLocked(context)
            applyConfigLocked()
            if (!prefs.masterEnabled) releaseLocked()
            publishLocked()
            // Re-apply even if unchanged: the overlay permission may have just been granted.
            syncOverlayLocked(force = true)
        }
    }

    /**
     * Number of AdMute's own activities currently resumed. While any is in the foreground, Screen
     * OCR must not act on what it reads (it would see our own settings, pill and toasts).
     */
    @Volatile private var appUiResumedCount = 0

    /** Call from every AdMute activity's onResume(). */
    fun onAppActivityResumed() {
        synchronized(lock) { appUiResumedCount++ }
    }

    /** Call from every AdMute activity's onPause(). */
    fun onAppActivityPaused() {
        synchronized(lock) { appUiResumedCount = (appUiResumedCount - 1).coerceAtLeast(0) }
    }

    /** True while one of AdMute's own screens is in the foreground. */
    val isAppUiInForeground: Boolean
        get() = appUiResumedCount > 0

    /** True when the device reports fixed volume, so Android ignores app volume / mute changes. */
    fun isVolumeFixed(context: Context): Boolean {
        val controller = synchronized(lock) {
            ensureInitLocked(context)
            audio
        }
        return controller.isVolumeFixed
    }

    fun setServiceActive(context: Context, source: DetectionSource, active: Boolean) {
        synchronized(lock) {
            ensureInitLocked(context)
            _status.update {
                when (source) {
                    DetectionSource.ACCESSIBILITY -> it.copy(accessibilityActive = active)
                    DetectionSource.OCR -> it.copy(ocrActive = active)
                }
            }
            // Never leave the TV silent because the detector that muted it went away.
            val s = _status.value
            if (!active && !s.accessibilityActive && !s.ocrActive) releaseLocked() else publishLocked()
        }
    }

    fun reportScan(context: Context, source: DetectionSource, match: MatchResult) {
        synchronized(lock) {
            ensureInitLocked(context)
            if (!prefs.masterEnabled) {
                if (machine.isCurrentlyMuted()) releaseLocked()
                return
            }

            val now = SystemClock.elapsedRealtime()
            checkUserOverrideLocked(now)
            val action = machine.onScanResult(source, match, now)
            applyActionLocked(action)

            publishLocked()
            _status.update { s ->
                var next = s
                if (match.suppressedBy != null) next = next.copy(lastIgnoredRule = match.suppressedBy)
                if (match.matched) {
                    next = next.copy(
                        lastMatchedText = match.matchedText,
                        lastMatchSource = source,
                        lastMatchReason = match.reason
                    )
                }
                if (action == MuteAction.MUTE) {
                    next = next.copy(adsMutedCount = next.adsMutedCount + 1)
                }
                next
            }
        }
    }

    /** Lets the hold timer expire even when no new scan results arrive. */
    fun checkTimeout(context: Context) {
        synchronized(lock) {
            ensureInitLocked(context)
            if (!machine.isCurrentlyMuted() && !machine.isSkipActive()) return
            val now = SystemClock.elapsedRealtime()
            checkUserOverrideLocked(now)
            val action = machine.evaluateTimeout(now)
            applyActionLocked(action)
            publishLocked()
        }
    }

    /**
     * "Skip Mute": restore audio now and keep it on for the rest of the current ad break (unlike a
     * plain unmute, which the next scan would undo). The next ad break mutes normally.
     */
    fun skipCurrentMute(context: Context) {
        synchronized(lock) {
            ensureInitLocked(context)
            machine.skipCurrentAd(SystemClock.elapsedRealtime())
            audio.unmute(false)
            publishLocked()
        }
    }

    /** Immediately restore audio and clear all debounce state. */
    fun forceUnmute(context: Context) {
        synchronized(lock) {
            ensureInitLocked(context)
            releaseLocked()
        }
    }

    // --- internals (call with [lock] held) ---

    /** Volume up / unmute by the user during a muted ad counts as "Skip Mute" for this break. */
    private fun checkUserOverrideLocked(now: Long) {
        if (machine.isCurrentlyMuted() && audio.userOverrode()) {
            machine.skipCurrentAd(now)
        }
    }

    private fun publishLocked() {
        _status.update {
            it.copy(
                masterEnabled = prefs.masterEnabled,
                currentlyMuted = machine.isCurrentlyMuted(),
                skipActive = machine.isSkipActive(),
                audioMode = audio.currentMode,
                skipOverlayEnabled = prefs.skipOverlayEnabled,
                overlayPosition = prefs.overlayPosition
            )
        }
        syncOverlayLocked()
    }

    /**
     * The pill is wanted only while AdMute itself is holding the audio down for an ad, the user
     * enabled it, auto-mute is on and at least one detector runs. Permission is checked by the host.
     */
    private fun syncOverlayLocked(force: Boolean = false) {
        val s = _status.value
        val mode = audio.currentMode
        val wanted = if (
            prefs.skipOverlayEnabled && s.masterEnabled && machine.isCurrentlyMuted() && mode != null &&
            (s.accessibilityActive || s.ocrActive)
        ) {
            OverlayState(true, mode, prefs.overlayPosition)
        } else {
            OverlayState.HIDDEN
        }
        if (!force && wanted == overlayState) return
        overlayState = wanted
        val host = overlayHost ?: return
        val ctx = appContext
        mainHandler.post {
            try {
                if (wanted.visible && wanted.mode != null) host.show(ctx, wanted.mode, wanted.position) else host.hide()
            } catch (t: Throwable) {
                Log.w(TAG, "Skip overlay update failed", t)
            }
        }
    }

    private data class OverlayState(
        val visible: Boolean,
        val mode: MuteMode?,
        val position: OverlayPosition
    ) {
        companion object {
            val HIDDEN = OverlayState(false, null, OverlayPosition.DEFAULT)
        }
    }

    private const val TAG = "AdMuteCoordinator"

    private fun ensureInitLocked(context: Context) {
        if (initialized) return
        val app = context.applicationContext ?: context
        appContext = app
        prefs = Prefs(app)
        audio = AudioMuteController.create(app, prefs.muteRecoveryStore)
        // A previous process may have died (crash, low-memory kill, force-stop) while it held a
        // mute: give the user their sound back before anything else happens.
        if (audio.recoverFromPreviousProcess()) Log.i(TAG, "Restored audio left muted by a previous process")
        applyConfigLocked()
        initialized = true
        publishLocked()
    }

    private fun applyConfigLocked() {
        val ignore = prefs.ignoreRules
        matcher = AdMatcher(prefs.customKeywords, prefs.matchStandaloneAnywhere, ignore.words, ignore.phrases)
        ignoreScope = prefs.ignoreScope
        scanConfig = prefs.scanConfig
        machine.updateConfig(prefs.hitsToMute, prefs.unmuteDelayMs)
    }

    private fun applyActionLocked(action: MuteAction) {
        when (action) {
            MuteAction.MUTE -> audio.mute(prefs.muteMode, prefs.reduceVolumePercent, prefs.showStatusToast)
            MuteAction.UNMUTE -> audio.unmute(prefs.showStatusToast)
            MuteAction.NONE -> Unit
        }
    }

    private fun releaseLocked() {
        machine.reset()
        audio.unmute(false)
        if (initialized) publishLocked()
    }
}
