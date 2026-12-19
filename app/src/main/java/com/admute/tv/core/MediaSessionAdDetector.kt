package com.admute.tv.core

/**
 * One `MediaController` update, reduced to the plain values [MediaSessionAdDetector] needs.
 *
 * [playbackState] uses the `android.media.session.PlaybackState.STATE_*` values and [actions] the
 * `PlaybackState.getActions()` bit mask. [durationMs] is `MediaMetadata.METADATA_KEY_DURATION`
 * (0 or negative when unknown / live).
 */
data class MediaSessionSnapshot(
    val sessionKey: String,
    val packageName: String,
    val playbackState: Int,
    val actions: Long,
    val durationMs: Long,
    val title: String?,
    val subtitle: String?,
    val timestampMs: Long
)

/**
 * The detector's view of all active media sessions after an update.
 *
 * - [inAd]: an ad is playing (or an ad pod is briefly buffering between two ads).
 * - [contentResumed]: the ad just ended and real content is playing again, so audio can be
 *   restored immediately instead of waiting for the unmute delay.
 * - [isPlaying]: some session is actively playing.
 */
data class MediaSessionVerdict(
    val inAd: Boolean,
    val contentResumed: Boolean,
    val isPlaying: Boolean,
    val reason: String?,
    val packageName: String?
) {
    companion object {
        val IDLE = MediaSessionVerdict(inAd = false, contentResumed = false, isPlaying = false, reason = null, packageName = null)
    }
}

/**
 * Zero-CPU ad detector built on `MediaSession` playback state (pure Kotlin, JVM unit-testable).
 *
 * Verified on YouTube for Android TV (Xiaomi MiTV-AXSO2, Android 11): normal videos play with
 * `ACTION_SEEK_TO` set in the session's actions (379); every ad (pre-roll, mid-roll, post-roll
 * pod) plays with `ACTION_SEEK_TO` cleared (51), and the bit returns the moment content resumes.
 *
 * Rules, per session:
 * - PLAYING and seekable: content. Remembers that this session had seekable content; if it was in
 *   an ad, reports [MediaSessionVerdict.contentResumed].
 * - PLAYING and not seekable:
 *   - after seekable content (mid-roll / post-roll, any app): ad;
 *   - known YouTube TV packages (pre-roll): ad when the item has a short finite duration
 *     ([SHORT_AD_DURATION_MS]), no title, or ad-like metadata. A live stream (no duration, real
 *     title) is not an ad;
 *   - any other app that starts non-seekable (live TV, radio): only when the title or subtitle
 *     itself looks like an ad ([AdMatcher]).
 * - BUFFERING / PAUSED / CONNECTING / SKIPPING while in an ad: the ad state is held for up to
 *   [POD_HOLD_MS] so back-to-back ads in a pod do not flap.
 * - STOPPED / NONE / ERROR, or the session going away: the session is forgotten (not in an ad).
 *
 * As a last line of defence an ad state never lasts longer than [MAX_AD_BREAK_MS]; after that the
 * session is treated as content until it becomes seekable again (so a seekable video followed by a
 * live stream in the same session can't keep the TV muted).
 *
 * Not thread-safe; call from one thread (the listener's main thread).
 */
class MediaSessionAdDetector(private val matcherProvider: () -> AdMatcher? = { null }) {

    /** Convenience for a fixed matcher (tests). */
    constructor(matcher: AdMatcher?) : this({ matcher })


    private class SessionState(val key: String, var packageName: String) {
        var hadSeekableContent = false
        var wasInAd = false
        var lastAdMs = 0L
        var adStartMs = 0L
        var playing = false
        /** Ad state given up after [MAX_AD_BREAK_MS]; cleared once seekable content returns. */
        var gaveUp = false
        var reason: String? = null
        /** Paused / buffering during an ad: the ad state is held until [holdStartMs] + [POD_HOLD_MS]. */
        var holding = false
        var holdStartMs = 0L
    }

