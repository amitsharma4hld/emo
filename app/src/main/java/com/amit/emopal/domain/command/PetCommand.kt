package com.amit.emopal.domain.command

import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.model.Emotion
import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.model.GameKind
import com.amit.emopal.domain.model.LocalStart
import com.amit.emopal.domain.model.Reaction
import com.amit.emopal.domain.model.RoundWinner
import com.amit.emopal.domain.model.ScreenCard
import com.amit.emopal.domain.model.SystemSettingsRequest

/**
 * Everything the model is allowed to do to the phone, as a closed set of types.
 *
 * Why a sealed interface instead of letting the LLM emit free-form actions: the model proposes,
 * the domain disposes. A tool call becomes one of these or it is rejected at the parse boundary,
 * so a hallucinated function name or a prompt-injected instruction from a passenger can never
 * reach an Android API. Adding a capability means adding a type here — a code review, not a
 * prompt edit.
 */
sealed interface PetCommand {
    data class PlayMusic(val query: String) : PetCommand
    data object PauseMedia : PetCommand
    data object NextTrack : PetCommand
    /** "Play my usual" — resolved via [com.amit.emopal.domain.ports.TrackPreferences], not a
     *  query the model can construct itself. */
    data object PlayMyUsual : PetCommand
    /** "I don't like this song" — records the dislike against whatever [com.amit.emopal.domain.ports.NowPlayingObserver]
     *  says is currently playing, then skips, in one call. Distinct from plain [NextTrack] because
     *  it also writes to [com.amit.emopal.domain.ports.TrackPreferences]. */
    data object DislikeCurrentSong : PetCommand
    data class PlayVideo(val query: String) : PetCommand
    data class TakePhoto(val note: String?) : PetCommand
    data class RecordClip(val seconds: Int) : PetCommand
    /** "Show me that photo" — the most recent one [TakePhoto] saved, see
     *  [com.amit.emopal.domain.ports.CaptureController.lastPhotoUri]. */
    data object ShowLastPhoto : PetCommand
    data class Express(val expression: String) : PetCommand
    data object DescribeCabin : PetCommand
    /** "Mute me for twenty minutes" — how long the pet should stop speaking first, unprompted. */
    data class Mute(val minutes: Int) : PetCommand
    /** "Keep an eye on me" — turns on drowsiness/attention monitoring for a while; opt-in only. */
    data class WatchMe(val minutes: Int) : PetCommand
    data object StopWatching : PetCommand
    /** "Abhi raftaar kitni hai?" — the GPS speed the app already tracks. */
    data object CurrentSpeed : PetCommand
    /** A back-seat passenger wants to play face games while the car is moving — see
     *  [com.amit.emopal.domain.service.PassengerPlayController] and
     *  [com.amit.emopal.domain.service.DriveModePolicy.eligibleFace]. The one command allowed to
     *  turn Parked Mode's mimicry on outside of an actually-parked car, and even then only ever
     *  reacting to the back seat. */
    data class PlayWithMe(val minutes: Int) : PetCommand
    /** Someone said who they are — opt-in, self-declared only. See
     *  [com.amit.emopal.domain.ports.MemoryStore]. */
    data class IdentifySelf(val name: String) : PetCommand
    /** A fact worth carrying to the next drive, about someone already identified this one. */
    data class RememberFact(val personName: String, val fact: String) : PetCommand
    /** The model noticed a shift in how the human feels — see [com.amit.emopal.domain.service.EmoBrain]. */
    data class ReportMood(val feeling: Emotion) : PetCommand
    /** Answers a car-identity question EMO was just hinted to raise — see
     *  [com.amit.emopal.domain.service.PendingCarIdentification] and
     *  [com.amit.emopal.domain.ports.CarMemory]. */
    data class NameThisCar(val name: String) : PetCommand

    /** Voice games — see [com.amit.emopal.domain.model.GameKind]. The model hosts; the app
     *  keeps score via [RecordRound] so the tally survives a long, streaming conversation. */
    data class StartGame(val kind: GameKind, val category: String?) : PetCommand
    data class RecordRound(val winner: RoundWinner) : PetCommand
    data object EndGame : PetCommand

