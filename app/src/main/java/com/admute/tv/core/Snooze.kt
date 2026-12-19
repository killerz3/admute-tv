package com.admute.tv.core

/** Where the snooze deadline lives (SharedPreferences in the app, memory in tests). */
interface SnoozeStore {
    /** Wall-clock epoch ms until which protection is paused; 0 when not paused. */
    var snoozeUntilEpochMs: Long

    class Memory(override var snoozeUntilEpochMs: Long = 0L) : SnoozeStore
}

/**
 * "Pause for 30 min": while paused, nothing is muted or auto-skipped. Uses a wall clock so the
 * deadline survives activity / process restarts; an expired deadline is cleared lazily on the
 * next query. Pure Kotlin with an injectable [clock].
 */
class SnoozeController(
    private val store: SnoozeStore,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    /** Pauses protection for [durationMs] from now and returns the new deadline. */
    fun pause(durationMs: Long = DEFAULT_PAUSE_MS): Long {
        val until = clock() + durationMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS)
        store.snoozeUntilEpochMs = until
        return until
    }

    /** Ends the pause now. */
    fun resume() {
        if (store.snoozeUntilEpochMs != 0L) store.snoozeUntilEpochMs = 0L
    }

    /** True while paused; clears an expired (or absurdly far-future) deadline. */
    fun isSnoozed(): Boolean {
        val until = store.snoozeUntilEpochMs
        if (until <= 0L) return false
        val now = clock()
        // A deadline further away than any pause we offer means the clock jumped back: drop it.
        if (now >= until || until - now > MAX_PAUSE_MS) {
            store.snoozeUntilEpochMs = 0L
            return false
        }
        return true
    }

    /** The active deadline, or 0 when not paused. */
    fun snoozedUntil(): Long = if (isSnoozed()) store.snoozeUntilEpochMs else 0L

    /** Milliseconds of pause left (0 when not paused). */
    fun remainingMs(): Long = if (isSnoozed()) store.snoozeUntilEpochMs - clock() else 0L

    /** True when ads may be muted / skipped: Auto-Mute is on and protection is not paused. */
    fun allowsMuting(masterEnabled: Boolean): Boolean = masterEnabled && !isSnoozed()

    companion object {
        const val DEFAULT_PAUSE_MS = 30 * 60_000L
        const val MIN_PAUSE_MS = 1_000L
        const val MAX_PAUSE_MS = 24 * 60 * 60_000L

        /** Whole minutes left, rounded up ("28m left"); 0 when [remainingMs] <= 0. */
        fun remainingMinutes(remainingMs: Long): Int =
            if (remainingMs <= 0L) 0 else ((remainingMs + 59_999L) / 60_000L).toInt()
    }
}
