package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.DeviceAudioState
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Decides whether the pet gets to speak first, unprompted.
 *
 * Every gate here is a reason to say nothing, checked in order from "obviously wrong moment" to
 * "technically fine but let's not be a pest": a call or music playing blocks outright, same as a
 * mute the driver asked for; a recent safety alert or another nudge earns a cooldown even once
 * things are calm again. There's no separate "delay" outcome — this gets re-evaluated continuously
 * as cabin/vehicle state changes and on a plain timer, so "not now" and "ask again shortly" are the
 * same thing here.
 *
 * The crawling read is deliberately inverted from what you'd guess: crawling speed on its own
 * reads as stop-and-go traffic, which is exactly when a driver's patience is thinnest — so that
 * blocks. A steady speed on a quiet stretch, or sitting parked, is the actual opening.
 */
@Singleton
class InitiativeEngine @Inject constructor(
    private val muteController: MuteController,
    private val deviceAudio: DeviceAudioState,
    private val personaController: PersonaController,
    private val clock: Clock
) {
    fun evaluate(
        driving: DrivingState,
        /** A cached count from the last cabin scan, not a live reading — the camera isn't kept
         *  running just to feed this. */
        occupantCount: Int,
        sessionActive: Boolean,
        lastSpeechAt: Long,
        lastNudgeAt: Long,
        lastAttentionAlertAt: Long
    ): Decision {
        val now = clock.now()
        val persona = personaController.current()
        // The persona stretches or shrinks the two "let's not be a pest" windows — it never
        // touches the hard gates above them (a call is a call in every mode).
        val quietFor = (QUIET_FOR * persona.initiativeScale).toLong()
        val nudgeCooldown = (NUDGE_COOLDOWN * persona.initiativeScale).toLong()
        return when {
            persona == DrivePersona.FOCUS -> Decision.Block
            sessionActive -> Decision.Block
            muteController.isMuted() -> Decision.Block
            deviceAudio.isCallActive() -> Decision.Block
            deviceAudio.isMusicPlaying() -> Decision.Block
            occupantCount == 0 -> Decision.Block
            driving == DrivingState.Unknown -> Decision.Block
            driving is DrivingState.Moving && driving.isCrawling -> Decision.Block
            now - lastAttentionAlertAt < ATTENTION_QUIET_AFTER -> Decision.Block
            now - lastNudgeAt < nudgeCooldown -> Decision.Block
            now - lastSpeechAt < quietFor -> Decision.Block
            else -> Decision.Allow(randomOpener(persona))
        }
    }

    sealed interface Decision {
        /** [hint] is context for the model, not literal text — it speaks in its own voice. */
        data class Allow(val hint: String) : Decision
        data object Block : Decision
    }

    companion object {
        private const val QUIET_FOR = 4 * 60 * 1000L
        private const val NUDGE_COOLDOWN = 10 * 60 * 1000L
        private const val ATTENTION_QUIET_AFTER = 60 * 1000L

        // Plain text, not pre-bracketed — callers decide how to wrap this as hidden context.
        private val OPENERS = listOf(
            "it's been quiet for a while — tease them lightly about it, like asking if they " +
                "always drive this quietly, then trail off",
            "break the silence with a quick, fun question — nothing that needs real thought",
            "offer a short game, or ask if they want to hear something interesting",
            "check in casually — ask if everyone's doing okay, in a warm, low-key way",
            "gently point out you haven't talked in a while, like you were starting to wonder"
        )

        /**
         * Shared with [ProactiveNudgeWorker][com.amit.emopal.service.ProactiveNudgeWorker] so a
         * companion revived from a notification opens in the same voice as one that spoke up
         * live — a background nudge can't run [evaluate] itself (no driving/audio/occupant state
         * to check), but it can still hand the LLM the same kind of hint.
         */
        fun randomOpener(persona: DrivePersona = DrivePersona.COMPANION): String {
            val pool = if (persona == DrivePersona.ROAD_TRIP) OPENERS + ROAD_TRIP_OPENERS else OPENERS
            return pool[Random.nextInt(pool.size)]
        }

        /** Road-trip mode leans harder on the things that make two hours go faster. */
        private val ROAD_TRIP_OPENERS = listOf(
            "offer a round of trivia — ask what topic they'd like, Bollywood, cricket, or a mix",
            "suggest twenty questions, and say you've already thought of something",
            "offer to start a story together, one line each",
            "ask where they're headed and what they're looking forward to there",
            "ask for a rapid-fire round — this or that — to learn their taste"
        )
    }
}
