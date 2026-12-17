package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteStateMachineTest {

    private val hit = MatchResult(matched = true, matchedText = "Ad", reason = "test")
    private val miss = MatchResult(matched = false)

    private val acc = DetectionSource.ACCESSIBILITY
    private val ocr = DetectionSource.OCR

    @Test
    fun startsUnmuted() {
        val m = MuteStateMachine()
        assertFalse(m.isCurrentlyMuted())
        assertEquals(MuteAction.NONE, m.evaluateTimeout(0))
        assertEquals(MuteAction.NONE, m.evaluateTimeout(1_000_000))
    }

    @Test
    fun singleHitMutesByDefault() {
        val m = MuteStateMachine()
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        assertTrue(m.isCurrentlyMuted())
    }

    @Test
    fun missWhileUnmutedDoesNothing() {
        val m = MuteStateMachine()
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 0))
        assertEquals(MuteAction.NONE, m.onScanResult(ocr, miss, 5000))
        assertFalse(m.isCurrentlyMuted())
    }

    @Test
    fun holdsMuteUntilDelayElapsesAfterLastHit() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 3000)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 1000))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 2999))
        assertTrue(m.isCurrentlyMuted())
        assertEquals(MuteAction.UNMUTE, m.onScanResult(acc, miss, 3000))
        assertFalse(m.isCurrentlyMuted())
    }

    @Test
    fun evaluateTimeoutUnmutesAfterDelay() {
        val m = MuteStateMachine(unmuteDelayMs = 3000)
        m.onScanResult(acc, hit, 100)
        assertEquals(MuteAction.NONE, m.evaluateTimeout(3099))
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(3100))
        assertFalse(m.isCurrentlyMuted())
        // Only one UNMUTE is ever emitted.
        assertEquals(MuteAction.NONE, m.evaluateTimeout(9999))
    }

    @Test
    fun hitWhileMutedRefreshesHoldTimerWithoutNewMute() {
        val m = MuteStateMachine(unmuteDelayMs = 3000)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 2000))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 4000))
        assertEquals(MuteAction.NONE, m.evaluateTimeout(4999))
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(5000))
    }

    @Test
    fun holdTimerIsSharedAcrossSources() {
        val m = MuteStateMachine(unmuteDelayMs = 3000)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        // OCR sees the ad later and keeps the mute alive...
        assertEquals(MuteAction.NONE, m.onScanResult(ocr, hit, 2000))
        // ...so a miss from accessibility at 4000 must not unmute.
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 4000))
        assertTrue(m.isCurrentlyMuted())
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(5000))
    }

    @Test
    fun missFromOneSourceDoesNotCancelMuteHeldByAnother() {
        val m = MuteStateMachine(unmuteDelayMs = 3000)
        m.onScanResult(ocr, hit, 1000)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 1500))
        assertTrue(m.isCurrentlyMuted())
    }

    @Test
    fun anySourceCanTriggerMute() {
        assertEquals(MuteAction.MUTE, MuteStateMachine().onScanResult(ocr, hit, 0))
        assertEquals(MuteAction.MUTE, MuteStateMachine().onScanResult(acc, hit, 0))
    }

    @Test
    fun canMuteAgainAfterUnmute() {
        val m = MuteStateMachine(unmuteDelayMs = 1000)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(1000))
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 5000))
        assertTrue(m.isCurrentlyMuted())
    }

    // ---- debounce ----

    @Test
    fun requiresConsecutiveHitsBeforeMuting() {
        val m = MuteStateMachine(hitsToMute = 2)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 0))
        assertFalse(m.isCurrentlyMuted())
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 1200))
        assertTrue(m.isCurrentlyMuted())
    }

    @Test
    fun threeHitsDebounce() {
        val m = MuteStateMachine(hitsToMute = 3)
        assertEquals(MuteAction.NONE, m.onScanResult(ocr, hit, 0))
        assertEquals(MuteAction.NONE, m.onScanResult(ocr, hit, 1200))
        assertEquals(MuteAction.MUTE, m.onScanResult(ocr, hit, 2400))
    }

    @Test
    fun missResetsPendingStreakForThatSource() {
        val m = MuteStateMachine(hitsToMute = 2)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 1000))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 2000))
        assertFalse(m.isCurrentlyMuted())
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 3000))
    }

    @Test
    fun streaksAreTrackedPerSource() {
        val m = MuteStateMachine(hitsToMute = 2)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 0))
        // OCR miss must not reset the accessibility streak.
        assertEquals(MuteAction.NONE, m.onScanResult(ocr, miss, 500))
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 1000))
    }

    @Test
    fun staleStreakExpiresWhenScansStopArriving() {
        val m = MuteStateMachine(hitsToMute = 2, unmuteDelayMs = 3000)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 0))
        // Far too late to count as "consecutive".
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 20_000))
        assertFalse(m.isCurrentlyMuted())
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 21_000))
    }

    // ---- reset / config ----

    @Test
    fun resetWhileMutedReturnsUnmute() {
        val m = MuteStateMachine()
        m.onScanResult(acc, hit, 0)
        assertEquals(MuteAction.UNMUTE, m.reset())
        assertFalse(m.isCurrentlyMuted())
        assertEquals(MuteAction.NONE, m.evaluateTimeout(100_000))
    }

    @Test
    fun resetWhileUnmutedReturnsNone() {
        val m = MuteStateMachine()
        assertEquals(MuteAction.NONE, m.reset())
        assertFalse(m.isCurrentlyMuted())
    }

    @Test
    fun resetClearsPendingStreak() {
        val m = MuteStateMachine(hitsToMute = 2)
        m.onScanResult(acc, hit, 0)
        m.reset()
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 100))
    }

    @Test
    fun updateConfigChangesHoldDelay() {
        val m = MuteStateMachine(unmuteDelayMs = 3000)
        m.updateConfig(hitsToMute = 1, unmuteDelayMs = 500)
        m.onScanResult(acc, hit, 0)
        assertEquals(MuteAction.NONE, m.evaluateTimeout(499))
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(500))
    }

    @Test
    fun updateConfigChangesDebounce() {
        val m = MuteStateMachine(hitsToMute = 1)
        m.updateConfig(hitsToMute = 2, unmuteDelayMs = 3000)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 1000))
    }

    @Test
    fun updateConfigAppliesToAnAlreadyMutedMachine() {
        val m = MuteStateMachine(unmuteDelayMs = 10_000)
        m.onScanResult(acc, hit, 0)
        m.updateConfig(hitsToMute = 1, unmuteDelayMs = 1000)
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(1000))
    }

    @Test
    fun invalidConfigValuesAreClamped() {
        val m = MuteStateMachine(hitsToMute = 0, unmuteDelayMs = -5)
        // hitsToMute coerced to 1 -> single hit mutes
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 100))
        // unmuteDelay coerced to 0 -> unmute right away
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(100))

        m.updateConfig(hitsToMute = -3, unmuteDelayMs = -1)
        assertEquals(MuteAction.MUTE, m.onScanResult(ocr, hit, 200))
    }

    @Test
    fun defaultConfigMatchesContract() {
        val m = MuteStateMachine()
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.NONE, m.evaluateTimeout(2999))
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(3000))
    }

    @Test
    fun unmuteHappensExactlyAtTheHoldBoundary() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 3000)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 1000))
        assertEquals(MuteAction.NONE, m.evaluateTimeout(3999))
        assertEquals(MuteAction.UNMUTE, m.evaluateTimeout(4000))
        assertFalse(m.isCurrentlyMuted())
        // A second timeout check after unmuting is a no-op, never a double UNMUTE.
        assertEquals(MuteAction.NONE, m.evaluateTimeout(10_000))
    }

    @Test
    fun missesFromBothSourcesUnmuteOnlyAfterTheDelay() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 2000)
        m.onScanResult(ocr, hit, 0)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 500))
        assertEquals(MuteAction.NONE, m.onScanResult(ocr, miss, 1999))
        assertEquals(MuteAction.UNMUTE, m.onScanResult(acc, miss, 2000))
    }

    // ---- Skip Mute (skipCurrentAd) ----

    @Test
    fun skipUnmutesAndSuppressesRemutingDuringContinuousAd() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 3000)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 0))
        assertEquals(MuteAction.UNMUTE, m.skipCurrentAd(500))
        assertFalse(m.isCurrentlyMuted())
        assertTrue(m.isSkipActive())
        // The ad keeps showing for a long time: scans every second never re-mute.
        var t = 1000L
        while (t <= 60_000L) {
            assertEquals("t=$t", MuteAction.NONE, m.onScanResult(acc, hit, t))
            assertEquals("t=$t", MuteAction.NONE, m.onScanResult(ocr, hit, t))
            assertEquals(MuteAction.NONE, m.evaluateTimeout(t + 1))
            assertFalse(m.isCurrentlyMuted())
            assertTrue(m.isSkipActive())
            t += 1000L
        }
    }

    @Test
    fun skipSurvivesShortGapsInsideTheSameAdBreak() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 3000)
        m.onScanResult(acc, hit, 0)
        m.skipCurrentAd(100)
        m.onScanResult(acc, hit, 1000)
        // Badge flickers off for less than the unmute delay (e.g. between two ads in one break).
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 2000))
        assertEquals(MuteAction.NONE, m.evaluateTimeout(3999))
        assertTrue(m.isSkipActive())
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 3999))
        assertFalse(m.isCurrentlyMuted())
    }

    @Test
    fun skipResetsAfterUnmuteDelayOfNonAdScans() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 3000)
        m.onScanResult(acc, hit, 0)
        m.skipCurrentAd(500)
        m.onScanResult(acc, hit, 2000) // last ad sighting
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 3000))
        assertTrue(m.isSkipActive())
        assertEquals(MuteAction.NONE, m.onScanResult(acc, miss, 5000))
        assertFalse("skip clears once the ad has been gone for the delay", m.isSkipActive())
        // The next ad break mutes normally.
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 20_000))
        assertTrue(m.isCurrentlyMuted())
    }

    @Test
    fun skipClearsViaTimeoutEvenWithoutScans() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 2000)
        m.onScanResult(ocr, hit, 0)
        m.skipCurrentAd(0)
        assertEquals(MuteAction.NONE, m.evaluateTimeout(1999))
        assertTrue(m.isSkipActive())
        assertEquals(MuteAction.NONE, m.evaluateTimeout(2000))
        assertFalse(m.isSkipActive())
        assertEquals(MuteAction.MUTE, m.onScanResult(ocr, hit, 2500))
    }

    @Test
    fun nextAdAfterLongGapMutesEvenIfOnlyAHitArrives() {
        // No miss / timeout in between (e.g. scans paused): the first positive after the hold
        // period ends the skip and starts a fresh ad break.
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 3000)
        m.onScanResult(acc, hit, 0)
        m.skipCurrentAd(0)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 10_000))
        assertFalse(m.isSkipActive())
    }

    @Test
    fun skipWhileNotMutedReturnsNoneAndStillSuppresses() {
        val m = MuteStateMachine(hitsToMute = 2, unmuteDelayMs = 3000)
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 0)) // streak 1 of 2
        assertEquals(MuteAction.NONE, m.skipCurrentAd(100))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 500))
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 1000))
        assertFalse(m.isCurrentlyMuted())
    }

    @Test
    fun skipWithDebounceRequiresFreshStreakForNextAd() {
        val m = MuteStateMachine(hitsToMute = 2, unmuteDelayMs = 2000)
        m.onScanResult(acc, hit, 0)
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 500))
        m.skipCurrentAd(600)
        m.evaluateTimeout(5000) // skip expires
        assertFalse(m.isSkipActive())
        assertEquals(MuteAction.NONE, m.onScanResult(acc, hit, 6000))
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 6500))
    }

    @Test
    fun resetClearsSkip() {
        val m = MuteStateMachine()
        m.onScanResult(acc, hit, 0)
        m.skipCurrentAd(0)
        assertEquals(MuteAction.NONE, m.reset())
        assertFalse(m.isSkipActive())
        assertEquals(MuteAction.MUTE, m.onScanResult(acc, hit, 100))
    }

    @Test
    fun suppressedResultsCountAsMisses() {
        val m = MuteStateMachine(hitsToMute = 1, unmuteDelayMs = 1000)
        val suppressed = MatchResult(matched = false, suppressedBy = "ad astra")
        assertEquals(MuteAction.NONE, m.onScanResult(acc, suppressed, 0))
        assertFalse(m.isCurrentlyMuted())
        m.onScanResult(acc, hit, 100)
        assertEquals(MuteAction.UNMUTE, m.onScanResult(acc, suppressed, 1100))
    }
}
