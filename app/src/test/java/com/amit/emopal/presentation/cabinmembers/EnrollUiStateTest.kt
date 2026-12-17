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

class EnrollUiStatePhotosTest {

    @Test
    fun `every saved photo with a picture is shown, then the new ones`() {
        val state = EnrollUiState(savedSamples = 2, savedPhotos = listOf("a.jpg", "b.jpg"), acceptedSamples = listOf("c.jpg"))
        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), state.shownPhotos)
        assertEquals(0, state.previewsMissing)
    }

    @Test
    fun `older photos saved without a picture are counted, not hidden`() {
        val state = EnrollUiState(savedSamples = 17, savedPhotos = listOf("thumb.jpg"))
        assertEquals(17, state.totalSamples)
        assertEquals(1, state.shownPhotos.size)
        assertEquals(16, state.previewsMissing)
    }
}
