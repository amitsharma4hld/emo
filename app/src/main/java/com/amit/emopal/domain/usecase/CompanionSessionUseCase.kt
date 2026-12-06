package com.amit.emopal.domain.usecase

import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.MemoryStore
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.ports.PlaceMemory
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.ports.SessionContext
import com.amit.emopal.domain.repository.PetRepository
import com.amit.emopal.domain.service.PersonaController
import com.amit.emopal.domain.service.RelationshipTracker
import javax.inject.Inject

/**
 * Opens a live voice session and keeps its ambient context fresh.
 *
 * The context update is a text summary, not a stream of frames. Two reasons: sending video to the
 * Live API continuously would eat mobile data and battery on a long drive, and a summary is the
 * only form of cabin information that is safe to send off-device at all.
 *
 * [occupantCount] is whatever the caller last knows, not necessarily a live camera reading — the
 * cabin camera doesn't run for the whole drive just to keep this number current.
 */
class OpenCompanionSessionUseCase @Inject constructor(
    private val engine: ConversationEngine,
    private val repository: PetRepository,
    private val memory: MemoryStore,
    private val places: PlaceMemory,
    private val personaController: PersonaController,
    private val relationship: RelationshipTracker,
    private val proactiveState: ProactiveStateStore,
    private val nowPlaying: NowPlayingObserver
) {
    suspend operator fun invoke(driving: DrivingState, occupantCount: Int): ConversationSession {
        val pet = repository.getPet()
        return engine.open(
            SessionContext(
                petName = pet.name,
                occupantCount = occupantCount,
                driving = driving,
                // User-set from Settings — see ConversationLanguage's own doc for why this has to
                // be a fixed choice rather than auto-detected per turn. Live's own audio
                // understanding was multilingual regardless of this value, but
                // GeminiTextConversationEngine's platform SpeechRecognizer needs a real locale
                // hint to transcribe correctly.
                language = proactiveState.conversationLanguage().tag,
                persona = personaController.current(),
                relationship = relationship.level(),
                remembered = memory.recallPreferences().map { it.fact },
                knownPlaces = places.all().map { it.name },
                musicPlaying = runCatching { nowPlaying.current() }.getOrNull()
                    ?.takeIf { it.isPlaying && !it.title.isNullOrBlank() }
                    ?.let { t -> listOfNotNull(t.title, t.artist?.takeIf { it.isNotBlank() }).joinToString(" by ") }
            )
        )
    }
}

