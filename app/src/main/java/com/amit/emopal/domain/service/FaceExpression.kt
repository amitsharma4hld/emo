package com.amit.emopal.domain.service

import com.amit.emopal.domain.model.ClosedEye
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.perception.FaceSignal
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the face should look like this frame, as pure numbers. The renderer interpolates toward
 * these; it never decides them.
 */
data class FaceExpression(
    val eyeOpenness: Float,
    val eyeCurve: Float,
    val eyeTilt: Float,
    val mouthOpen: Float,
    val mouthCurve: Float,
    val tongue: Float,
    val intensity: FaceIntensity,
    /** Mood never sets this — it's the one asymmetry a wink needs, see [com.amit.emopal.domain.model.ExpressionFrame]. */
    val closedEye: ClosedEye = ClosedEye.NONE
) {
    companion object {
        /**
         * The ambient face for each mood, in the six numbers the renderer understands:
         * (eyeOpenness, eyeCurve, eyeTilt, mouthOpen, mouthCurve, tongue). A positive curve is a
         * happy arc, a negative one a hooded droop; tilt is the head-tilt-in-disguise that makes
         * CURIOUS and CONFUSED read without teaching the renderer a new shape.
         */
        fun forMood(mood: Mood, intensity: FaceIntensity): FaceExpression = when (mood) {
            Mood.CONTENT -> FaceExpression(1f, 0f, 0f, 0.1f, 0.3f, 0f, intensity)
            Mood.DELIGHTED -> FaceExpression(1f, 1f, 0f, 0.4f, 1f, 0f, intensity)
            // Wide arcs and an open grin — bigger than DELIGHTED in every dimension.
            Mood.EXCITED -> FaceExpression(1f, 0.7f, 0f, 0.6f, 1f, 0f, intensity)
            // A tilt and a small "hm?" mouth.
            Mood.CURIOUS -> FaceExpression(1f, 0f, 8f, 0.15f, 0.2f, 0f, intensity)
            Mood.PLAYFUL -> FaceExpression(1f, 0.6f, 5f, 0.3f, 0.9f, 0f, intensity)
            // Round eyes, mouth dropped open, no smile.
            Mood.SURPRISED -> FaceExpression(1f, 0f, 0f, 0.9f, 0f, 0f, intensity)
            // The opposite tilt to CURIOUS, with a flat mouth.
            Mood.CONFUSED -> FaceExpression(0.85f, 0f, -8f, 0.1f, -0.1f, 0f, intensity)
            Mood.PROUD -> FaceExpression(0.9f, 0.8f, 0f, 0.2f, 0.8f, 0f, intensity)
            // Half-lidded happy eyes, looking slightly away.
            Mood.SHY -> FaceExpression(0.8f, 0.5f, 4f, 0.1f, 0.5f, 0f, intensity)
            // Narrowed, hooded, turned away, mouth turned down — a sulk, not a snarl.
            Mood.ANNOYED -> FaceExpression(0.65f, -0.5f, -8f, 0.1f, -0.5f, 0f, intensity)
            // Softer eyes, no smile, still — a gentle "I noticed" rather than a worried face.
            Mood.CONCERNED -> FaceExpression(0.6f, -0.3f, 0f, 0f, 0f, 0f, intensity)
            // Steady and minimal — the drive-mode face by another name.
            Mood.FOCUSED -> FaceExpression(0.85f, 0f, 0f, 0f, 0.1f, 0f, intensity)
            // Heavy-lidded, mouth flat.
            Mood.BORED -> FaceExpression(0.6f, 0f, 0f, 0.05f, -0.1f, 0f, intensity)
            Mood.SLEEPY -> FaceExpression(0.45f, 0f, 0f, 0.1f, 0.1f, 0f, intensity)
            // Eyes closed to a line; the renderer's blink and bob slow right down for this one.
            Mood.ASLEEP -> FaceExpression(0.04f, 0f, 0f, 0.05f, 0.1f, 0f, intensity)
        }
    }
}

/**
 * Parked Mode's face game. When someone sticks their tongue out at the pet, the pet sticks its
 * tongue out back and laughs; wink at it and it winks back; glare at it and — the one reaction
 * that isn't a mirror — it flinches, wide-eyed, rather than glaring back; hold eye contact and it
 * holds a steady gaze rather than its usual idle drift. One blendshape score each, and it's the
 * single most convincing "it's alive" moment you can build.
 *
 * Two rules keep it from being annoying or dangerous:
 *
 * 1. **Confirmed-parked only.** Enforced upstream by [DriveModePolicy.parkedModeEnabled]. This is
 *    a game that rewards looking at the screen and pulling faces, which is the exact behaviour you
 *    do not want from someone steering a car — or from a "probably parked, GPS hasn't updated yet"
 *    guess.
 * 2. **It mirrors the closest face, not the driver specifically.** Parked, the person leaning in
 *    to make a face is whoever is playing with it.
 */
@Singleton
class MimicryMapper @Inject constructor() {

    fun apply(base: FaceExpression, signal: FaceSignal?, enabled: Boolean): FaceExpression {
        if (!enabled || signal == null) return base

        // A scowl gets flinched at, not copied back — the one reaction here that isn't a mirror.
        if (signal.isAngry) return scared(base)

        val tongue = if (signal.tongueOut > TONGUE_THRESHOLD) signal.tongueOut else 0f
        val smile = signal.smile
        val wink = signal.wink

        val mirrored = base.copy(
            // Mirroring a smile back is the cheap half of the effect and always safe.
            mouthCurve = if (smile > SMILE_THRESHOLD) maxOf(base.mouthCurve, smile) else base.mouthCurve,
            mouthOpen = maxOf(base.mouthOpen, tongue * 0.7f),
            tongue = maxOf(base.tongue, tongue),
            // Laughing eyes when it's playing along.
            eyeCurve = if (tongue > TONGUE_THRESHOLD || smile > 0.75f) 1f else base.eyeCurve,
            closedEye = wink ?: base.closedEye
        )

        // Nothing else going on, and they're just looking straight down the lens — a staring
        // contest, so hold a steady, wide-eyed gaze back instead of the usual idle drift.
        val isPlainStare = wink == null && tongue == 0f && smile <= SMILE_THRESHOLD && signal.isStaring
        return if (isPlainStare) mirrored.copy(eyeOpenness = 1f, eyeTilt = 0f) else mirrored
    }

    /** Wide, round eyes and a small, tight mouth — startled, not amused. */
    private fun scared(base: FaceExpression): FaceExpression = base.copy(
        eyeOpenness = 1f,
        eyeCurve = 0f,
        eyeTilt = 0f,
        mouthOpen = 0.15f,
        mouthCurve = 0f,
        tongue = 0f,
        closedEye = ClosedEye.NONE
    )

    /** True when the pet should also make a sound — mirroring silently reads as a glitch. */
    fun shouldLaugh(signal: FaceSignal?): Boolean =
        signal != null && signal.tongueOut > TONGUE_THRESHOLD

    private companion object {
        const val TONGUE_THRESHOLD = 0.4f
        const val SMILE_THRESHOLD = 0.5f
    }
}
