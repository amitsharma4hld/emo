package com.amit.emopal.domain.perception

/**
 * Almost every safety decision in the app keys off this. Deliberately coarse: exact speed is
 * unreliable from GPS in tunnels and heavy traffic, and the interesting question is only ever
 * "is this car moving?"
 */
sealed interface DrivingState {
    data object Parked : DrivingState
    data class Moving(val speedKmh: Float) : DrivingState
    data object Unknown : DrivingState

    val isMoving: Boolean get() = this is Moving

    /** Crawling in traffic is where a companion is most wanted and least risky. */
    val isCrawling: Boolean get() = this is Moving && speedKmh < CRAWL_SPEED

    companion object { const val CRAWL_SPEED = 8f }
}
