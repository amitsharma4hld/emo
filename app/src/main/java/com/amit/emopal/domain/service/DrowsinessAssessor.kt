package com.amit.emopal.domain.service

import com.amit.emopal.domain.perception.FaceSignal

enum class SleepinessLevel { ALERT, MILD, MODERATE, SEVERE }

/** Something the camera just saw happen, worth reacting to on its own. */
enum class SleepinessCue { YAWN, NOD, MICROSLEEP }

/** What the last few minutes of the driver's face add up to. */
data class SleepinessSignals(
    /** Share of the last minute the eyes were mostly shut (PERCLOS), 0–1. */
    val heavyEyes: Float = 0f,
    val yawns: Int = 0,
    val nods: Int = 0,
    val microsleeps: Int = 0,
    /** Times they looked well away from the road for several seconds (neck turned, head down). */
    val lookAways: Int = 0
)

data class SleepinessAssessment(
    val level: SleepinessLevel,
    val signals: SleepinessSignals,
    val cue: SleepinessCue?
)

/**
 * Turns the driver's face, a few frames a second, into a sleepiness level, using the cues
 * fatigue research leans on and a phone camera can actually see:
 *
 * - **Heavy eyes (PERCLOS):** the share of the last minute the eyes were mostly closed. The
 *   most reliable single sign; alert drivers sit well under 8%.
 * - **Microsleeps:** eyes fully shut for over 1.2 s. One is enough to say "pull over".
 * - **Yawns:** jaw wide open for 1.5 s or more (talking never holds it that long).
 * - **Nods:** head dropping (or falling back) 18° or more from where it normally sits, then
 *   coming back up within 4 s: the head going before the driver notices.
 * - **Looking away:** head turned off the road for 4 s or more; counted for the warning text,
 *   distraction itself is [AttentionMonitor]'s job.
 *
 * Events count over the last [EVENT_WINDOW_MS], so the level eases back down after a break.
 * Same caveat as [AttentionMonitor]: a phone on a dash mount is a nudge that is sometimes
 * wrong (sunglasses, night, glare), not a safety system. One instance per watching window;
 * not thread-safe, feed it from one collector.
 */