    /** "EMO, road trip mode" — see [com.amit.emopal.domain.model.DrivePersona]. */
    data class SetPersona(val persona: DrivePersona) : PetCommand
    /** A preference of whoever's driving, with no name attached — see [com.amit.emopal.domain.ports.MemoryStore]. */
    data class RememberPreference(val category: MemoryCategory, val fact: String) : PetCommand
    /** "Forget what I told you about my project" — deletes every fact mentioning the topic. */
    data class Forget(val topic: String) : PetCommand

    /** "Take me home" — resolved through [com.amit.emopal.domain.ports.PlaceMemory] first, then
     *  handed to the navigation app as free text. */
    data class NavigateTo(val destination: String) : PetCommand
    /** "Find a petrol pump" — a nearby search, not turn-by-turn. */
    data class FindNearby(val query: String) : PetCommand
    /** "How far is Jaipur", "how long till we reach the airport" — a question, not a request to
     *  go anywhere. Never opens a maps app; see [com.amit.emopal.domain.ports.TripEstimator]. */
    data class EstimateTrip(val destination: String) : PetCommand
    /** "Show me Jaipur on the map" — the same route lookup as [EstimateTrip], asked for as a
     *  picture rather than a number. Never opens a maps app either. */
    data class ShowMap(val destination: String) : PetCommand
    /** "Who won the match yesterday", "what's the weather in Shimla" — anything that needs the
     *  live web, answered with Google Search grounding. See [com.amit.emopal.domain.ports.WebSearcher]. */
    data class WebSearch(val query: String) : PetCommand
    /** "Close that", "hide it" — takes down whatever [ScreenCard] is up. */
    data object CloseScreen : PetCommand
    /** "Home is 12 Sector 45, Gurgaon" — see [com.amit.emopal.domain.ports.PlaceMemory]. */
    data class SavePlace(val name: String, val address: String) : PetCommand
    /** "Remind me in twenty minutes to call Rahul." */
    data class SetReminder(val minutes: Int, val note: String) : PetCommand

    /** "Call Rahul" — resolved and read back, never dialled until [ConfirmPhoneAction]. See
     *  [com.amit.emopal.domain.service.PendingPhoneAction]. */
    data class CallContact(val name: String) : PetCommand
    /** "Any new messages?", "what did Rahul say?" — [from] null means everyone. */
    data class ReadMessages(val from: String?) : PetCommand
    /** "Reply to Rahul, I'm 10 minutes away" — like [CallContact], only queued until confirmed. */
    data class ReplyToMessage(val contact: String, val text: String) : PetCommand
    /** The person said yes to whatever [CallContact] or [ReplyToMessage] just read back. */
    data object ConfirmPhoneAction : PetCommand
    data class SetAlarm(val hour: Int, val minute: Int, val label: String?) : PetCommand
    data class SetTimer(val seconds: Int, val label: String?) : PetCommand
    data class AddCalendarEvent(val title: String, val start: LocalStart, val durationMinutes: Int) : PetCommand
}

sealed interface CommandResult {
    /** [reaction] is set only when the command has a one-shot face cue to play — see [PetCommand.Express].
     *  [systemSettingsRequest] is set only when a command needs a grant EMO can't ask for itself —
     *  see [com.amit.emopal.domain.usecase.ExecuteCommandUseCase]'s Notification Access gate. */
    data class Done(
        val speakBack: String,
        val reaction: Reaction? = null,
        val systemSettingsRequest: SystemSettingsRequest? = null,
        /** Something to put up on screen with the answer — see [ScreenCard]. Null when there's
         *  nothing to show, the car is moving, or cards are off in Settings. */
        val card: ScreenCard? = null,
        /** Set only by [PetCommand.CloseScreen]. */
        val closeCard: Boolean = false
    ) : CommandResult
    /** Blocked by [com.amit.emopal.domain.service.DriveModePolicy] — the model is told why. */
    data class BlockedWhileDriving(val speakBack: String) : CommandResult
    data class Failed(val speakBack: String) : CommandResult
}
