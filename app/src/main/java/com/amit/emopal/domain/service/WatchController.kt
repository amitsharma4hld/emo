package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Keep an eye on me" is opt-in, not the default — running the cabin camera continuously for
 * drowsiness detection is a real battery cost on a phone that is also holding a WebSocket open on
 * a dashboard all day. A driver who wants it says so, for a while; the camera runs only for that
 * window, the same self-expiring-timestamp shape as [MuteController].
 */
@Singleton
class WatchController @Inject constructor(private val clock: Clock) {

    private var watchUntil: Long = 0L

    fun watch(duration: Long) {
        watchUntil = clock.now() + duration
    }

    fun stop() {
        watchUntil = 0L
    }

    fun isWatching(): Boolean = clock.now() < watchUntil
}
