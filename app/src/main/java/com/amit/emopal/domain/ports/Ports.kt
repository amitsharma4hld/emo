package com.amit.emopal.domain.ports

import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.identity.CabinIdentitySnapshot
import com.amit.emopal.domain.identity.CabinMember
import com.amit.emopal.domain.identity.MemberSample
import com.amit.emopal.domain.identity.FaceEmbedding
import com.amit.emopal.domain.model.ContactMatch
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.model.IncomingMessage
import com.amit.emopal.domain.model.LocalStart
import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.NearbyPlaceResult
import com.amit.emopal.domain.model.PlaceCategory
import com.amit.emopal.domain.model.RelationshipLevel
import com.amit.emopal.domain.model.NowPlayingTrack
import com.amit.emopal.domain.model.TripEstimate
import com.amit.emopal.domain.model.WebAnswer
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import kotlinx.coroutines.flow.Flow

/**
 * Ports: interfaces the domain declares and the data layer implements (hexagonal style).
 *
 * Everything platform-shaped — CameraX, MediaPipe, Firebase, MediaSession, TTS — sits behind one
 * of these. That means the whole companion loop can be exercised in a JVM test with fakes, and
 * swapping Gemini for a local Gemma model is a binding change in a Hilt module, not a rewrite.
 */

interface CabinPerception {
    /** Emits at a few Hz while running. Never emits frames — only derived signals. */
    fun observe(): Flow<CabinSnapshot>
    suspend fun start()
    suspend fun stop()
}

interface VehicleStateProvider {
    fun observe(): Flow<DrivingState>
}

/**
 * "Hey EMO" — always listening, cheap to run continuously because it's a tiny on-device
 * keyword spotter, not the conversation model itself. [start] and [stop] are called around a
 * live [ConversationSession]'s lifetime: the mic can only belong to one of them at a time.
 */
interface WakeWordDetector {
    /** Emits once per detected wake word. */
    fun detections(): Flow<Unit>
    suspend fun start()
    suspend fun stop()
}

/** A live, bidirectional voice session with a model. */
interface ConversationEngine {
    val id: String
    suspend fun open(context: SessionContext): ConversationSession
}

interface ConversationSession {
    val events: Flow<CompanionEvent>
    suspend fun sendText(text: String)
    /** Like [sendText], but for a safety warning: cuts off whatever EMO is saying and goes now,
     *  instead of waiting for the current sentence to end. */
    suspend fun sendUrgent(text: String) = sendText(text)
    /**
     * A non-urgent safety note (sleepiness check-in, eyes on the road): [hint] asks the model to
     * say it; [line] is the fixed sentence to say instead when no model may or can (e.g. past the
     * daily cap). Safety never counts against the cap and is never skipped.
     */
    suspend fun sendSafety(hint: String, line: String) = sendText(hint)
    /** Ambient context the model should know without the user saying it. */
    suspend fun updateContext(summary: String)
    /** Drop whatever EMO is answering right now — mid-thought or mid-sentence — and go straight
     *  back to listening, as if that question was never asked. A no-op between turns. */
    suspend fun interrupt()
    suspend fun close()
}

data class SessionContext(
    val petName: String,
    val occupantCount: Int,
    val driving: DrivingState,
    val language: String,
    val persona: DrivePersona = DrivePersona.COMPANION,
    val relationship: RelationshipLevel = RelationshipLevel.NEW_COMPANION,
    /** General preferences worth knowing at the start — see [MemoryStore.recallPreferences]. */
    val remembered: List<String> = emptyList(),
    /** Named places EMO can navigate to without asking for an address — see [PlaceMemory]. */
    val knownPlaces: List<String> = emptyList(),
    /** What was playing when the conversation opened ("Title by Artist"), paused while EMO talks. */
    val musicPlaying: String? = null
)

sealed interface CompanionEvent {
    data class Speaking(val amplitude: Float) : CompanionEvent
    data class Said(val text: String) : CompanionEvent
    data class Heard(val text: String) : CompanionEvent
    data class Requested(val command: PetCommand, val respond: suspend (String) -> Unit) : CompanionEvent
    data class Failed(val error: Throwable) : CompanionEvent
    data object Idle : CompanionEvent
    /** The session is done listening on its own terms — currently: music is playing and the
     *  follow-up window passed with nobody talking to EMO. Not an error; back to the wake word. */
    data object Dismissed : CompanionEvent
}

interface SpeechOutput {
    suspend fun say(text: String, urgent: Boolean = false)
    fun stop()
}

