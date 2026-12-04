package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Correlates "EMO just asked whose car this is" with the [com.amit.emopal.domain.command.PetCommand.NameThisCar]
 * answer that comes back in conversation — [com.amit.emopal.service.CarConnectWorker] learns the
 * Bluetooth address, but only [com.amit.emopal.domain.usecase.ExecuteCommandUseCase] hears the
 * spoken answer, and neither has the other's half without this. Same shape as
 * [PendingMusicRequest], for the same reason: a plain in-memory singleton, nothing here needs to
 * survive process death.
 */
@Singleton
class PendingCarIdentification @Inject constructor(private val clock: Clock) {

    private var address: String? = null
    private var setAt: Long = 0L

    fun set(address: String) {
        this.address = address
        this.setAt = clock.now()
    }

    /** A window measured in minutes, not seconds, unlike [PendingMusicRequest] — answering "whose
     *  car is this" mid-conversation isn't instant the way a follow-up song request is. */
    fun consumeIfRecent(): String? {
        val pending = address
        address = null
        return pending?.takeIf { clock.now() - setAt <= WINDOW_MS }
    }

    private companion object {
        const val WINDOW_MS = 5 * 60_000L
    }
}
