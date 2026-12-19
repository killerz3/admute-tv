package com.admute.tv.core

/**
 * Where a detection came from. [ACCESSIBILITY] is a scanner (results arrive every scan and are
 * debounced by `hitsToMute`); [MEDIA_SESSION] is a level signal (one update per playback change).
 */
enum class DetectionSource { ACCESSIBILITY, MEDIA_SESSION }

enum class MuteAction { NONE, MUTE, UNMUTE }

/**
 * How audio is silenced during an ad. Stored by [name] in [Prefs].
 *
 * The old third mode ("lower to 0", stored as `"DUCK"`) is now [REDUCE] at 0%: [fromName] maps the
 * legacy name to [REDUCE] so saved settings and crash-recovery records still load, and [Prefs]
 * migrates the stored setting to REDUCE with `reduceVolumePercent = 0`.
 */
enum class MuteMode {
    /** Full stream mute (ADJUST_MUTE / ADJUST_UNMUTE). */
    MUTE,

    /**
     * Lower the volume to a percentage of the current level (0% = volume 0, for CEC soundbars
     * that ignore mute) and restore it afterwards.
     */
    REDUCE;

    fun next(): MuteMode = values()[(ordinal + 1) % values().size]

    companion object {
        val DEFAULT = MUTE

        /** Stored name of the retired "lower to 0" mode. */
        const val LEGACY_LOWER_TO_ZERO_NAME = "DUCK"

        fun fromName(name: String?): MuteMode? =
            if (name == LEGACY_LOWER_TO_ZERO_NAME) REDUCE else values().firstOrNull { it.name == name }
    }
}

/**
 * Pure (Android-free) state machine turning detection results into mute / unmute actions.
 *
 * - Accessibility muting is debounced: it needs [hitsToMute] consecutive positive scans (a negative
 *   scan resets its streak). MediaSession reports are authoritative and mute on the first report.
 * - Once muted, the mute is held until [unmuteDelayMs] have passed since the last positive match
 *   from ANY source, so ad-text flicker between scans does not cause audio pumping. While the
 *   MediaSession detector reports an ad ([isMediaSessionInAd]) the hold never expires, so an
 *   Accessibility miss can't unmute in the middle of a YouTube ad.
 * - [onContentResumed]: the MediaSession detector saw real content resume, so audio comes back at
 *   once (no hold, no dialogue cut off). Stale Accessibility hits are ignored for
 *   [RESUME_GRACE_MS] afterwards.
 * - A mute that starts within [BREAK_CONTINUATION_WINDOW_MS] of the last unmute is still applied,
 *   but flagged as a continuation of the same ad break ([isBreakContinuation]), so the caller
 *   doesn't count it as a new ad or toast again.
 * - [skipCurrentAd] unmutes and suppresses re-muting for the rest of the current ad break: while
 *   ads keep being detected nothing is muted; once [unmuteDelayMs] pass without a positive match
 *   (or content resumes) the suppression clears, so the next ad break mutes normally.
 *
 * All methods take the current time explicitly so tests do not need a clock. Thread-safe.
 */
class MuteStateMachine(hitsToMute: Int = 1, unmuteDelayMs: Long = 3000L) {

    private var requiredHits: Int = hitsToMute.coerceAtLeast(1)
    private var holdMs: Long = unmuteDelayMs.coerceAtLeast(0L)

    private var muted = false
    private var skipped = false
    private var hasPositive = false
    private var lastPositiveMs = 0L
    private val streak = IntArray(DetectionSource.values().size)

    private var mediaSessionInAd = false
    private var hasUnmuted = false
    private var lastUnmuteMs = 0L
    private var resumeGraceUntilMs = Long.MIN_VALUE
    private var continuation = false

    @Synchronized
    fun updateConfig(hitsToMute: Int, unmuteDelayMs: Long) {
        requiredHits = hitsToMute.coerceAtLeast(1)
        holdMs = unmuteDelayMs.coerceAtLeast(0L)
    }

    @Synchronized
    fun isCurrentlyMuted(): Boolean = muted

    /** True while the user has skipped the current ad break (see [skipCurrentAd]). */
    @Synchronized
    fun isSkipActive(): Boolean = skipped

    /** True while the MediaSession detector reports an ad. */
    @Synchronized
    fun isMediaSessionInAd(): Boolean = mediaSessionInAd

    /**
     * True when the most recent MUTE continued an ad break that was unmuted less than
     * [BREAK_CONTINUATION_WINDOW_MS] earlier (do not count it as a new ad, do not toast).
     */
    @Synchronized
    fun isBreakContinuation(): Boolean = continuation

    /**
     * The user wants to hear the current ad (or it is a false positive). Returns UNMUTE if we were
     * muted. Until ads have been absent for the unmute delay, positive scans are ignored.
     */
    @Synchronized
    fun skipCurrentAd(nowMs: Long): MuteAction {
        val wasMuted = muted
        muted = false
        skipped = true
        hasPositive = true
        lastPositiveMs = nowMs
        streak.fill(0)
        return if (wasMuted) MuteAction.UNMUTE else MuteAction.NONE
    }

