package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Play with me" said while the car is moving is the one voice command that turns Parked Mode's
 * face game on outside of [DriveModePolicy.parkedModeEnabled] — see [DriveModePolicy.faceGameEnabled]
 * and [DriveModePolicy.eligibleFace]. Opt-in and self-expiring, the same shape as [WatchController],
 * because it should not quietly stay on for the rest of the drive once whoever asked stops playing.
 */
@Singleton
class PassengerPlayController @Inject constructor(private val clock: Clock) {

    private var playUntil: Long = 0L

    fun play(duration: Long) {
        playUntil = clock.now() + duration
    }

    fun stop() {
        playUntil = 0L
    }

    fun isActive(): Boolean = clock.now() < playUntil
}
