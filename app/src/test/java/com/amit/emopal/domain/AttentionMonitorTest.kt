package com.amit.emopal.domain

import com.amit.emopal.domain.perception.AttentionAlert
import com.amit.emopal.domain.perception.AttentionLevel
import com.amit.emopal.domain.perception.AttentionTrack
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.service.AttentionMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The attention rules are the part of this app most likely to hurt someone if they're wrong, and
 * they're pure functions — so they get tested properly. No camera, no car, just timestamps.
 */
class AttentionMonitorTest {

    private val monitor = AttentionMonitor()

    private fun driver(
        yaw: Float = FaceSignal.ROAD_YAW_CENTER,
        eyesOpen: Float = 1f,
        at: Long
    ) = CabinSnapshot(
        timestamp = at,
        faces = listOf(
            FaceSignal(
                zone = OccupantZone.DRIVER,
                trackingId = 0,
                eyesOpen = eyesOpen,
                smile = 0f,
                tongueOut = 0f,
                headYawDegrees = yaw,
                headPitchDegrees = 0f,
                timestamp = at
            )
        )
    )

    @Test
    fun `nothing fires while parked`() {
        val result = monitor.next(
            AttentionTrack(), driver(yaw = 120f, at = 0L), DrivingState.Parked, 10_000L
        )
        assertNull(result.alert)
    }

    @Test
    fun `nothing fires while crawling in traffic`() {
        val result = monitor.next(
            AttentionTrack(), driver(yaw = 120f, at = 0L), DrivingState.Moving(4f), 10_000L
        )
        assertNull(result.alert)
    }

    @Test
    fun `a short glance away gets a non-verbal cue, not a lecture`() {
        val moving = DrivingState.Moving(50f)
        var track = AttentionTrack()
        var alert: AttentionAlert? = null

        // Look away at t=0, still away at t=3.5s
        monitor.next(track, driver(yaw = 120f, at = 0L), moving, 0L).let { track = it.track }
        monitor.next(track, driver(yaw = 120f, at = 3_500L), moving, 3_500L).let {
            track = it.track; alert = it.alert
        }

        assertEquals(AttentionLevel.GLANCING_AWAY, track.level)
        assertTrue(alert is AttentionAlert.LookAhead)
    }

    @Test
    fun `a long glance escalates to speech`() {
        val moving = DrivingState.Moving(50f)
        var track = AttentionTrack()
        monitor.next(track, driver(yaw = 120f, at = 0L), moving, 0L).let { track = it.track }
        val result = monitor.next(track, driver(yaw = 120f, at = 7_000L), moving, 7_000L)

        assertEquals(AttentionLevel.EYES_OFF_ROAD, result.track.level)
        assertTrue(result.alert is AttentionAlert.Spoken)
    }

    @Test
    fun `it cannot nag - a second alert inside the cooldown is suppressed`() {
        val moving = DrivingState.Moving(50f)
        var track = AttentionTrack()
        monitor.next(track, driver(yaw = 120f, at = 0L), moving, 0L).let { track = it.track }
        monitor.next(track, driver(yaw = 120f, at = 7_000L), moving, 7_000L).let { track = it.track }

        val second = monitor.next(track, driver(yaw = 120f, at = 15_000L), moving, 15_000L)

        assertNull(second.alert)
    }

    @Test
    fun `closed eyes escalate faster than a glance`() {
        val moving = DrivingState.Moving(50f)
        var track = AttentionTrack()
        monitor.next(track, driver(eyesOpen = 0.05f, at = 0L), moving, 0L).let { track = it.track }
        val result = monitor.next(track, driver(eyesOpen = 0.05f, at = 1_500L), moving, 1_500L)

        assertEquals(AttentionLevel.DROWSY, result.track.level)
        assertTrue((result.alert as AttentionAlert.Spoken).urgent)
    }
}
