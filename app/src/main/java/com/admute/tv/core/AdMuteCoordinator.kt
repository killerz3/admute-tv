package com.admute.tv.core

import android.content.Context
import android.content.pm.PackageManager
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
    /** The MediaSession (Notification access) listener is connected. */
    val mediaSessionActive: Boolean = false,
    /** The MediaSession detector currently reports an ad. */
    val mediaSessionInAd: Boolean = false,
    val currentlyMuted: Boolean = false,
    val lastMatchedText: String? = null,
    val lastMatchSource: DetectionSource? = null,
    val lastMatchReason: String? = null,
    /** Ad breaks silenced this session (re-mutes within the same break are not counted again). */
    val adsMutedCount: Int = 0,
    /** "Skip Ad" buttons pressed by Auto-Skip this session. */
    val adsSkippedCount: Int = 0,
    /** The user skipped the current ad break: ads are still showing but are not muted. */
    val skipActive: Boolean = false,
    /** How audio is being silenced right now (null when AdMute is not holding the audio). */
    val audioMode: MuteMode? = null,
    /** Last "Never Mute" rule that blocked an ad match. */
    val lastIgnoredRule: String? = null,
    val skipOverlayEnabled: Boolean = false,
    val overlayPosition: OverlayPosition = OverlayPosition.DEFAULT,
    /** "Pause for 30 min" deadline (wall-clock epoch ms), or 0 when protection is not paused. */
    val snoozedUntilEpochMs: Long = 0L,
    /** A 2-second Test Mute is holding the audio right now. */
    val testingAudio: Boolean = false,
    /** Last [ActivityLog.DEFAULT_CAPACITY] ad events, newest first. */
    val recentActivity: List<ActivityEntry> = emptyList()
) {
    val snoozed: Boolean get() = snoozedUntilEpochMs > 0L
}

/** Outcome of [AdMuteCoordinator.runTestMute]. */
enum class TestMuteResult {
    /** Audio is silenced / lowered for [AdMuteCoordinator.TEST_MUTE_MS], then restored. */
    STARTED,

    /** A test is already running, or AdMute is holding the audio for a real ad. */
    BUSY,

    /** Nothing to change: the TV is already muted / at volume 0, or the volume can't go lower. */
    UNCHANGED
}