    private val sessions = LinkedHashMap<String, SessionState>()

    /** True while some session is in an ad (including a pod hold). */
    val isInAd: Boolean get() = sessions.values.any { it.wasInAd }

    /** True when [evaluate] may change the verdict later without a new snapshot (hold or cap timers). */
    val hasPendingTimers: Boolean get() = sessions.values.any { it.wasInAd }

    /** Applies one session update and returns the overall verdict. */
    fun onSnapshot(s: MediaSessionSnapshot): MediaSessionVerdict {
        val st = sessions.getOrPut(s.sessionKey) { SessionState(s.sessionKey, s.packageName) }
        st.packageName = s.packageName
        val now = s.timestampMs
        var resumed = false

        when (s.playbackState) {
            STATE_PLAYING, STATE_FAST_FORWARDING, STATE_REWINDING -> {
                st.playing = true
                st.holding = false
                val seekable = (s.actions and ACTION_SEEK_TO) != 0L
                if (seekable) {
                    st.hadSeekableContent = true
                    st.gaveUp = false
                    if (st.wasInAd) resumed = true
                    clearAd(st)
                } else {
                    val reason = if (st.gaveUp) null else adReason(st, s)
                    if (reason != null) {
                        if (!st.wasInAd) {
                            st.wasInAd = true
                            st.adStartMs = now
                        }
                        st.lastAdMs = now
                        st.reason = reason
                        if (now - st.adStartMs >= MAX_AD_BREAK_MS) giveUp(st)
                    } else {
                        // e.g. a pre-roll that turned into a live stream: real content is playing.
                        if (st.wasInAd) resumed = true
                        clearAd(st)
                    }
                }
            }
            STATE_BUFFERING, STATE_PAUSED, STATE_CONNECTING,
            STATE_SKIPPING_TO_NEXT, STATE_SKIPPING_TO_PREVIOUS, STATE_SKIPPING_TO_QUEUE_ITEM -> {
                st.playing = false
                if (st.wasInAd) {
                    // Hold measured from when the ad stopped playing (start of the pause / buffer).
                    if (!st.holding) {
                        st.holding = true
                        st.holdStartMs = now
                    }
                    if (now - st.holdStartMs > POD_HOLD_MS) clearAd(st)
                }
            }
            else -> {
                // STATE_NONE, STATE_STOPPED, STATE_ERROR or unknown: playback is over.
                sessions.remove(s.sessionKey)
            }
        }
        return verdict(resumed && !isInAd, focus = st)
    }

    /** The session went away (`onSessionDestroyed` or no longer in the active list). */
    fun onSessionRemoved(sessionKey: String, @Suppress("UNUSED_PARAMETER") nowMs: Long): MediaSessionVerdict {
        sessions.remove(sessionKey)
        return verdict(false, focus = null)
    }

    /** Keeps only [activeKeys]; returns the verdict afterwards. */
    fun retainSessions(activeKeys: Set<String>): MediaSessionVerdict {
        sessions.keys.retainAll(activeKeys)
        return verdict(false, focus = null)
    }

    /** Re-checks time-based rules (pod hold expiry, ad-break cap) without a new snapshot. */
    fun evaluate(nowMs: Long): MediaSessionVerdict {
        for (st in sessions.values) {
            if (!st.wasInAd) continue
            if (st.holding && nowMs - st.holdStartMs > POD_HOLD_MS) clearAd(st)
            else if (nowMs - st.adStartMs >= MAX_AD_BREAK_MS) giveUp(st)
        }
        return verdict(false, focus = null)
    }

    /** Forget every session (listener disconnected). */
    fun clear() {
        sessions.clear()
    }

    // ------------------------------------------------------------------ internals

