package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizedBoxTest {

    private val eps = 0.0001f

    private fun assertBox(expected: NormalizedBox, actual: NormalizedBox) {
        assertEquals(expected.leftPct, actual.leftPct, eps)
        assertEquals(expected.topPct, actual.topPct, eps)
        assertEquals(expected.rightPct, actual.rightPct, eps)
        assertEquals(expected.bottomPct, actual.bottomPct, eps)
        assertEquals(expected.label, actual.label)
    }

    private fun assertValid(b: NormalizedBox) {
        assertTrue("left >= 0: $b", b.leftPct >= 0f)
        assertTrue("top >= 0: $b", b.topPct >= 0f)
        assertTrue("right <= 100: $b", b.rightPct <= 100f)
        assertTrue("bottom <= 100: $b", b.bottomPct <= 100f)
        assertTrue("min width: $b", b.widthPct >= NormalizedBox.MIN_SIZE - eps)
        assertTrue("min height: $b", b.heightPct >= NormalizedBox.MIN_SIZE - eps)
    }

    // ---- normalisation ----

    @Test
    fun ofSortsInvertedEdges() {
        assertBox(NormalizedBox(10f, 20f, 30f, 40f), NormalizedBox.of(30f, 40f, 10f, 20f))
    }

    @Test
    fun ofClampsToScreen() {
        assertBox(NormalizedBox(0f, 0f, 100f, 100f), NormalizedBox.of(-50f, -1f, 150f, 1000f))
    }

    @Test
    fun ofEnforcesMinimumSize() {
        val b = NormalizedBox.of(50f, 50f, 50f, 51f)
        assertEquals(50f, b.leftPct, eps)
        assertEquals(54f, b.rightPct, eps)
        assertEquals(54f, b.bottomPct, eps)
        val edge = NormalizedBox.of(99f, 99f, 100f, 100f)
        assertBox(NormalizedBox(96f, 96f, 100f, 100f), edge)
    }

    @Test
    fun ofRejectsNaNAndInfinity() {
        val b = NormalizedBox.of(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 50f)
        assertValid(b)
    }

    @Test
    fun labelsAreSanitised() {
        assertEquals("Top left", NormalizedBox.of(0f, 0f, 10f, 10f, "  Top;\nleft ").label)
        assertEquals(NormalizedBox.MAX_LABEL_LENGTH, NormalizedBox.of(0f, 0f, 10f, 10f, "x".repeat(99)).label.length)
        assertEquals("a b c", NormalizedBox.sanitizeLabel("a,b|c"))
    }

    // ---- move / resize (D-pad steps) ----

    @Test
    fun moveKeepsSizeAndStopsAtEdges() {
        val b = NormalizedBox.of(10f, 10f, 30f, 20f)
        assertBox(NormalizedBox(12f, 8f, 32f, 18f), b.moveBy(2f, -2f))
        assertBox(NormalizedBox(0f, 0f, 20f, 10f), b.moveBy(-50f, -50f))
        assertBox(NormalizedBox(80f, 90f, 100f, 100f), b.moveBy(500f, 500f))
    }

    @Test
    fun manySmallStepsDoNotDrift() {
        var b = NormalizedBox.of(0f, 0f, 10f, 10f)
        repeat(37) { b = b.moveBy(2f, 2f) }
        assertBox(NormalizedBox(74f, 74f, 84f, 84f), b)
        repeat(37) { b = b.moveBy(-2f, -2f) }
        assertBox(NormalizedBox(0f, 0f, 10f, 10f), b)
        repeat(1000) { b = b.moveBy(0.1f, 0.3f) }
        assertValid(b)
        assertEquals(10f, b.widthPct, 0.02f)
    }

    @Test
    fun resizeMovesRightAndBottomEdgesWithLimits() {
        val b = NormalizedBox.of(10f, 10f, 30f, 20f)
        assertBox(NormalizedBox(10f, 10f, 32f, 22f), b.resizeBy(2f, 2f))
        assertBox(NormalizedBox(10f, 10f, 14f, 14f), b.resizeBy(-100f, -100f))
        assertBox(NormalizedBox(10f, 10f, 100f, 100f), b.resizeBy(500f, 500f))
    }

    @Test
    fun movingAndResizingAlwaysYieldsValidBoxes() {
        var b = NormalizedBox.of(40f, 40f, 60f, 60f)
        val steps = listOf(2f to 0f, -2f to 0f, 0f to 2f, 0f to -2f, 5f to 5f, -5f to -5f)
        repeat(300) { i ->
            val (dx, dy) = steps[i % steps.size]
            b = if (i % 3 == 0) b.resizeBy(dx * 3, dy * 3) else b.moveBy(dx * 7, dy * 11)
            assertValid(b)
        }
    }

    @Test
    fun containsPointIsInclusive() {
        val b = NormalizedBox.of(10f, 10f, 20f, 20f)
        assertTrue(b.containsPoint(10.0, 10.0))
        assertTrue(b.containsPoint(20.0, 20.0))
        assertTrue(b.containsPoint(15.0, 15.0))
        assertFalse(b.containsPoint(20.01, 15.0))
        assertFalse(b.containsPoint(15.0, 9.99))
    }

    // ---- starter boxes ----

    @Test
    fun starterBoxesFillFreeCornersFirstAndStopAtTheLimit() {
        val list = ArrayList<NormalizedBox>()
        val first = NormalizedBox.nextStarterBox(list)
        assertBox(NormalizedBox.STARTER_BOXES[0], first!!)
        list.add(first)
        val second = NormalizedBox.nextStarterBox(list)
        assertBox(NormalizedBox.STARTER_BOXES[1], second!!)
        while (list.size < NormalizedBox.MAX_BOXES) list.add(NormalizedBox.nextStarterBox(list)!!)
        assertNull(NormalizedBox.nextStarterBox(list))
        NormalizedBox.STARTER_BOXES.forEach { assertValid(it) }
    }

    @Test
    fun starterSkipsSpotsAlreadyCovered() {
        val existing = listOf(NormalizedBox.of(0f, 0f, 30f, 20f)) // covers the top-left starter
        assertBox(NormalizedBox.STARTER_BOXES[1], NormalizedBox.nextStarterBox(existing)!!)
        val fullScreen = listOf(NormalizedBox.of(0f, 0f, 100f, 100f))
        assertNotNull(NormalizedBox.nextStarterBox(fullScreen)) // still offers one
    }

    // ---- codec ----

    @Test
    fun codecRoundTrips() {
        val boxes = listOf(
            NormalizedBox.of(2f, 3f, 24f, 13f, "Top left"),
            NormalizedBox.of(76.5f, 85.25f, 98f, 95f),
        )
        val encoded = CustomBoxCodec.encode(boxes)
        assertEquals("v1;2,3,24,13,Top left;76.5,85.25,98,95,", encoded)
        val decoded = CustomBoxCodec.decode(encoded)
        assertEquals(2, decoded.size)
        boxes.zip(decoded).forEach { (a, b) -> assertBox(a, b) }
    }

    @Test
    fun codecHandlesEmptyAndGarbage() {
        assertTrue(CustomBoxCodec.decode(null).isEmpty())
        assertTrue(CustomBoxCodec.decode("").isEmpty())
        assertTrue(CustomBoxCodec.decode("v1").isEmpty())
        assertEquals("v1", CustomBoxCodec.encode(emptyList()))
        assertTrue(CustomBoxCodec.decode("hello;world;1,2,3").isEmpty())
        assertTrue(CustomBoxCodec.decode("v1;NaN,1,2,3;1,Infinity,2,3;a,b,c,d").isEmpty())
    }

    @Test
    fun codecSkipsBadEntriesButKeepsGoodOnes() {
        val decoded = CustomBoxCodec.decode("v1;oops;10,10,20,20;;1,2;30,30,40,40,Name")
        assertEquals(2, decoded.size)
        assertEquals("Name", decoded[1].label)
    }

    @Test
    fun codecNormalisesDecodedValuesAndAcceptsMissingVersion() {
        val decoded = CustomBoxCodec.decode("40,40,-10,150")
        assertEquals(1, decoded.size)
        assertBox(NormalizedBox(0f, 40f, 40f, 100f), decoded[0])
    }

    @Test
    fun codecCapsBoxCount() {
        val many = (0 until 20).map { NormalizedBox.of(it.toFloat(), 0f, it + 10f, 10f) }
        assertEquals(NormalizedBox.MAX_BOXES, CustomBoxCodec.decode(CustomBoxCodec.encode(many)).size)
        val raw = "v1" + ";1,1,10,10".repeat(20)
        assertEquals(NormalizedBox.MAX_BOXES, CustomBoxCodec.decode(raw).size)
    }

    @Test
    fun codecIsLocaleIndependent() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY) // decimal comma
            val encoded = CustomBoxCodec.encode(listOf(NormalizedBox.of(12.5f, 3.25f, 30f, 13f)))
            assertEquals("v1;12.5,3.25,30,13,", encoded)
            assertEquals(12.5f, CustomBoxCodec.decode(encoded)[0].leftPct, eps)
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    @Test
    fun labelWithSeparatorsSurvivesRoundTrip() {
        val encoded = CustomBoxCodec.encode(listOf(NormalizedBox(0f, 0f, 10f, 10f, "a;b,c")))
        val decoded = CustomBoxCodec.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals("a b c", decoded[0].label)
    }
}
