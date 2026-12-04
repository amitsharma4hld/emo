package com.amit.emopal.domain.service

import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single gate between "the model wants to do X" and X happening.
 *
 * Two things drive every rule here:
 *
 * 1. **Video to a driver is illegal and dangerous.** Playing a YouTube *video* on a dash-mounted
 *    screen while moving is distracted driving under the Motor Vehicles Act, and Play policy
 *    treats it the same way. So a video request while moving becomes audio, or is deferred.
 *
 * 2. **The face is itself a distraction source.** An expressive animated character on the
 *    dashboard is designed to be looked at — which is exactly wrong at 60 km/h. So while moving,
 *    the face gets dimmer, slower, and stops doing anything that rewards looking at it.
 *    Parked Mode (mirroring a smile, a wink, a stuck-out tongue, staring back) is confirmed-parked
 *    only for the same reason: it is a game that pays the driver for taking their eyes off the
 *    road, and it stays off on a plain "not moving yet" guess — see [parkedModeEnabled].
 */
@Singleton
class DriveModePolicy @Inject constructor() {

    fun evaluate(command: PetCommand, driving: DrivingState): Decision = when (command) {
        is PetCommand.PlayVideo -> when {
            !driving.isMoving -> Decision.Allow
            else -> Decision.Substitute(
                "I can't put a video up while we're moving. Want the audio instead?"
            )
        }
        is PetCommand.RecordClip -> when {
            !driving.isMoving -> Decision.Allow
            driving.isCrawling -> Decision.Allow
            else -> Decision.Block("Let's do that when we've stopped.")
        }
        is PetCommand.Express -> if (driving.isMoving && !driving.isCrawling) {
            Decision.Block("")
        } else {
            Decision.Allow
        }
        // Always allowed — it only arms the back-seat face game, it doesn't perform one. The
        // actual restriction (back seat only, dimmed intensity) lives in [eligibleFace] and
        // [faceIntensity], applied every frame regardless of when this was called.
        is PetCommand.PlayWithMe -> Decision.Allow
        else -> Decision.Allow
    }

    /**
     * Whether a [com.amit.emopal.domain.model.ScreenCard] may go up at all. A card is the most
     * look-at-me thing this app can draw — a map, a list of restaurants with photos, a video — so
     * it's the same rule as video: not while moving, crawling included. Moving, the spoken answer
     * is the whole answer, exactly as it was before cards existed.
     */
    fun screenCardsAllowed(driving: DrivingState): Boolean = !driving.isMoving

    fun faceIntensity(driving: DrivingState): FaceIntensity = when {
        !driving.isMoving -> FaceIntensity.FULL
        driving.isCrawling -> FaceIntensity.CALM
        else -> FaceIntensity.MINIMAL
    }

    /**
     * Parked Mode: the pet plays face games with whoever's closest to the camera — smile back,
     * wink back, flinch from a glare, hold a stare. A look-at-me game, so it's gated on *confirmed*
     * [DrivingState.Parked], not merely `!isMoving` — [DrivingState.Unknown] (no GPS fix yet) is
     * "we don't know", not "we know it's parked", and this feature has no business running on a guess.
     */
    fun parkedModeEnabled(driving: DrivingState): Boolean = driving is DrivingState.Parked

    /**
     * The one deliberate exception: a back-seat passenger can ask for the face game while the car
     * is moving (see [PetCommand.PlayWithMe] and [com.amit.emopal.domain.service.PassengerPlayController]).
     * It's safe to allow because [eligibleFace] never lets it react to anything but the back seat
     * once the car is actually moving — the driver gets nothing on screen to look at for looking.
     */
    fun faceGameEnabled(driving: DrivingState, passengerPlaying: Boolean): Boolean =
        parkedModeEnabled(driving) || passengerPlaying

    /**
     * Which face, if any, the face game is allowed to react to right now. Parked, that's whoever's
     * closest — the whole cabin is fair game, same as always. Moving, it's back seat only: that's
     * the one guarantee that makes [faceGameEnabled]'s moving-car exception safe. Front-seat-vs-driver
     * is a mount-side calibration guess (see
     * [com.amit.emopal.data.perception.MediaPipeCabinPerception]'s `DRIVER_SIDE_X`) that this app
     * isn't willing to bet a driving-safety rule on; REAR is a face-size signal instead, which
     * doesn't share that ambiguity.
     */
    fun eligibleFace(faces: List<FaceSignal>, driving: DrivingState): FaceSignal? =
        if (driving is DrivingState.Parked) faces.firstOrNull()
        else faces.firstOrNull { it.zone == OccupantZone.REAR }

    sealed interface Decision {
        data object Allow : Decision
        data class Substitute(val speakBack: String) : Decision
        data class Block(val speakBack: String) : Decision
    }
}

/**
 * How much the face is allowed to move and glow.
 * MINIMAL is close to a dimmed idle: enough to show the app is alive, not enough to invite a look.
 */
enum class FaceIntensity(val glowAlpha: Float, val motionScale: Float) {
    FULL(1f, 1f),
    CALM(0.7f, 0.6f),
    MINIMAL(0.35f, 0.15f)
}
