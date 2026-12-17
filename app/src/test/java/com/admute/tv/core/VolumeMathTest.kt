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
    fun neverSilentAndAlwaysQuieter() {
        for (pct in VolumeMath.REDUCE_PERCENT_OPTIONS) {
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
        assertEquals(1, reduce(2, pct = 90))
    }

    @Test
    fun maxVolumeAndOutOfRangeInputsAreClamped() {
        assertEquals(20, reduce(100, 100, 20))
        assertEquals(20, reduce(250, 100, 20)) // current above max -> max
        assertEquals(0, reduce(-5, 100, 20))
        assertEquals(10, reduce(50, 0, 20)) // unknown max: no clamp
        assertEquals(1, reduce(100, 100, 0)) // pct below min -> 1%
        assertEquals(90, reduce(100, 100, 150)) // pct above max -> 90%
    }

    @Test
    fun sanitizeAndCyclePercent() {
        assertEquals(20, VolumeMath.sanitizePercent(20))
        assertEquals(VolumeMath.DEFAULT_REDUCE_PERCENT, VolumeMath.sanitizePercent(0))
        assertEquals(VolumeMath.DEFAULT_REDUCE_PERCENT, VolumeMath.sanitizePercent(95))
        assertEquals(20, VolumeMath.nextPercent(10))
        assertEquals(30, VolumeMath.nextPercent(20))
        assertEquals(50, VolumeMath.nextPercent(30))
        assertEquals(10, VolumeMath.nextPercent(50))
        assertEquals(10, VolumeMath.nextPercent(42)) // unknown -> first option
        assertTrue(VolumeMath.DEFAULT_REDUCE_PERCENT in VolumeMath.REDUCE_PERCENT_OPTIONS)
    }

    @Test
    fun userVolumeUpDetection() {
        assertTrue(VolumeMath.isUserVolumeUp(3, 4))
        assertFalse(VolumeMath.isUserVolumeUp(3, 3))
        assertFalse(VolumeMath.isUserVolumeUp(3, 2))
        assertFalse(VolumeMath.isUserVolumeUp(-1, 50))
    }

    @Test
    fun muteModeCyclesMuteDuckReduce() {
        assertEquals(MuteMode.DUCK, MuteMode.MUTE.next())
        assertEquals(MuteMode.REDUCE, MuteMode.DUCK.next())
        assertEquals(MuteMode.MUTE, MuteMode.REDUCE.next())
        assertEquals(MuteMode.DUCK, MuteMode.fromName("DUCK")) // legacy stored value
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
