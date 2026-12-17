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
        var fixed: Boolean = false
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
    fun duckThenUnmuteRestoresVolume() {
        val audio = FakeAudio(level = 12)
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.DUCK))
        assertEquals(0, audio.level)
        assertEquals(MuteMode.DUCK, c.currentMode)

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
    fun secondMuteWhileHoldingIsIgnored() {
        val audio = FakeAudio()
        val c = AudioMuteController(audio)
        assertTrue(c.mute(MuteMode.MUTE))
        assertFalse(c.mute(MuteMode.DUCK))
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
    fun volumeUpDuringDuckIsUserOverrideAndRespected() {
        val audio = FakeAudio(level = 12)
        val c = AudioMuteController(audio)
        c.mute(MuteMode.DUCK)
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
        c.mute(MuteMode.DUCK)
        assertEquals(MuteRecoveryState(MuteMode.DUCK, savedVolume = 12, appliedVolume = 0, muteConfirmed = false), store.state)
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
    fun recoveryRestoresVolumeDuckedByDeadProcess() {
        val audio = FakeAudio(level = 12)
        val store = MemoryStore()
        AudioMuteController(audio, store).mute(MuteMode.DUCK)
        // ... process killed while holding the duck; a new process starts:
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
        val store = MemoryStore(MuteRecoveryState(MuteMode.DUCK, savedVolume = 12, appliedVolume = 0, muteConfirmed = false))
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
        val store = MemoryStore(MuteRecoveryState(MuteMode.DUCK, savedVolume = 8, appliedVolume = 0, muteConfirmed = false))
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
        val c = AudioMuteController(FakeAudio(), notify = { messages += it })
        c.mute(MuteMode.MUTE, showToast = true)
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
}
