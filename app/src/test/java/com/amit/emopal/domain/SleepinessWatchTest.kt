package com.amit.emopal.domain

import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.perception.CabinSnapshot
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
    fun `a quick dip is a nod, a head that stays down counts at once`() {
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face(pitch = 5f))
        a.feed(10_000, 11_000, face(pitch = -20f))
        val back = a.feed(11_000, 11_500, face(pitch = 5f))
        assertEquals(SleepinessCue.NOD, back.mapNotNull { it.cue }.single())
        assertEquals(SleepinessLevel.MODERATE, back.last().level)

        // On-device 2026-12-06: the head went to -30° and stayed there; nothing was said.
        val b = DrowsinessAssessor()
        b.feed(0, 10_000, face(pitch = -2f))
        val down = b.feed(10_000, 16_000, face(pitch = -31f))
        assertEquals(1, down.count { it.cue == SleepinessCue.NOD })
        assertTrue(b.feed(16_000, 16_500, face(pitch = -2f)).all { it.cue == null }) // not counted twice
    }

    @Test
    fun `a smaller yawn and eyes that never read fully shut still count`() {
        // On-device 2026-12-06: a real yawn peaked at jaw 0.33; shut eyes read 0.21 open.
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face(eyes = 0.88f))
        assertEquals(1, a.feed(10_000, 12_000, face(jaw = 0.33f)).count { it.cue == SleepinessCue.YAWN })
        a.feed(12_000, 15_000, face(eyes = 0.88f))
        assertEquals(1, a.feed(15_000, 17_000, face(eyes = 0.24f)).count { it.cue == SleepinessCue.MICROSLEEP })
    }

    @Test
    fun `turning the face away, or out of view, for a few seconds is a look-away`() {
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face(yaw = -15f))
        assertTrue(a.feed(10_000, 11_500, face(yaw = 25f)).all { it.cue == null }) // a glance
        a.feed(11_500, 13_000, face(yaw = -15f))
        assertEquals(1, a.feed(13_000, 17_000, face(yaw = 30f)).count { it.cue == SleepinessCue.LOOK_AWAY })

        val b = DrowsinessAssessor()
        b.feed(0, 10_000, face(yaw = -15f))
        b.feed(10_000, 10_300, face(yaw = 0f)) // starting to turn
        var gone = listOf<SleepinessAssessment>()
        var t = 10_300L
        while (t < 14_300) { gone = gone + b.observe(null, t); t += 166 }
        assertEquals(1, gone.count { it.cue == SleepinessCue.LOOK_AWAY })
    }

    @Test
    fun `coach says eyes-on-road, but not right on top of another warning`() {
        val c = SleepinessCoach()
        val away = SleepinessAssessment(SleepinessLevel.ALERT, SleepinessSignals(lookAways = 1), SleepinessCue.LOOK_AWAY)
        val first = c.next(away, DriverLanguage.HINGLISH, 0)!!
        assertTrue(first.lookAway && first.line.contains("road"))
        assertNull(c.next(away, DriverLanguage.HINGLISH, 10_000))
        assertNotNull(c.next(away, DriverLanguage.HINGLISH, 25_000))
        c.next(at(SleepinessLevel.MODERATE), DriverLanguage.HINGLISH, 60_000)
        assertNull(c.next(away, DriverLanguage.HINGLISH, 63_000))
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
        assertEquals(false, mild.urgent)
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
        assertTrue(severe.urgent)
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

    @Test
    fun `a yawn that tips the head back is one yawn, not nods`() {
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face(pitch = 0f))
        val yawn = a.feed(10_000, 12_500, face(jaw = 0.6f, pitch = 25f)) +
            a.feed(12_500, 13_500, face(pitch = 0f))
        assertEquals(listOf(SleepinessCue.YAWN), yawn.mapNotNull { it.cue })
    }

    @Test
    fun `the first seconds only learn, so talking to EMO at the start is not sleepiness`() {
        // Drive 2026-12-06: warnings 7 s in, built from the first frame's head position.
        val a = DrowsinessAssessor()
        val start = a.feed(0, 2_000, face(pitch = 20f)) +
            a.feed(2_000, 4_000, face(pitch = -9f, eyes = 0.3f)) +
            a.feed(4_000, 8_000, face(pitch = 20f))
        assertTrue(start.all { it.cue == null && it.level == SleepinessLevel.ALERT })
    }

    @Test
    fun `looking down at the phone is not a microsleep, a short look is not a nod`() {
        val a = DrowsinessAssessor()
        a.feed(0, 30_000, face(pitch = 18f))
        // 1.8 s looking down at the screen, lids reading shut.
        val glance = a.feed(30_000, 31_800, face(pitch = -9f, eyes = 0.1f)) + a.feed(31_800, 33_000, face(pitch = 18f))
        assertTrue(glance.all { it.cue == null })
        assertEquals(SleepinessLevel.ALERT, glance.last().level)
        // Eyes shut while looking at the road still are.
        assertEquals(1, a.feed(33_000, 35_000, face(pitch = 18f, eyes = 0.1f)).count { it.cue == SleepinessCue.MICROSLEEP })
    }

    @Test
    fun `a face the camera drops while facing the road is not a look-away`() {
        val a = DrowsinessAssessor()
        a.feed(0, 10_000, face(yaw = 15f))
        var lost = listOf<SleepinessAssessment>()
        var t = 10_000L
        while (t < 25_000) { lost = lost + a.observe(null, t); t += 166 }
        assertTrue(lost.all { it.cue == null })
    }

    @Test
    fun `with several faces and no driver zone, the nearest is watched`() {
        val near = face(eyes = 0.1f).copy(zone = OccupantZone.REAR, faceHeight = 0.16f)
        val far = face().copy(zone = OccupantZone.REAR, faceHeight = 0.08f)
        assertEquals(near, CabinSnapshot(0, listOf(far, near)).watchedFace)
    }
}
