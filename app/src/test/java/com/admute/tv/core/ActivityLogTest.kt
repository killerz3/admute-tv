package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityLogTest {

    private fun ActivityLog.start(i: Int, source: DetectionSource = DetectionSource.ACCESSIBILITY): Long =
        startBreak(1_000L * i, "pkg.$i", "App $i", source, "reason $i")

    @Test
    fun newestFirstAndCappedAtFifteen() {
        val log = ActivityLog()
        assertEquals(15, log.capacity)
        val ids = (1..20).map { log.start(it) }
        val entries = log.entries()
        assertEquals(15, entries.size)
        assertEquals(ids.takeLast(15).reversed(), entries.map { it.id })
        assertEquals("App 20", entries.first().appLabel)
        assertEquals("App 6", entries.last().appLabel)
        assertFalse("oldest evicted", log.contains(ids[4]))
        assertTrue(log.contains(ids[5]))
    }

    @Test
    fun breakStartsOngoingAndDurationUpdates() {
        val log = ActivityLog()
        val id = log.start(1, DetectionSource.MEDIA_SESSION)
        val e = log.entries().single()
        assertTrue(e.isOngoing)
        assertEquals(ActivityEntry.ONGOING, e.durationMs)
        assertEquals(DetectionSource.MEDIA_SESSION, e.source)
        assertEquals("reason 1", e.reason)
        assertEquals(1_000L, e.startedAtMs)

        assertTrue(log.updateDuration(id, 14_000L))
        assertEquals(14_000L, log.entries().single().durationMs)
        assertFalse(log.entries().single().isOngoing)

        // A break continuation reopens it, then a longer total is stored.
        assertTrue(log.updateDuration(id, ActivityEntry.ONGOING))
        assertTrue(log.entries().single().isOngoing)
        assertTrue(log.updateDuration(id, 20_000L))
        assertEquals(20_000L, log.entries().single().durationMs)

        assertTrue(log.updateDuration(id, -50L))
        assertEquals("negative durations clamp to 0", 0L, log.entries().single().durationMs)
    }

    @Test
    fun autoSkippedFlagAndStandaloneSkip() {
        val log = ActivityLog()
        val id = log.start(1)
        assertFalse(log.entries().single().autoSkipped)
        assertTrue(log.markSkipped(id))
        assertTrue(log.entries().single().autoSkipped)

        val skipId = log.recordSkip(5_000L, "com.example", "Example", DetectionSource.ACCESSIBILITY, "Auto-Skip")
        val skip = log.entries().first()
        assertEquals(skipId, skip.id)
        assertTrue(skip.autoSkipped)
        assertEquals(0L, skip.durationMs)
        assertFalse(skip.isOngoing)
    }

    @Test
    fun updatesToEvictedOrUnknownEntriesAreIgnored() {
        val log = ActivityLog(capacity = 2)
        val first = log.start(1)
        log.start(2)
        log.start(3)
        assertFalse(log.updateDuration(first, 1_000L))
        assertFalse(log.markSkipped(first))
        assertFalse(log.markSkipped(999L))
        assertEquals(2, log.size)
    }

    @Test
    fun clearEmptiesButIdsStayUnique() {
        val log = ActivityLog()
        val a = log.start(1)
        log.clear()
        assertTrue(log.entries().isEmpty())
        assertEquals(0, log.size)
        val b = log.start(2)
        assertTrue(b > a)
        assertEquals(listOf(b), log.entries().map { it.id })
    }

    @Test
    fun snapshotsAreImmutableCopies() {
        val log = ActivityLog()
        log.start(1)
        val snapshot = log.entries()
        log.start(2)
        assertEquals(1, snapshot.size)
        assertEquals(2, log.entries().size)
    }

    @Test
    fun concurrentWritersNeverExceedCapacity() {
        val log = ActivityLog()
        val threads = (1..8).map { t ->
            Thread {
                repeat(500) { i ->
                    val id = log.startBreak(i.toLong(), "p$t", null, DetectionSource.ACCESSIBILITY, "r")
                    log.updateDuration(id, i.toLong())
                    if (i % 3 == 0) log.markSkipped(id)
                    log.entries()
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(15, log.size)
        assertEquals(log.entries().map { it.id }.sortedDescending(), log.entries().map { it.id })
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroCapacityRejected() {
        ActivityLog(capacity = 0)
    }
}
