package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.GameKind
import com.amit.emopal.domain.model.GameSession
import com.amit.emopal.domain.model.RoundWinner
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one game in progress, if any. Same shape as [MuteController] and [WatchController]: a
 * tiny in-memory singleton the model drives through tool calls and the app reads whenever it
 * needs to know "are we in the middle of something?" — the [InitiativeEngine] shouldn't butt in
 * with "want to play a game?" during one, and the face should stay [com.amit.emopal.domain.model.Mood.PLAYFUL].
 *
 * Nothing here survives process death on purpose: a game is a moment, not a record. What *does*
 * get kept — rounds played, games finished — goes through [RelationshipTracker] as it happens.
 */
@Singleton
class GameController @Inject constructor(private val clock: Clock) {

    private val _current = MutableStateFlow<GameSession?>(null)
    val current: StateFlow<GameSession?> = _current.asStateFlow()

    fun isPlaying(): Boolean = _current.value != null

    fun start(kind: GameKind, category: String?): GameSession =
        GameSession(kind = kind, category = category, startedAt = clock.now()).also { _current.value = it }

    /** Returns the updated session, or null if no game is running (a stray tool call). */
    fun recordRound(winner: RoundWinner): GameSession? {
        val game = _current.value ?: return null
        return game.copy(
            rounds = game.rounds + 1,
            humanScore = game.humanScore + if (winner == RoundWinner.HUMAN) 1 else 0,
            emoScore = game.emoScore + if (winner == RoundWinner.EMO) 1 else 0
        ).also { _current.value = it }
    }

    /** Ends whatever's running and hands back its final state, or null if nothing was. */
    fun end(): GameSession? = _current.value.also { _current.value = null }

    /**
     * A game nobody has touched for a long while — the conversation drifted, or the session
     * dropped — shouldn't keep the pet in play mode forever. Checked from the app's coarse
     * ticker, same as the other timed controllers.
     */
    fun isStale(): Boolean {
        val game = _current.value ?: return false
        return clock.now() - game.startedAt > MAX_GAME_MS
    }

    private companion object {
        const val MAX_GAME_MS = 30 * 60_000L
    }
}
