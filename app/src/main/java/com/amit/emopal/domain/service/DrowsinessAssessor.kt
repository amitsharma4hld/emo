package com.amit.emopal.domain.service

import com.amit.emopal.domain.perception.FaceSignal

enum class SleepinessLevel { ALERT, MILD, MODERATE, SEVERE }

/** Something the camera just saw happen, worth reacting to on its own. */
enum class SleepinessCue { YAWN, NOD, MICROSLEEP, LOOK_AWAY }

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
 * - **Microsleeps:** eyes shut for over 1.2 s. One is enough to say "pull over".
 * - **Yawns:** jaw open for 1.2 s or more (talking opens and closes it every syllable).
 * - **Nods / head drop:** head 18° or more off where it normally sits (down, or fallen back),
 *   either a quick dip (under 1.2 s) that comes back or held for 2 s.
 * - **Looking away:** head turned 25° or more from where it normally points, or the face gone
 *   from view after starting to turn, for 2.5 s: the neck turned, eyes off the road.
 *
 * "Shut", "normal pitch" and "normal yaw" are learned per person and per mount from the frames
 * where they look alert: on-device 2026-12-06 one driver's closed eyes still read 0.21 open,
 * a yawn peaked at jaw 0.33, and "facing the phone" was yaw −7…−25.
 *
 * Drive 2026-12-06 (false alarms at 7 s, while the driver talked to EMO): the first
 * [WARMUP_FRAMES] only learn where the head sits, PERCLOS waits for [MIN_PERCLOS_SAMPLES], and
 * eyes that read shut while the head is pitched down are a look at the phone, not a microsleep.
 * A dip down and back that lasts longer than a nod but shorter than a head drop is a glance.
 *
 * Events count over the last [EVENT_WINDOW_MS], so the level eases back down after a break.
 * Same caveat as [AttentionMonitor]: a phone on a dash mount is a nudge that is sometimes
 * wrong (sunglasses, night, glare), not a safety system. One instance per watching window;
 * not thread-safe, feed it from one collector.
 */
class DrowsinessAssessor {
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
    private var headDropCounted = false
    private var offRoadSince: Long? = null
    private var lookAwayCounted = false
    private var lastFaceAt: Long? = null
    /** Whether the last face seen was already turning away: then losing it means they turned. */
    private var lastFaceTurning = false
    /** Where this driver's head normally sits and points on this mount, learned while they're alert. */
    private var baselinePitch: Float? = null
    private var baselineYaw: Float? = null
    private var pitchFrames = 0
    private var yawFrames = 0
    private val pitchSettled get() = pitchFrames >= WARMUP_FRAMES
    private val yawSettled get() = yawFrames >= WARMUP_FRAMES
    /** How open this driver's eyes are when awake. */
    private var baselineEyes = 0.85f
    private val shutBelow get() = maxOf(SHUT_EYES_OPEN, baselineEyes * SHUT_FRACTION)
    private val heavyBelow get() = maxOf(HEAVY_EYES_OPEN, baselineEyes * HEAVY_FRACTION)

