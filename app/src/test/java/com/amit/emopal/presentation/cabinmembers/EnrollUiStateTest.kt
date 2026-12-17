package com.amit.emopal.presentation.cabinmembers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrollUiStateTest {

    @Test
    fun `an existing member's saved photos count toward the tally`() {
        val state = EnrollUiState(step = EnrollStep.CAPTURE, savedSamples = 17)
        assertEquals(17, state.totalSamples)
        assertTrue(state.canFinish)
        assertEquals(0, state.remaining)
    }

    @Test
    fun `saved and new photos add up`() {
        val state = EnrollUiState(savedSamples = 1, acceptedSamples = listOf("a.jpg"))
        assertEquals(2, state.totalSamples)
        assertFalse(state.canFinish)
        assertEquals(1, state.remaining)
    }

    @Test
    fun `a new member starts at zero and needs three`() {
        val state = EnrollUiState()
        assertEquals(0, state.totalSamples)
        assertFalse(state.canFinish)
        assertEquals(3, state.remaining)
    }
}
