package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoozeTest {

    private var now = 1_700_000_000_000L
    private val store = SnoozeStore.Memory()
    private val snooze = SnoozeController(store) { now }

    @Test
    fun notPausedByDefault() {
        assertFalse(snooze.isSnoozed())
        assertTrue(snooze.allowsMuting(masterEnabled = true))
        assertFalse(snooze.allowsMuting(masterEnabled = false))
        assertEquals(0L, snooze.snoozedUntil())
        assertEquals(0L, snooze.remainingMs())
    }

    @Test
    fun pauseThirtyMinutesSuppressesMuting() {
        val until = snooze.pause()
        assertEquals(now + 30 * 60_000L, until)
        assertEquals(until, store.snoozeUntilEpochMs)
        assertTrue(snooze.isSnoozed())
        assertFalse("muting and Auto-Skip suppressed", snooze.allowsMuting(masterEnabled = true))
        assertEquals(30, SnoozeController.remainingMinutes(snooze.remainingMs()))

        now += 2 * 60_000L + 1
        assertTrue(snooze.isSnoozed())
        assertEquals(28, SnoozeController.remainingMinutes(snooze.remainingMs()))
    }

    @Test
    fun autoExpiresAfterThirtyMinutes() {
        snooze.pause(30 * 60_000L)
        now += 30 * 60_000L - 1
        assertTrue(snooze.isSnoozed())
        now += 1
        assertFalse(snooze.isSnoozed())
        assertTrue(snooze.allowsMuting(masterEnabled = true))
        assertEquals("expired deadline cleared lazily", 0L, store.snoozeUntilEpochMs)
        assertEquals(0L, snooze.snoozedUntil())
    }

    @Test
    fun earlyResumeRestoresProtection() {
        snooze.pause()
        now += 5 * 60_000L
        snooze.resume()
        assertFalse(snooze.isSnoozed())
        assertTrue(snooze.allowsMuting(masterEnabled = true))
        assertEquals(0L, store.snoozeUntilEpochMs)
        snooze.resume() // idempotent
        assertEquals(0L, store.snoozeUntilEpochMs)
    }

    @Test
    fun deadlineSurvivesANewControllerInstance() {
        snooze.pause()
        val restarted = SnoozeController(store) { now + 60_000L }
        assertTrue(restarted.isSnoozed())
        assertEquals(29, SnoozeController.remainingMinutes(restarted.remainingMs()))
    }

    @Test
    fun clockJumpingBackwardsDropsAnAbsurdDeadline() {
        store.snoozeUntilEpochMs = now + SnoozeController.MAX_PAUSE_MS + 1
        assertFalse(snooze.isSnoozed())
        assertEquals(0L, store.snoozeUntilEpochMs)
    }

    @Test
    fun pauseDurationIsClamped() {
        assertEquals(now + SnoozeController.MIN_PAUSE_MS, snooze.pause(0L))
        assertEquals(now + SnoozeController.MAX_PAUSE_MS, snooze.pause(Long.MAX_VALUE / 4))
    }

    @Test
    fun remainingMinutesRoundsUp() {
        assertEquals(0, SnoozeController.remainingMinutes(0L))
        assertEquals(0, SnoozeController.remainingMinutes(-5L))
        assertEquals(1, SnoozeController.remainingMinutes(1L))
        assertEquals(1, SnoozeController.remainingMinutes(60_000L))
        assertEquals(2, SnoozeController.remainingMinutes(60_001L))
        assertEquals(30, SnoozeController.remainingMinutes(30 * 60_000L))
    }
}
