package com.admute.tv.core

import kotlin.math.roundToInt

/** Pure volume arithmetic for [MuteMode.REDUCE] ("Reduce Volume Only"). */
object VolumeMath {

    /** Reduce levels offered in the UI, as a percentage of the volume before the ad. */
    val REDUCE_PERCENT_OPTIONS: IntArray = intArrayOf(10, 20, 30, 50)
    const val DEFAULT_REDUCE_PERCENT = 20
    const val MIN_REDUCE_PERCENT = 1
    const val MAX_REDUCE_PERCENT = 90

    /**
     * Volume to use while an ad plays: [percent] of [currentVol], rounded to the nearest step,
     * never below 1 (faint audio rather than silence) and always at least one step below the
     * current volume when that is possible.
     *
     * - [currentVol] is clamped to 0..[maxVol] (when [maxVol] > 0); 0 stays 0 (nothing to reduce).
     * - At volume 1 there is no step left between silence and the current level, so 1 is returned
     *   (unchanged): use [MuteMode.DUCK] or [MuteMode.MUTE] for silence.
     * - [percent] is clamped to [MIN_REDUCE_PERCENT]..[MAX_REDUCE_PERCENT].
     */
    fun calculateReducedVolume(currentVol: Int, maxVol: Int, percent: Int): Int {
        val current = if (maxVol > 0) currentVol.coerceIn(0, maxVol) else currentVol.coerceAtLeast(0)
        if (current <= 1) return current
        val p = percent.coerceIn(MIN_REDUCE_PERCENT, MAX_REDUCE_PERCENT)
        val target = (current * p / 100.0).roundToInt()
        return target.coerceIn(1, current - 1)
    }

    /** Clamps a stored percentage to the supported range, falling back to the default. */
    fun sanitizePercent(percent: Int): Int =
        if (percent in MIN_REDUCE_PERCENT..MAX_REDUCE_PERCENT) percent else DEFAULT_REDUCE_PERCENT

    /** Next option in [REDUCE_PERCENT_OPTIONS] after [current] (first option if not listed). */
    fun nextPercent(current: Int): Int {
        val i = REDUCE_PERCENT_OPTIONS.indexOf(current)
        return REDUCE_PERCENT_OPTIONS[(i + 1) % REDUCE_PERCENT_OPTIONS.size]
    }

    /**
     * True when the user turned the volume up during an ad we lowered: the stream is now louder
     * than the level we set. [appliedVol] < 0 means "unknown", which never counts as an override.
     */
    fun isUserVolumeUp(appliedVol: Int, nowVol: Int): Boolean = appliedVol >= 0 && nowVol > appliedVol
}
