package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeMathTest {

    private fun reduce(cur: Int, max: Int = 100, pct: Int) = VolumeMath.calculateReducedVolume(cur, max, pct)

    @Test
    fun reducesToPercentageOfCurrentVolume() {
        assertEquals(10, reduce(100, pct = 10))
        assertEquals(20, reduce(100, pct = 20))
        assertEquals(30, reduce(100, pct = 30))
        assertEquals(50, reduce(100, pct = 50))
        assertEquals(6, reduce(30, pct = 20))
        assertEquals(15, reduce(30, pct = 50))
    }

    @Test
    fun typicalTvScaleRoundsToNearestStep() {
        // Android TV music stream usually has 15 or 100 steps.
        assertEquals(2, reduce(15, 15, 10)) // 1.5 -> 2
        assertEquals(3, reduce(15, 15, 20))
        assertEquals(5, reduce(15, 15, 30)) // 4.5 -> 5
        assertEquals(8, reduce(15, 15, 50)) // 7.5 -> 8
        assertEquals(1, reduce(4, 15, 10)) // 0.4 -> 0 -> floor of 1
    }

    @Test
    fun zeroPercentLowersToZero() {
        assertEquals(0, reduce(100, pct = 0))
        assertEquals(0, reduce(15, 15, 0))
        assertEquals(0, reduce(1, 15, 0))
        assertEquals(0, reduce(0, 15, 0))
        assertEquals(0, reduce(100, 100, -10)) // below range -> 0%
    }

    @Test
    fun sliderStopsAreZeroToFiftyInFives() {
        assertEquals(listOf(0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50), VolumeMath.REDUCE_PERCENT_OPTIONS.toList())
        // Stepped values at 100 steps are exact; at 15 steps they round.
        for (pct in VolumeMath.REDUCE_PERCENT_OPTIONS) assertEquals(pct, reduce(100, pct = pct))
        assertEquals(1, reduce(15, 15, 5)) // 0.75 -> 1
        assertEquals(2, reduce(15, 15, 15)) // 2.25 -> 2
        assertEquals(4, reduce(15, 15, 25)) // 3.75 -> 4
        assertEquals(6, reduce(15, 15, 40))
        assertEquals(7, reduce(15, 15, 45)) // 6.75 -> 7
    }

    @Test
    fun neverSilentAndAlwaysQuieter() {
        for (pct in VolumeMath.REDUCE_PERCENT_OPTIONS.filter { it > 0 }) {
            for (cur in 2..100) {
                val r = reduce(cur, pct = pct)
                assertTrue("cur=$cur pct=$pct -> $r", r in 1 until cur)
            }
        }
    }

    @Test
    fun lowVolumesAreLeftAlone() {
        assertEquals(0, reduce(0, pct = 20))
        assertEquals(1, reduce(1, pct = 20))
        assertEquals(1, reduce(2, pct = 50))
        assertEquals(1, reduce(2, pct = 50))
    }

    @Test
    fun maxVolumeAndOutOfRangeInputsAreClamped() {
        assertEquals(20, reduce(100, 100, 20))
        assertEquals(20, reduce(250, 100, 20)) // current above max -> max
        assertEquals(0, reduce(-5, 100, 20))
        assertEquals(10, reduce(50, 0, 20)) // unknown max: no clamp
        assertEquals(0, reduce(100, 100, 0)) // 0% -> volume 0
        assertEquals(50, reduce(100, 100, 150)) // pct above max -> 50%
    }

    @Test
    fun sanitizeAndCyclePercent() {
        assertEquals(20, VolumeMath.sanitizePercent(20))
        assertEquals(0, VolumeMath.sanitizePercent(0))
        assertEquals(50, VolumeMath.sanitizePercent(50))
        assertEquals(10, VolumeMath.sanitizePercent(12)) // snaps to the nearest 5%
        assertEquals(15, VolumeMath.sanitizePercent(13))
        assertEquals(VolumeMath.DEFAULT_REDUCE_PERCENT, VolumeMath.sanitizePercent(-1))
        assertEquals(VolumeMath.DEFAULT_REDUCE_PERCENT, VolumeMath.sanitizePercent(95))
        // Legacy v1.1 choices (10 / 20 / 30 / 50) load unchanged.
        for (legacy in intArrayOf(10, 20, 30, 50)) assertEquals(legacy, VolumeMath.sanitizePercent(legacy))
        assertEquals(5, VolumeMath.nextPercent(0))
        assertEquals(25, VolumeMath.nextPercent(20))
        assertEquals(0, VolumeMath.nextPercent(50)) // wraps
        assertTrue(VolumeMath.DEFAULT_REDUCE_PERCENT in VolumeMath.REDUCE_PERCENT_OPTIONS)
    }

    @Test
    fun stepPercentClampsWithoutWrapping() {
        assertEquals(25, VolumeMath.stepPercent(20, 1))
        assertEquals(15, VolumeMath.stepPercent(20, -1))
        assertEquals(0, VolumeMath.stepPercent(0, -1))
        assertEquals(50, VolumeMath.stepPercent(50, 1))
        assertEquals(50, VolumeMath.stepPercent(5, 20))
    }

    @Test
    fun userVolumeUpDetection() {
        assertTrue(VolumeMath.isUserVolumeUp(3, 4))
        assertFalse(VolumeMath.isUserVolumeUp(3, 3))
        assertFalse(VolumeMath.isUserVolumeUp(3, 2))
        assertFalse(VolumeMath.isUserVolumeUp(-1, 50))
    }

    @Test
    fun muteModeTogglesMuteReduceAndMapsLegacyName() {
        assertEquals(listOf(MuteMode.MUTE, MuteMode.REDUCE), MuteMode.values().toList())
        assertEquals(MuteMode.REDUCE, MuteMode.MUTE.next())
        assertEquals(MuteMode.MUTE, MuteMode.REDUCE.next())
        assertEquals(MuteMode.REDUCE, MuteMode.fromName("DUCK")) // legacy "lower to 0" -> Reduce (0%)
        assertEquals(MuteMode.MUTE, MuteMode.fromName("MUTE"))
        assertEquals(null, MuteMode.fromName("LOWER"))
    }

    @Test
    fun overlayPositionCyclesAllCorners() {
        var p = OverlayPosition.DEFAULT
        val seen = HashSet<OverlayPosition>()
        repeat(4) { seen += p; p = p.next() }
        assertEquals(OverlayPosition.values().toSet(), seen)
        assertEquals(OverlayPosition.DEFAULT, p)
        assertTrue(OverlayPosition.TOP_LEFT.top && OverlayPosition.TOP_LEFT.left)
        assertFalse(OverlayPosition.BOTTOM_RIGHT.top || OverlayPosition.BOTTOM_RIGHT.left)
    }
}
