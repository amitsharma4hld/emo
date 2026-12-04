package com.amit.emopal.domain.service

import com.amit.emopal.domain.perception.AttentionAlert
import com.amit.emopal.domain.perception.AttentionLevel
import com.amit.emopal.domain.perception.AttentionTrack
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A pure state machine over time-stamped cabin snapshots.
 *
 * ## Read this before tuning the numbers
 *
 * A phone camera on a dash mount is a *comfort* feature, not a safety system. The mount angle
 * moves, Indian afternoon sun blows out the exposure, sunglasses defeat eye-openness entirely, and
 * at night you get almost nothing without IR. Treat every alert here as a nudge that is sometimes
 * wrong, never as protection — and never market it as drowsiness detection.
 *
 * ## Why not "one minute"
 *
 * Distraction research puts the risk threshold for eyes-off-road at roughly two seconds; a full
 * minute is not a nudge, it's an obituary. But alerting every two seconds is unusable and gets the
 * app muted, so this escalates:
 *
 *   3s continuous  → non-verbal cue (the face turns to look at the road)
 *   6s continuous  → one short spoken line, then a 30s cooldown so it can't nag
 *   1.2s eyes shut → urgent line, shorter cooldown
 *
 * Nothing fires while parked or crawling below walking speed.
 */
@Singleton
class AttentionMonitor @Inject constructor() {

    fun next(
        track: AttentionTrack,
        snapshot: CabinSnapshot,
        driving: DrivingState,
        now: Long
    ): Result {
        if (!driving.isMoving || driving.isCrawling) {
            return Result(AttentionTrack(lastAlertAt = track.lastAlertAt), null)
        }

        val driver = snapshot.driver
            ?: return Result(track.copy(level = AttentionLevel.UNKNOWN), null)

        val closedSince = if (driver.isEyesClosed) track.eyesClosedSince ?: now else null
        val offRoadSince = if (!driver.isLookingAtRoad()) track.eyesOffRoadSince ?: now else null

        val closedFor = closedSince?.let { now - it } ?: 0L
        val offRoadFor = offRoadSince?.let { now - it } ?: 0L

        val level = when {
            closedFor >= DROWSY_MS -> AttentionLevel.DROWSY
            offRoadFor >= SPOKEN_MS -> AttentionLevel.EYES_OFF_ROAD
            offRoadFor >= GLANCE_MS -> AttentionLevel.GLANCING_AWAY
            else -> AttentionLevel.FOCUSED
        }

        val cooldown = if (level == AttentionLevel.DROWSY) URGENT_COOLDOWN_MS else COOLDOWN_MS
        val canSpeak = track.lastAlertAt?.let { now - it >= cooldown } ?: true

        val alert = when {
            level == AttentionLevel.DROWSY && canSpeak ->
                AttentionAlert.Spoken("Hey — eyes are closing. Pull over when you can.", urgent = true)
            level == AttentionLevel.EYES_OFF_ROAD && canSpeak ->
                AttentionAlert.Spoken("Road, please. I'll still be here.", urgent = false)
            level == AttentionLevel.GLANCING_AWAY -> AttentionAlert.LookAhead
            else -> null
        }

        return Result(
            track = track.copy(
                level = level,
                eyesOffRoadSince = offRoadSince,
                eyesClosedSince = closedSince,
                lastAlertAt = if (alert is AttentionAlert.Spoken) now else track.lastAlertAt,
                lastFaceSeenAt = now
            ),
            alert = alert
        )
    }

    data class Result(val track: AttentionTrack, val alert: AttentionAlert?)

    private companion object {
        const val GLANCE_MS = 3_000L
        const val SPOKEN_MS = 6_000L
        const val DROWSY_MS = 1_200L
        const val COOLDOWN_MS = 30_000L
        const val URGENT_COOLDOWN_MS = 8_000L
    }
}