interface MediaControls {
    suspend fun playMusic(query: String): Boolean
    suspend fun playVideo(query: String, audioOnly: Boolean): Boolean
    /** The top YouTube result's video id for [query], to play inline on a
     *  [com.amit.emopal.domain.model.ScreenCard.Video] — null with no network or no match. */
    suspend fun findVideoId(query: String): String?
    suspend fun pause(): Boolean
    suspend fun next(): Boolean
}

interface CaptureController {
    suspend fun takePhoto(): Result<String>
    suspend fun recordClip(seconds: Int): Result<String>
    /** 3, 2, 1, then null, timed to land right before the shutter fires — see
     *  [com.amit.emopal.data.capture.CameraXCaptureController.takePhoto]. Null the rest of the time. */
    fun countdown(): Flow<Int?>
    /** The most recently saved photo this process has taken, for "show me that" — see
     *  [PetCommand.ShowLastPhoto]. Null until the first successful [takePhoto]. */
    fun lastPhotoUri(): String?
}

/** Two of the clearest "not now" signals a phone can give without asking a new permission. */
interface DeviceAudioState {
    fun isCallActive(): Boolean
    fun isMusicPlaying(): Boolean
}

/**
 * Live read on whatever media session is currently active on the phone — title, artist, playback
 * state. Requires the same Notification Access grant [MediaControls]' pause/next already need;
 * without it, [current] and [observe] both degrade to "nothing to report" rather than throwing.
 */
interface NowPlayingObserver {
    /** Emits `null` whenever there is no active/resolvable media session. */
    fun observe(): Flow<NowPlayingTrack?>
    suspend fun current(): NowPlayingTrack?
    fun hasAccess(): Boolean
}

/**
 * "My usual" / "I don't like this song" — but only for tracks EMO itself was asked to play (see
 * [com.amit.emopal.domain.usecase.ExecuteCommandUseCase]'s `pendingQuery` correlation). Deliberately
 * not keyed to a [MemoryStore] person: this is about what the car plays, not who's in it, and
 * gating it behind `identifySelf` would make the single most obvious use — a driver alone who's
 * never given a name — silently fail.
 */
interface TrackPreferences {
    suspend fun recordPlayed(track: NowPlayingTrack, query: String)
    suspend fun markDisliked(title: String, artist: String?)
    suspend fun usual(): TrackPreference?
}

data class TrackPreference(val title: String, val artist: String?, val query: String)

/**
 * "Take me home", "find a petrol pump." EMO never draws a map — it's the voice layer over
 * whichever navigation app the phone already has, the same relationship [MediaControls] has with
 * music apps. Both calls return false when no app could take the intent.
 */
interface NavigationLauncher {
    /** Starts turn-by-turn navigation to a free-text destination or address. */
    suspend fun navigateTo(destination: String): Boolean
    /** Opens a nearby search ("petrol pump", "chai") around the current location. The fallback
     *  path for [PetCommand.FindNearby] now — see [NearbyPlaceFinder.search] for the spoken-answer
     *  path that's tried first. */
    suspend fun findNearby(query: String): Boolean
    /** Puts the navigation app back in front if a route was started in the last [withinMs] —
     *  after music opened on top of it. False if there's no recent route. */
    fun bringRouteToFront(withinMs: Long): Boolean = false
}

/**
 * Coarse "where are we" for callouts — a city or town name, and nothing finer. Emits only when
 * the answer changes, and only while observed (this is the one thing here that costs battery on
 * a long drive, so it's not always on).
 */
interface RegionObserver {
    fun observe(): Flow<String>

    /** The last (state, city) seen while driving, kept across restarts; null before the first fix. Text only, never coordinates. */
    fun lastRegion(): Region?
}

/** What the backend learns about where the driver is: a state and a city name, nothing finer. */
data class Region(val state: String, val city: String)

/**
 * "Remind me in twenty minutes." Survives the app being swiped away: the reminder fires as a
 * notification, and is spoken if EMO happens to be open when it lands.
 */
interface ReminderScheduler {
    fun schedule(minutes: Int, note: String)
}

/** "Call Rahul" — name to number, from the phone's own contacts. Needs READ_CONTACTS; without it
 *  [find] returns nothing rather than throwing. */
interface ContactDirectory {
    fun hasAccess(): Boolean
    /** At most a handful of matches, one per contact, best number already picked. */
    suspend fun find(name: String): List<ContactMatch>
}

interface PhoneDialer {
    /** CALL_PHONE granted — [call] rings straight away instead of opening the dialer for a tap. */
    fun canCallDirectly(): Boolean
    fun call(number: String): Boolean
}

