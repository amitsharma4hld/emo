package com.amit.emopal.domain

import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.service.DrowsinessAssessor
import com.amit.emopal.domain.service.SleepinessAssessment
import com.amit.emopal.domain.service.SleepinessCoach
import com.amit.emopal.domain.service.SleepinessCue
import com.amit.emopal.domain.service.SleepinessLevel
import com.amit.emopal.domain.service.SleepinessSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepinessWatchTest {

    private fun face(eyes: Float = 0.9f, jaw: Float = 0f, pitch: Float = 0f, yaw: Float = FaceSignal.ROAD_YAW_CENTER) =
        FaceSignal(OccupantZone.DRIVER, 0, eyesOpen = eyes, smile = 0f, tongueOut = 0f, jawOpen = jaw,
            headYawDegrees = yaw, headPitchDegrees = pitch, timestamp = 0)

    /** Feeds one face every 166 ms (6 fps) from [from] until [until]; returns every assessment. */
    private fun DrowsinessAssessor.feed(from: Long, until: Long, f: FaceSignal): List<SleepinessAssessment> {
        val out = mutableListOf<SleepinessAssessment>()
        var t = from
        while (t < until) { out += observe(f, t); t += 166 }
        return out
    }

    @Test
    fun `an alert driver stays alert`() {
        val a = DrowsinessAssessor()
        val last = a.feed(0, 60_000, face()).last()
        assertEquals(SleepinessLevel.ALERT, last.level)
        assertEquals(0f, last.signals.heavyEyes)
    }

    @Test
    fun `talking is not a yawn, a long wide jaw is`() {
        val a = DrowsinessAssessor()
        a.feed(0, 5_000, face())
        assertTrue(a.feed(5_000, 5_800, face(jaw = 0.6f)).none { it.cue == SleepinessCue.YAWN })
        a.feed(5_800, 7_000, face())
        val yawn = a.feed(7_000, 9_500, face(jaw = 0.7f))
        assertEquals(1, yawn.count { it.cue == SleepinessCue.YAWN })
        assertEquals(SleepinessLevel.MILD, yawn.last().level)
    }

    @Test
    fun `three yawns make it moderate`() {
        val a = DrowsinessAssessor()
        var t = 0L
        repeat(3) {
            a.feed(t, t + 10_000, face()); t += 10_000
            a.feed(t, t + 2_000, face(jaw = 0.7f)); t += 2_000
        }
        assertEquals(SleepinessLevel.MODERATE, a.feed(t, t + 500, face()).last().level)
    }

    @Test
    fun `eyes shut over a second is a microsleep and severe`() {
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face())
        val shut = a.feed(10_000, 11_600, face(eyes = 0.05f))
        assertEquals(SleepinessCue.MICROSLEEP, shut.mapNotNull { it.cue }.single())
        assertEquals(SleepinessLevel.SEVERE, shut.last().level)
        // A normal blink is not.
        val b = DrowsinessAssessor()
        b.feed(0, 10_000, face())
        assertTrue(b.feed(10_000, 10_300, face(eyes = 0.05f)).all { it.cue == null })
    }

    @Test
    fun `head dropping and coming back is a nod, looking down for long is not`() {
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face(pitch = 5f))
        a.feed(10_000, 11_000, face(pitch = -20f))
        val back = a.feed(11_000, 11_500, face(pitch = 5f))
        assertEquals(SleepinessCue.NOD, back.mapNotNull { it.cue }.single())
        assertEquals(SleepinessLevel.MODERATE, back.last().level)

        val b = DrowsinessAssessor()
        b.feed(0, 10_000, face(pitch = 5f))
        b.feed(10_000, 16_000, face(pitch = -20f)) // reading something for 6 s
        assertTrue(b.feed(16_000, 16_500, face(pitch = 5f)).all { it.cue == null })
    }

    @Test
    fun `heavy eyes over a minute raise the level`() {
        val a = DrowsinessAssessor()
        var t = 0L
        // 20% of each 5 s with drooping (not shut) eyes.
        repeat(12) {
            a.feed(t, t + 4_000, face()); t += 4_000
            a.feed(t, t + 1_000, face(eyes = 0.3f)); t += 1_000
        }
        val level = a.feed(t, t + 166, face()).last()
        assertTrue(level.signals.heavyEyes in 0.15f..0.25f)
        assertEquals(SleepinessLevel.MODERATE, level.level)
    }

    @Test
    fun `signals age out and the level comes back down`() {
        val a = DrowsinessAssessor()
        a.feed(0, 5_000, face())
        a.feed(5_000, 7_000, face(jaw = 0.7f))
        assertEquals(SleepinessLevel.ALERT, a.feed(7_000, 6 * 60_000 + 10_000, face()).last().level)
    }

    private fun at(level: SleepinessLevel, cue: SleepinessCue? = null) =
        SleepinessAssessment(level, SleepinessSignals(yawns = 1), cue)

    @Test
    fun `coach speaks once per level on the way up and repeats only at moderate and above`() {
        val c = SleepinessCoach()
        val lang = DriverLanguage.HINGLISH
        assertNull(c.next(at(SleepinessLevel.ALERT), lang, 0))
        val mild = c.next(at(SleepinessLevel.MILD), lang, 1_000)!!
        assertEquals(false, mild.speakLocally)
        assertNull(c.next(at(SleepinessLevel.MILD), lang, 10 * 60_000))
        val moderate = c.next(at(SleepinessLevel.MODERATE), lang, 10 * 60_000 + 1)!!
        assertTrue(moderate.line.contains("muh dho"))
        assertNull(c.next(at(SleepinessLevel.MODERATE), lang, 10 * 60_000 + 60_000))
        assertNotNull(c.next(at(SleepinessLevel.MODERATE), lang, 10 * 60_000 + SleepinessCoach.MODERATE_REPEAT_MS + 1))
    }

    @Test
    fun `a microsleep is said out loud at once, even right after another warning`() {
        val c = SleepinessCoach()
        c.next(at(SleepinessLevel.MILD), DriverLanguage.HINDI, 0)
        val severe = c.next(at(SleepinessLevel.MILD, SleepinessCue.MICROSLEEP), DriverLanguage.HINDI, 2_000)!!
        assertTrue(severe.urgent && severe.speakLocally)
        assertTrue(severe.line.contains("गाड़ी रोक"))
        assertEquals(SleepinessLevel.SEVERE, c.worstLevel)
        assertNull(c.next(at(SleepinessLevel.SEVERE, SleepinessCue.MICROSLEEP), DriverLanguage.HINDI, 5_000))
        assertNotNull(c.next(at(SleepinessLevel.SEVERE, SleepinessCue.MICROSLEEP), DriverLanguage.HINDI, 13_000))
    }

    @Test
    fun `the hint tells the model what the camera saw`() {
        val text = SleepinessCoach.describe(SleepinessSignals(heavyEyes = 0.18f, yawns = 3, nods = 1))
        assertEquals("head nodded once, 3 yawns, eyes heavy 18% of the last minute in the last few minutes", text)
    }

    @Test
    fun `driver language follows what they said`() {
        assertEquals(DriverLanguage.HINDI, DriverLanguage.detect("मुझे नींद आ रही है"))
        assertEquals(DriverLanguage.HINGLISH, DriverLanguage.detect("Neend aa rahi hai, mera dhyan rakhna"))
        assertEquals(DriverLanguage.ENGLISH, DriverLanguage.detect("I'm feeling sleepy, keep an eye on me"))
        assertEquals(DriverLanguage.HINGLISH, DriverLanguage.detect("எனக்கு தூக்கம் வருது"))
        assertNull(DriverLanguage.detect("..."))
    }
}
