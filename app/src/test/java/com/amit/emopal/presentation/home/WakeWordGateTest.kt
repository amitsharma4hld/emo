package com.amit.emopal.presentation.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordGateTest {

    @Test
    fun `answers Hey EMO when on screen, not muted and not already talking`() =
        assertTrue(shouldAnswerWakeWord(muted = false, onScreen = true, sessionOpen = false))

    @Test
    fun `ignores Hey EMO while muted`() =
        assertFalse(shouldAnswerWakeWord(muted = true, onScreen = true, sessionOpen = false))

    @Test
    fun `ignores Hey EMO off screen`() =
        assertFalse(shouldAnswerWakeWord(muted = false, onScreen = false, sessionOpen = false))

    @Test
    fun `ignores Hey EMO during a conversation`() =
        assertFalse(shouldAnswerWakeWord(muted = false, onScreen = true, sessionOpen = true))
}