    fun observe(driver: FaceSignal?, now: Long): SleepinessAssessment {
        var cue: SleepinessCue? = null
        if (driver == null) {
            jawOpenSince = null; eyesShutSince = null; headOffSince = null
            // A face that was there a moment ago and is now gone has usually turned right away.
            cue = trackFaceGone(now)
        } else {
            lastFaceAt = now
            lastFaceTurning = baselineYaw?.let { kotlin.math.abs(driver.headYawDegrees - it) >= LOOK_AWAY_DEGREES / 2 } == true
            if (driver.eyesOpen > 0.5f) baselineEyes += (driver.eyesOpen - baselineEyes) * BASELINE_RATE
            // Head well down: the lids look closed because they're looking at the phone or dash.
            val headDown = baselinePitch?.let { kotlin.math.abs(driver.headPitchDegrees - it) >= NOD_DEGREES } == true
            eyeSamples.addLast(now to (!headDown && driver.eyesOpen < heavyBelow))
            val yawn = trackYawn(driver, now)
            val microsleep = if (headDown) { eyesShutSince = null; microsleepCounted = false; null } else trackMicrosleep(driver, now)
            val nod = trackNod(driver, now)
            val away = trackLookAway(driver, now)
            cue = microsleep ?: nod ?: yawn ?: away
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
        if (face.eyesOpen >= shutBelow) {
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
        // A yawn tips the head back: that's the yawn, not a nod (on-device 2026-12-06, one yawn
        // read as three nods).
        if (face.jawOpen >= YAWN_JAW_OPEN) {
            headOffSince = null; headDropCounted = true
            return null
        }
        val offBy = base?.let { kotlin.math.abs(face.headPitchDegrees - it) } ?: 0f
        if (base == null || !pitchSettled || offBy < NOD_DEGREES) {
            val since = headOffSince
            val counted = headDropCounted
            headOffSince = null; headDropCounted = false
            // Learn the resting pitch only from upright, eyes-open frames.
            if (face.eyesOpen > 0.5f && face.jawOpen < YAWN_JAW_OPEN) {
                pitchFrames++
                baselinePitch = learn(base, face.headPitchDegrees, pitchFrames)
            }
            // A quick dip that came back up: a nod (one per head movement, not per frame wobble).
            // Longer than a nod but back up before a head drop: a glance at the phone or dash.
            if (since != null && !counted && now - since in NOD_MIN_MS..NOD_MAX_MS &&
                now - (nods.lastOrNull() ?: Long.MIN_VALUE / 2) >= NOD_REFRACTORY_MS
            ) {
                nods.addLast(now)
                return SleepinessCue.NOD
            }
            return null
        }
        val since = headOffSince ?: now.also { headOffSince = it }
        // Still down: the head has dropped, don't wait for it to come back.
        if (!headDropCounted && now - since >= HEAD_DROP_MS &&
            now - (nods.lastOrNull() ?: Long.MIN_VALUE / 2) >= NOD_REFRACTORY_MS
        ) {
            headDropCounted = true
            nods.addLast(now)
            return SleepinessCue.NOD
        }
        return null
    }

    private fun trackLookAway(face: FaceSignal, now: Long): SleepinessCue? {
        val base = baselineYaw
        val offBy = base?.let { kotlin.math.abs(face.headYawDegrees - it) } ?: 0f
        if (base == null || !yawSettled || offBy < LOOK_AWAY_DEGREES) {
            offRoadSince = null; lookAwayCounted = false
            if (face.eyesOpen > 0.5f) {
                yawFrames++
                baselineYaw = learn(base, face.headYawDegrees, yawFrames)
            }
            return null
        }
        return lookedAway(now)
    }

    /** A plain average while warming up (the first frame may not be a resting pose), then slow. */
    private fun learn(base: Float?, value: Float, frames: Int): Float =
        base?.let { it + (value - it) * maxOf(BASELINE_RATE, 1f / frames) } ?: value

    private fun trackFaceGone(now: Long): SleepinessCue? {
        if (!yawSettled) return null
        val seen = lastFaceAt ?: return null
        // Lost while facing the road: the camera dropped them (glare, angle), not a turned head.
        // Drive 2026-12-06: 0 faces for 10–15 s at a time gave three "eyes on the road".
        if (!lastFaceTurning) { offRoadSince = null; return null }
        if (now - seen > FACE_GONE_FORGET_MS) { lastFaceAt = null; offRoadSince = null; return null }
        return lookedAway(now)
    }

    private fun lookedAway(now: Long): SleepinessCue? {
        val since = offRoadSince ?: now.also { offRoadSince = it }
        if (!lookAwayCounted && now - since >= LOOK_AWAY_MS) {
            lookAwayCounted = true
            lookAways.addLast(now)
            return SleepinessCue.LOOK_AWAY
        }
        return null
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
        const val HEAVY_FRACTION = 0.45f
        const val SHUT_EYES_OPEN = 0.2f
        const val SHUT_FRACTION = 0.38f
        const val MICROSLEEP_MS = 1_200L
        const val YAWN_JAW_OPEN = 0.28f
        const val YAWN_MS = 1_200L
        const val NOD_DEGREES = 18f
        const val NOD_MIN_MS = 300L
        const val NOD_MAX_MS = 1_200L
        const val HEAD_DROP_MS = 2_000L
        const val NOD_REFRACTORY_MS = 3_000L
        const val BASELINE_RATE = 0.02f
        const val LOOK_AWAY_DEGREES = 25f
        const val LOOK_AWAY_MS = 2_500L
        /** Gone longer than this, they've left the seat or the camera lost them: not "looking away". */
        const val FACE_GONE_FORGET_MS = 30_000L
        const val PERCLOS_WINDOW_MS = 60_000L
        /** ~20 s of frames at 6 fps before PERCLOS means anything (at 5 s, 3 squints made 10%). */
        const val MIN_PERCLOS_SAMPLES = 120
        /** ~10 s of upright frames before head position is trusted as "normal". */
        const val WARMUP_FRAMES = 60
        const val EVENT_WINDOW_MS = 5 * 60_000L
    }
}
