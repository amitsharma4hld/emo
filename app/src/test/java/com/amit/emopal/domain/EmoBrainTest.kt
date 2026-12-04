package com.amit.emopal.domain

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.Emotion
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.service.EmoBrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmoBrainTest {

    private val clock = BrainTestClock(startAt = 10_000_000L)
    private val brain = EmoBrain(clock)

    @Test
    fun `starts content`() {
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `a reported neutral feeling stays content`() {
        brain.reportMood(Emotion.NEUTRAL)
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `tired, stressed, sad and angry all turn EMO concerned`() {
        for (feeling in listOf(Emotion.TIRED, Emotion.STRESSED, Emotion.SAD, Emotion.ANGRY)) {
            brain.onSessionStarted()
            brain.reportMood(feeling)
            assertEquals(feeling.name, Mood.CONCERNED, brain.mood.value)
        }
    }

    @Test
    fun `a reported happy feeling delights EMO`() {
        brain.reportMood(Emotion.HAPPY)
        assertEquals(Mood.DELIGHTED, brain.mood.value)
    }

    @Test
    fun `excitement and pride are mirrored`() {
        brain.reportMood(Emotion.EXCITED)
        assertEquals(Mood.EXCITED, brain.mood.value)
        brain.reportMood(Emotion.PROUD)
        assertEquals(Mood.PROUD, brain.mood.value)
    }

    @Test
    fun `a bored human gets a playful EMO, not a bored one`() {
        brain.reportMood(Emotion.BORED)
        assertEquals(Mood.PLAYFUL, brain.mood.value)
    }

    @Test
    fun `a compliment makes EMO shy and an insult makes it annoyed`() {
        brain.reportMood(Emotion.AFFECTIONATE)
        assertEquals(Mood.SHY, brain.mood.value)
        brain.reportMood(Emotion.RUDE)
        assertEquals(Mood.ANNOYED, brain.mood.value)
    }

    @Test
    fun `a strong smile signal delights EMO on its own`() {
        brain.onFaceSignal(smiling(0.9f))
        assertEquals(Mood.DELIGHTED, brain.mood.value)
    }

    @Test
    fun `a faint smile signal is not enough on its own`() {
        brain.onFaceSignal(smiling(0.2f))
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `no face signal at all is a no-op`() {
        brain.onFaceSignal(null)
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `a new session resets an ongoing mood`() {
        brain.reportMood(Emotion.TIRED)
        assertEquals(Mood.CONCERNED, brain.mood.value)
        brain.onSessionStarted()
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `a reaction mood fades back to content after its lifetime`() {
        brain.reportMood(Emotion.HAPPY)
        clock.advance(10_000L)
        brain.tick(DrivingState.Parked)
        assertEquals("still fresh", Mood.DELIGHTED, brain.mood.value)
        clock.advance(30_000L)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `left alone while parked EMO gets bored, then sleepy, then falls asleep`() {
        clock.advance(EmoBrain.BORED_AFTER_MS + 1)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.BORED, brain.mood.value)

        clock.advance(EmoBrain.SLEEPY_AFTER_MS - EmoBrain.BORED_AFTER_MS)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.SLEEPY, brain.mood.value)

        clock.advance(EmoBrain.ASLEEP_AFTER_MS - EmoBrain.SLEEPY_AFTER_MS)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.ASLEEP, brain.mood.value)
    }

    @Test
    fun `EMO never dozes while the car is moving — it focuses instead`() {
        clock.advance(EmoBrain.ASLEEP_AFTER_MS + 1)
        brain.tick(DrivingState.Moving(60f))
        assertEquals(Mood.FOCUSED, brain.mood.value)
        assertFalse(brain.mood.value.isDozing)
    }

    @Test
    fun `starting to move wakes a dozing EMO`() {
        clock.advance(EmoBrain.ASLEEP_AFTER_MS + 1)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.ASLEEP, brain.mood.value)
        brain.tick(DrivingState.Moving(40f))
        assertFalse(brain.mood.value.isDozing)
    }

    @Test
    fun `an interaction wakes EMO with a start and reports that it did`() {
        clock.advance(EmoBrain.ASLEEP_AFTER_MS + 1)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.ASLEEP, brain.mood.value)

        assertTrue(brain.onInteraction())
        assertEquals(Mood.SURPRISED, brain.mood.value)
        assertFalse("already awake", brain.onInteraction())
    }

    @Test
    fun `talking to a bored EMO cheers it up`() {
        clock.advance(EmoBrain.BORED_AFTER_MS + 1)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.BORED, brain.mood.value)
        brain.onInteraction()
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `the app cannot request the idle-arc moods directly`() {
        brain.feel(Mood.ASLEEP)
        assertEquals(Mood.CONTENT, brain.mood.value)
        brain.feel(Mood.SLEEPY)
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    @Test
    fun `focus lifts once the car stops`() {
        clock.advance(EmoBrain.FOCUS_AFTER_MS + 1)
        brain.tick(DrivingState.Moving(60f))
        assertEquals(Mood.FOCUSED, brain.mood.value)
        brain.tick(DrivingState.Parked)
        assertEquals(Mood.CONTENT, brain.mood.value)
    }

    private fun smiling(amount: Float) = FaceSignal(
        zone = OccupantZone.DRIVER,
        trackingId = 0,
        eyesOpen = 1f,
        smile = amount,
        tongueOut = 0f,
        headYawDegrees = 0f,
        headPitchDegrees = 0f,
        timestamp = 0L
    )
}

private class BrainTestClock(startAt: Long) : Clock {
    private var current = startAt
    override fun now(): Long = current
    fun advance(ms: Long) { current += ms }
}
