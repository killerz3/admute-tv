package com.admute.tv.core

enum class DetectionSource { ACCESSIBILITY, OCR }

enum class MuteAction { NONE, MUTE, UNMUTE }

/**
 * How audio is silenced during an ad. Stored by [name] in [Prefs]; [DUCK] keeps its historical
 * name so existing settings ("DUCK") load unchanged.
 */
enum class MuteMode {
    /** Full stream mute (ADJUST_MUTE / ADJUST_UNMUTE). */
    MUTE,

    /** Lower the volume to 0 and restore it afterwards (for CEC soundbars that ignore mute). */
    DUCK,

    /** Lower the volume to a percentage of the current level and restore it afterwards. */
    REDUCE;

    fun next(): MuteMode = values()[(ordinal + 1) % values().size]

    companion object {
        val DEFAULT = MUTE
        fun fromName(name: String?): MuteMode? = values().firstOrNull { it.name == name }
    }
}

/**
 * Pure (Android-free) state machine turning a stream of scan results into mute / unmute actions.
 *
 * - Muting is debounced: a source needs [hitsToMute] consecutive positive scans (a negative scan
 *   from the same source resets its streak) before the machine asks for a mute.
 * - Once muted, the mute is held until [unmuteDelayMs] have passed since the last positive match
 *   from ANY source, so ad-text flicker between scans does not cause audio pumping.
 * - [skipCurrentAd] unmutes and suppresses re-muting for the rest of the current ad break: while
 *   ads keep being detected nothing is muted; once [unmuteDelayMs] pass without a positive match
 *   the suppression clears by itself, so the next ad break mutes normally.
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
        if (!match.matched) {
            streak[source.ordinal] = 0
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
        if (streak[idx] >= requiredHits) {
            muted = true
            streak.fill(0)
            return MuteAction.MUTE
        }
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
        return if (wasMuted) MuteAction.UNMUTE else MuteAction.NONE
    }

    private fun evaluateLocked(nowMs: Long): MuteAction {
        if (muted) {
            if (nowMs - lastPositiveMs >= holdMs) {
                muted = false
                hasPositive = false
                streak.fill(0)
                return MuteAction.UNMUTE
            }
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

    private companion object {
        const val STREAK_TTL_MS = 5000L
    }
}
