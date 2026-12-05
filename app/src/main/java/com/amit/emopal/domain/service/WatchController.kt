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

    private val _changes = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Ticks on every [watch]/[stop], so the camera follows at once instead of on the next timer. */
    val changes: kotlinx.coroutines.flow.StateFlow<Int> = _changes

    /** True when the window ended because the driver asked, not because time ran out — the
     *  model already answered "okay, stopping", so nothing more should be said. */
    var stoppedByRequest: Boolean = false
        private set

    fun watch(duration: Long) {
        watchUntil = clock.now() + duration
        stoppedByRequest = false
        _changes.value++
    }

    fun stop() {
        if (isWatching()) stoppedByRequest = true
        watchUntil = 0L
        _changes.value++
    }

    /** Milliseconds left in the window, 0 when not watching. */
    fun remainingMs(): Long = (watchUntil - clock.now()).coerceAtLeast(0L)

    fun isWatching(): Boolean = clock.now() < watchUntil
}