    @Synchronized
    fun onScanResult(source: DetectionSource, match: MatchResult, nowMs: Long): MuteAction {
        if (source == DetectionSource.MEDIA_SESSION) mediaSessionInAd = match.matched
        if (!match.matched) {
            streak[source.ordinal] = 0
            return evaluateLocked(nowMs)
        }
        // Right after content resumed, a lingering "Ad" node must not mute the show again.
        if (source == DetectionSource.ACCESSIBILITY && nowMs < resumeGraceUntilMs) {
            return evaluateLocked(nowMs)
        }

        // A skipped ad break ends only after a full hold period without positives.
        if (skipped && nowMs - lastPositiveMs >= holdMs) skipped = false

        expireStaleStreaks(nowMs)
        lastPositiveMs = nowMs
        hasPositive = true
        if (muted) return MuteAction.NONE // hold timer refreshed, nothing else to do
        if (skipped) return MuteAction.NONE // user chose to hear this ad break

        val idx = source.ordinal
        streak[idx]++
        if (source == DetectionSource.MEDIA_SESSION || streak[idx] >= requiredHits) {
            return muteLocked(nowMs)
        }
        return MuteAction.NONE
    }

    /**
     * Real content is playing again ([source] is normally [DetectionSource.MEDIA_SESSION]): unmute
     * right away instead of waiting for the hold, and end a skipped break.
     */
    @Synchronized
    fun onContentResumed(source: DetectionSource, nowMs: Long): MuteAction {
        if (source == DetectionSource.MEDIA_SESSION) mediaSessionInAd = false
        resumeGraceUntilMs = nowMs + RESUME_GRACE_MS
        streak.fill(0)
        hasPositive = false
        if (skipped) {
            skipped = false
            return MuteAction.NONE
        }
        if (muted) return unmuteLocked(nowMs)
        return MuteAction.NONE
    }

    @Synchronized
    fun evaluateTimeout(nowMs: Long): MuteAction = evaluateLocked(nowMs)

    /** Forget everything. Returns UNMUTE if we were muted so the caller can restore audio. */
    @Synchronized
    fun reset(): MuteAction {
        val wasMuted = muted
        muted = false
        skipped = false
        hasPositive = false
        lastPositiveMs = 0L
        streak.fill(0)
        mediaSessionInAd = false
        hasUnmuted = false
        lastUnmuteMs = 0L
        resumeGraceUntilMs = Long.MIN_VALUE
        continuation = false
        return if (wasMuted) MuteAction.UNMUTE else MuteAction.NONE
    }

    private fun muteLocked(nowMs: Long): MuteAction {
        muted = true
        streak.fill(0)
        continuation = hasUnmuted && nowMs - lastUnmuteMs <= BREAK_CONTINUATION_WINDOW_MS
        return MuteAction.MUTE
    }

    private fun unmuteLocked(nowMs: Long): MuteAction {
        muted = false
        hasPositive = false
        streak.fill(0)
        hasUnmuted = true
        lastUnmuteMs = nowMs
        return MuteAction.UNMUTE
    }

    private fun evaluateLocked(nowMs: Long): MuteAction {
        if (mediaSessionInAd) {
            // The MediaSession ad is still playing: keep the mute (or the skip) alive.
            lastPositiveMs = nowMs
            hasPositive = true
            return MuteAction.NONE
        }
        if (muted) {
            if (nowMs - lastPositiveMs >= holdMs) return unmuteLocked(nowMs)
        } else if (skipped) {
            if (nowMs - lastPositiveMs >= holdMs) {
                skipped = false
                hasPositive = false
                streak.fill(0)
            }
        } else {
            expireStaleStreaks(nowMs)
        }
        return MuteAction.NONE
    }

    /** Half-built streaks (hitsToMute > 1) must not live forever if scans stop arriving. */
    private fun expireStaleStreaks(nowMs: Long) {
        if (!muted && hasPositive && nowMs - lastPositiveMs > maxOf(holdMs, STREAK_TTL_MS)) {
            streak.fill(0)
        }
    }

    companion object {
        private const val STREAK_TTL_MS = 5000L

        /** A re-mute this soon after an unmute is the same ad break (no new count, no toast). */
        const val BREAK_CONTINUATION_WINDOW_MS = 15_000L

        /** Accessibility hits are ignored this long after MediaSession saw content resume. */
        const val RESUME_GRACE_MS = 1_500L
    }
}

/**
 * Playback-Only Guard: should an Accessibility ad match be allowed to mute? Browse screens show
 * "Ad" cards (e.g. JioHotstar's "Ad · Spotify" home tile) with nothing playing; those must never
 * mute. Muting does not stop `AudioManager.isMusicActive()` (the player keeps writing silent
 * frames), so an ad that AdMute already muted still counts as active playback.
 */
object PlaybackGate {
    fun isPlaybackActive(musicActive: Boolean, mediaSessionPlaying: Boolean, mediaSessionInAd: Boolean): Boolean =
        musicActive || mediaSessionPlaying || mediaSessionInAd

    fun allowsAccessibilityMute(
        requireActivePlayback: Boolean,
        musicActive: Boolean,
        mediaSessionPlaying: Boolean,
        mediaSessionInAd: Boolean
    ): Boolean = !requireActivePlayback || isPlaybackActive(musicActive, mediaSessionPlaying, mediaSessionInAd)
}
