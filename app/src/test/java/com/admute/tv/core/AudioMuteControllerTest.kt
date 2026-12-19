package com.admute.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioMuteControllerTest {

    /** In-memory music stream. [reportsMute] = false models TV ROMs where isStreamMute() is always false. */
    private class FakeAudio(
        var muted: Boolean = false,
        var level: Int = 10,
        val max: Int = 15,
        val reportsMute: Boolean = true,
        var fixed: Boolean = false,
        var playing: Boolean = false,
        var failMusicActive: Boolean = false
    ) : AudioBackend {
        val calls = mutableListOf<String>()

        override fun isMuted(): Boolean = reportsMute && muted
        override fun volume(): Int = level
        override fun maxVolume(): Int = max
        override fun setVolume(volume: Int) {
            calls += "SET_VOLUME $volume"
            level = volume.coerceIn(0, max)
        }
        override fun mute() {
            calls += "ADJUST_MUTE"
            muted = true
        }
        override fun unmute() {
            calls += "ADJUST_UNMUTE"
            muted = false
        }
        override fun isVolumeFixed(): Boolean = fixed
        // Like AudioManager.isMusicActive(): independent of mute / volume (frames keep flowing).
        override fun isMusicActive(): Boolean {
            if (failMusicActive) throw IllegalStateException("audio service died")
            return playing
        }
    }

    private class MemoryStore(var state: MuteRecoveryState? = null) : MuteRecoveryStore {
        override fun save(state: MuteRecoveryState) {
            this.state = state
        }
        override fun load(): MuteRecoveryState? = state
        override fun clear() {
            state = null
        }
    }

    // ------------------------------------------------------------ normal cycles

    @Test
    fun muteThenUnmuteRestoresStream() {
        val audio = FakeAudio()
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.MUTE))
        assertTrue(audio.muted)
        assertEquals(MuteMode.MUTE, c.currentMode)

        c.unmute()
        assertFalse(audio.muted)
        assertNull(c.currentMode)
        assertEquals(listOf("ADJUST_MUTE", "ADJUST_UNMUTE"), audio.calls)
    }

    @Test
    fun reduceToZeroThenUnmuteRestoresVolume() {
        val audio = FakeAudio(level = 12)
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.REDUCE, reducePercent = 0))
        assertEquals(0, audio.level)
        assertEquals(MuteMode.REDUCE, c.currentMode)

        c.unmute()
        assertEquals(12, audio.level)
        assertNull(c.currentMode)
    }

    @Test
    fun reduceThenUnmuteRestoresVolume() {
        val audio = FakeAudio(level = 10)
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.REDUCE, reducePercent = 20))
        assertEquals(2, audio.level)
        assertEquals(MuteMode.REDUCE, c.currentMode)

        c.unmute()
        assertEquals(10, audio.level)
        assertNull(c.currentMode)
    }

    @Test
    fun reduceAtVolumeOneChangesNothing() {
        val audio = FakeAudio(level = 1)
        val c = AudioMuteController(audio)
        assertFalse(c.mute(MuteMode.REDUCE, reducePercent = 20))
        assertNull(c.currentMode)
        assertTrue(audio.calls.isEmpty())
    }

    @Test
    fun reduceToZeroWorksEvenAtVolumeOne() {
        val audio = FakeAudio(level = 1)
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.REDUCE, reducePercent = 0))
        assertEquals(0, audio.level)
        c.unmute()
        assertEquals(1, audio.level)
    }

    @Test
    fun reduceToZeroWhenAlreadySilentChangesNothing() {
        val audio = FakeAudio(level = 0)
        val c = AudioMuteController(audio)
        assertFalse(c.mute(MuteMode.REDUCE, reducePercent = 0))
        assertNull(c.currentMode)
        assertTrue(audio.calls.isEmpty())
    }

    @Test
    fun everySliderStopLowersAndRestores() {
        for (pct in VolumeMath.REDUCE_PERCENT_OPTIONS) {
            val audio = FakeAudio(level = 15, max = 15)
            val c = AudioMuteController(audio)
            assertTrue("pct=$pct", c.mute(MuteMode.REDUCE, reducePercent = pct))
            assertEquals("pct=$pct", VolumeMath.calculateReducedVolume(15, 15, pct), audio.level)
            assertTrue("pct=$pct quieter", audio.level < 15)
            c.unmute()
            assertEquals("pct=$pct restored", 15, audio.level)
        }
    }

    @Test
    fun legacyLowerToZeroRecoveryRecordStillRestores() {
        // A v1.1 process died holding "DUCK"; the record now loads as REDUCE and restores the same way.
        val mode = MuteMode.fromName(MuteMode.LEGACY_LOWER_TO_ZERO_NAME)
        assertEquals(MuteMode.REDUCE, mode)
        val audio = FakeAudio(level = 0)
        val store = MemoryStore(MuteRecoveryState(mode!!, savedVolume = 11, appliedVolume = 0, muteConfirmed = false))
        assertTrue(AudioMuteController(audio, store).recoverFromPreviousProcess())
        assertEquals(11, audio.level)
    }

    @Test
    fun secondMuteWhileHoldingIsIgnored() {
        val audio = FakeAudio()
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.MUTE))
        assertFalse(c.mute(MuteMode.REDUCE, reducePercent = 0))
        assertEquals(listOf("ADJUST_MUTE"), audio.calls)
    }

    @Test
    fun unmuteWithoutMuteDoesNothing() {
        val audio = FakeAudio()
        AudioMuteController(audio).unmute()
        assertTrue(audio.calls.isEmpty())
    }

    // ------------------------------------------------- C2: quirky TV ROMs

    @Test
    fun unmuteStillSendsAdjustUnmuteWhenRomNeverReportsMute() {
        val audio = FakeAudio(reportsMute = false)
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.MUTE))
        assertTrue("stream really is muted", audio.muted)

        c.unmute()
        assertEquals(listOf("ADJUST_MUTE", "ADJUST_UNMUTE"), audio.calls)
        assertFalse("must never stay stuck muted", audio.muted)
    }

    @Test
    fun quirkyRomNeverReportsFalseUserOverride() {
        val audio = FakeAudio(reportsMute = false)
        val c = AudioMuteController(audio)
        c.mute(MuteMode.MUTE)
        assertFalse(c.userOverrode())
        assertEquals(MuteMode.MUTE, c.currentMode)
    }

    @Test
    fun confirmedMuteAlreadyUndoneByUserIsNotUnmutedAgain() {
        val audio = FakeAudio()
        val c = AudioMuteController(audio)
        c.mute(MuteMode.MUTE)
        audio.muted = false // user pressed unmute; the ROM reports it reliably
        c.unmute()
        assertEquals(listOf("ADJUST_MUTE"), audio.calls)
    }

    // --------------------------------------------- user already muted manually

    @Test
    fun userMutedStreamIsNeverTouched() {
        val audio = FakeAudio(muted = true)
        val c = AudioMuteController(audio)
        for (mode in MuteMode.values()) assertFalse(c.mute(mode))
        c.unmute()
        assertTrue(audio.calls.isEmpty())
        assertTrue("still muted by the user", audio.muted)
    }

    @Test
    fun userVolumeZeroIsNeverTouched() {
        val audio = FakeAudio(level = 0)
        val c = AudioMuteController(audio)
        for (mode in MuteMode.values()) assertFalse(c.mute(mode))
        c.unmute()
        assertTrue(audio.calls.isEmpty())
        assertEquals(0, audio.level)
    }

    // ------------------------------------------- user override during an ad

    @Test
    fun volumeUpDuringReduceToZeroIsUserOverrideAndRespected() {
        val audio = FakeAudio(level = 12)
        val c = AudioMuteController(audio)
        c.mute(MuteMode.REDUCE, reducePercent = 0)
        audio.level = 5 // user pressed Volume Up during the ad

        assertTrue(c.userOverrode())
        assertNull(c.currentMode)
        c.unmute()
        assertEquals("user's level kept", 5, audio.level)
    }

    @Test
    fun volumeUpDuringReduceIsUserOverride() {
        val audio = FakeAudio(level = 10)
        val c = AudioMuteController(audio)
        c.mute(MuteMode.REDUCE, reducePercent = 20)
        audio.level = 3
        assertTrue(c.userOverrode())
        c.unmute()
        assertEquals(3, audio.level)
    }

    @Test
    fun volumeDownDuringReduceIsNotOverrideButNotRestored() {
        val audio = FakeAudio(level = 10)
        val c = AudioMuteController(audio)
        c.mute(MuteMode.REDUCE, reducePercent = 50)
        audio.level = 4 // user turned it further down
        assertFalse(c.userOverrode())
        c.unmute()
        assertEquals("user's change respected", 4, audio.level)
    }

    @Test
    fun unmuteDuringConfirmedMuteIsUserOverride() {
        val audio = FakeAudio()
        val c = AudioMuteController(audio)
        c.mute(MuteMode.MUTE)
        assertFalse(c.userOverrode())
        audio.muted = false
        assertTrue(c.userOverrode())
        assertNull(c.currentMode)
    }

    // ------------------------------------------------ M2: crash recovery

    @Test
    fun muteIsPersistedAndClearedOnUnmute() {
        val store = MemoryStore()
        val c = AudioMuteController(FakeAudio(level = 12), store)
        c.mute(MuteMode.REDUCE, reducePercent = 0)
        assertEquals(MuteRecoveryState(MuteMode.REDUCE, savedVolume = 12, appliedVolume = 0, muteConfirmed = false), store.state)
        c.unmute()
        assertNull(store.state)
    }

    @Test
    fun userOverrideClearsPersistedState() {
        val store = MemoryStore()
        val audio = FakeAudio()
        val c = AudioMuteController(audio, store)
        c.mute(MuteMode.MUTE)
        assertNotNull(store.state)
        audio.muted = false
        assertTrue(c.userOverrode())
        assertNull(store.state)
    }

    @Test
    fun recoveryRestoresVolumeLoweredToZeroByDeadProcess() {
        val audio = FakeAudio(level = 12)
        val store = MemoryStore()
        AudioMuteController(audio, store).mute(MuteMode.REDUCE, reducePercent = 0)
        // ... process killed while holding the lowered volume; a new process starts:
        val fresh = AudioMuteController(audio, store)
        assertTrue(fresh.recoverFromPreviousProcess())
        assertEquals(12, audio.level)
        assertNull(store.state)
        assertNull(fresh.currentMode)
    }

    @Test
    fun recoveryRestoresReducedVolume() {
        val audio = FakeAudio(level = 3)
        val store = MemoryStore(MuteRecoveryState(MuteMode.REDUCE, savedVolume = 9, appliedVolume = 3, muteConfirmed = false))
        assertTrue(AudioMuteController(audio, store).recoverFromPreviousProcess())
        assertEquals(9, audio.level)
    }

    @Test
    fun recoveryUnmutesStreamMutedByDeadProcess() {
        val audio = FakeAudio(muted = true)
        val store = MemoryStore(MuteRecoveryState(MuteMode.MUTE, savedVolume = 0, appliedVolume = -1, muteConfirmed = true))
        assertTrue(AudioMuteController(audio, store).recoverFromPreviousProcess())
        assertFalse(audio.muted)
        assertEquals(listOf("ADJUST_UNMUTE"), audio.calls)
        assertNull(store.state)
    }

    @Test
    fun recoveryUnmutesEvenWhenRomNeverReportedTheMute() {
        val audio = FakeAudio(muted = true, reportsMute = false)
        val store = MemoryStore(MuteRecoveryState(MuteMode.MUTE, savedVolume = 0, appliedVolume = -1, muteConfirmed = false))
        assertTrue(AudioMuteController(audio, store).recoverFromPreviousProcess())
        assertFalse(audio.muted)
    }

    @Test
    fun recoveryRespectsVolumeChangedSinceTheCrash() {
        val audio = FakeAudio(level = 7)
        val store = MemoryStore(MuteRecoveryState(MuteMode.REDUCE, savedVolume = 12, appliedVolume = 0, muteConfirmed = false))
        assertTrue(AudioMuteController(audio, store).recoverFromPreviousProcess())
        assertEquals(7, audio.level)
        assertTrue(audio.calls.isEmpty())
        assertNull("stale record dropped", store.state)
    }

    @Test
    fun recoveryWithNothingPersistedDoesNothing() {
        val audio = FakeAudio()
        assertFalse(AudioMuteController(audio, MemoryStore()).recoverFromPreviousProcess())
        assertTrue(audio.calls.isEmpty())
    }

    @Test
    fun controllerWorksNormallyAfterRecovery() {
        val audio = FakeAudio(level = 0)
        val store = MemoryStore(MuteRecoveryState(MuteMode.REDUCE, savedVolume = 8, appliedVolume = 0, muteConfirmed = false))
        val c = AudioMuteController(audio, store)
        c.recoverFromPreviousProcess()
        assertEquals(8, audio.level)
        assertTrue(c.mute(MuteMode.REDUCE, reducePercent = 50))
        assertEquals(4, audio.level)
        c.unmute()
        assertEquals(8, audio.level)
    }

    // --------------------------------------------------- M7 / M1 polish

    @Test
    fun reportsFixedVolume() {
        assertTrue(AudioMuteController(FakeAudio(fixed = true)).isVolumeFixed)
        assertFalse(AudioMuteController(FakeAudio(fixed = false)).isVolumeFixed)
    }

    @Test
    fun statusToastsGoThroughNotifier() {
        val messages = mutableListOf<String>()
        val clock = Clock(0)
        val c = AudioMuteController(FakeAudio(), notify = { messages += it }, clock = clock)
        c.mute(MuteMode.MUTE, showToast = true)
        clock.now += AudioMuteController.MIN_TOAST_GAP_MS
        c.unmute(showToast = true)
        assertEquals(listOf(AudioMuteController.MSG_SILENCED, AudioMuteController.MSG_RESTORED), messages)
    }

    @Test
    fun ownToastsAndPillCanNeverReadAsAnAd() {
        val strictest = AdMatcher(matchStandaloneAdAnywhere = true)
        val own = listOf(
            AudioMuteController.MSG_SILENCED,
            AudioMuteController.MSG_LOWERED,
            AudioMuteController.MSG_RESTORED,
            "Muted · Skip", // res/values/strings.xml overlay_muted
            "Quiet · Skip" // res/values/strings.xml overlay_reduced
        )
        for (text in own) assertFalse(text, strictest.match(text).matched)
    }

    // ------------------------------------------------------------ playback (isMusicActive)

    @Test
    fun isMusicActiveReflectsBackend() {
        val audio = FakeAudio(playing = false)
        val c = AudioMuteController(audio)
        assertFalse(c.isMusicActive())
        audio.playing = true
        assertTrue(c.isMusicActive())
    }

    @Test
    fun isMusicActiveStaysTrueWhileWeHoldTheMute() {
        for (mode in MuteMode.values()) {
            val audio = FakeAudio(playing = true, level = 10)
            val c = AudioMuteController(audio)
            assertTrue(c.mute(mode))
            assertTrue("$mode: muting must not look like stopped playback", c.isMusicActive())
            c.unmute()
            assertTrue(c.isMusicActive())
        }
    }

    @Test
    fun isMusicActiveFailureReadsAsNotPlaying() {
        val c = AudioMuteController(FakeAudio(playing = true, failMusicActive = true))
        assertFalse(c.isMusicActive())
    }

    // ------------------------------------------------------------ toast rate limiting

    private class Clock(var now: Long = 0L) : () -> Long {
        override fun invoke(): Long = now
    }

    @Test
    fun toastsAreRateLimited() {
        val audio = FakeAudio()
        val toasts = mutableListOf<String>()
        val clock = Clock(1_000)
        val c = AudioMuteController(audio, notify = { toasts += it }, clock = clock)

        assertTrue(c.mute(MuteMode.MUTE, showToast = true))
        assertEquals(listOf(AudioMuteController.MSG_SILENCED), toasts)

        clock.now += 2_000 // flap: restored 2 s later
        c.unmute(showToast = true)
        clock.now += 1_000 // and silenced again 1 s after that
        assertTrue(c.mute(MuteMode.MUTE, showToast = true))
        assertEquals("no toast spam inside the gap", 1, toasts.size)
        assertTrue(audio.muted) // audio itself is still handled every time

        clock.now += AudioMuteController.MIN_TOAST_GAP_MS
        c.unmute(showToast = true)
        assertEquals(listOf(AudioMuteController.MSG_SILENCED, AudioMuteController.MSG_RESTORED), toasts)
    }

    @Test
    fun toastExactlyAtTheGapIsShown() {
        val toasts = mutableListOf<String>()
        val clock = Clock(0)
        val c = AudioMuteController(FakeAudio(), notify = { toasts += it }, clock = clock)
        c.mute(MuteMode.MUTE, showToast = true)
        clock.now = AudioMuteController.MIN_TOAST_GAP_MS
        c.unmute(showToast = true)
        assertEquals(2, toasts.size)
    }

    @Test
    fun suppressedToastsDoNotExtendTheGap() {
        val toasts = mutableListOf<String>()
        val clock = Clock(0)
        val c = AudioMuteController(FakeAudio(), notify = { toasts += it }, clock = clock)
        c.mute(MuteMode.MUTE, showToast = true) // t=0 shown
        clock.now = 4_000
        c.unmute(showToast = true) // suppressed
        clock.now = 5_000
        c.mute(MuteMode.MUTE, showToast = true) // 5 s after the last SHOWN toast
        assertEquals(listOf(AudioMuteController.MSG_SILENCED, AudioMuteController.MSG_SILENCED), toasts)
    }

    @Test
    fun noToastWhenNotRequested() {
        val toasts = mutableListOf<String>()
        val c = AudioMuteController(FakeAudio(), notify = { toasts += it }, clock = Clock(0))
        c.mute(MuteMode.MUTE, showToast = false)
        c.unmute(showToast = false)
        assertTrue(toasts.isEmpty())
    }
}
