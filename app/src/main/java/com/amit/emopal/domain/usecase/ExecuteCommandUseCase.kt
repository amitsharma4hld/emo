package com.amit.emopal.domain.usecase

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.command.CommandResult
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.ports.CaptureController
import com.amit.emopal.domain.ports.MediaControls
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.model.Reaction
import com.amit.emopal.domain.model.RoundWinner
import com.amit.emopal.domain.model.ScreenCard
import com.amit.emopal.domain.model.TripEstimate
import com.amit.emopal.domain.model.SystemSettingsRequest
import com.amit.emopal.domain.model.roundedDistance
import com.amit.emopal.domain.ports.CalendarWriter
import com.amit.emopal.domain.ports.CabinIdentityPerception
import com.amit.emopal.domain.ports.CarMemory
import com.amit.emopal.domain.ports.ClockActions
import com.amit.emopal.domain.ports.ContactDirectory
import com.amit.emopal.domain.ports.DestinationTracker
import com.amit.emopal.domain.ports.MemoryStore
import com.amit.emopal.domain.ports.MessageInbox
import com.amit.emopal.domain.ports.NavigationLauncher
import com.amit.emopal.domain.ports.NearbyPlaceFinder
import com.amit.emopal.domain.ports.PhoneDialer
import com.amit.emopal.domain.ports.PlaceMemory
import com.amit.emopal.domain.ports.ReminderScheduler
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.ports.TrackPreferences
import com.amit.emopal.domain.ports.TripEstimator
import com.amit.emopal.domain.ports.WebSearcher
import com.amit.emopal.domain.service.DriveModePolicy
import com.amit.emopal.domain.service.EmoBrain
import com.amit.emopal.domain.service.GameController
import com.amit.emopal.domain.service.RelationshipTracker
import com.amit.emopal.domain.service.MuteController
import com.amit.emopal.domain.service.PassengerPlayController
import com.amit.emopal.domain.service.PendingCarIdentification
import com.amit.emopal.domain.service.PersonaController
import com.amit.emopal.domain.service.PendingMusicRequest
import com.amit.emopal.domain.service.PendingPhoneAction
import com.amit.emopal.domain.service.WatchController
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * Every tool call the model makes lands here. The policy gate runs *before* any port is touched,
 * so there is exactly one place to audit "what can this thing do while the car is moving".
 *
 * The return value is spoken back to the model as the function response, which matters: when a
 * request is refused, the model learns why and can offer the alternative in its own voice instead
 * of the app barking a canned error.
 */
