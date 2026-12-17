package com.amit.emopal.domain

import com.amit.emopal.domain.service.MuteController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteControllerTest {
    private val clock = InitiativeTestClock(startAt = 1_000_000L)
    private val store = FakeProactiveStateStore()

    @Test
    fun `muting publishes when it ends and for how long`() {
        val mute = MuteController(clock, store)
        mute.mute(5 * 60_000L)
        assertEquals(1_000_000L + 300_000L, mute.state.value?.until)
        assertEquals(300_000L, mute.state.value?.totalMs)
        assertTrue(mute.isMuted())
    }

    @Test
    fun `unmute clears it`() {
        val mute = MuteController(clock, store)
        mute.mute(60_000L)
        mute.unmute()
        assertNull(mute.state.value)
        assertFalse(mute.isMuted())
    }

    @Test
    fun `a mute saved before a restart is picked up, counting down from what is left`() {
        store.setMutedUntil(1_000_000L + 120_000L)
        val mute = MuteController(clock, store)
        assertEquals(120_000L, mute.state.value?.totalMs)
        assertTrue(mute.isMuted())
    }

    @Test
    fun `an expired saved mute is not shown`() {
        store.setMutedUntil(999_000L)
        assertNull(MuteController(clock, store).state.value)
    }
}