class DrowsinessAssessor(
    private val roadYawCenter: Float = FaceSignal.ROAD_YAW_CENTER
) {
    private val eyeSamples = ArrayDeque<Pair<Long, Boolean>>()
    private val yawns = ArrayDeque<Long>()
    private val nods = ArrayDeque<Long>()
    private val microsleeps = ArrayDeque<Long>()
    private val lookAways = ArrayDeque<Long>()

    private var jawOpenSince: Long? = null
    private var yawnCounted = false
    private var eyesShutSince: Long? = null
    private var microsleepCounted = false
    private var headOffSince: Long? = null
    private var offRoadSince: Long? = null
    private var lookAwayCounted = false
    /** Where this driver's head normally sits on this mount, learned while they're alert. */
    private var baselinePitch: Float? = null

    fun observe(driver: FaceSignal?, now: Long): SleepinessAssessment {
        var cue: SleepinessCue? = null
        if (driver == null) {
            // Face lost (turned right away, hand over it): stop any running episode, don't count it.
            jawOpenSince = null; eyesShutSince = null; headOffSince = null
        } else {
            eyeSamples.addLast(now to (driver.eyesOpen < HEAVY_EYES_OPEN))
            val yawn = trackYawn(driver, now)
            val microsleep = trackMicrosleep(driver, now)
            val nod = trackNod(driver, now)
            cue = microsleep ?: nod ?: yawn
            trackLookAway(driver, now)
        }
        prune(now)
        val signals = signals()
        return SleepinessAssessment(levelFor(signals), signals, cue)
    }

    private fun trackYawn(face: FaceSignal, now: Long): SleepinessCue? {
        if (face.jawOpen < YAWN_JAW_OPEN) {
            jawOpenSince = null; yawnCounted = false
            return null
        }
        val since = jawOpenSince ?: now.also { jawOpenSince = it }
        if (!yawnCounted && now - since >= YAWN_MS) {
            yawnCounted = true
            yawns.addLast(now)
            return SleepinessCue.YAWN
        }
        return null
    }

    private fun trackMicrosleep(face: FaceSignal, now: Long): SleepinessCue? {
        if (face.eyesOpen >= SHUT_EYES_OPEN) {
            eyesShutSince = null; microsleepCounted = false
            return null
        }
        val since = eyesShutSince ?: now.also { eyesShutSince = it }
        if (!microsleepCounted && now - since >= MICROSLEEP_MS) {
            microsleepCounted = true
            microsleeps.addLast(now)
            return SleepinessCue.MICROSLEEP
        }
        return null
    }

    private fun trackNod(face: FaceSignal, now: Long): SleepinessCue? {
        val base = baselinePitch
        val offBy = base?.let { kotlin.math.abs(face.headPitchDegrees - it) } ?: 0f
        if (base == null || offBy < NOD_DEGREES) {
            val since = headOffSince
            headOffSince = null
            // Learn the resting pitch only from upright, eyes-open frames.
            if (face.eyesOpen > 0.5f && face.jawOpen < YAWN_JAW_OPEN) {
                baselinePitch = base?.let { it + (face.headPitchDegrees - it) * BASELINE_RATE } ?: face.headPitchDegrees
            }
            // Back up after a short drop: that was a nod. A long one was just looking down.
            if (since != null && now - since in NOD_MIN_MS..NOD_MAX_MS) {
                nods.addLast(now)
                return SleepinessCue.NOD
            }
            return null
        }
        if (headOffSince == null) headOffSince = now
        return null
    }

    private fun trackLookAway(face: FaceSignal, now: Long) {
        if (face.isLookingAtRoad(roadYawCenter) || face.eyesOpen < FaceSignal.EYES_OPEN_THRESHOLD) {
            offRoadSince = null; lookAwayCounted = false
            return
        }
        val since = offRoadSince ?: now.also { offRoadSince = it }
        if (!lookAwayCounted && now - since >= LOOK_AWAY_MS) {
            lookAwayCounted = true
            lookAways.addLast(now)
        }
    }

    private fun prune(now: Long) {
        while (eyeSamples.isNotEmpty() && now - eyeSamples.first().first > PERCLOS_WINDOW_MS) eyeSamples.removeFirst()
        for (q in listOf(yawns, nods, microsleeps, lookAways)) {
            while (q.isNotEmpty() && now - q.first() > EVENT_WINDOW_MS) q.removeFirst()
        }
    }

    private fun signals() = SleepinessSignals(
        heavyEyes = if (eyeSamples.size < MIN_PERCLOS_SAMPLES) 0f
            else eyeSamples.count { it.second }.toFloat() / eyeSamples.size,
        yawns = yawns.size,
        nods = nods.size,
        microsleeps = microsleeps.size,
        lookAways = lookAways.size
    )

    companion object {
        fun levelFor(s: SleepinessSignals): SleepinessLevel = when {
            s.microsleeps > 0 || s.nods >= 2 || s.heavyEyes >= 0.25f -> SleepinessLevel.SEVERE
            s.yawns >= 3 || s.nods >= 1 || s.heavyEyes >= 0.15f ||
                (s.yawns >= 2 && s.heavyEyes >= 0.08f) -> SleepinessLevel.MODERATE
            s.yawns >= 1 || s.heavyEyes >= 0.08f -> SleepinessLevel.MILD
            else -> SleepinessLevel.ALERT
        }

        const val HEAVY_EYES_OPEN = 0.35f
        const val SHUT_EYES_OPEN = 0.2f
        const val MICROSLEEP_MS = 1_200L
        const val YAWN_JAW_OPEN = 0.45f
        const val YAWN_MS = 1_500L
        const val NOD_DEGREES = 18f
        const val NOD_MIN_MS = 300L
        const val NOD_MAX_MS = 4_000L
        const val BASELINE_RATE = 0.02f
        const val LOOK_AWAY_MS = 4_000L
        const val PERCLOS_WINDOW_MS = 60_000L
        /** ~5 s of frames at 6 fps before PERCLOS means anything. */
        const val MIN_PERCLOS_SAMPLES = 30
        const val EVENT_WINDOW_MS = 5 * 60_000L
    }
}