/**
 * Messages EMO can read out and reply to — the ones other apps posted as notifications with an
 * inline reply action, the same surface Android Auto replies through. Nothing is stored: it only
 * knows what arrived while its listener was bound, and only in memory.
 */
interface MessageInbox {
    /** Newest first; [from] narrows to senders whose name contains it, case-insensitively. */
    fun recent(from: String? = null): List<IncomingMessage>
    suspend fun reply(messageKey: String, text: String): Boolean
}

/** The phone's own clock app — alarms and timers live there, so they ring even if EMO is closed. */
interface ClockActions {
    fun setAlarm(hour: Int, minute: Int, label: String?): Boolean
    fun setTimer(seconds: Int, label: String?): Boolean
}

/** Writes straight into the phone's primary calendar, no UI. Needs READ/WRITE_CALENDAR. */
interface CalendarWriter {
    fun hasAccess(): Boolean
    suspend fun addEvent(title: String, start: LocalStart, durationMinutes: Int): Boolean
}

/**
 * Real nearby points of interest with real distances — Google Places, the one third-party data
 * API this app calls, because "there's a coffee shop about 500 meters away" needs data a phone
 * has no other way to get (a [Geocoder][android.location.Geocoder] only gives place *names* for
 * where you already are, not what's around you). Best-effort like every port here: no network, no
 * key configured, or nothing nearby all come back as `null`, never a crash — see
 * [com.amit.emopal.domain.event.DrivingEvent.NearbyPlaceOfInterest].
 */
interface NearbyPlaceFinder {
    suspend fun findNearest(categories: List<PlaceCategory>, radiusMeters: Int = 1_500): NearbyPlace?

    /**
     * Free-text nearby search for [com.amit.emopal.domain.command.PetCommand.FindNearby] —
     * "petrol pump", "dhaba", "ATM" — real names and real distances to speak back, instead of
     * opening a maps app the driver then has to look at while moving. Empty either with nothing
     * found nearby, or with the feature unconfigured — see [isConfigured] for telling those apart.
     */
    suspend fun search(query: String, radiusMeters: Int = 3_000, maxResults: Int = 3): List<NearbyPlaceResult>

    /**
     * Whether there's an API key to even try with. An empty [search] result on top of `false`
     * here means "we have no way to answer" — worth falling back to
     * [NavigationLauncher.findNearby]. An empty result on top of `true` means "we tried and there
     * genuinely isn't one nearby" — worth just saying so, not popping a maps app open over it.
     */
    fun isConfigured(): Boolean
}

/**
 * Ambient nearby-place callouts while driving — "there's a coffee shop about 500 meters away" —
 * on the same coarse, rate-limited cadence [RegionObserver] uses, because every reading here is a
 * paid API call this app is picking up the tab for, not a free platform lookup.
 */
interface NearbyPlaceObserver {
    fun observe(): Flow<NearbyPlace>
}

/**
 * Whatever EMO was last asked to navigate to, tracked well enough to say "we're almost there" or
 * "we've arrived" — without ever reading Google Maps' own notification. That line is deliberate:
 * see [com.amit.emopal.service.CompanionNotificationListener], which holds the same Notification
 * Access grant purely to unlock media-session reads and never reads a notification's content.
 * Knowing the destination because *we* were told to go there, and watching GPS distance to it
 * ourselves, stays on the right side of that line.
 */
interface DestinationTracker {
    /** Best-effort: geocodes [destination] and remembers the point. Silent no-op on failure —
     *  navigation still starts either way, this just won't have anything to say about it. */
    suspend fun setDestination(destination: String)
    /** Forgets the tracked destination — call once the drive it belonged to is over. */
    fun clear()
    /** Emits once, the first time GPS distance to the tracked destination drops under the
     *  "almost there" radius. Silent forever if no destination is set. */
    fun observeApproaching(): Flow<Unit>
    /** The last GPS fix's distance to the tracked destination, or `null` with no destination set
     *  or no fix yet. A synchronous best-effort read, not a live stream —
     *  [com.amit.emopal.domain.usecase.PublishDrivingEventsUseCase] checks this at the exact
     *  moment a drive ends to decide whether it was an arrival. */
    fun distanceToDestinationMeters(): Int?
}

/**
 * "How far is Jaipur", "how long till we reach the airport" — answered directly, without opening
 * a maps app or starting navigation. [NavigationLauncher.navigateTo] is the "just take me there"
 * version of a destination; this is the "just tell me" version, so a question never has to look
 * like a command to get answered.
 */