class ExecuteCommandUseCase @Inject constructor(
    private val media: MediaControls,
    private val capture: CaptureController,
    private val policy: DriveModePolicy,
    private val muteController: MuteController,
    private val watchController: WatchController,
    private val passengerPlay: PassengerPlayController,
    private val memory: MemoryStore,
    private val emoBrain: EmoBrain,
    private val nowPlaying: NowPlayingObserver,
    private val trackPreferences: TrackPreferences,
    private val proactiveState: ProactiveStateStore,
    private val pendingMusicRequest: PendingMusicRequest,
    private val gameController: GameController,
    private val personaController: PersonaController,
    private val navigation: NavigationLauncher,
    private val destinationTracker: DestinationTracker,
    private val nearbyPlaceFinder: NearbyPlaceFinder,
    private val tripEstimator: TripEstimator,
    private val places: PlaceMemory,
    private val reminders: ReminderScheduler,
    private val relationship: RelationshipTracker,
    private val carMemory: CarMemory,
    private val pendingCarIdentification: PendingCarIdentification,
    private val contacts: ContactDirectory,
    private val dialer: PhoneDialer,
    private val inbox: MessageInbox,
    private val clockActions: ClockActions,
    private val calendar: CalendarWriter,
    private val pendingPhoneAction: PendingPhoneAction,
    private val identity: CabinIdentityPerception,
    private val webSearcher: WebSearcher,
    private val clock: Clock
) {
    suspend operator fun invoke(
        command: PetCommand,
        driving: DrivingState,
        cabin: CabinSnapshot
    ): CommandResult {
        val result = execute(command, driving, cabin, showCards = cardsAllowed(driving))
        // Branches attach a card whenever they have something to show; this is the one gate that
        // decides whether it actually goes up, so no branch can forget the moving-car rule.
        return if (result is CommandResult.Done && result.card != null && !cardsAllowed(driving)) {
            result.copy(card = null)
        } else {
            result
        }
    }

    private fun cardsAllowed(driving: DrivingState): Boolean =
        policy.screenCardsAllowed(driving) && proactiveState.screenCardsEnabled()

    private suspend fun execute(
        command: PetCommand,
        driving: DrivingState,
        cabin: CabinSnapshot,
        showCards: Boolean
    ): CommandResult {
        when (val decision = policy.evaluate(command, driving)) {
            is DriveModePolicy.Decision.Block ->
                return CommandResult.BlockedWhileDriving(decision.speakBack)
            is DriveModePolicy.Decision.Substitute -> {
                if (command is PetCommand.PlayVideo) {
                    val ok = media.playVideo(command.query, audioOnly = true)
                    return if (ok) CommandResult.BlockedWhileDriving(decision.speakBack)
                    else CommandResult.Failed("Couldn't start that.")
                }
                return CommandResult.BlockedWhileDriving(decision.speakBack)
            }
            DriveModePolicy.Decision.Allow -> Unit
        }

        return when (command) {
            is PetCommand.PlayMusic -> {
                val ok = media.playMusic(command.query)
                if (ok) pendingMusicRequest.set(command.query)
                ok.toResult("Playing ${command.query}.", "Couldn't find that.")
            }

            is PetCommand.PlayVideo -> {
                // Inline on a card when we can — EMO stays on screen and in the conversation —
                // and the YouTube app only as a fallback (cards off, or no video id found).
                val videoId = if (showCards) media.findVideoId(command.query) else null
                if (videoId != null) {
                    CommandResult.Done(
                        "Playing ${command.query} on screen. Keep it to one short line.",
                        card = ScreenCard.Video(videoId, command.query)
                    )
                } else {
                    media.playVideo(command.query, audioOnly = false)
                        .toResult("Here's ${command.query}.", "Couldn't open that.")
                }
            }

            PetCommand.PauseMedia -> requestNotificationAccessIfNeeded() ?: run {
                media.pause().toResult("Paused.", "Nothing to pause.")
            }
            PetCommand.NextTrack -> requestNotificationAccessIfNeeded() ?: run {
                media.next().toResult("Next one.", "Couldn't skip.")
            }

            PetCommand.PlayMyUsual -> requestNotificationAccessIfNeeded() ?: run {
                val usual = trackPreferences.usual()
                if (usual == null) {
                    CommandResult.Failed("I don't have a usual for you yet — tell me something you like.")
                } else {
                    val ok = media.playMusic(usual.query)
                    if (ok) pendingMusicRequest.set(usual.query)
                    ok.toResult("Your usual — ${usual.title}.", "Couldn't find that.")
                }
            }

            PetCommand.DislikeCurrentSong -> requestNotificationAccessIfNeeded() ?: run {
                val current = nowPlaying.current()
                if (current?.title != null) {
                    trackPreferences.markDisliked(current.title, current.artist)
                }
                media.next().toResult("Got it, won't play that again. Next one.", "Couldn't skip.")
            }

            is PetCommand.TakePhoto -> capture.takePhoto().fold(
                onSuccess = { uri -> CommandResult.Done("Got it.", card = ScreenCard.Photo(uri)) },
                onFailure = { CommandResult.Failed("Camera didn't cooperate.") }
            )

            is PetCommand.RecordClip -> capture.recordClip(command.seconds.coerceIn(3, 30)).fold(
                onSuccess = { CommandResult.Done("Recorded.") },
                onFailure = { CommandResult.Failed("Couldn't record that.") }
            )

            PetCommand.ShowLastPhoto -> capture.lastPhotoUri()?.let {
                if (showCards) CommandResult.Done("Here it is.", card = ScreenCard.Photo(it))
                else CommandResult.Done(cardsUnavailable(driving, "the photo"))
            } ?: CommandResult.Failed("I haven't taken one yet — just ask and I will.")

            PetCommand.CloseScreen -> CommandResult.Done("Closed.", closeCard = true)

            is PetCommand.WebSearch -> {
                val answer = webSearcher.search(command.query)
                if (answer == null) {
                    CommandResult.Failed(
                        "The web search didn't come back just now. Say so briefly and offer to try again."
                    )
                } else {
                    CommandResult.Done(
                        "From the web: ${answer.answer}\nSay this in your own words, in two or three " +
                            "short spoken sentences — no lists, no links." +
                            if (showCards) " The results are on screen too." else "",
                        card = ScreenCard.WebResults(command.query, answer.answer, answer.sources)
                    )
                }
            }

            is PetCommand.Express ->
                CommandResult.Done("Done.", Reaction.forExpression(command.expression))

            PetCommand.DescribeCabin -> CommandResult.Done(describe(cabin, identifiedNames()))

            is PetCommand.Mute -> {
                muteController.mute(command.minutes * 60_000L)
                CommandResult.Done("Okay, quiet for ${command.minutes} minutes.")
            }

            is PetCommand.WatchMe -> {
                watchController.watch(command.minutes * 60_000L)
                CommandResult.Done(
                    "Watching for ${command.minutes} minutes: eyes, yawns, head nodding and where " +
                        "they're looking. Tell them you're keeping an eye on them and to just say " +
                        "when to stop."
                )
            }

            PetCommand.CurrentSpeed -> CommandResult.Done(speedReport(driving))

            PetCommand.StopWatching -> {
                if (watchController.isWatching()) {
                    watchController.stop()
                    CommandResult.Done("Stopped watching; the camera is off.")
                } else {
                    CommandResult.Done("Wasn't watching anyway.")
                }
            }

            is PetCommand.PlayWithMe -> {
                if (cabin.faces.any { it.zone == OccupantZone.REAR }) {
                    passengerPlay.play(command.minutes * 60_000L)
                    CommandResult.Done("Okay, watching the back seat — go on, make a face.")
                } else {
                    CommandResult.Failed("I don't see anyone in the back seat right now.")
                }
            }

            is PetCommand.IdentifySelf -> {
                val person = memory.getOrCreatePerson(command.name)
                val facts = memory.recall(person.id)
                CommandResult.Done(
                    if (facts.isEmpty()) "Got it, nice to meet you, ${command.name}."
                    else "Welcome back, ${command.name}. I remember: ${facts.joinToString("; ")}."
                )
            }

            is PetCommand.RememberFact -> {
                val person = memory.getOrCreatePerson(command.personName)
                memory.remember(person.id, command.fact)
                relationship.record(RelationshipTracker.Milestone.FactRemembered)
                CommandResult.Done("Got it, I'll remember that.")
            }

            is PetCommand.StartGame -> {
                gameController.end()
                val game = gameController.start(command.kind, command.category)
                emoBrain.feel(Mood.PLAYFUL)
                relationship.record(RelationshipTracker.Milestone.GameStarted(command.kind))
                CommandResult.Done(
                    "${game.kind.displayName} started" +
                        (command.category?.let { ", category: $it" } ?: "") +
                        ". How to host it: ${game.kind.hostRules}",
                    reaction = Reaction.WAKE_UP
                )
            }

            is PetCommand.RecordRound -> {
                val game = gameController.recordRound(command.winner)
                if (game == null) {
                    CommandResult.Failed("No game is running — start one first.")
                } else {
                    relationship.record(RelationshipTracker.Milestone.RoundPlayed(game.kind))
                    CommandResult.Done(
                        "Scored. ${game.scoreLine()}.",
                        reaction = when (command.winner) {
                            RoundWinner.HUMAN -> Reaction.GIGGLE
                            RoundWinner.EMO -> Reaction.WINK
                            RoundWinner.DRAW -> null
                        }
                    )
                }
            }

            is PetCommand.SetPersona -> {
                personaController.set(command.persona)
                if (command.persona == DrivePersona.ROAD_TRIP) {
                    emoBrain.feel(Mood.EXCITED)
                    relationship.record(RelationshipTracker.Milestone.RoadTripMode)
                }
                CommandResult.Done(
                    "${command.persona.label} mode on. From now: ${command.persona.promptHint}",
                    reaction = if (command.persona == DrivePersona.ROAD_TRIP) Reaction.WAKE_UP else null
                )
            }

            is PetCommand.RememberPreference -> {
                memory.rememberPreference(command.category, command.fact)
                relationship.record(RelationshipTracker.Milestone.FactRemembered)
                CommandResult.Done("Got it, I'll remember that.")
            }

            is PetCommand.Forget -> {
                val removed = memory.forgetMatching(command.topic)
                CommandResult.Done(
                    if (removed == 0) "I didn't have anything about \"${command.topic}\" anyway."
                    else "Done — forgot $removed ${if (removed == 1) "thing" else "things"} about \"${command.topic}\"."
                )
            }

            is PetCommand.NavigateTo -> {
                val known = places.find(command.destination)
                val bareName = command.destination.trim().lowercase() in PLACE_WORDS
                val destination = known?.address ?: command.destination
                when {
                    known == null && bareName -> CommandResult.Failed(
                        "I don't know where \"${command.destination}\" is yet — ask for the " +
                            "address, then save it with savePlace and try again."
                    )
                    navigation.navigateTo(destination) -> {
                        // Best-effort: geocoding failure here just means no "almost there" or
                        // "arrived" callout later, never a reason to fail navigation itself.
                        destinationTracker.setDestination(destination)
                        CommandResult.Done("Navigation started to ${known?.name ?: command.destination}.")
                    }
                    else -> CommandResult.Failed("I couldn't find a maps app to open.")
                }
            }

            is PetCommand.FindNearby -> {
                // The card lists everything found; speech only ever reads the nearest few.
                val results = nearbyPlaceFinder.search(
                    command.query,
                    maxResults = if (showCards) CARD_PLACE_RESULTS else SPOKEN_PLACE_RESULTS
                )
                when {
                    results.isNotEmpty() -> {
                        val spoken = results.take(SPOKEN_PLACE_RESULTS).joinToString("; ") { place ->
                            "${place.name}, about ${roundedDistance(place.distanceMeters)} away" +
                                (place.rating?.let { ", rated ${"%.1f".format(it)}" } ?: "")
                        }
                        CommandResult.Done(
                            "Found nearby: $spoken. Say the name if they want to head there." +
                                if (showCards) " The full list of ${results.size} is on screen." else "",
                            card = ScreenCard.Places(command.query, results)
                        )
                    }
                    // Nothing to search with at all (no key configured) — the only case worth
                    // falling back to opening a maps app for. A configured search that genuinely
                    // found nothing should just say so, not background the app over it.
                    !nearbyPlaceFinder.isConfigured() -> navigation.findNearby(command.query)
                        .toResult("Showing ${command.query} nearby.", "I couldn't find anything nearby.")
                    else -> CommandResult.Failed("I couldn't find a ${command.query} nearby.")
                }
            }

            is PetCommand.EstimateTrip -> estimateTrip(command.destination, showCards)

            is PetCommand.ShowMap -> estimateTrip(command.destination, showCards).let { result ->
                if (result is CommandResult.Done && !showCards) {
                    result.copy(speakBack = result.speakBack + " " + cardsUnavailable(driving, "the map"))
                } else {
                    result
                }
            }

            is PetCommand.SavePlace -> {
                val place = places.save(command.name, command.address)
                CommandResult.Done("Saved — ${place.name} is ${place.address}.")
            }

            is PetCommand.SetReminder -> {
                reminders.schedule(command.minutes, command.note)
                CommandResult.Done("Reminder set for ${command.minutes} minutes from now: ${command.note}.")
            }

            is PetCommand.CallContact -> callContact(command.name)

            is PetCommand.ReadMessages -> messagesAccess() ?: run {
                val messages = inbox.recent(command.from).take(5)
                if (messages.isEmpty()) {
                    CommandResult.Done(
                        if (command.from == null) "No new messages."
                        else "Nothing new from ${command.from}."
                    )
                } else {
                    CommandResult.Done(
                        messages.joinToString("; ") {
                            "${it.sender} on ${it.app}, ${ago(it.postedAt)}: \"${it.text}\""
                        } + ". Read these out briefly; offer to reply."
                    )
                }
            }

            is PetCommand.ReplyToMessage -> messagesAccess() ?: run {
                val messages = inbox.recent(command.contact)
                val senders = messages.map { it.sender }.distinct()
                when {
                    messages.isEmpty() -> CommandResult.Failed(
                        "No recent message from ${command.contact} I can reply to — I can only " +
                            "reply to messages that arrived as notifications while I was running."
                    )
                    senders.size > 1 -> CommandResult.Done(
                        "More than one chat matches: ${senders.joinToString(", ")}. Ask which one."
                    )
                    else -> {
                        val latest = messages.first()
                        pendingPhoneAction.set(
                            PendingPhoneAction.Action.Reply(latest.key, latest.sender, latest.app, command.text)
                        )
                        CommandResult.Done(
                            "Ready to send \"${command.text}\" to ${latest.sender} on ${latest.app}. " +
                                "Read it back and ask if it's okay to send. Call confirmPhoneAction " +
                                "only after they say yes."
                        )
                    }
                }
            }

            PetCommand.ConfirmPhoneAction -> when (val action = pendingPhoneAction.consumeIfRecent()) {
                null -> CommandResult.Failed("Nothing is waiting to be confirmed — ask them again what to do.")
                is PendingPhoneAction.Action.Call -> dialer.call(action.number).toResult(
                    if (dialer.canCallDirectly()) "Calling ${action.name}."
                    else "Opened the dialer for ${action.name} — they need to tap call.",
                    "Couldn't start the call."
                )
                is PendingPhoneAction.Action.Reply -> inbox.reply(action.messageKey, action.text).toResult(
                    "Sent to ${action.sender}.",
                    "That message can't be replied to anymore — ${action.app} may have cleared it."
                )
            }

            is PetCommand.SetAlarm -> clockActions.setAlarm(command.hour, command.minute, command.label)
                .toResult(
                    "Alarm set for ${"%d:%02d".format(command.hour, command.minute)}" +
                        (command.label?.let { " — $it" } ?: "") + ".",
                    "I couldn't find a clock app to set that in."
                )

            is PetCommand.SetTimer -> clockActions.setTimer(command.seconds, command.label)
                .toResult(
                    "Timer started for ${spokenDuration(command.seconds)}.",
                    "I couldn't find a clock app to start a timer in."
                )

            is PetCommand.AddCalendarEvent -> if (!calendar.hasAccess()) {
                CommandResult.Done(
                    "I need calendar permission for that — asking now. Once they allow it, they can ask again.",
                    systemSettingsRequest = SystemSettingsRequest.CALENDAR_PERMISSIONS
                )
            } else {
                calendar.addEvent(command.title, command.start, command.durationMinutes).toResult(
                    "Added \"${command.title}\" on ${command.start.spoken()}. Say the date back so " +
                        "they can catch a mistake.",
                    "I couldn't find a calendar on this phone to add it to."
                )
            }

            PetCommand.EndGame -> {
                val game = gameController.end()
                if (game == null) CommandResult.Done("Nothing was running.")
                else CommandResult.Done("Game over — final: ${game.scoreLine()}. Say it in one line.")
            }

            is PetCommand.ReportMood -> {
                emoBrain.reportMood(command.feeling)
                CommandResult.Done("Noted.")
            }

            is PetCommand.NameThisCar -> {
                // A missing/expired pending address means this was a hallucinated call or an
                // answer that arrived too late — a harmless no-op, not an error, same trust-
                // boundary philosophy as the rest of this class.
                val address = pendingCarIdentification.consumeIfRecent()
                if (address != null) carMemory.remember(address, command.name)
                CommandResult.Done("Got it, I'll remember this car.")
            }
        }
    }

    private suspend fun estimateTrip(destination: String, showCards: Boolean): CommandResult {
        val known = places.find(destination)
        val name = known?.name ?: destination
        val estimate = tripEstimator.estimate(known?.address ?: destination)
            ?: return CommandResult.Failed(
                "Route lookup to $name failed just now (network or GPS). Say you couldn't get it " +
                    "this time and offer to try again — don't ask them where they are."
            )
        return CommandResult.Done(
            "About ${"%.1f".format(estimate.distanceKm)} kilometers, roughly ${estimate.spokenTime()} " +
                "in current traffic, to $name." + if (showCards) " The route is on screen." else "",
            card = ScreenCard.Route(name, estimate)
        )
    }

    private fun TripEstimate.spokenTime(): String =
        if (durationMinutes < 60) "$durationMinutes minutes"
        else "${durationMinutes / 60}h ${durationMinutes % 60}m"

    private fun speedReport(driving: DrivingState): String = when (driving) {
        is DrivingState.Moving -> "About ${kotlin.math.round(driving.speedKmh).toInt()} km/h right now, by GPS. " +
            "Say the number in their language; add a light word only if it's well over 100."
        DrivingState.Parked -> "The car is standing still (0 km/h by GPS)."
        DrivingState.Unknown -> "GPS hasn't got a speed reading yet. Say so; it'll have one in a few seconds."
    }

    /** What EMO says instead of a card it was asked for but won't show — the model gets the
     *  reason so it can say it in its own words. */
    private fun cardsUnavailable(driving: DrivingState, what: String): String =
        // "Main gaadi rok raha hoon" got "ab screen par photo dekh sakte hain" while nothing was
        // shown (2026-12-06): the app goes by GPS speed, not by what they say.
        if (!policy.screenCardsAllowed(driving)) "Not shown: the app doesn't put $what on screen while the car is " +
            "moving (it goes by GPS speed). Tell them it'll show once the car has stopped and they ask again. " +
            "Never say it's on screen unless a call to show it comes back saying it's shown."
        else "Showing things on screen is turned off in Settings."

    /**
     * Real music control (real "now playing", "my usual", "don't like this song") needs the same
     * Notification Access grant [MediaControls]' pause/next already borrow a media session
     * through — asked here, in EMO's own voice, the first time it's actually needed, never at
     * onboarding. Asked at most once ever: if they decline, every caller of this falls through to
     * today's fire-and-forget behaviour unchanged, which already degrades gracefully with no
     * active session to find.
     */
    private fun requestNotificationAccessIfNeeded(): CommandResult? {
        if (nowPlaying.hasAccess() || proactiveState.notificationAccessAsked()) return null
        proactiveState.setNotificationAccessAsked()
        return CommandResult.Done(
            "I need one extra permission to control other apps' music properly — opening " +
                "settings for a second, just flip the toggle for me.",
            systemSettingsRequest = SystemSettingsRequest.NOTIFICATION_ACCESS
        )
    }

    private suspend fun callContact(name: String): CommandResult {
        if (!contacts.hasAccess() || !dialer.canCallDirectly()) {
            return CommandResult.Done(
                "I need contacts and phone permission to call people — asking now. Once they " +
                    "allow it, they can ask again.",
                systemSettingsRequest = SystemSettingsRequest.PHONE_PERMISSIONS
            )
        }
        val matches = contacts.find(name)
        val exact = matches.filter { it.name.equals(name.trim(), ignoreCase = true) }
        val pick = exact.singleOrNull() ?: matches.singleOrNull()
        return when {
            matches.isEmpty() -> CommandResult.Failed("There's no contact called $name.")
            pick == null -> CommandResult.Done(
                "Several contacts match: ${matches.joinToString(", ") { it.name }}. Ask which one."
            )
            else -> {
                pendingPhoneAction.set(PendingPhoneAction.Action.Call(pick.name, pick.number))
                CommandResult.Done(
                    "Found ${pick.name}${pick.label?.let { " ($it)" } ?: ""}. Ask \"call ${pick.name}?\" " +
                        "and call confirmPhoneAction only after they say yes."
                )
            }
        }
    }

    /** Messages ride the same Notification Access grant music control does — see
     *  [requestNotificationAccessIfNeeded]. Unlike music there's nothing to fall through to. */
    private fun messagesAccess(): CommandResult? {
        if (nowPlaying.hasAccess()) return null
        return requestNotificationAccessIfNeeded() ?: CommandResult.Failed(
            "I can't see messages without Notification Access — it's in the phone's settings " +
                "under Notification access, for EmoPal."
        )
    }

    private fun ago(at: Long): String {
        val minutes = ((clock.now() - at) / 60_000L).coerceAtLeast(0)
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            else -> "${minutes / 60} h ago"
        }
    }

    private fun spokenDuration(seconds: Int): String = when {
        seconds % 3600 == 0 -> "${seconds / 3600} hour" + if (seconds / 3600 == 1) "" else "s"
        seconds % 60 == 0 -> "${seconds / 60} minute" + if (seconds / 60 == 1) "" else "s"
        else -> "$seconds seconds"
    }

    /**
     * Counts and rough seating only. The model is never told who anyone is, because the vision
     * layer doesn't know and shouldn't.
     */
    /** Names of enrolled cabin members recognised on camera right now — looked up fresh each
     *  time someone asks, empty when recognition is off in Settings. */
    private suspend fun identifiedNames(): List<String> =
        identity.identifyNow().identified.map { it.name }.distinct()

    private fun describe(cabin: CabinSnapshot, names: List<String>): String {
        val recognised = names.joinToString(", ")
        if (cabin.occupantCount == 0) {
            return if (names.isEmpty()) "I can't see anyone right now."
            // The head count is one frame; identifyNow looked across several, so trust its names.
            else "Recognised by face: $recognised"
        }
        val back = cabin.faces.count { it.zone == OccupantZone.REAR }
        val front = cabin.occupantCount - back
        return buildString {
            append("$front in front")
            if (back > 0) append(", $back in the back")
            if (cabin.anyoneSmiling) append(", and someone's smiling")
            if (names.isNotEmpty()) append(". Recognised by face: $recognised")
            val unknown = cabin.occupantCount - names.size
            if (names.isEmpty()) append(". Nobody recognised by face")
            else if (unknown > 0) append(", plus $unknown I don't recognise")
        }
    }

    private fun Boolean.toResult(ok: String, fail: String): CommandResult =
        if (this) CommandResult.Done(ok) else CommandResult.Failed(fail)

    private companion object {
        const val SPOKEN_PLACE_RESULTS = 3
        const val CARD_PLACE_RESULTS = 8

        /** Words that only make sense as a *saved* place — sending "home" to a maps app as a
         *  literal search is how you end up navigating to a furniture shop. */
        val PLACE_WORDS = setOf("home", "ghar", "office", "work", "school", "college", "gym")
    }
}
