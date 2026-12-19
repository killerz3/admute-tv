package com.admute.tv.core

import kotlin.math.roundToInt

/** Pure volume arithmetic for [MuteMode.REDUCE] ("Reduce"). */
object VolumeMath {

    const val MIN_REDUCE_PERCENT = 0
    const val MAX_REDUCE_PERCENT = 50
    const val REDUCE_PERCENT_STEP = 5
    const val DEFAULT_REDUCE_PERCENT = 20

    /** Slider stops offered in the UI: 0%, 5%, ... 50% of the volume before the ad. */
    val REDUCE_PERCENT_OPTIONS: IntArray =
        IntArray((MAX_REDUCE_PERCENT - MIN_REDUCE_PERCENT) / REDUCE_PERCENT_STEP + 1) {
            MIN_REDUCE_PERCENT + it * REDUCE_PERCENT_STEP
        }

    /**
     * Volume to use while an ad plays: [percent] of [currentVol], rounded to the nearest step.
     *
     * - [percent] is clamped to [MIN_REDUCE_PERCENT]..[MAX_REDUCE_PERCENT].
     * - 0% returns 0: the volume is lowered all the way (for HDMI-CEC soundbars that ignore mute).
     * - Otherwise the result is never below 1 (faint audio rather than silence) and always at least
     *   one step below the current volume when that is possible. At volume 1 there is no step left
     *   between silence and the current level, so 1 is returned (unchanged).
     * - [currentVol] is clamped to 0..[maxVol] (when [maxVol] > 0); 0 stays 0 (nothing to reduce).
     */
    fun calculateReducedVolume(currentVol: Int, maxVol: Int, percent: Int): Int {
        val current = if (maxVol > 0) currentVol.coerceIn(0, maxVol) else currentVol.coerceAtLeast(0)
        if (current <= 0) return 0
        val p = percent.coerceIn(MIN_REDUCE_PERCENT, MAX_REDUCE_PERCENT)
        if (p == 0) return 0
        if (current == 1) return 1
        val target = (current * p / 100.0).roundToInt()
        return target.coerceIn(1, current - 1)
    }

    /**
     * Clamps a stored percentage to a slider stop: values in range snap to the nearest
     * [REDUCE_PERCENT_STEP]; anything outside falls back to [DEFAULT_REDUCE_PERCENT].
     */
    fun sanitizePercent(percent: Int): Int {
        if (percent !in MIN_REDUCE_PERCENT..MAX_REDUCE_PERCENT) return DEFAULT_REDUCE_PERCENT
        val snapped = ((percent + REDUCE_PERCENT_STEP / 2) / REDUCE_PERCENT_STEP) * REDUCE_PERCENT_STEP
        return snapped.coerceIn(MIN_REDUCE_PERCENT, MAX_REDUCE_PERCENT)
    }

    /** [current] moved by [steps] slider stops, clamped to the range (no wrap-around). */
    fun stepPercent(current: Int, steps: Int): Int =
        (sanitizePercent(current) + steps * REDUCE_PERCENT_STEP).coerceIn(MIN_REDUCE_PERCENT, MAX_REDUCE_PERCENT)

    /** Next slider stop after [current], wrapping from the maximum back to 0%. */
    fun nextPercent(current: Int): Int {
        val c = sanitizePercent(current)
        return if (c >= MAX_REDUCE_PERCENT) MIN_REDUCE_PERCENT else c + REDUCE_PERCENT_STEP
    }

    /**
     * True when the user turned the volume up during an ad we lowered: the stream is now louder
     * than the level we set. [appliedVol] < 0 means "unknown", which never counts as an override.
     */
    fun isUserVolumeUp(appliedVol: Int, nowVol: Int): Boolean = appliedVol >= 0 && nowVol > appliedVol
}
