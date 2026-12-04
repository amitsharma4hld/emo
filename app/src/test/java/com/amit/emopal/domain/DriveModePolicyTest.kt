package com.amit.emopal.domain

import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.service.DriveModePolicy
import com.amit.emopal.domain.service.FaceIntensity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveModePolicyTest {

    private val policy = DriveModePolicy()

    @Test
    fun `video while moving becomes audio, never a picture`() {
        val decision = policy.evaluate(PetCommand.PlayVideo("lofi"), DrivingState.Moving(60f))
        assertTrue(decision is DriveModePolicy.Decision.Substitute)
    }

    @Test
    fun `video is allowed when parked`() {
        assertEquals(
            DriveModePolicy.Decision.Allow,
            policy.evaluate(PetCommand.PlayVideo("lofi"), DrivingState.Parked)
        )
    }

    @Test
    fun `music is always allowed`() {
        assertEquals(
            DriveModePolicy.Decision.Allow,
            policy.evaluate(PetCommand.PlayMusic("anything"), DrivingState.Moving(90f))
        )
    }

    @Test
    fun `playing your usual and disliking a song are always allowed too`() {
        assertEquals(
            DriveModePolicy.Decision.Allow,
            policy.evaluate(PetCommand.PlayMyUsual, DrivingState.Moving(90f))
        )
        assertEquals(
            DriveModePolicy.Decision.Allow,
            policy.evaluate(PetCommand.DislikeCurrentSong, DrivingState.Moving(90f))
        )
    }

    @Test
    fun `the face dims at speed`() {
        assertEquals(FaceIntensity.FULL, policy.faceIntensity(DrivingState.Parked))
        assertEquals(FaceIntensity.CALM, policy.faceIntensity(DrivingState.Moving(4f)))
        assertEquals(FaceIntensity.MINIMAL, policy.faceIntensity(DrivingState.Moving(60f)))
    }

    @Test
    fun `parked mode is confirmed-parked only, not just a guess`() {
        assertTrue(policy.parkedModeEnabled(DrivingState.Parked))
        assertFalse(policy.parkedModeEnabled(DrivingState.Moving(30f)))
        assertFalse(policy.parkedModeEnabled(DrivingState.Unknown))
    }

    @Test
    fun `passenger play is the one thing that arms the face game while moving`() {
        assertFalse(policy.faceGameEnabled(DrivingState.Moving(60f), passengerPlaying = false))
        assertTrue(policy.faceGameEnabled(DrivingState.Moving(60f), passengerPlaying = true))
        assertTrue(policy.faceGameEnabled(DrivingState.Parked, passengerPlaying = false))
    }

    @Test
    fun `while moving, only a rear face is ever eligible for the face game`() {
        val driver = face(OccupantZone.DRIVER)
        val front = face(OccupantZone.FRONT_PASSENGER)
        val rear = face(OccupantZone.REAR)

        assertEquals(rear, policy.eligibleFace(listOf(driver, front, rear), DrivingState.Moving(60f)))
        assertNull(policy.eligibleFace(listOf(driver, front), DrivingState.Moving(60f)))
    }

    @Test
    fun `parked, any face is eligible, driver included`() {
        val driver = face(OccupantZone.DRIVER)
        assertEquals(driver, policy.eligibleFace(listOf(driver), DrivingState.Parked))
    }

    private fun face(zone: OccupantZone) = FaceSignal(
        zone = zone,
        trackingId = 0,
        eyesOpen = 1f,
        smile = 0f,
        tongueOut = 0f,
        headYawDegrees = 0f,
        headPitchDegrees = 0f,
        timestamp = 0L
    )
}
