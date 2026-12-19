package com.admute.tv.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playback-Only Guard (JioHotstar "Ad · Spotify" browse tile must never mute). */
class PlaybackGateTest {

    @Test
    fun browseScreenWithNothingPlayingIsBlocked() {
        assertFalse(PlaybackGate.allowsAccessibilityMute(true, musicActive = false, mediaSessionPlaying = false, mediaSessionInAd = false))
    }

    @Test
    fun musicActiveAllowsMute() {
        assertTrue(PlaybackGate.allowsAccessibilityMute(true, musicActive = true, mediaSessionPlaying = false, mediaSessionInAd = false))
    }

    @Test
    fun mediaSessionPlayingAllowsMuteEvenIfMusicInactive() {
        // e.g. a player routing audio somewhere isMusicActive doesn't see.
        assertTrue(PlaybackGate.allowsAccessibilityMute(true, musicActive = false, mediaSessionPlaying = true, mediaSessionInAd = false))
    }

    @Test
    fun mediaSessionAdCountsAsPlaybackDuringPodBuffering() {
        // Between two ads of a pod nothing is audible and no session is PLAYING, but the ad break
        // is still on: keep the mute.
        assertTrue(PlaybackGate.allowsAccessibilityMute(true, musicActive = false, mediaSessionPlaying = false, mediaSessionInAd = true))
    }

    @Test
    fun guardOffAlwaysAllows() {
        assertTrue(PlaybackGate.allowsAccessibilityMute(false, musicActive = false, mediaSessionPlaying = false, mediaSessionInAd = false))
    }

    @Test
    fun mutedAdStillCountsAsPlaying() {
        // AdMute's own mute keeps isMusicActive() true (frames still flow), so it never self-cancels.
        val audio = object : AudioBackend {
            var muted = false
            override fun isMuted() = muted
            override fun volume() = 10
            override fun maxVolume() = 15
            override fun setVolume(volume: Int) = Unit
            override fun mute() { muted = true }
            override fun unmute() { muted = false }
            override fun isVolumeFixed() = false
            override fun isMusicActive() = true
        }
        val c = AudioMuteController(audio)
        c.mute(MuteMode.MUTE)
        assertTrue(PlaybackGate.allowsAccessibilityMute(true, c.isMusicActive(), false, false))
    }

    @Test
    fun pausedToHomeWhileMutedReleasesThroughHold() {
        // User paused / left to the home screen with a mute held: the guard turns every later
        // Accessibility match into a miss, so the normal hold unmutes.
        val m = MuteStateMachine(unmuteDelayMs = 3000)
        m.onScanResult(DetectionSource.ACCESSIBILITY, MatchResult(true, "Ad", "test"), 0)
        val gate = PlaybackGate.allowsAccessibilityMute(true, musicActive = false, mediaSessionPlaying = false, mediaSessionInAd = false)
        val effective = if (gate) MatchResult(true, "Ad · Spotify", "test") else MatchResult.NO_MATCH
        m.onScanResult(DetectionSource.ACCESSIBILITY, effective, 1000)
        assertTrue(m.isCurrentlyMuted())
        m.onScanResult(DetectionSource.ACCESSIBILITY, effective, 3000)
        assertFalse(m.isCurrentlyMuted())
    }
}
