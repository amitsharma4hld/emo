package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Correlates a [com.amit.emopal.domain.command.PetCommand.PlayMusic]/`PlayMyUsual` request with
 * the [com.amit.emopal.domain.event.DrivingEvent.MusicChanged] it causes, so
 * [com.amit.emopal.presentation.home.HomeViewModel] knows whether to persist a play into
 * [com.amit.emopal.domain.ports.TrackPreferences] — only tracks EMO was actually asked to play
 * get remembered, not whatever the user happens to be playing on their own (see the plan's privacy
 * note: this app doesn't ambiently log music nobody asked it about).
 *
 * Same shape as [WatchController]/[PassengerPlayController]: a plain in-memory singleton, nothing
 * here needs to survive process death.
 */
@Singleton
class PendingMusicRequest @Inject constructor(private val clock: Clock) {

    private var query: String? = null
    private var setAt: Long = 0L

    fun set(query: String) {
        this.query = query
        this.setAt = clock.now()
    }

    /** A [com.amit.emopal.domain.event.DrivingEvent.MusicChanged] arriving more than [WINDOW_MS]
     *  after this was set is assumed to be something else happening in the car, not the result of
     *  this request — the window closes either way, consumed or not. */
    fun consumeIfRecent(): String? {
        val pending = query
        query = null
        return pending?.takeIf { clock.now() - setAt <= WINDOW_MS }
    }

    private companion object {
        const val WINDOW_MS = 10_000L
    }
}
