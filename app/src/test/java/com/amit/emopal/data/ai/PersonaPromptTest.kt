package com.amit.emopal.data.ai

import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.SessionContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaPromptTest {

    private val a = SessionContext(
        petName = "Zorbix", occupantCount = 2, driving = DrivingState.Parked, language = "hi-IN",
        remembered = listOf("likes cardamom chai"), knownPlaces = listOf("Quillon Lane", "Mount Fuzz"),
        musicPlaying = "Moonwalk by Nobody"
    )
    private val b = SessionContext(
        petName = "Pixel", occupantCount = 1, driving = DrivingState.Unknown, language = "en-IN",
        remembered = emptyList(), knownPlaces = emptyList(), musicPlaying = null
    )

    @Test
    fun static_is_identical_for_any_context() {
        // static() takes no context at all; the guarantee is that nothing per-session leaks in.
        val s = PersonaPrompt.static()
        assertEquals(s, PersonaPrompt.static())
        for (v in listOf("Zorbix", "likes cardamom chai", "Quillon Lane", "Mount Fuzz", "Moonwalk by Nobody")) {
            assertFalse("static() leaks $v", v in s)
        }
        assertFalse(PersonaPrompt.session(a) == PersonaPrompt.session(b))
    }

    @Test
    fun session_carries_context() {
        val s = PersonaPrompt.session(a)
        assertTrue(a.petName in s)
        a.knownPlaces.forEach { assertTrue(it in s) }
        assertTrue(a.musicPlaying!! in s)
        assertTrue("likes cardamom chai" in s)
    }

    @Test
    fun build_is_static_then_session() {
        assertTrue(PersonaPrompt.build(a).startsWith(PersonaPrompt.static()))
        assertTrue(PersonaPrompt.build(a).endsWith(PersonaPrompt.session(a)))
    }

    @Test
    fun a_plan_without_web_answers_is_never_told_about_webSearch() {
        val free = PersonaPrompt.static(webSearch = false)
        assertFalse("webSearch" in free)
        assertFalse("search anything" in free)
        assertTrue("can't look that up" in free)
        assertEquals(free, PersonaPrompt.static(webSearch = false))
        assertTrue(PersonaPrompt.build(a, webSearch = false).startsWith(free))
        assertFalse("webSearch" in PersonaPrompt.build(a, webSearch = false))
    }

    @Test
    fun the_default_prompt_still_offers_webSearch() {
        assertTrue("call webSearch rather than guessing" in PersonaPrompt.static())
        assertEquals(PersonaPrompt.static(), PersonaPrompt.static(webSearch = true))
        assertFalse("can't look that up" in PersonaPrompt.static())
    }
}