interface TripEstimator {
    /** Best-effort: `null` with no network, no location fix, or an address Google can't resolve —
     *  the caller falls back to a plain "I couldn't work that out" rather than guessing. */
    suspend fun estimate(destination: String): TripEstimate?
}

/**
 * Questions that need today's web — scores, weather, news, opening times — answered by Gemini
 * with Google Search grounding, so the answer comes with the pages it came from. Separate from
 * the conversation's own model turn because grounding and function calling don't mix in one
 * Gemini request.
 */
interface WebSearcher {
    /** Null with no network or nothing the model could ground an answer in. */
    suspend fun search(query: String): WebAnswer?
}

/**
 * Who EMO is allowed to recognise, and whether it's allowed to at all. Everything here is local to
 * this install — see [CabinMember]'s KDoc for why that's a deliberate, separate capability from
 * [CabinPerception] rather than a change to it. [CabinMember.id] is a UUID rather than an
 * autoincrement row id on purpose: nothing today syncs this anywhere, but a future cross-device
 * sync layer should never have to renumber a member a user already has on one phone.
 */
interface CabinMemberRepository {
    fun observeAll(): Flow<List<CabinMember>>

    /** Creates an empty member with no samples yet — call [addSample] to actually make them
     *  matchable. Split in two so the enrollment screen can show the new member immediately and
     *  stream samples in one at a time, each with its own accept/reject feedback. */
    suspend fun addMember(name: String, relationship: String?): CabinMember

    suspend fun rename(id: String, name: String, relationship: String?)

    /** Delegates to [FaceEmbedder]; only persists on [FaceEmbedder.Outcome.Success]. The very
     *  first accepted sample for a member also becomes their [CabinMember.thumbnailPath]. Every
     *  accepted sample's face crop is kept too, so [samples] can show it. */
    suspend fun addSample(memberId: String, imageUri: String): FaceEmbedder.Outcome

    /** Every saved photo of this member, oldest first: exactly [CabinMember.sampleCount] of them,
     *  each with its picture when one was kept. */
    suspend fun samples(memberId: String): List<MemberSample>

    /** Forgets one saved photo: EMO stops matching against it, and its picture is deleted. */
    suspend fun deleteSample(memberId: String, sampleId: String)

    /** Retakes one saved photo in place: same position, new face data and picture. If the new
     *  photo is rejected, the old one stays as it was. */
    suspend fun replaceSample(memberId: String, sampleId: String, imageUri: String): FaceEmbedder.Outcome

    /** Removes the member row, every embedding sample row, and the thumbnail file. Immediate and
     *  irreversible — this is the "forget this person" action, there's no undo. */
    suspend fun deleteMember(id: String)

    /** `(memberId, embedding)` for every stored sample of every member — read once when live
     *  matching (re)starts, not per frame. See [CabinIdentitySnapshot]. */
    suspend fun embeddingsSnapshot(): List<Pair<String, FaceEmbedding>>

    /** Off by default. Enrolling members has no effect on the live camera feed until this is on —
     *  see the Settings consent copy next to this toggle. */
    fun observeRecognitionEnabled(): Flow<Boolean>
    suspend fun setRecognitionEnabled(enabled: Boolean)
}

/**
 * Turns one photo into one face embedding, on-device. Takes a URI string rather than a `Bitmap` —
 * the same convention [CaptureController.takePhoto] already returns — so a camera-saved file and a
 * gallery `content://` pick need no special-casing by the caller.
 */
interface FaceEmbedder {
    suspend fun embed(imageUri: String): Outcome

    sealed interface Outcome {
        data class Success(val embedding: FaceEmbedding, val croppedImagePath: String) : Outcome
        data object NoFaceDetected : Outcome
        data object MultipleFacesDetected : Outcome
    }
}

/**
 * The identity counterpart to [CabinPerception] — deliberately a *separate* interface, shaped the
 * same way for symmetry, so nothing that already depends on [CabinPerception] gains an identity
 * dependency just by being near this code. Emits nothing (an empty [CabinIdentitySnapshot])
 * whenever recognition is off in Settings.
 */
interface CabinIdentityPerception {
    /** The result of the most recent [identifyNow] — not a live feed. */
    fun observe(): Flow<CabinIdentitySnapshot>
    suspend fun start()
    suspend fun stop()
    /** Looks at the camera right now (up to a few seconds) and names whoever it recognises.
     *  Empty when recognition is off, nobody's in view, or nobody matches. */
    suspend fun identifyNow(): CabinIdentitySnapshot
}
