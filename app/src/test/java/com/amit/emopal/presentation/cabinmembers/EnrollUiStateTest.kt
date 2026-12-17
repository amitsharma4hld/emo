package com.amit.emopal.presentation.cabinmembers

import com.amit.emopal.domain.identity.MemberSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrollUiStateTest {

    private fun samples(withPicture: Int, without: Int) =
        List(without) { MemberSample("old$it", null) } + List(withPicture) { MemberSample("new$it", "/p/new$it.jpg") }

    @Test
    fun `the count is the number of tiles, pictures or not`() {
        val state = EnrollUiState(step = EnrollStep.CAPTURE, samples = samples(withPicture = 3, without = 12))
        assertEquals(15, state.totalSamples)
        assertEquals(15, state.samples.size)
        assertEquals(12, state.withoutPicture)
        assertTrue(state.canFinish)
    }

    @Test
    fun `a member whose photos all predate pictures still shows a tile per photo`() {
        val state = EnrollUiState(samples = samples(withPicture = 0, without = 12))
        assertEquals(12, state.samples.size)
        assertEquals(12, state.totalSamples)
    }

    @Test
    fun `a new member starts at zero and needs three`() {
        val state = EnrollUiState()
        assertEquals(0, state.totalSamples)
        assertFalse(state.canFinish)
        assertEquals(3, state.remaining)
    }

    @Test
    fun `fewer than three photos asks for the rest`() {
        val state = EnrollUiState(samples = samples(withPicture = 1, without = 1))
        assertFalse(state.canFinish)
        assertEquals(1, state.remaining)
    }
}