/**
 * Process-wide hub shared by the Accessibility service, the MediaSession listener and the UI.
 *
 * The Accessibility detector calls [reportScan] with every scan result and the MediaSession
 * listener calls [reportMediaSession] with every playback verdict; the coordinator feeds the
 * [MuteStateMachine], applies the resulting action through [AudioMuteController] and publishes
 * an [AdMuteStatus] for the UI. All entry points are thread-safe.
 *
 * It also owns the v1.2.0 extras: the in-memory Recent Activity log ([ActivityLog]), the 2-second
 * Test Mute ([runTestMute]) and "Pause for 30 min" ([pauseFor] / [resumeFromPause], backed by
 * [SnoozeController]). While paused, neither detector mutes and Auto-Skip stays off.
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
    private lateinit var snooze: SnoozeController

    private val activityLog = ActivityLog()
    /** Log entry of the current / most recent muted ad break (reopened by a break continuation). */
    private var currentEntryId: Long? = null
    /** elapsedRealtime when the current mute started, or -1 while not muted. */
    private var mutedSinceMs = -1L
    /** Muted time of the current entry before [mutedSinceMs] (a break can mute more than once). */
    private var mutedAccumMs = 0L
    /** elapsedRealtime when the last muted break ended, or -1. */
    private var lastBreakEndMs = -1L
    private val appLabels = HashMap<String, String>()

    /** A Test Mute is holding the audio (see [runTestMute]). */
    private var testing = false
    private val testEnd = object : Runnable {
        override fun run() {
            synchronized(lock) {
                if (!testing) return
                testing = false
                // A real ad that started meanwhile keeps the audio; its own unmute restores it.
                if (!machine.isCurrentlyMuted()) audio.unmute(false)
                publishLocked()
            }
        }
    }

    /** Fires when a pause runs out so the UI and overlay update without waiting for a scan. */
    private val snoozeWake = object : Runnable {
        override fun run() {
            synchronized(lock) {
                if (!initialized) return
                if (snooze.isSnoozed()) scheduleSnoozeWakeLocked()
                publishLocked()
            }
        }
    }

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
            // A running Test Mute is left alone: it must work even with Auto-Mute off.
            if (!protectionActiveLocked() && !testing) releaseLocked()
            publishLocked()
            // Re-apply even if unchanged: the overlay permission may have just been granted.
            syncOverlayLocked(force = true)
        }
    }

    /**
     * True when ads may be muted / skipped right now: Auto-Mute is on and protection is not paused.
     * The detectors check this before scanning / auto-skipping.
     */
    fun isProtectionActive(context: Context): Boolean = synchronized(lock) {
        ensureInitLocked(context)
        protectionActiveLocked()
    }

    /**
     * "Pause for 30 min": releases any mute (or Test Mute) now, then suppresses all muting and
     * Auto-Skip until the returned wall-clock deadline. Survives app restarts (stored in [Prefs]).
     */
    fun pauseFor(context: Context, durationMs: Long = SnoozeController.DEFAULT_PAUSE_MS): Long {
        synchronized(lock) {
            ensureInitLocked(context)
            val until = snooze.pause(durationMs)
            releaseLocked()
            scheduleSnoozeWakeLocked()
            publishLocked()
            return until
        }
    }

    /** Ends a pause early: protection is back immediately. */
    fun resumeFromPause(context: Context) {
        synchronized(lock) {
            ensureInitLocked(context)
            snooze.resume()
            mainHandler.removeCallbacks(snoozeWake)
            publishLocked()
        }
    }

    /**
     * Applies the selected Audio Action (Mute, or Reduce at [Prefs.reduceVolumePercent]) for
     * [TEST_MUTE_MS], then restores audio on a main-thread timer. Works with the detectors off.
     * A real ad that starts during the test takes over the hold (the test timer then leaves it).
     */
    fun runTestMute(context: Context): TestMuteResult {
        synchronized(lock) {
            ensureInitLocked(context)
            if (testing || machine.isCurrentlyMuted() || audio.currentMode != null) return TestMuteResult.BUSY
            if (!audio.mute(prefs.muteMode, prefs.reduceVolumePercent, showToast = false)) {
                return TestMuteResult.UNCHANGED
            }
            testing = true
            mainHandler.removeCallbacks(testEnd)
            mainHandler.postDelayed(testEnd, TEST_MUTE_MS)
            publishLocked()
            return TestMuteResult.STARTED
        }
    }

    /** Clears Recent Activity. */
    fun clearActivityLog(context: Context) {
        synchronized(lock) {
            ensureInitLocked(context)
            activityLog.clear()
            currentEntryId = null
            mutedAccumMs = 0L
            publishLocked()
        }
    }

    /** Last MediaSession verdict: some session is playing / in an ad. */
    private var mediaSessionPlaying = false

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
                    DetectionSource.MEDIA_SESSION -> it.copy(mediaSessionActive = active)
                }
            }
            if (source == DetectionSource.MEDIA_SESSION && !active) {
                // The listener is gone: its ad / playback state no longer holds anything.
                mediaSessionPlaying = false
                _status.update { it.copy(mediaSessionInAd = false) }
                applyActionLocked(machine.onScanResult(source, MatchResult.NO_MATCH, SystemClock.elapsedRealtime()))
            }
            // Never leave the TV silent because the detector that muted it went away.
            val s = _status.value
            if (!active && !s.accessibilityActive && !s.mediaSessionActive) releaseLocked() else publishLocked()
        }
    }

    /**
     * One Accessibility scan result. With the Playback-Only Guard on, a match while nothing is
     * playing (browse / home screens) is treated as no match, so it never mutes and a held mute
     * runs out normally when the user leaves playback. [packageName] (the foreground app) is only
     * used for Recent Activity.
     */
    fun reportScan(context: Context, source: DetectionSource, match: MatchResult, packageName: String? = null) {
        synchronized(lock) {
            ensureInitLocked(context)
            if (!protectionActiveLocked()) {
                if (machine.isCurrentlyMuted()) releaseLocked() else publishLocked()
                return
            }

            val effective = if (match.matched && !playbackAllowsMuteLocked()) MatchResult.NO_MATCH else match
            val now = SystemClock.elapsedRealtime()
            checkUserOverrideLocked(now)
            val action = machine.onScanResult(source, effective, now)
            applyActionLocked(action, source, packageName, describe(effective))

            publishLocked()
            recordMatchLocked(source, effective, match.suppressedBy, action)
        }
    }

    /**
     * One MediaSession verdict (see [MediaSessionAdDetector]). [MediaSessionVerdict.contentResumed]
     * restores audio immediately; while [MediaSessionVerdict.inAd] is true no Accessibility miss can
     * unmute.
     */
    fun reportMediaSession(context: Context, verdict: MediaSessionVerdict) {
        synchronized(lock) {
            ensureInitLocked(context)
            mediaSessionPlaying = verdict.isPlaying
            _status.update { it.copy(mediaSessionInAd = verdict.inAd) }
            val source = DetectionSource.MEDIA_SESSION
            if (!protectionActiveLocked()) {
                // Auto-Mute is off or paused: never mute, and make sure nothing we silenced stays silent.
                applyActionLocked(machine.onScanResult(source, MatchResult.NO_MATCH, SystemClock.elapsedRealtime()))
                if (machine.isCurrentlyMuted()) releaseLocked() else publishLocked()
                return
            }

            val now = SystemClock.elapsedRealtime()
            checkUserOverrideLocked(now)
            val match = if (verdict.inAd) {
                MatchResult(matched = true, matchedText = verdict.packageName ?: MEDIA_SESSION_LABEL, reason = verdict.reason)
            } else {
                MatchResult.NO_MATCH
            }
            val action = if (verdict.contentResumed && !verdict.inAd) {
                machine.onContentResumed(source, now)
            } else {
                machine.onScanResult(source, match, now)
            }
            applyActionLocked(action, source, verdict.packageName, verdict.reason ?: MEDIA_SESSION_REASON)
            publishLocked()
            recordMatchLocked(source, match, null, action)
        }
    }

    /**
     * Auto-Skip pressed a "Skip Ad" button labelled [label] in [packageName]. Flags the current ad
     * break in Recent Activity, or logs a standalone skip if nothing was muted.
     */
    fun recordAdSkipped(context: Context, packageName: String? = null, label: String? = null) {
        synchronized(lock) {
            ensureInitLocked(context)
            val now = SystemClock.elapsedRealtime()
            val id = currentEntryId
            val inBreak = machine.isCurrentlyMuted() || machine.isSkipActive() ||
                (lastBreakEndMs >= 0L && now - lastBreakEndMs < SKIP_LINK_WINDOW_MS)
            if (id == null || !inBreak || !activityLog.markSkipped(id)) {
                val reason = if (label.isNullOrBlank()) SKIP_REASON else "$SKIP_REASON: \"$label\""
                activityLog.recordSkip(System.currentTimeMillis(), packageName, appLabelLocked(packageName), DetectionSource.ACCESSIBILITY, reason)
            }
            _status.update { it.copy(adsSkippedCount = it.adsSkippedCount + 1) }
            publishLocked()
        }
    }

    /** True if media is playing (music stream active, or a MediaSession playing / in an ad). */
    fun isPlaybackActive(context: Context): Boolean = synchronized(lock) {
        ensureInitLocked(context)
        isPlaybackActiveLocked()
    }

    /** True while an ad is known to be on: MediaSession reports one, or AdMute is muting / skipping one. */
    fun isAdActive(context: Context): Boolean = synchronized(lock) {
        ensureInitLocked(context)
        machine.isMediaSessionInAd() || machine.isCurrentlyMuted() || machine.isSkipActive()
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
            val now = SystemClock.elapsedRealtime()
            machine.skipCurrentAd(now)
            audio.unmute(false)
            onBreakUnmutedLocked(now)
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

    private fun protectionActiveLocked(): Boolean = snooze.allowsMuting(prefs.masterEnabled)

    private fun scheduleSnoozeWakeLocked() {
        mainHandler.removeCallbacks(snoozeWake)
        val left = snooze.remainingMs()
        if (left > 0L) mainHandler.postDelayed(snoozeWake, left + SNOOZE_WAKE_SLACK_MS)
    }

    /** Short "why" for Recent Activity from an Accessibility match. */
    private fun describe(match: MatchResult): String =
        match.reason?.takeIf { it.isNotBlank() }
            ?: match.matchedText?.takeIf { it.isNotBlank() }?.let { "\"${it.take(40)}\"" }
            ?: ACCESSIBILITY_REASON

    /** Display name of [packageName] (cached), or the package name if it can't be resolved. */
    private fun appLabelLocked(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        appLabels[packageName]?.let { return it }
        val label = try {
            val pm = appContext.packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        } ?: packageName
        if (appLabels.size > MAX_LABEL_CACHE) appLabels.clear()
        appLabels[packageName] = label
        return label
    }

    /** A mute was applied: start a Recent Activity entry, or reopen it for a break continuation. */
    private fun onBreakMutedLocked(source: DetectionSource, packageName: String?, reason: String, now: Long) {
        if (mutedSinceMs >= 0L) return // already counting this mute
        val id = currentEntryId
        if (machine.isBreakContinuation() && id != null && activityLog.updateDuration(id, ActivityEntry.ONGOING)) {
            // Same ad break muted again: keep adding to its duration.
        } else {
            currentEntryId = activityLog.startBreak(System.currentTimeMillis(), packageName, appLabelLocked(packageName), source, reason)
            mutedAccumMs = 0L
        }
        mutedSinceMs = now
    }

    /** The mute ended (unmute, Skip Mute, release, user override): store the break's duration. */
    private fun onBreakUnmutedLocked(now: Long) {
        if (mutedSinceMs < 0L) return
        mutedAccumMs += (now - mutedSinceMs).coerceAtLeast(0L)
        mutedSinceMs = -1L
        lastBreakEndMs = now
        currentEntryId?.let { activityLog.updateDuration(it, mutedAccumMs) }
    }

    private fun isPlaybackActiveLocked(): Boolean =
        PlaybackGate.isPlaybackActive(audio.isMusicActive(), mediaSessionPlaying, machine.isMediaSessionInAd())

    private fun playbackAllowsMuteLocked(): Boolean =
        !prefs.requireActivePlayback || isPlaybackActiveLocked()

    private fun recordMatchLocked(source: DetectionSource, match: MatchResult, suppressedBy: String?, action: MuteAction) {
        _status.update { s ->
            var next = s
            if (suppressedBy != null) next = next.copy(lastIgnoredRule = suppressedBy)
            if (match.matched) {
                next = next.copy(
                    lastMatchedText = match.matchedText,
                    lastMatchSource = source,
                    lastMatchReason = match.reason
                )
            }
            // A re-mute inside the same ad break is not a new ad.
            if (action == MuteAction.MUTE && !machine.isBreakContinuation()) {
                next = next.copy(adsMutedCount = next.adsMutedCount + 1)
            }
            next
        }
    }

    /** Volume up / unmute by the user during a muted ad counts as "Skip Mute" for this break. */
    private fun checkUserOverrideLocked(now: Long) {
        if (machine.isCurrentlyMuted() && audio.userOverrode()) {
            machine.skipCurrentAd(now)
            onBreakUnmutedLocked(now)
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
                overlayPosition = prefs.overlayPosition,
                snoozedUntilEpochMs = snooze.snoozedUntil(),
                testingAudio = testing,
                recentActivity = activityLog.entries()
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
            (s.accessibilityActive || s.mediaSessionActive)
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

    /** How long [runTestMute] holds the audio. */
    const val TEST_MUTE_MS = 2_000L

    private const val TAG = "AdMuteCoordinator"
    /** Release-visible QA log tag shared with the MediaSession listener (`adb logcat -s AdMute`). */
    private const val QA_LOG_TAG = "AdMute"
    private const val MEDIA_SESSION_LABEL = "Media playback"
    private const val MEDIA_SESSION_REASON = "Seek disabled"
    private const val ACCESSIBILITY_REASON = "On-screen label"
    private const val SKIP_REASON = "Auto-Skip"
    /** An Auto-Skip this soon after a muted break ended still belongs to that break. */
    private const val SKIP_LINK_WINDOW_MS = 10_000L
    private const val SNOOZE_WAKE_SLACK_MS = 250L
    private const val MAX_LABEL_CACHE = 64

    private fun ensureInitLocked(context: Context) {
        if (initialized) return
        val app = context.applicationContext ?: context
        appContext = app
        prefs = Prefs(app)
        snooze = SnoozeController(prefs.snoozeStore)
        audio = AudioMuteController.create(app, prefs.muteRecoveryStore)
        // A previous process may have died (crash, low-memory kill, force-stop) while it held a
        // mute: give the user their sound back before anything else happens.
        if (audio.recoverFromPreviousProcess()) Log.i(TAG, "Restored audio left muted by a previous process")
        applyConfigLocked()
        initialized = true
        if (snooze.isSnoozed()) scheduleSnoozeWakeLocked()
        publishLocked()
    }

    private fun applyConfigLocked() {
        val ignore = prefs.ignoreRules
        matcher = AdMatcher(prefs.customKeywords, prefs.matchStandaloneAnywhere, ignore.words, ignore.phrases)
        ignoreScope = prefs.ignoreScope
        scanConfig = prefs.scanConfig
        machine.updateConfig(prefs.hitsToMute, prefs.unmuteDelayMs)
    }

    private fun applyActionLocked(
        action: MuteAction,
        source: DetectionSource = DetectionSource.ACCESSIBILITY,
        packageName: String? = null,
        reason: String = ACCESSIBILITY_REASON
    ) {
        val now = SystemClock.elapsedRealtime()
        when (action) {
            MuteAction.MUTE -> {
                Log.i(QA_LOG_TAG, "MUTE source=$source pkg=$packageName reason=$reason mode=${prefs.muteMode}")
                // A real ad takes over from a Test Mute: the audio is already down, keep it.
                if (testing) cancelTestLocked()
                // A continuation of the same ad break is silenced again without a second toast.
                audio.mute(
                    prefs.muteMode,
                    prefs.reduceVolumePercent,
                    prefs.showStatusToast && !machine.isBreakContinuation()
                )
                onBreakMutedLocked(source, packageName, reason, now)
            }
            MuteAction.UNMUTE -> {
                Log.i(QA_LOG_TAG, "UNMUTE (audio restored)")
                audio.unmute(prefs.showStatusToast)
                onBreakUnmutedLocked(now)
            }
            MuteAction.NONE -> Unit
        }
    }

    /** Stops the Test Mute timer without touching the audio. */
    private fun cancelTestLocked() {
        testing = false
        mainHandler.removeCallbacks(testEnd)
    }

    private fun releaseLocked() {
        machine.reset()
        cancelTestLocked()
        audio.unmute(false)
        onBreakUnmutedLocked(SystemClock.elapsedRealtime())
        if (initialized) publishLocked()
    }
}
