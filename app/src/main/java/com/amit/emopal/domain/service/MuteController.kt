package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.ports.ProactiveStateStore
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Singleton

/**
 * "Mute me for twenty minutes" has to actually mean twenty minutes, not just "until the app
 * forgets." A single timestamp is the whole mechanism: the [InitiativeEngine] checks it before
 * ever opening a session on its own, and it self-expires — nothing has to remember to unmute.
 *
 * Backed by [ProactiveStateStore] rather than an in-memory field — a mute set here still has to
 * hold if a background nudge check runs later in a process that only exists because the original
 * one died after the app was swiped away.
 */
@Singleton
class MuteController @Inject constructor(
    private val clock: Clock,
    private val store: ProactiveStateStore
) {

    /** The mute in force, or null. The dock's countdown ring reads this; a voice "mute for 20
     *  minutes" and the dock's own Mute chip both write it, so they're one and the same mute. */
    data class Mute(val until: Long, val totalMs: Long)

    // A mute saved before the process died counts down from what's left (its start isn't stored).
    private val _state = MutableStateFlow(
        store.mutedUntil().let { until -> (until - clock.now()).takeIf { it > 0 }?.let { Mute(until, it) } }
    )
    val state: StateFlow<Mute?> = _state.asStateFlow()

    fun mute(duration: Long) {
        val until = clock.now() + duration
        store.setMutedUntil(until)
        _state.value = Mute(until, duration)
    }

    fun unmute() {
        store.setMutedUntil(0L)
        _state.value = null
    }

    /** Self-expiring: nothing has to unmute when the time is up. */
    fun isMuted(): Boolean = clock.now() < store.mutedUntil()
}
