package com.amit.emopal.presentation.home

import com.amit.emopal.domain.model.GameSession
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.model.Reaction
import com.amit.emopal.domain.model.ScreenCard
import com.amit.emopal.domain.model.SystemSettingsRequest
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.service.FaceExpression
import com.amit.emopal.domain.service.FaceIntensity

/**
 * One immutable snapshot the screen can render without asking any further questions. Note that
 * everything here is already presentation-shaped — the composables do no business logic, which is
 * what makes them previewable and cheap to recompose.
 *
 * There's only one screen now — talking and driving-awareness aren't separate modes, just this
 * state reacting to whatever's actually happening (parked vs. moving, wake word vs. petting).
 */
data class HomeUiState(
    val isLoading: Boolean = true,
    val name: String = "",
    val mood: Mood = Mood.CONTENT,
    val expression: FaceExpression = FaceExpression.forMood(Mood.CONTENT, FaceIntensity.FULL),
    val reaction: ReactionEvent? = null,
    val message: String? = null,
    val listening: Boolean = false,
    val transcript: String? = null,
    val conversationStatus: ConversationStatus? = null,
    val driving: DrivingState = DrivingState.Unknown,
    val occupants: Int = 0,
    /** Names of currently-recognised cabin members — always empty unless the user opted into
     *  recognition in Settings. See [com.amit.emopal.domain.ports.CabinIdentityPerception]. */
    val identifiedOccupants: List<String> = emptyList(),
    val systemSettingsRequest: SystemSettingsRequest? = null,
    /** The voice game in progress, if any — shown as a one-line score caption while parked. */
    val game: GameSession? = null,
    /** 3, 2, 1, then null — see [com.amit.emopal.domain.ports.CaptureController.countdown]. */
    val photoCountdown: Int? = null,
    /** What EMO has up on screen above its face, until [HomeIntent.CloseScreenCard], a
     *  `closeScreen` tool call, or the car starting to move takes it down. See [ScreenCard]. */
    val screenCard: ScreenCard? = null,
    /** "Mute" on the voice dock: "Hey EMO" is ignored until unmuted. Tap to talk still works. */
    val wakeWordMuted: Boolean = false
)

enum class ConversationStatus { LISTENING, SPEAKING }

/** Wrapping the reaction with an id makes repeats of the same reaction distinct events. */
data class ReactionEvent(val id: Long, val reaction: Reaction)

sealed interface HomeIntent {
    /** Pets when idle; ends the conversation early if one's already running. */
    data object Pet : HomeIntent
    data class Rename(val name: String) : HomeIntent
    data object MessageShown : HomeIntent
    data object ReactionShown : HomeIntent
    data object SystemSettingsRequestShown : HomeIntent
    data object CloseScreenCard : HomeIntent
    data object ToggleWakeWordMute : HomeIntent
    /** The Navigate button on a route card — same path as saying "take me there". */
    data class NavigateTo(val destination: String) : HomeIntent
}

/** Whether a "Hey EMO" detection opens a conversation. Muting only ignores detections: the
 *  spotter keeps its usual start/stop around Live sessions, so the mic hand-off is unchanged. */
fun shouldAnswerWakeWord(muted: Boolean, onScreen: Boolean, sessionOpen: Boolean): Boolean =
    !muted && onScreen && !sessionOpen
