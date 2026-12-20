package com.admute.tv.core

import com.admute.tv.core.MediaSessionAdDetector.Companion.STATE_BUFFERING
import com.admute.tv.core.MediaSessionAdDetector.Companion.STATE_NONE
import com.admute.tv.core.MediaSessionAdDetector.Companion.STATE_PAUSED
import com.admute.tv.core.MediaSessionAdDetector.Companion.STATE_PLAYING
import com.admute.tv.core.MediaSessionAdDetector.Companion.STATE_STOPPED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays the MediaSession sequences captured on a Xiaomi MiTV-AXSO2 (Android 11) with YouTube
 * for Android TV: content plays with actions = 379 (ACTION_SEEK_TO set), every ad with 51 (cleared).
 */
class MediaSessionAdDetectorTest {

    private val yt = "com.google.android.youtube.tv"
    private val content = 379L
    private val ad = 51L

    private fun snap(
        state: Int,
        actions: Long,
        t: Long,
        title: String? = "Video title",
        duration: Long = 600_000L,
        pkg: String = yt,
        key: String = "s1",
        subtitle: String? = "Channel"
    ) = MediaSessionSnapshot(key, pkg, state, actions, duration, title, subtitle, t)

    @Test
    fun verifiedActionMasks() {
        assertTrue(content and MediaSessionAdDetector.ACTION_SEEK_TO != 0L)
        assertEquals(0L, ad and MediaSessionAdDetector.ACTION_SEEK_TO)
    }

    @Test
    fun normalContentIsNotAnAd() {
        val d = MediaSessionAdDetector()
        val v = d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertFalse(v.inAd)
        assertTrue(v.isPlaying)
        assertFalse(v.contentResumed)
    }

