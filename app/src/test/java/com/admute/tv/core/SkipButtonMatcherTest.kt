package com.admute.tv.core

import com.admute.tv.core.SkipButtonMatcher.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipButtonMatcherTest {

    @Test
    fun explicitSkipAdLabels() {
        for (label in listOf(
            "Skip Ad", "Skip Ads", "skip ad", "SKIP ADS", "  Skip   Ad  ", "Skip Ad >", "Skip Ads >",
            "Skip ad ›", "Skip Ad ▶", "Skip Ad in 0", "Skip Ad in 0s", "Skip ads in 0 sec", "Skip\u00A0Ad"
        )) {
            assertEquals(label, Kind.EXPLICIT, SkipButtonMatcher.classify(label))
        }
    }

    @Test
    fun genericSkipLabels() {
        for (label in listOf("Skip", "skip", " Skip ", "Skip >", "Skip ›", "Skip in 0", "Skip in 0s", "⏭ Skip")) {
            assertEquals(label, Kind.GENERIC, SkipButtonMatcher.classify(label))
        }
    }

    @Test
    fun rejectsCountdowns() {
        for (label in listOf(
            "Skip in 5", "Skip in 4s", "Skip in 10", "Skip ad in 5", "Skip Ads in 3s",
            "You can skip to video in 3", "You can skip ad in 5", "Skip in 1 second"
        )) {
            assertNull(label, SkipButtonMatcher.classify(label))
            assertFalse(label, SkipButtonMatcher.shouldClick(label, adDetected = true))
        }
    }

    @Test
    fun rejectsNonAdSkips() {
        for (label in listOf(
            "Skip Intro", "Skip Recap", "Skip Credits", "Skip Opening", "Skip Ending", "Skip Preview",
            "Skip Ahead", "Skip Back", "Skip 10s", "Skip 30 seconds", "Skip Intro >", "Skip to next episode",
            "Skipping", "Ad", "Advertisement", "Skip this", "Skip song"
        )) {
            assertNull(label, SkipButtonMatcher.classify(label))
            assertFalse(label, SkipButtonMatcher.shouldClick(label, adDetected = true))
        }
    }

    @Test
    fun rejectsBlank() {
        assertNull(SkipButtonMatcher.classify(null))
        assertNull(SkipButtonMatcher.classify(""))
        assertNull(SkipButtonMatcher.classify("   "))
        assertNull(SkipButtonMatcher.classify(" > "))
    }

    @Test
    fun explicitSkipAdIsPressedWithoutPriorDetection() {
        assertTrue(SkipButtonMatcher.shouldClick("Skip Ad", adDetected = false))
        assertTrue(SkipButtonMatcher.shouldClick("Skip Ads >", adDetected = false))
    }

    @Test
    fun genericSkipOnlyDuringAnAd() {
        assertFalse(SkipButtonMatcher.shouldClick("Skip", adDetected = false))
        assertTrue(SkipButtonMatcher.shouldClick("Skip", adDetected = true))
        assertFalse(SkipButtonMatcher.shouldClick("Skip in 0", adDetected = false))
        assertTrue(SkipButtonMatcher.shouldClick("Skip in 0", adDetected = true))
    }

    @Test
    fun negativeRulesWin() {
        val skipWord = AdMatcher(negativeWords = setOf("skip"))
        assertFalse(SkipButtonMatcher.shouldClick("Skip Ad", adDetected = true, matcher = skipWord))
        assertFalse(SkipButtonMatcher.shouldClick("Skip", adDetected = true, matcher = skipWord))

        val skipAdPhrase = AdMatcher(negativePhrases = setOf("skip ad"))
        assertFalse(SkipButtonMatcher.shouldClick("Skip Ad >", adDetected = true, matcher = skipAdPhrase))
        // A rule for a different label does not block a real skip button.
        val intro = AdMatcher(negativePhrases = setOf("skip intro"))
        assertTrue(SkipButtonMatcher.shouldClick("Skip Ad", adDetected = false, matcher = intro))
    }

    @Test
    fun wholeScreenSuppressionBlocksEveryClick() {
        assertFalse(SkipButtonMatcher.shouldClick("Skip Ad", adDetected = true, screenSuppressed = true))
        assertFalse(SkipButtonMatcher.shouldClick("Skip", adDetected = true, screenSuppressed = true))
    }

    @Test
    fun normalizeStripsDecorations() {
        assertEquals("skip ad", SkipButtonMatcher.normalize("  Skip  Ad  >> "))
        assertEquals("skip", SkipButtonMatcher.normalize("⏭ Skip ›"))
        assertEquals("", SkipButtonMatcher.normalize(null))
    }
}
