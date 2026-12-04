package com.amit.emopal.domain.model

/**
 * A driving estimate to somewhere EMO was *asked about*, not necessarily somewhere it's
 * navigating to — see [com.amit.emopal.domain.ports.TripEstimator]. Real road distance and a
 * live-traffic-aware duration from Google Routes, not a straight line.
 *
 * [mapImageUrl] is a ready-to-fetch picture of the route for a [ScreenCard.Route] — null when the
 * route came back without a shape to draw. Never needed for the spoken answer.
 */
data class TripEstimate(
    val distanceKm: Double,
    val durationMinutes: Int,
    val mapImageUrl: String? = null
)