    @Test
    fun youtubeMidRoll379to51to379() {
        val d = MediaSessionAdDetector()
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, content, 0)).inAd)
        val inAd = d.onSnapshot(snap(STATE_PLAYING, ad, 60_000, title = "", duration = 15_000))
        assertTrue(inAd.inAd)
        assertEquals(MediaSessionAdDetector.REASON_SEEK_DISABLED, inAd.reason)
        assertEquals(yt, inAd.packageName)
        // Metadata changes during the ad keep it an ad.
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 65_000, title = "Buy stuff", duration = 30_000)).inAd)
        val back = d.onSnapshot(snap(STATE_PLAYING, content, 75_000))
        assertFalse(back.inAd)
        assertTrue("content resume is reported instantly", back.contentResumed)
        // Only once.
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, content, 76_000)).contentResumed)
    }

    @Test
    fun youtubeMidRollWithUnchangedMetadataIsStillAnAd() {
        // Any app: seekable -> non-seekable during playback means an ad, whatever the metadata says.
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 1000)).inAd)
    }

    @Test
    fun youtubePreRollShortDuration() {
        val d = MediaSessionAdDetector()
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = "Advertiser", duration = 15_000))
        assertTrue(v.inAd)
        assertEquals(MediaSessionAdDetector.REASON_PRE_ROLL, v.reason)
        val c = d.onSnapshot(snap(STATE_PLAYING, content, 15_000))
        assertFalse(c.inAd)
        assertTrue(c.contentResumed)
    }

    @Test
    fun youtubePreRollUntitled() {
        val d = MediaSessionAdDetector()
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = null, duration = 0))
        assertTrue(v.inAd)
        assertEquals(MediaSessionAdDetector.REASON_PRE_ROLL_UNTITLED, v.reason)
    }

    @Test
    fun youtubePreRollMetadataMatch() {
        val d = MediaSessionAdDetector(AdMatcher())
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = "Sponsored", duration = 0))
        assertTrue(v.inAd)
        assertTrue(v.reason!!.startsWith(MediaSessionAdDetector.REASON_METADATA))
    }

    @Test
    fun youtubePreRollPodThenContent() {
        val d = MediaSessionAdDetector()
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = "", duration = 6_000)).inAd)
        // Ad 2 of 2: longer than the short-ad window, real advertiser title: still the same pod.
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 6_000, title = "Advertiser", duration = 240_000)).inAd)
        val c = d.onSnapshot(snap(STATE_PLAYING, content, 30_000))
        assertTrue(c.contentResumed)
        assertFalse(c.inAd)
    }

    @Test
    fun youtubePostRoll() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 600_000, title = "", duration = 10_000)).inAd)
        val end = d.onSnapshot(snap(STATE_STOPPED, 0, 610_000))
        assertFalse(end.inAd)
        assertFalse(end.isPlaying)
    }

    @Test
    fun youtubeLiveStreamIsNotFalselyMuted() {
        val d = MediaSessionAdDetector(AdMatcher())
        for (t in 0L..60_000L step 5_000L) {
            val v = d.onSnapshot(snap(STATE_PLAYING, ad, t, title = "Live: Space launch", duration = 0))
            assertFalse("t=$t", v.inAd)
            assertTrue(v.isPlaying)
        }
        // Unknown (negative) duration behaves the same.
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 70_000, title = "News 24/7", duration = -1)).inAd)
    }

    @Test
    fun preRollBeforeLiveStreamEndsWhenLiveStarts() {
        val d = MediaSessionAdDetector()
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = "", duration = 15_000)).inAd)
        val live = d.onSnapshot(snap(STATE_PLAYING, ad, 15_000, title = "Live: Match day", duration = 0))
        assertFalse(live.inAd)
        assertTrue(live.contentResumed)
    }

    @Test
    fun adPodBufferingHoldsTheAd() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 10_000, title = "")).inAd)
        // Ad 1 played for 30 s, then the pod buffers before ad 2.
        val buffering = d.onSnapshot(snap(STATE_BUFFERING, ad, 40_000, title = ""))
        assertTrue("pod transition must not flap", buffering.inAd)
        assertFalse(buffering.isPlaying)
        assertTrue(d.evaluate(44_000).inAd)
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 44_500, title = "Ad 2")).inAd)
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, content, 60_000)).contentResumed)
    }

    @Test
    fun bufferingHoldExpires() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 10_000))
        assertTrue(d.onSnapshot(snap(STATE_BUFFERING, ad, 20_000)).inAd)
        assertTrue(d.hasPendingTimers)
        assertTrue(d.evaluate(20_000 + MediaSessionAdDetector.POD_HOLD_MS).inAd)
        val after = d.evaluate(20_001 + MediaSessionAdDetector.POD_HOLD_MS)
        assertFalse(after.inAd)
        assertFalse("hold expiry is not a content resume", after.contentResumed)
        assertFalse(d.hasPendingTimers)
    }

    @Test
    fun pausedDuringAdHoldsBrieflyThenReleases() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000))
        assertTrue(d.onSnapshot(snap(STATE_PAUSED, ad, 2_000)).inAd)
        assertFalse(d.onSnapshot(snap(STATE_PAUSED, ad, 60_000)).inAd)
        // Resuming the ad is an ad again (the session still had seekable content).
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 61_000)).inAd)
    }

    @Test
    fun bufferingOfNormalContentIsNotAnAd() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertFalse(d.onSnapshot(snap(STATE_BUFFERING, content, 1_000)).inAd)
        assertFalse(d.onSnapshot(snap(STATE_BUFFERING, 0, 2_000)).inAd)
    }

    @Test
    fun nonYouTubeSeekableToNonSeekableIsAnAd() {
        val d = MediaSessionAdDetector()
        val pkg = "com.example.vod"
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, content, 0, pkg = pkg)).inAd)
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 5_000, pkg = pkg, title = "Show S1E1"))
        assertTrue(v.inAd)
        assertEquals(pkg, v.packageName)
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, content, 35_000, pkg = pkg)).contentResumed)
    }

    @Test
    fun nonSeekableRadioOrLiveTvIsNeverAnAd() {
        val d = MediaSessionAdDetector(AdMatcher())
        for (pkg in listOf("com.example.radio", "com.example.iptv")) {
            // Short "duration" and blank title must not matter outside YouTube.
            assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 0, pkg = pkg, key = pkg, title = "Morning Show", duration = 0)).inAd)
            assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 1, pkg = pkg, key = pkg, title = null, duration = 30_000)).inAd)
        }
    }

    @Test
    fun nonYouTubeNonSeekableWithAdMetadataIsAnAd() {
        val d = MediaSessionAdDetector(AdMatcher())
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 0, pkg = "com.example.radio", title = "Advertisement", duration = 0))
        assertTrue(v.inAd)
    }

    @Test
    fun negativeRulesBlockMetadataMatch() {
        val d = MediaSessionAdDetector(AdMatcher(negativePhrases = setOf("ad astra")))
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 0, pkg = "com.example.radio", title = "Ad Astra", duration = 0)).inAd)
    }

    @Test
    fun stopOrNoneClearsTheSession() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 1_000)).inAd)
        assertFalse(d.onSnapshot(snap(STATE_NONE, 0, 2_000)).inAd)
        // Session state was forgotten: a non-seekable live stream starting now is not an "ad".
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 3_000, title = "Live: News", duration = 0)).inAd)
    }

    @Test
    fun sessionDestroyedClearsAdAfterPodHold() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000))
        val v = d.onSessionRemoved("s1", 2_000)
        assertTrue("tombstone holds the ad while a replacement may appear", v.inAd)
        assertTrue(v.podHold)
        assertFalse(v.isPlaying)
        val after = d.evaluate(2_000 + MediaSessionAdDetector.POD_HOLD_MS)
        assertFalse(after.inAd)
        assertFalse(after.contentResumed)
    }

    @Test
    fun sessionRemovedWithoutPodHoldForgetsImmediately() {
        // Excluded app (Monitored Apps off): no tombstone at all.
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000))
        val v = d.onSessionRemoved("s1", 2_000, keepPodHold = false)
        assertFalse(v.inAd)
        assertFalse(d.hasPendingTimers)
    }

    @Test
    fun removedContentSessionLeavesNoTombstone() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertFalse(d.onSessionRemoved("s1", 1_000).inAd)
        assertFalse(d.hasPendingTimers)
    }

    @Test
    fun retainSessionsDropsGoneSessions() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "a"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "a"))
        d.onSnapshot(snap(STATE_PLAYING, content, 1_000, key = "b", pkg = "com.example.music"))
        val v = d.retainSessions(setOf("b"), 2_000)
        assertTrue("YouTube ad session gone: pod tombstone", v.inAd)
        assertEquals(yt, v.packageName)
        assertTrue(v.isPlaying)
        assertFalse(d.evaluate(2_000 + MediaSessionAdDetector.POD_HOLD_MS).inAd)
    }

    // ------------------------------------------------ v1.2.1: pods across session recreation

    @Test
    fun podAcrossSessionRecreationStaysMutedWithContentTitledLongAd() {
        // MiTV-AXSO2: Ad 1 (81.3 s) -> session destroyed -> ~1.3 s later a new session plays Ad 2
        // (actions 51, 194.5 s, carrying the video's own title).
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 10_000, key = "A", duration = 81_300)).inAd)
        assertTrue(d.onSessionRemoved("A", 91_300).inAd)
        // Every tick during the gap keeps the ad: zero drop to false.
        for (t in 91_300L..92_600L step 100L) assertTrue("t=$t", d.tick(t).inAd)
        // The replacement first appears as NONE / buffering, then plays.
        assertTrue(d.onSnapshot(snap(STATE_NONE, 0, 92_500, key = "B")).inAd)
        assertTrue(d.onSnapshot(snap(STATE_BUFFERING, ad, 92_550, key = "B", title = "Ed Sheeran - Shape of You", duration = 195_000)).inAd)
        val ad2 = d.onSnapshot(snap(STATE_PLAYING, ad, 92_600, key = "B", title = "Ed Sheeran - Shape of You", duration = 195_000))
        assertTrue(ad2.inAd)
        assertFalse(ad2.podHold)
        assertFalse(ad2.contentResumed)
        assertEquals(MediaSessionAdDetector.REASON_SEEK_DISABLED, ad2.reason)
        // Ad 2 plays well past the old 5 s hold and the old 180 s ceiling.
        for (t in 93_000L..280_000L step 10_000L) assertTrue("t=$t", d.tick(t).inAd)
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 280_000, key = "B", title = "Ed Sheeran - Shape of You", duration = 195_000)).inAd)
        val back = d.onSnapshot(snap(STATE_PLAYING, content, 287_100, key = "B", title = "Ed Sheeran - Shape of You"))
        assertFalse(back.inAd)
        assertTrue(back.contentResumed)
    }

    @Test
    fun preRollPodAcrossSessionRecreationWithoutPriorContent() {
        val d = MediaSessionAdDetector()
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 0, key = "A", title = "", duration = 15_000)).inAd)
        assertTrue(d.onSessionRemoved("A", 15_000).inAd)
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 16_300, key = "B", title = "Ed Sheeran - Shape of You", duration = 195_000))
        assertTrue(v.inAd)
        assertEquals(MediaSessionAdDetector.REASON_PRE_ROLL, v.reason)
    }

    @Test
    fun recreatedSeekableSessionResumesContentInstantly() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 10_000, key = "A", duration = 30_000)).inAd)
        assertTrue(d.onSessionRemoved("A", 40_000).inAd)
        val v = d.onSnapshot(snap(STATE_PLAYING, content, 41_300, key = "B", title = "Ed Sheeran - Shape of You"))
        assertFalse(v.inAd)
        assertTrue("instant unmute on the recreated content session", v.contentResumed)
        assertFalse(d.hasPendingTimers)
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, content, 42_000, key = "B")).contentResumed)
    }

    @Test
    fun replacementRegisteredBeforeOldSessionWasRemoved() {
        // syncSessions can see the new controller before the old one is dropped.
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 10_000, key = "A")).inAd)
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, content, 40_000, key = "B")).inAd)
        val v = d.retainSessions(setOf("B"), 40_050)
        assertFalse(v.inAd)
        assertTrue(v.contentResumed)
        assertFalse(d.hasPendingTimers)
    }

    @Test
    fun tombstoneExpiresWithoutReplacement() {
        // User leaves YouTube mid-ad: no more callbacks, only the 1 s heartbeat.
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000))
        assertTrue(d.onSessionRemoved("s1", 10_000).inAd)
        assertTrue(d.hasPendingTimers)
        assertTrue(d.tick(10_000 + MediaSessionAdDetector.POD_HOLD_MS - 1).inAd)
        val expired = d.tick(10_000 + MediaSessionAdDetector.POD_HOLD_MS)
        assertFalse(expired.inAd)
        assertFalse(expired.contentResumed)
        assertFalse(d.isInAd)
        assertFalse(d.hasPendingTimers)
        // A session arriving after expiry does not inherit anything: a live stream is not an ad.
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 20_000, key = "C", title = "Live: News", duration = 0)).inAd)
    }

    @Test
    fun tombstoneNeverOutlivesTheAdBreakCap() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000))
        val removedAt = 1_000 + MediaSessionAdDetector.MAX_AD_BREAK_MS - 2_000
        assertTrue(d.onSessionRemoved("s1", removedAt).inAd)
        assertFalse(d.tick(1_000 + MediaSessionAdDetector.MAX_AD_BREAK_MS).inAd)
    }

    @Test
    fun recreatedSessionOpeningOnLiveStreamIsContent() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "A"))
        assertTrue(d.onSessionRemoved("A", 2_000).inAd)
        val live = d.onSnapshot(snap(STATE_PLAYING, ad, 3_000, key = "B", title = "Live: Match day", duration = 0))
        assertFalse(live.inAd)
        assertTrue(live.contentResumed)
        assertFalse(d.hasPendingTimers)
    }

    @Test
    fun tombstoneIsPerPackage() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "A"))
        d.onSessionRemoved("A", 2_000)
        // Another app's new session does not inherit YouTube's ad.
        val other = "com.example.vod"
        d.onSnapshot(snap(STATE_PLAYING, ad, 2_500, key = "X", pkg = other, title = "Show", duration = 0))
        assertFalse(d.tick(2_000 + MediaSessionAdDetector.POD_HOLD_MS).inAd)
    }

    @Test
    fun stoppedSessionUnmutesNowButReplacementStillInherits() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "A"))
        assertFalse(d.onSnapshot(snap(STATE_STOPPED, 0, 5_000, key = "A")).inAd)
        // A new session of the same app within POD_HOLD_MS continues the break (it had seekable content).
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 6_000, key = "B", title = "Video title")).inAd)
    }

    @Test
    fun youtubePreRollLongerThanThreeMinutesIsAnAd() {
        val d = MediaSessionAdDetector()
        val v = d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = "Ed Sheeran - Shape of You", duration = 195_000))
        assertTrue(v.inAd)
        assertEquals(MediaSessionAdDetector.REASON_PRE_ROLL, v.reason)
        assertEquals(51L, v.actions)
        assertEquals(195_000L, v.durationMs)
    }

    @Test
    fun youtubeLiveStreamWithNonSeekableActionsIsStillNotAnAd() {
        val d = MediaSessionAdDetector()
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 0, title = "Live: Lofi radio", duration = 0)).inAd)
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, title = "Live: Lofi radio", duration = -1)).inAd)
    }

    @Test
    fun drainEventsReportsTombstoneLifecycle() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "A"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "A"))
        d.onSessionRemoved("A", 2_000)
        assertTrue(d.drainEvents().single().startsWith("tombstone created"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 3_000, key = "B"))
        assertTrue(d.drainEvents().single().startsWith("tombstone inherited"))
        assertTrue(d.drainEvents().isEmpty())
        d.onSessionRemoved("B", 4_000)
        d.drainEvents()
        d.tick(4_000 + MediaSessionAdDetector.POD_HOLD_MS)
        assertTrue(d.drainEvents().single().startsWith("tombstone expired"))
    }

    @Test
    fun anotherSessionInAdKeepsOverallAdAndBlocksResume() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "a"))
        d.onSnapshot(snap(STATE_PLAYING, content, 0, key = "b", pkg = "com.example.vod"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "a"))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, key = "b", pkg = "com.example.vod"))
        val v = d.onSnapshot(snap(STATE_PLAYING, content, 2_000, key = "a"))
        assertTrue(v.inAd)
        assertFalse("no instant unmute while another session is still in an ad", v.contentResumed)
        assertNotNull(v.reason)
    }

    @Test
    fun adBreakCapPreventsEndlessMute() {
        // Seekable video, then (same session) a non-seekable live stream: muted at most MAX_AD_BREAK_MS.
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 1_000, title = "Live: Concert", duration = 0)).inAd)
        assertTrue(d.evaluate(1_000 + MediaSessionAdDetector.MAX_AD_BREAK_MS - 1).inAd)
        assertFalse(d.evaluate(1_000 + MediaSessionAdDetector.MAX_AD_BREAK_MS).inAd)
        // Stays content until the session becomes seekable again.
        assertFalse(d.onSnapshot(snap(STATE_PLAYING, ad, 1_000 + MediaSessionAdDetector.MAX_AD_BREAK_MS + 5_000, title = "")).inAd)
        d.onSnapshot(snap(STATE_PLAYING, content, 999_000))
        assertTrue(d.onSnapshot(snap(STATE_PLAYING, ad, 1_000_000)).inAd)
    }

    @Test
    fun clearForgetsEverything() {
        val d = MediaSessionAdDetector()
        d.onSnapshot(snap(STATE_PLAYING, content, 0))
        d.onSnapshot(snap(STATE_PLAYING, ad, 1_000))
        d.clear()
        assertFalse(d.isInAd)
        assertEquals(MediaSessionVerdict.IDLE, d.evaluate(2_000))
    }

    @Test
    fun allYouTubeTvPackagesRecognised() {
        for (p in listOf(
            "com.google.android.youtube.tv", "com.google.android.youtube.tvkids",
            "com.google.android.youtube.tvmusic", "com.amazon.firetv.youtube"
        )) {
            assertTrue(p, MediaSessionAdDetector.isYouTube(p))
            val d = MediaSessionAdDetector()
            assertTrue(p, d.onSnapshot(snap(STATE_PLAYING, ad, 0, pkg = p, title = "", duration = 20_000)).inAd)
        }
        assertFalse(MediaSessionAdDetector.isYouTube("com.google.android.youtube"))
        assertFalse(MediaSessionAdDetector.isYouTube(null))
    }
}
