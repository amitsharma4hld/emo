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
    /** The mute in force, set from the dock or by voice: EMO ignores "Hey EMO" and doesn't start
     *  talking by itself until it ends. Tap to talk still works. */
    val mute: com.amit.emopal.domain.service.MuteController.Mute? = null
)

/** What the dock's Mute offers: a tap takes the first, a long press shows them all. */
data class MuteChoice(val minutes: Int, val label: String)

val MuteChoices = listOf(MuteChoice(5, "5 min"), MuteChoice(20, "20 min"), MuteChoice(60, "1 hr"), MuteChoice(1440, "1 day"))

/** "4:59" under an hour, "23h 59m" from an hour up. Rounds up, so it never shows 0:00 while muted. */
fun muteTimeLeft(remainingMs: Long): String {
    val s = ((remainingMs.coerceAtLeast(0) + 999) / 1000)
    return if (s >= 3600) "${s / 3600}h ${(s % 3600) / 60}m" else "${s / 60}:${"%02d".format(s % 60)}"
}

/** How much of the ring around Mute is still drawn: 1 when just muted, 0 when it ends. */
fun muteRingFraction(remainingMs: Long, totalMs: Long): Float =
    if (totalMs <= 0) 0f else (remainingMs.toFloat() / totalMs).coerceIn(0f, 1f)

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
    data class MuteFor(val minutes: Int) : HomeIntent
    data object Unmute : HomeIntent
    /** The Navigate button on a route card — same path as saying "take me there". */
    data class NavigateTo(val destination: String) : HomeIntent
}

/** Whether a "Hey EMO" detection opens a conversation. Muting only ignores detections: the
 *  spotter keeps its usual start/stop around Live sessions, so the mic hand-off is unchanged. */
fun shouldAnswerWakeWord(muted: Boolean, onScreen: Boolean, sessionOpen: Boolean): Boolean =
    !muted && onScreen && !sessionOpen
