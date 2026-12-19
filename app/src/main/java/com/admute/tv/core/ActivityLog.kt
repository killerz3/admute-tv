package com.admute.tv.core

/**
 * One ad event shown under Activity & System → Recent Activity.
 *
 * - [startedAtMs]: wall-clock time (epoch ms) the ad break was silenced (or skipped).
 * - [durationMs]: how long audio was held down; [ONGOING] while the break is still silenced and
 *   0 for a standalone Auto-Skip event that never muted.
 * - [autoSkipped]: Auto-Skip pressed a "Skip Ad" button during this break.
 */
data class ActivityEntry(
    val id: Long,
    val startedAtMs: Long,
    val durationMs: Long,
    val packageName: String?,
    val appLabel: String?,
    val source: DetectionSource,
    val reason: String,
    val autoSkipped: Boolean
) {
    val isOngoing: Boolean get() = durationMs == ONGOING

    companion object {
        const val ONGOING = -1L
    }
}

/**
 * Thread-safe, in-memory ring buffer of the last [capacity] ad events, newest first. Pure Kotlin
 * (no Android), so it is unit-tested on the JVM. Nothing is persisted or sent anywhere.
 */
class ActivityLog(val capacity: Int = DEFAULT_CAPACITY) {

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val lock = Any()
    /** Newest first. */
    private val entries = ArrayDeque<ActivityEntry>()
    private var nextId = 1L

    /** Starts a new (ongoing) muted ad break and returns its id. */
    fun startBreak(
        startedAtMs: Long,
        packageName: String?,
        appLabel: String?,
        source: DetectionSource,
        reason: String
    ): Long = add(startedAtMs, ActivityEntry.ONGOING, packageName, appLabel, source, reason, autoSkipped = false)

    /** Records an Auto-Skip that happened outside any muted break (it never muted). */
    fun recordSkip(
        startedAtMs: Long,
        packageName: String?,
        appLabel: String?,
        source: DetectionSource,
        reason: String
    ): Long = add(startedAtMs, 0L, packageName, appLabel, source, reason, autoSkipped = true)

    /** Sets the muted duration of entry [id] ([ActivityEntry.ONGOING] reopens it). False if it is gone. */
    fun updateDuration(id: Long, durationMs: Long): Boolean = modify(id) {
        it.copy(durationMs = if (durationMs == ActivityEntry.ONGOING) durationMs else durationMs.coerceAtLeast(0L))
    }

    /** Flags entry [id] as auto-skipped. False if it has already dropped out of the buffer. */
    fun markSkipped(id: Long): Boolean = modify(id) { it.copy(autoSkipped = true) }

    /** Snapshot, newest first. */
    fun entries(): List<ActivityEntry> = synchronized(lock) { entries.toList() }

    fun contains(id: Long): Boolean = synchronized(lock) { entries.any { it.id == id } }

    val size: Int get() = synchronized(lock) { entries.size }

    fun clear() = synchronized(lock) { entries.clear() }

    private fun add(
        startedAtMs: Long,
        durationMs: Long,
        packageName: String?,
        appLabel: String?,
        source: DetectionSource,
        reason: String,
        autoSkipped: Boolean
    ): Long = synchronized(lock) {
        val id = nextId++
        entries.addFirst(ActivityEntry(id, startedAtMs, durationMs, packageName, appLabel, source, reason, autoSkipped))
        while (entries.size > capacity) entries.removeLast()
        id
    }

    private inline fun modify(id: Long, change: (ActivityEntry) -> ActivityEntry): Boolean = synchronized(lock) {
        val i = entries.indexOfFirst { it.id == id }
        if (i < 0) return false
        entries[i] = change(entries[i])
        true
    }

    companion object {
        const val DEFAULT_CAPACITY = 15
    }
}
