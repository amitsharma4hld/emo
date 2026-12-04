package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The confirm step between "call Rahul" and the phone actually ringing Rahul.
 *
 * [com.amit.emopal.domain.command.PetCommand.CallContact] and
 * [com.amit.emopal.domain.command.PetCommand.ReplyToMessage] never act directly: they resolve who
 * and what, park it here, and EMO reads it back. Only a separate
 * [com.amit.emopal.domain.command.PetCommand.ConfirmPhoneAction] — the person saying yes — fires
 * it. A misheard name or a passenger's stray "call my wife" therefore costs one spoken question,
 * never a call or a sent message. Same in-memory shape as [PendingCarIdentification].
 */
@Singleton
class PendingPhoneAction @Inject constructor(private val clock: Clock) {

    sealed interface Action {
        data class Call(val name: String, val number: String) : Action
        data class Reply(val messageKey: String, val sender: String, val app: String, val text: String) : Action
    }

    private var action: Action? = null
    private var setAt: Long = 0L

    fun set(action: Action) {
        this.action = action
        this.setAt = clock.now()
    }

    /** Short on purpose: a "yes" two minutes later is about something else. */
    fun consumeIfRecent(): Action? {
        val pending = action
        action = null
        return pending?.takeIf { clock.now() - setAt <= WINDOW_MS }
    }

    private companion object {
        const val WINDOW_MS = 90_000L
    }
}
