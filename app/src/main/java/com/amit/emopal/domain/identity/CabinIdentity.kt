package com.amit.emopal.domain.identity

import com.amit.emopal.domain.perception.OccupantZone

/**
 * This is the one place in EmoPal that *does* know who someone is. It exists only because the
 * user explicitly enrolled them (see [com.amit.emopal.domain.ports.CabinMemberRepository]) and
 * explicitly turned matching on in Settings — [com.amit.emopal.domain.perception.CabinSnapshot]
 * and [com.amit.emopal.domain.perception.FaceSignal] remain exactly as anonymous as they always
 * were. The two streams are correlated only where a call site has decided identity actually
 * belongs, by `(timestamp, trackingId)` — never by changing what the anonymous types mean.
 */
data class CabinMember(
    val id: String,
    val name: String,
    val relationship: String?,
    val sampleCount: Int,
    val thumbnailPath: String?,
    val createdAt: Long,
    val updatedAt: Long
)

/** A bare numeric carrier so a face embedding can cross the [com.amit.emopal.domain.ports.FaceEmbedder]
 *  port boundary without either side knowing about the model that produced it. */
data class FaceEmbedding(val vector: FloatArray) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is FaceEmbedding && vector.contentEquals(other.vector))

    override fun hashCode(): Int = vector.contentHashCode()
}

/** Identity's counterpart to [com.amit.emopal.domain.perception.FaceSignal] — one matched face,
 *  for one tracked face, in one frame. [confidence] is 1 minus the normalised match distance, not
 *  a probability; treat it as a ranking, not a percentage. */
data class OccupantIdentity(
    val memberId: String,
    val name: String,
    val zone: OccupantZone,
    val trackingId: Int,
    val confidence: Float,
    val timestamp: Long
)

/** Identity's counterpart to [com.amit.emopal.domain.perception.CabinSnapshot]. Empty whenever
 *  recognition is off, no stored member matches, or nobody enrolled yet. */
data class CabinIdentitySnapshot(
    val timestamp: Long,
    val identified: List<OccupantIdentity> = emptyList()
) {
    companion object { fun empty(now: Long) = CabinIdentitySnapshot(now) }
}

/** One saved photo of a cabin member: the face data EMO matches against, plus its picture if one
 *  was kept. Photos saved before pictures were kept have [photoPath] null. [photoVersion] changes
 *  when the picture is replaced, so a screen showing it knows to reload it. */
data class MemberSample(val id: String, val photoPath: String?, val photoVersion: Long = 0)
