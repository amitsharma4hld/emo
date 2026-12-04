package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.ports.ProactiveStateStore
import javax.inject.Inject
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

    fun mute(duration: Long) {
        store.setMutedUntil(clock.now() + duration)
    }

    fun unmute() {
        store.setMutedUntil(0L)
    }

    fun isMuted(): Boolean = clock.now() < store.mutedUntil()
}
