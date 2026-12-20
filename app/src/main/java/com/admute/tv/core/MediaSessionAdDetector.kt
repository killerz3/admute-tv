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
    val packageName: String?,
    /** Actions / duration of the session update behind this verdict (diagnostics only; -1 / 0 when none). */
    val actions: Long = -1L,
    val durationMs: Long = 0L,
    /** The ad state is held by a [MediaSessionAdDetector] pod tombstone (the ad's session was torn down). */
    val podHold: Boolean = false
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
 *   - known YouTube TV packages: ad whenever the item has a finite duration (whatever its length
 *     or title: YouTube can label an ad with the video's own title), no title, or ad-like metadata.
 *     A live stream (no duration, real title) is not an ad;
 *   - any other app that starts non-seekable (live TV, radio): only when the title or subtitle
 *     itself looks like an ad ([AdMatcher]).
 * - BUFFERING / PAUSED / CONNECTING / SKIPPING while in an ad: the ad state is held for up to
 *   [POD_HOLD_MS] so back-to-back ads in a pod do not flap.
 * - STOPPED / NONE / ERROR: the session is forgotten (not in an ad).
 *
 * Ad pods across session recreation: YouTube TV can tear down its `MediaSession` between two ads of
 * a pod, or between the last ad and the content, and create a new one ~1 s later. When a session
 * that was in an ad goes away ([onSessionRemoved] / [retainSessions]), a per-package [Tombstone]
 * keeps the ad state for [POD_HOLD_MS]. A new session of the same package within that window
 * inherits the ad state: non-seekable playback continues the same ad break (no unmute gap), and
 * seekable playback is reported as [MediaSessionVerdict.contentResumed] at once. Without a
 * replacement the tombstone expires after [POD_HOLD_MS] ([evaluate] / [tick]). A session that
 * reports STOPPED / NONE leaves a "soft" tombstone that only lets a replacement inherit (a stopped
 * session ends the ad immediately, e.g. a post-roll at the end of a video).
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
        /** Ad state inherited from a [Tombstone]; cleared once this session plays seekable content. */
        var inheritedPod = false
        var lastActions = -1L
        var lastDurationMs = 0L
    }

    /**
     * The ad state of a removed session, kept per package so a recreated session can continue it.
     * [holdsAd]: the overall verdict stays in an ad while the tombstone is live (session destroyed);
     * false for a session that reported STOPPED / NONE (only a replacement can inherit it).
     */
    private class Tombstone(
        val packageName: String,
        val removedAtMs: Long,
        val adStartMs: Long,
        val reason: String?,
        val hadSeekableContent: Boolean,
        val holdsAd: Boolean
    ) {
        fun isLive(nowMs: Long): Boolean =
            nowMs - removedAtMs < POD_HOLD_MS && nowMs - adStartMs < MAX_AD_BREAK_MS
    }

    private val sessions = LinkedHashMap<String, SessionState>()
    private val tombstones = LinkedHashMap<String, Tombstone>()

    /** Diagnostics for the listener's logcat: tombstone events since the last [drainEvents]. */
    private val events = ArrayList<String>()

    /** True while some session is in an ad (including a pod hold or a pending pod tombstone). */
    val isInAd: Boolean get() = sessions.values.any { it.wasInAd } || tombstones.values.any { it.holdsAd }

    /** True when [evaluate] may change the verdict later without a new snapshot (hold, cap or tombstone timers). */
    val hasPendingTimers: Boolean get() = sessions.values.any { it.wasInAd } || tombstones.isNotEmpty()

    /** Applies one session update and returns the overall verdict. */
    fun onSnapshot(s: MediaSessionSnapshot): MediaSessionVerdict {
        val now = s.timestampMs
        expireTombstones(now)
        val created = s.sessionKey !in sessions
        val st = sessions.getOrPut(s.sessionKey) { SessionState(s.sessionKey, s.packageName) }
        st.packageName = s.packageName
        st.lastActions = s.actions
        st.lastDurationMs = s.durationMs
        var resumed = false

        if (created && isLiveState(s.playbackState)) inheritTombstone(st, now)

        when (s.playbackState) {
            STATE_PLAYING, STATE_FAST_FORWARDING, STATE_REWINDING -> {
                st.playing = true
                st.holding = false
                val seekable = (s.actions and ACTION_SEEK_TO) != 0L
                if (seekable) {
                    st.hadSeekableContent = true
                    st.inheritedPod = false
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
                // STATE_NONE, STATE_STOPPED, STATE_ERROR or unknown: playback is over. A replacement
                // session may still inherit the ad state (soft tombstone), but the ad ends now.
                removeSession(s.sessionKey, now, holdsAd = false)
            }
        }
        return verdict(resumed && !isInAd, focus = st, nowMs = now)
    }

    /**
     * The session went away (`onSessionDestroyed` or no longer in the active list). If it was in an
     * ad, its package keeps the ad state for [POD_HOLD_MS] (see [Tombstone]) unless [keepPodHold] is
     * false (the app was excluded in Monitored Apps: forget it completely).
     */
    fun onSessionRemoved(sessionKey: String, nowMs: Long, keepPodHold: Boolean = true): MediaSessionVerdict {
        expireTombstones(nowMs)
        val resumed = if (keepPodHold) {
            removeSession(sessionKey, nowMs, holdsAd = true)
        } else {
            sessions.remove(sessionKey)
            false
        }
        return verdict(resumed && !isInAd, focus = null, nowMs = nowMs)
    }

    /** Keeps only [activeKeys] (removed sessions in an ad leave a pod tombstone); returns the verdict afterwards. */
    fun retainSessions(activeKeys: Set<String>, nowMs: Long): MediaSessionVerdict {
        expireTombstones(nowMs)
        var resumed = false
        for (key in sessions.keys.filter { it !in activeKeys }) {
            if (removeSession(key, nowMs, holdsAd = true)) resumed = true
        }
        return verdict(resumed && !isInAd, focus = null, nowMs = nowMs)
    }

    /** Re-checks time-based rules (pod hold / tombstone expiry, ad-break cap) without a new snapshot. */
    fun evaluate(nowMs: Long): MediaSessionVerdict {
        expireTombstones(nowMs)
        for (st in sessions.values) {
            if (!st.wasInAd) continue
            if (st.holding && nowMs - st.holdStartMs > POD_HOLD_MS) clearAd(st)
            else if (nowMs - st.adStartMs >= MAX_AD_BREAK_MS) giveUp(st)
        }
        return verdict(false, focus = null, nowMs = nowMs)
    }

    /** Heartbeat alias of [evaluate] (the listener's 1 s timer). */
    fun tick(nowMs: Long): MediaSessionVerdict = evaluate(nowMs)

    /** Forget every session (listener disconnected). */
    fun clear() {
        sessions.clear()
        tombstones.clear()
        events.clear()
    }

    /** Tombstone events (created / inherited / expired / superseded) since the last call, for logging. */
    fun drainEvents(): List<String> {
        if (events.isEmpty()) return emptyList()
        val out = ArrayList(events)
        events.clear()
        return out
    }

    // ------------------------------------------------------------------ internals

    /**
     * Removes [key]. If it was in an ad, either hands the ad state to another live session of the same
     * package that already replaced it (returns true when that one is already playing content: an
     * instant content resume), or leaves a [Tombstone] for a replacement that has yet to appear.
     */
    private fun removeSession(key: String, nowMs: Long, holdsAd: Boolean): Boolean {
        val st = sessions.remove(key) ?: return false
        if (!st.wasInAd) return false
        if (st.holding && nowMs - st.holdStartMs > POD_HOLD_MS) return false
        if (nowMs - st.adStartMs >= MAX_AD_BREAK_MS) return false

        // The replacement session may have registered before the old one was reported gone.
        val successor = sessions.values.lastOrNull { it.packageName == st.packageName && !it.wasInAd }
        if (successor != null) {
            if (successor.playing) {
                // Already playing something that is not an ad (seekable content or a live stream).
                events += "tombstone superseded pkg=${st.packageName}: replacement already playing content -> resume"
                return true
            }
            // A stopped session ends its ad now; only a not-yet-seen replacement may inherit it.
            if (!holdsAd) return false
            // Replacement is still buffering / connecting: it continues the ad break, held for POD_HOLD_MS.
            successor.wasInAd = true
            successor.adStartMs = st.adStartMs
            successor.reason = st.reason
            successor.hadSeekableContent = successor.hadSeekableContent || st.hadSeekableContent
            successor.holding = true
            successor.holdStartMs = nowMs
            events += "tombstone handed to existing session pkg=${st.packageName} reason=${st.reason}"
            return false
        }

        tombstones[st.packageName] = Tombstone(
            packageName = st.packageName,
            removedAtMs = nowMs,
            adStartMs = st.adStartMs,
            reason = st.reason,
            hadSeekableContent = st.hadSeekableContent,
            holdsAd = holdsAd
        )
        events += "tombstone created pkg=${st.packageName} reason=${st.reason} holdsAd=$holdsAd adAgeMs=${nowMs - st.adStartMs}"
        return false
    }

    /** A new session of a package with a live tombstone continues that package's ad break. */
    private fun inheritTombstone(st: SessionState, nowMs: Long) {
        val t = tombstones.remove(st.packageName) ?: return
        st.wasInAd = true
        st.inheritedPod = true
        st.adStartMs = t.adStartMs
        st.lastAdMs = nowMs
        st.reason = t.reason
        st.hadSeekableContent = t.hadSeekableContent
        events += "tombstone inherited pkg=${t.packageName} key=${st.key} gapMs=${nowMs - t.removedAtMs}"
    }

    private fun expireTombstones(nowMs: Long) {
        val it = tombstones.values.iterator()
        while (it.hasNext()) {
            val t = it.next()
            if (!t.isLive(nowMs)) {
                it.remove()
                events += "tombstone expired pkg=${t.packageName} (no replacement session)"
            }
        }
    }

    private fun isLiveState(state: Int): Boolean = when (state) {
        STATE_PLAYING, STATE_FAST_FORWARDING, STATE_REWINDING,
        STATE_BUFFERING, STATE_PAUSED, STATE_CONNECTING,
        STATE_SKIPPING_TO_NEXT, STATE_SKIPPING_TO_PREVIOUS, STATE_SKIPPING_TO_QUEUE_ITEM -> true
        else -> false
    }

    private fun adReason(st: SessionState, s: MediaSessionSnapshot): String? {
        val metadataMatch = metadataMatch(s)
        // A replacement session that opens on a live stream is content, not the rest of the pod.
        if (st.inheritedPod && looksLikeLive(s, metadataMatch)) return null
        if (st.hadSeekableContent) return REASON_SEEK_DISABLED
        if (st.wasInAd && isYouTube(s.packageName) && !looksLikeLive(s, metadataMatch)) return st.reason ?: REASON_PRE_ROLL
        if (isYouTube(s.packageName)) {
            // Any finite, non-seekable item is an ad on YouTube TV: ads can exceed 3 minutes and can
            // carry the video's own title. MAX_AD_BREAK_MS caps a misdetection.
            if (s.durationMs > 0L) return REASON_PRE_ROLL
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

    private fun verdict(contentResumed: Boolean, focus: SessionState?, nowMs: Long): MediaSessionVerdict {
        val adSession = sessions.values.firstOrNull { it.wasInAd }
        val tomb = if (adSession == null) tombstones.values.firstOrNull { it.holdsAd && it.isLive(nowMs) } else null
        val playing = sessions.values.any { it.playing }
        val detail = adSession ?: focus
        return MediaSessionVerdict(
            inAd = adSession != null || tomb != null,
            contentResumed = contentResumed,
            isPlaying = playing,
            reason = adSession?.reason ?: tomb?.reason,
            packageName = adSession?.packageName ?: tomb?.packageName ?: focus?.packageName,
            actions = detail?.lastActions ?: -1L,
            durationMs = detail?.lastDurationMs ?: 0L,
            podHold = adSession == null && tomb != null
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

        /**
         * Pod transitions keep the ad state this long: buffering / skipping between two ads, and a
         * torn-down ad session waiting for its replacement ([Tombstone]).
         */
        const val POD_HOLD_MS = 5_000L

        /** No ad break lasts longer than this; afterwards the session is treated as content. */
        const val MAX_AD_BREAK_MS = 6 * 60_000L

        val YOUTUBE_TV_PACKAGES: Set<String> = setOf(
            "com.google.android.youtube.tv",
            "com.google.android.youtube.tvkids",
            "com.google.android.youtube.tvmusic",
            "com.amazon.firetv.youtube"
        )

        const val REASON_SEEK_DISABLED = "seek disabled mid-playback"
        const val REASON_PRE_ROLL = "pre-roll (finite item, no seek)"
        const val REASON_PRE_ROLL_UNTITLED = "pre-roll (untitled, no seek)"
        const val REASON_METADATA = "ad metadata"

        fun isYouTube(packageName: String?): Boolean = packageName != null && packageName in YOUTUBE_TV_PACKAGES
    }
}
