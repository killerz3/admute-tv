package com.admute.tv.core

import com.admute.tv.core.RegionFilter.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionFilterTest {

    private val w = 1920
    private val h = 1080

    private fun corner(box: Box?, fw: Int = w, fh: Int = h) =
        RegionFilter.isInScanZone(box, fw, fh, cornerOnly = true)

    private fun anywhere(box: Box?, fw: Int = w, fh: Int = h) =
        RegionFilter.isInScanZone(box, fw, fh, cornerOnly = false)

    @Test
    fun acceptsTopLeftCorner() {
        assertTrue(corner(Box(10, 10, 200, 80)))
    }

    @Test
    fun acceptsTopRightCorner() {
        assertTrue(corner(Box(1700, 10, 1900, 80)))
    }

    @Test
    fun acceptsBottomLeftCorner() {
        assertTrue(corner(Box(20, 950, 300, 1050)))
    }

    @Test
    fun acceptsBottomRightCorner() {
        assertTrue(corner(Box(1600, 950, 1900, 1050)))
    }

    @Test
    fun rejectsScreenCenter() {
        assertFalse(corner(Box(900, 500, 1020, 560)))
    }

    @Test
    fun rejectsBottomCenterSubtitleZone() {
        assertFalse(corner(Box(600, 950, 1300, 1050)))
        assertFalse(corner(Box(900, 980, 1020, 1040)))
    }

    @Test
    fun rejectsTopCenter() {
        assertFalse(corner(Box(900, 10, 1020, 80)))
    }

    @Test
    fun rejectsMiddleLeftAndMiddleRight() {
        assertFalse(corner(Box(10, 500, 200, 560)))
        assertFalse(corner(Box(1700, 500, 1900, 560)))
    }

    @Test
    fun rejectsFullWidthBottomBarBecauseItsCenterIsInTheMiddle() {
        assertFalse(corner(Box(0, 950, 1920, 1080)))
    }

    @Test
    fun cornerBandBoundariesAreInclusive() {
        // 1000x1000 frame: horizontal side band = 30%, vertical band = 25%.
        // doubled-center x == 600 -> exactly 30%
        assertTrue(corner(Box(290, 0, 310, 10), 1000, 1000))
        // just past 30%
        assertFalse(corner(Box(291, 0, 311, 10), 1000, 1000))
        // vertical: center y == 250 (25%) is in, 251 is out
        assertTrue(corner(Box(0, 245, 10, 255), 1000, 1000))
        assertFalse(corner(Box(0, 246, 10, 256), 1000, 1000))
        // right/bottom edges mirror: center x == 700 in, 699 out
        assertTrue(corner(Box(690, 990, 710, 1000), 1000, 1000))
        assertFalse(corner(Box(689, 990, 709, 1000), 1000, 1000))
    }

    @Test
    fun invertedBoxIsNormalised() {
        assertTrue(corner(Box(200, 80, 10, 10)))
        assertFalse(corner(Box(1020, 560, 900, 500)))
    }

    @Test
    fun nullBoxIsRejectedInCornerModeButAllowedOtherwise() {
        assertFalse(corner(null))
        assertTrue(anywhere(null))
    }

    @Test
    fun invalidFrameSizeIsRejectedInCornerMode() {
        assertFalse(corner(Box(10, 10, 200, 80), 0, h))
        assertFalse(corner(Box(10, 10, 200, 80), w, 0))
        assertFalse(corner(Box(10, 10, 200, 80), -1, -1))
    }

    @Test
    fun nonCornerModeAcceptsEverywhere() {
        assertTrue(anywhere(Box(900, 500, 1020, 560)))
        assertTrue(anywhere(Box(600, 950, 1300, 1050)))
        assertTrue(anywhere(Box(10, 10, 200, 80)))
    }

    @Test
    fun scalesWithFrameSize() {
        // Same relative position on a 1280x720 frame.
        assertTrue(corner(Box(10, 10, 130, 50), 1280, 720))
        assertFalse(corner(Box(600, 330, 680, 390), 1280, 720))
        assertFalse(corner(Box(400, 650, 880, 710), 1280, 720))
    }

    @Test
    fun largeFramesDoNotOverflow() {
        assertTrue(corner(Box(10, 10, 400, 200), 7680, 4320))
        assertFalse(corner(Box(3700, 2100, 3900, 2200), 7680, 4320))
    }

    // ---- ScanMode ----

    private fun mode(box: Box?, m: ScanMode, boxes: List<NormalizedBox> = emptyList(), fw: Int = w, fh: Int = h) =
        RegionFilter.isInScanZone(box, fw, fh, m, boxes)

    private val topLeft = NormalizedBox.of(0f, 0f, 20f, 15f)
    private val bottomRight = NormalizedBox.of(75f, 85f, 100f, 100f)

    @Test
    fun cornersModeMatchesLegacyCornerOnlyFlag() {
        val samples = listOf(
            Box(10, 10, 200, 80), Box(900, 500, 1020, 560), Box(1600, 950, 1900, 1050),
            Box(600, 950, 1300, 1050), Box(900, 10, 1020, 80), null,
        )
        for (b in samples) {
            assertEquals(corner(b), mode(b, ScanMode.CORNERS_ONLY))
            assertEquals(anywhere(b), mode(b, ScanMode.FULL_SCREEN))
        }
    }

    @Test
    fun fullScreenAcceptsEverythingIncludingUnknownBoundsAndBadFrames() {
        assertTrue(mode(Box(900, 500, 1020, 560), ScanMode.FULL_SCREEN))
        assertTrue(mode(null, ScanMode.FULL_SCREEN))
        assertTrue(mode(Box(1, 1, 2, 2), ScanMode.FULL_SCREEN, fw = 0, fh = 0))
    }

    @Test
    fun customBoxesAcceptBoxWhoseCenterIsInsideAnyBox() {
        val boxes = listOf(topLeft, bottomRight)
        assertTrue(mode(Box(20, 20, 300, 100), ScanMode.CUSTOM_BOXES, boxes))       // top-left badge
        assertTrue(mode(Box(1600, 960, 1880, 1040), ScanMode.CUSTOM_BOXES, boxes))  // "Skip Ad"
    }

    @Test
    fun customBoxesRejectEverythingOutsideTheBoxes() {
        val boxes = listOf(topLeft, bottomRight)
        assertFalse(mode(Box(900, 500, 1020, 560), ScanMode.CUSTOM_BOXES, boxes))   // centre
        assertFalse(mode(Box(1700, 10, 1900, 80), ScanMode.CUSTOM_BOXES, boxes))    // top-right corner
        assertFalse(mode(Box(600, 950, 1300, 1050), ScanMode.CUSTOM_BOXES, boxes))  // subtitles
    }

    @Test
    fun customBoxesUseTheCenterNotMereOverlap() {
        // Overlaps the top-left box but its centre (x = 21.4%) is outside it.
        assertFalse(mode(Box(200, 20, 620, 100), ScanMode.CUSTOM_BOXES, listOf(topLeft)))
        // Edges are inclusive: centre exactly on the right edge (20% of 1000 = 200).
        assertTrue(mode(Box(190, 10, 210, 20), ScanMode.CUSTOM_BOXES, listOf(topLeft), 1000, 1000))
        assertFalse(mode(Box(191, 10, 211, 20), ScanMode.CUSTOM_BOXES, listOf(topLeft), 1000, 1000))
    }

    @Test
    fun customBoxesScaleAcrossResolutions() {
        val boxes = listOf(topLeft)
        assertTrue(mode(Box(10, 10, 100, 60), ScanMode.CUSTOM_BOXES, boxes, 1280, 720))
        assertTrue(mode(Box(20, 20, 200, 120), ScanMode.CUSTOM_BOXES, boxes, 1920, 1080))
        assertTrue(mode(Box(40, 40, 400, 240), ScanMode.CUSTOM_BOXES, boxes, 3840, 2160))
        assertFalse(mode(Box(1000, 40, 1400, 240), ScanMode.CUSTOM_BOXES, boxes, 3840, 2160))
    }

    @Test
    fun customModeWithNoBoxesFallsBackToCorners() {
        assertTrue(mode(Box(10, 10, 200, 80), ScanMode.CUSTOM_BOXES, emptyList()))
        assertFalse(mode(Box(900, 500, 1020, 560), ScanMode.CUSTOM_BOXES, emptyList()))
        assertFalse(mode(Box(600, 950, 1300, 1050), ScanMode.CUSTOM_BOXES, emptyList()))
    }

    @Test
    fun customModeRejectsUnknownBoundsAndBadFrames() {
        assertFalse(mode(null, ScanMode.CUSTOM_BOXES, listOf(topLeft)))
        assertFalse(mode(Box(10, 10, 200, 80), ScanMode.CUSTOM_BOXES, listOf(topLeft), 0, h))
        assertFalse(mode(Box(10, 10, 200, 80), ScanMode.CUSTOM_BOXES, listOf(topLeft), w, -5))
    }

    @Test
    fun customModeHandlesInvertedPixelBoxes() {
        assertTrue(mode(Box(300, 100, 20, 20), ScanMode.CUSTOM_BOXES, listOf(topLeft)))
    }

    @Test
    fun scanConfigDelegatesToRegionFilter() {
        val cfg = ScanConfig(ScanMode.CUSTOM_BOXES, listOf(bottomRight))
        assertTrue(cfg.customBoxesActive)
        assertTrue(cfg.accepts(Box(1600, 960, 1880, 1040), w, h))
        assertFalse(cfg.accepts(Box(10, 10, 200, 80), w, h))
        assertFalse(ScanConfig(ScanMode.CUSTOM_BOXES, emptyList()).customBoxesActive)
        assertFalse(ScanConfig(ScanMode.FULL_SCREEN, listOf(bottomRight)).customBoxesActive)
    }

    @Test
    fun scanModeCyclesThroughAllModes() {
        assertEquals(ScanMode.FULL_SCREEN, ScanMode.CORNERS_ONLY.next())
        assertEquals(ScanMode.CUSTOM_BOXES, ScanMode.FULL_SCREEN.next())
        assertEquals(ScanMode.CORNERS_ONLY, ScanMode.CUSTOM_BOXES.next())
        assertEquals(ScanMode.CUSTOM_BOXES, ScanMode.fromName("CUSTOM_BOXES"))
        assertNull(ScanMode.fromName("bogus"))
        assertNull(ScanMode.fromName(null))
        assertEquals(ScanMode.CORNERS_ONLY, ScanMode.DEFAULT)
    }
}
