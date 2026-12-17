package com.amit.emopal.presentation.home

import org.junit.Assert.assertEquals
import org.junit.Test

class MuteCountdownTest {
    @Test
    fun `under an hour shows minutes and seconds`() {
        assertEquals("5:00", muteTimeLeft(300_000L))
        assertEquals("0:09", muteTimeLeft(9_000L))
        assertEquals("19:59", muteTimeLeft(1_199_000L))
    }

    @Test
    fun `an hour or more shows hours and minutes`() {
        assertEquals("1h 0m", muteTimeLeft(3_600_000L))
        assertEquals("23h 59m", muteTimeLeft(86_399_000L))
    }

    @Test
    fun `ring shrinks from full to empty`() {
        assertEquals(1f, muteRingFraction(remainingMs = 300_000L, totalMs = 300_000L), 0.0001f)
        assertEquals(0.5f, muteRingFraction(remainingMs = 150_000L, totalMs = 300_000L), 0.0001f)
        assertEquals(0f, muteRingFraction(remainingMs = -5L, totalMs = 300_000L), 0.0001f)
    }

    @Test
    fun `the choices are 5 min, 20 min, 1 hr and 1 day, 5 min first`() {
        assertEquals(listOf(5, 20, 60, 1440), MuteChoices.map { it.minutes })
        assertEquals(5, MuteChoices.first().minutes)
    }
}
