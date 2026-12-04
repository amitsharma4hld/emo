package com.amit.emopal.domain.perception

enum class AttentionLevel { UNKNOWN, FOCUSED, GLANCING_AWAY, EYES_OFF_ROAD, DROWSY }

sealed interface AttentionAlert {
    /** Non-verbal: the face itself looks toward the road. Cheapest possible correction. */
    data object LookAhead : AttentionAlert
    data class Spoken(val line: String, val urgent: Boolean) : AttentionAlert
}

/**
 * Immutable running state for the attention state machine. Kept out of the monitor itself so the
 * monitor stays a pure function and the whole thing is testable by feeding it a list of snapshots.
 */
data class AttentionTrack(
    val level: AttentionLevel = AttentionLevel.UNKNOWN,
    val eyesOffRoadSince: Long? = null,
    val eyesClosedSince: Long? = null,
    /** Null, not 0 — a real alert timestamp of exactly epoch 0 is indistinguishable from "never
     *  alerted" otherwise, which silently swallows the very first alert. */
    val lastAlertAt: Long? = null,
    val lastFaceSeenAt: Long = 0L
)
