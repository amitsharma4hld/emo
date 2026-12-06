package com.amit.emopal.domain.perception

import com.amit.emopal.domain.model.ClosedEye

/**
 * Where a detected face sits in the cabin. Zone is inferred from the face's position and size in
 * the frame, not from identity — EmoPal never recognises *who* someone is, only that a face is
 * present and roughly where.
 */
enum class OccupantZone { DRIVER, FRONT_PASSENGER, REAR, UNKNOWN }

/**
 * One face, reduced to the handful of numbers the app actually needs.
 *
 * This type is the privacy boundary. Camera frames are analysed on-device and thrown away; only
 * these derived floats ever reach a use case, and only a text summary of them ever reaches a cloud
 * model. Raw pixels never leave the device unless the user explicitly asks for a photo.
 */
data class FaceSignal(
    val zone: OccupantZone,
    val trackingId: Int,
    val eyesOpen: Float,
    val smile: Float,
    val tongueOut: Float,
    /** Per-eye openness, for a wink — most call sites don't have this and mean "symmetric". */
    val eyeOpenLeft: Float = eyesOpen,
    val eyeOpenRight: Float = eyesOpen,
    val browFurrow: Float = 0f,
    /** How far the jaw hangs open, 0–1. Held wide for a second or more, that's a yawn. */
    val jawOpen: Float = 0f,
    val headYawDegrees: Float,
    val headPitchDegrees: Float,
    val timestamp: Long,
    /** Share of the frame's height the face takes up: bigger is nearer the camera. */
    val faceHeight: Float = 0f
) {
    /**
     * A dash-mounted phone sits to the driver's left (RHD) or right (LHD), so "looking at the road"
     * is a cone *away* from the camera, not toward it. Calibrate [ROAD_YAW_CENTER] per mount.
     */
    fun isLookingAtRoad(roadYawCenter: Float = ROAD_YAW_CENTER): Boolean =
        kotlin.math.abs(headYawDegrees - roadYawCenter) < ROAD_YAW_TOLERANCE &&
            kotlin.math.abs(headPitchDegrees) < ROAD_PITCH_TOLERANCE &&
            eyesOpen > EYES_OPEN_THRESHOLD

    val isEyesClosed: Boolean get() = eyesOpen < EYES_CLOSED_THRESHOLD

    /** One eye shut, the other clearly open — a wink, not a blink (which closes both together). */
    val wink: ClosedEye?
        get() = when {
            eyeOpenLeft < WINK_CLOSED_THRESHOLD && eyeOpenRight > WINK_OPEN_THRESHOLD -> ClosedEye.LEFT
            eyeOpenRight < WINK_CLOSED_THRESHOLD && eyeOpenLeft > WINK_OPEN_THRESHOLD -> ClosedEye.RIGHT
            else -> null
        }

    /** A furrowed brow reads as anger/frustration — distinct from a plain frown. */
    val isAngry: Boolean get() = browFurrow > ANGRY_THRESHOLD

    /** Looking straight down the lens with eyes open — eye contact held, not a passing glance. */
    val isStaring: Boolean
        get() = kotlin.math.abs(headYawDegrees) < STARE_ANGLE_TOLERANCE &&
            kotlin.math.abs(headPitchDegrees) < STARE_ANGLE_TOLERANCE &&
            eyesOpen > EYES_OPEN_THRESHOLD

    companion object {
        const val ROAD_YAW_CENTER = 25f
        const val ROAD_YAW_TOLERANCE = 30f
        const val ROAD_PITCH_TOLERANCE = 25f
        const val EYES_OPEN_THRESHOLD = 0.4f
        const val EYES_CLOSED_THRESHOLD = 0.2f
        const val WINK_CLOSED_THRESHOLD = 0.35f
        const val WINK_OPEN_THRESHOLD = 0.6f
        const val ANGRY_THRESHOLD = 0.5f
        const val STARE_ANGLE_TOLERANCE = 12f
    }
}

data class CabinSnapshot(
    val timestamp: Long,
    val faces: List<FaceSignal> = emptyList()
) {
    val driver: FaceSignal? get() = faces.firstOrNull { it.zone == OccupantZone.DRIVER }

    /**
     * Whose sleepiness to watch: the driver, or failing that the one front-seat face. The zone
     * split assumes a dash mount off to the side; a phone held or propped straight ahead puts
     * the driver mid-frame, where they'd read as the passenger (on-device 2026-12-06: nothing
     * was ever assessed). Someone who asked to be watched is the one in front of the camera.
     */
    val watchedFace: FaceSignal?
        // A lone face is the driver wherever its zone lands: turning to a mirror moved it out of
        // the front zones and read as "face gone" (drive 2026-12-06).
        // Several faces and none in the driver zone (drive 2026-12-06: the driver read as REAR on a
        // far mount, plus a stray second face): the nearest one is the one at the wheel.
        get() = driver ?: faces.singleOrNull() ?: faces.filter { it.zone == OccupantZone.FRONT_PASSENGER }.singleOrNull()
            ?: faces.maxByOrNull { it.faceHeight }
    val occupantCount: Int get() = faces.size
    val anyoneSmiling: Boolean get() = faces.any { it.smile > 0.6f }

    companion object { fun empty(now: Long) = CabinSnapshot(now) }
}