    private fun adReason(st: SessionState, s: MediaSessionSnapshot): String? {
        val metadataMatch = metadataMatch(s)
        if (st.hadSeekableContent) return REASON_SEEK_DISABLED
        if (st.wasInAd && isYouTube(s.packageName) && !looksLikeLive(s, metadataMatch)) return st.reason ?: REASON_PRE_ROLL
        if (isYouTube(s.packageName)) {
            if (s.durationMs in SHORT_AD_MIN_MS..SHORT_AD_DURATION_MS) return REASON_PRE_ROLL
            if (s.title.isNullOrBlank()) return REASON_PRE_ROLL_UNTITLED
        }
        if (metadataMatch != null) return "$REASON_METADATA: $metadataMatch"
        return null
    }

    /** YouTube live stream: no finite duration and a real title (that does not itself look like an ad). */
    private fun looksLikeLive(s: MediaSessionSnapshot, metadataMatch: String?): Boolean =
        s.durationMs <= 0L && !s.title.isNullOrBlank() && metadataMatch == null

    private fun metadataMatch(s: MediaSessionSnapshot): String? {
        val m = matcherProvider() ?: return null
        for (text in listOf(s.title, s.subtitle)) {
            val r = m.match(text)
            if (r.matched) return r.matchedText ?: r.reason
        }
        return null
    }

    private fun clearAd(st: SessionState) {
        st.wasInAd = false
        st.holding = false
        st.holdStartMs = 0L
        st.reason = null
        st.adStartMs = 0L
    }

    private fun giveUp(st: SessionState) {
        clearAd(st)
        st.gaveUp = true
        st.hadSeekableContent = false
    }

    private fun verdict(contentResumed: Boolean, focus: SessionState?): MediaSessionVerdict {
        val adSession = sessions.values.firstOrNull { it.wasInAd }
        val playing = sessions.values.any { it.playing }
        return MediaSessionVerdict(
            inAd = adSession != null,
            contentResumed = contentResumed,
            isPlaying = playing,
            reason = adSession?.reason,
            packageName = adSession?.packageName ?: focus?.packageName
        )
    }

    companion object {
        // android.media.session.PlaybackState constants (duplicated so this file stays Android-free).
        const val STATE_NONE = 0
        const val STATE_STOPPED = 1
        const val STATE_PAUSED = 2
        const val STATE_PLAYING = 3
        const val STATE_FAST_FORWARDING = 4
        const val STATE_REWINDING = 5
        const val STATE_BUFFERING = 6
        const val STATE_ERROR = 7
        const val STATE_CONNECTING = 8
        const val STATE_SKIPPING_TO_PREVIOUS = 9
        const val STATE_SKIPPING_TO_NEXT = 10
        const val STATE_SKIPPING_TO_QUEUE_ITEM = 11

        /** `PlaybackState.ACTION_SEEK_TO`. */
        const val ACTION_SEEK_TO = 256L

        /** Pod transitions (buffering / skipping between two ads) keep the ad state this long. */
        const val POD_HOLD_MS = 5_000L

        /** Finite durations in this range look like a pre-roll ad, not a video. */
        const val SHORT_AD_MIN_MS = 1_000L
        const val SHORT_AD_DURATION_MS = 180_000L

        /** No ad break lasts longer than this; afterwards the session is treated as content. */
        const val MAX_AD_BREAK_MS = 6 * 60_000L

        val YOUTUBE_TV_PACKAGES: Set<String> = setOf(
            "com.google.android.youtube.tv",
            "com.google.android.youtube.tvkids",
            "com.google.android.youtube.tvmusic",
            "com.amazon.firetv.youtube"
        )

        const val REASON_SEEK_DISABLED = "seek disabled mid-playback"
        const val REASON_PRE_ROLL = "pre-roll (short item, no seek)"
        const val REASON_PRE_ROLL_UNTITLED = "pre-roll (untitled, no seek)"
        const val REASON_METADATA = "ad metadata"

        fun isYouTube(packageName: String?): Boolean = packageName != null && packageName in YOUTUBE_TV_PACKAGES
    }
}
