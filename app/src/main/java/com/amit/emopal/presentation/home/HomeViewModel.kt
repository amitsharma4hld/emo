package com.amit.emopal.presentation.home

import kotlinx.coroutines.withTimeoutOrNull
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.domain.account.allowsCompanion
import android.Manifest
import android.app.ActivityManager
import com.amit.emopal.BuildConfig
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.core.Clock
import com.amit.emopal.domain.command.CommandResult
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.NowPlayingTrack
import com.amit.emopal.domain.model.PlaceCategory
import com.amit.emopal.domain.model.Reaction
import com.amit.emopal.domain.model.roundedDistance
import com.amit.emopal.domain.model.ScreenCard
import com.amit.emopal.domain.model.SystemSettingsRequest
import com.amit.emopal.domain.service.DrowsinessAssessor
import com.amit.emopal.domain.service.SleepinessCoach
import com.amit.emopal.domain.service.SleepinessLevel
import com.amit.emopal.domain.service.SleepinessPrompt
import com.amit.emopal.domain.ports.CabinIdentityPerception
import com.amit.emopal.domain.ports.CabinMemberRepository
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.CabinPerception
import com.amit.emopal.domain.ports.CaptureController
import com.amit.emopal.domain.ports.CarConnectionState
import com.amit.emopal.domain.ports.CarMemory
import com.amit.emopal.domain.ports.CompanionEvent
import com.amit.emopal.domain.ports.ConnectedCarDetector
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.NearbyPlaceFinder
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.ports.RegionObserver
import com.amit.emopal.domain.ports.SpeechOutput
import com.amit.emopal.domain.ports.TrackPreferences
import com.amit.emopal.domain.ports.VehicleStateProvider
import com.amit.emopal.domain.ports.WakeWordDetector
import com.amit.emopal.domain.service.DriveModePolicy
import com.amit.emopal.domain.service.EmoBrain
import com.amit.emopal.domain.service.FaceExpression
import com.amit.emopal.domain.service.GameController
import com.amit.emopal.domain.service.RelationshipTracker
import com.amit.emopal.domain.service.InitiativeEngine
import com.amit.emopal.domain.service.MimicryMapper
import com.amit.emopal.domain.service.MuteController
import com.amit.emopal.domain.service.PassengerPlayController
import com.amit.emopal.domain.service.PendingCarIdentification
import com.amit.emopal.domain.service.PendingMusicRequest
import com.amit.emopal.domain.service.PersonaController
import com.amit.emopal.domain.service.WatchController
import com.amit.emopal.domain.usecase.ExecuteCommandUseCase
import com.amit.emopal.domain.usecase.MonitorDriverAttentionUseCase
import com.amit.emopal.domain.usecase.ObservePetUseCase
import com.amit.emopal.domain.usecase.OpenCompanionSessionUseCase
import com.amit.emopal.domain.usecase.PublishDrivingEventsUseCase
import com.amit.emopal.domain.usecase.RenamePetUseCase
import com.amit.emopal.service.CompanionService
import com.amit.emopal.service.ProactiveNudgeScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The one and only screen's orchestrator. Talk and Drive Mode used to be separate ViewModels
 * behind separate buttons; now there's one conversation flow that's always driving-aware, because
 * the safety policy should apply based on whether the car is actually moving, not on which screen
 * happened to be open when you started talking.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    observePet: ObservePetUseCase,
    private val renamePet: RenamePetUseCase,
    private val openSession: OpenCompanionSessionUseCase,
    private val executeCommand: ExecuteCommandUseCase,
    private val cabin: CabinPerception,
    private val identityPerception: CabinIdentityPerception,
    private val memberRepository: CabinMemberRepository,
    private val capture: CaptureController,
    private val vehicle: VehicleStateProvider,
    private val wakeWord: WakeWordDetector,
    private val emoBrain: EmoBrain,
    private val monitorAttention: MonitorDriverAttentionUseCase,
    private val publishDrivingEvents: PublishDrivingEventsUseCase,
    private val drivingEvents: DrivingEventBus,
    private val initiativeEngine: InitiativeEngine,
    private val watchController: WatchController,
    private val passengerPlay: PassengerPlayController,
    private val nowPlaying: NowPlayingObserver,
    private val trackPreferences: TrackPreferences,
    private val pendingMusicRequest: PendingMusicRequest,
    private val carConnectionState: CarConnectionState,
    private val connectedCarDetector: ConnectedCarDetector,
    private val carMemory: CarMemory,
    private val pendingCarIdentification: PendingCarIdentification,
    private val gameController: GameController,
    private val relationship: RelationshipTracker,
    private val personaController: PersonaController,
    private val muteController: MuteController,
    private val region: RegionObserver,
    private val nearbyPlaceFinder: NearbyPlaceFinder,
    private val policy: DriveModePolicy,
    private val mimicry: MimicryMapper,
    private val speech: SpeechOutput,
    private val clock: Clock,
    private val navigation: com.amit.emopal.domain.ports.NavigationLauncher,
    private val driverLanguage: com.amit.emopal.domain.service.DriverLanguageTracker,
    @ApplicationContext private val context: Context,
    private val account: AccountRepository,
    liveMetrics: com.amit.emopal.data.ai.LiveMetricsRecorder,
    entitlements: com.amit.emopal.domain.ports.Entitlements,
    private val planLimits: com.amit.emopal.domain.billing.PlanLimitsSource,
    private val turnLedger: com.amit.emopal.domain.ports.TurnLedger
) : ViewModel() {

    /** Gemini Live timing numbers for the debug readout (see LiveTimingHud). */
    val liveHud: StateFlow<com.amit.emopal.data.ai.LiveHud?> = liveMetrics.hud

    private val cappedRefresh = MutableStateFlow(0)

    /** Today's conversations are used up on the current plan. Re-read after each turn, on resume and at midnight, not polled. */
    val capped: StateFlow<Boolean> = combine(entitlements.plan, cappedRefresh) { plan, _ ->
        turnLedger.today().turns >= planLimits.limits(plan).dailyTurns
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun refreshCapped() { cappedRefresh.value += 1 }

    /** The day's limit resets at local midnight: re-read then too, for a screen left open overnight. */
    private fun refreshCappedAtMidnight() {
        viewModelScope.launch {
            while (true) {
                val now = java.time.ZonedDateTime.now()
                val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay(java.time.Duration.between(now, midnight).toMillis() + 1_000)
                refreshCapped()
            }
        }
    }

    /** Ephemeral, UI-only state: a toast message and a one-shot animation cue. */
    private val transient = MutableStateFlow(TransientState())
    /** Last known headcount — a cache, not a live reading; see [CabinActivity]. */
    private val occupantCount = MutableStateFlow(0)
    /** Names of currently-recognised cabin members — a cache read the same way [occupantCount]
     *  is, from [watchCabinMemberRecognition]. Empty whenever recognition is off in Settings. */
    private val identifiedOccupantNames = MutableStateFlow<List<String>>(emptyList())
    private var session: ConversationSession? = null
    private var lastSpeechAt = clock.now()
    private var lastNudgeAt = 0L
    private var lastAttentionAlertAt = 0L
    private var lastLaughAt = 0L
    private var lastTrackKey: Pair<String?, String?>? = null
    private var sameTrackRepeatCount = 0
    private var lastRepeatJokeAt = 0L
    private var driveStartedAt: Long? = null
    private var occupantScanStarted = false
    private var wakeWordStarted = false
    private var cabinActivity = CabinActivity.IDLE
    /**
     * True from the moment [startTalking] commits to opening a session until [session] is
     * actually set (or the attempt fails). `session != null` alone isn't enough to guard against
     * a second call — opening a session is an async round-trip, and [session] stays null for the
     * whole time it's in flight. Without this, a wake-word hit landing while a tap-triggered open
     * is still connecting (or vice versa) opens two independent sessions, and both answer.
     */
    private var openingSession = false

    val uiState: StateFlow<HomeUiState> =
        combine(observePet(), cabin.observe(), vehicle.observe(), transient, gameController.current) { pet, snapshot, driving, extra, game ->
            val base = FaceExpression.forMood(extra.mood, policy.faceIntensity(driving))
            HomeUiState(
                isLoading = false,
                name = pet.name,
                mood = extra.mood,
                expression = mimicry.apply(
                    base = base,
                    signal = policy.eligibleFace(snapshot.faces, driving),
                    enabled = policy.faceGameEnabled(driving, passengerPlay.isActive())
                ),
                reaction = extra.reaction,
                message = extra.message,
                listening = extra.listening,
                transcript = extra.transcript,
                conversationStatus = extra.conversationStatus,
                driving = driving,
                occupants = occupantCount.value,
                identifiedOccupants = identifiedOccupantNames.value,
                systemSettingsRequest = extra.systemSettingsRequest,
                game = game,
                photoCountdown = extra.photoCountdown,
                screenCard = extra.screenCard,
                wakeWordMuted = extra.wakeWordMuted
            )
        }.stateIn(
            scope = viewModelScope,
            // Keep the flow warm across a rotation, drop it shortly after the screen leaves.
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = HomeUiState()
        )

    init {
        ensureListening()
        watchAccountAccess()
        watchWakeWord()
        watchCabinSnapshots()
        watchCabinMemberRecognition()
        watchWatchController()
        watchSleepiness()
        watchSilence()
        watchSessionHealth()
        watchEmoBrain()
        watchMilestones()
        watchPersona()
        watchDrivingForSession()
        watchDrivingForScreenCard()
        watchAppVisibility()
        watchParkedModeLaughs()
        watchDrivingEvents()
        watchPhotoCountdown()
        refreshCappedAtMidnight()
        viewModelScope.launch {
            publishDrivingEvents(cabin.observe(), vehicle.observe(), attentionResults(), region.observe())
        }
    }

    /** Shared shape for the two consumers of the attention state machine — see
     *  [MonitorDriverAttentionUseCase]'s doc for why it exposes the full result, not just alerts. */
    private fun attentionResults() = monitorAttention(cabin.observe(), vehicle.observe())

    private val companionAllowed: Boolean get() = account.state.value.allowsCompanion

    /** Revoked access (suspended, signed out, re-checking) ends everything; regaining it restarts listening. */
    private fun watchAccountAccess() {
        viewModelScope.launch {
            account.state.map { it.allowsCompanion }.distinctUntilChanged().collect { allowed ->
                if (allowed) ensureListening() else revokeCompanion()
            }
        }
    }

    /** Suspend, and called from the sequential collector, so a restore always runs after these stops finish. */
    private suspend fun revokeCompanion() {
        val closing = session
        session = null
        openingSession = false
        wakeWordStarted = false
        occupantScanStarted = false
        cabinActivity = CabinActivity.IDLE
        if (gameController.isPlaying()) gameController.end()
        runCatching { closing?.close() }
        transient.value = transient.value.copy(
            listening = false, transcript = null, conversationStatus = null, screenCard = null
        )
        // Bounded so a hung stop can't stall the account collector (and the restore behind it).
        withTimeoutOrNull(5_000) {
            wakeWord.stop()
            cabin.stop()
        }
        CompanionService.stop(context)
    }

    /**
     * Starting the mic foreground-service type before the runtime permission prompt has actually
     * been answered is a hard crash, not a soft no-op — this runs on ViewModel creation (first
     * launch, permissions not granted yet) and again on every resume (called from the route),
     * which is when a just-granted permission actually takes effect.
     */
    fun ensureListening() {
        // Signed-out / suspended / still-checking accounts get no companion service, mic or camera.
        if (!companionAllowed) return
        // Foreground with camera+microphone types, so both keep working past the Activity's own
        // lifecycle (screen off, another app briefly on top) without Android reclaiming the mic.
        CompanionService.start(context)
        warnIfBackgroundRestricted()
        // Whatever brought the app back — launcher icon, recents, a nudge notification — it's
        // open again, so the one-shot background check-in scheduled on the way out is moot.
        ProactiveNudgeScheduler.cancel(context)
        if (!occupantScanStarted && hasPermission(Manifest.permission.CAMERA)) {
            occupantScanStarted = true
            runOccupantScan()
        }
        if (!wakeWordStarted && hasPermission(Manifest.permission.RECORD_AUDIO)) {
            wakeWordStarted = true
            viewModelScope.launch { wakeWord.start() }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Battery usage "Restricted" makes Android demote [CompanionService] out of the foreground
     * within milliseconds of starting it, so the moment another app is on top (YouTube Music,
     * Maps) the wake word's mic is silenced and "Hey EMO" can't be heard — seen on-device
     * 2026-10-15. Nothing in code can override it; only the user can, so say so.
     */
    private fun warnIfBackgroundRestricted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val restricted = context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        if (!restricted) return
        Log.w(TAG, "battery usage is Restricted — wake word won't work while another app is open")
        transient.value = transient.value.copy(
            message = "Battery is set to Restricted for EmoPal, so \"Hey EMO\" stops working when another " +
                "app is open. Settings → Apps → EmoPal → Battery → Unrestricted."
        )
    }

    fun onIntent(intent: HomeIntent) {
        when (intent) {
            HomeIntent.Pet -> if (session != null) endTalking() else {
                val woke = emoBrain.onInteraction()
                pet()
                startTalking(opener = if (woke) WAKE_UP_OPENER else null)
            }
            is HomeIntent.Rename -> viewModelScope.launch { renamePet(intent.name) }
            HomeIntent.MessageShown -> transient.value = transient.value.copy(message = null)
            HomeIntent.ReactionShown -> transient.value = transient.value.copy(reaction = null)
            HomeIntent.SystemSettingsRequestShown ->
                transient.value = transient.value.copy(systemSettingsRequest = null)
            HomeIntent.CloseScreenCard -> closeScreenCard()
            HomeIntent.ToggleWakeWordMute ->
                transient.value = transient.value.copy(wakeWordMuted = !transient.value.wakeWordMuted)
            is HomeIntent.NavigateTo -> viewModelScope.launch {
                val result = executeCommand(
                    command = PetCommand.NavigateTo(intent.destination),
                    driving = uiState.value.driving,
                    cabin = cabin.observe().first()
                )
                if (result is CommandResult.Failed) {
                    transient.value = transient.value.copy(message = result.speakBack)
                }
            }
        }
    }

    /**
     * Closing a card by hand means "that's enough" — EMO stops talking about it mid-sentence and
     * listens for whatever's next, instead of finishing an answer nobody is looking at any more.
     * With no conversation open (a video hands back to the wake word, see
     * [com.amit.emopal.data.ai.HybridConversationEngine]), it opens one, listening. Voice
     * "close it" doesn't come through here: that's a turn of its own, already answering.
     *
     * Either way it's a short listen, not an open-ended one: if nobody says anything within
     * [CLOSE_LISTEN_WINDOW_MS], EMO lets go of the mic and goes back to waiting for "Hey EMO".
     */
    private fun closeScreenCard() {
        transient.value = transient.value.copy(screenCard = null)
        val closedAt = clock.now()
        val live = session
        if (live == null) {
            startTalking()
        } else {
            viewModelScope.launch {
                live.interrupt()
                transient.value = transient.value.copy(
                    transcript = null,
                    conversationStatus = ConversationStatus.LISTENING
                )
            }
        }
        viewModelScope.launch {
            delay(CLOSE_LISTEN_WINDOW_MS)
            // Anything heard or said since the close means a conversation is under way — leave it.
            if (session != null && lastSpeechAt < closedAt) endTalking()
        }
    }

    /** A tapped [com.amit.emopal.service.ProactiveNudgeWorker] notification reopened the app —
     *  pick up the conversation with the same opener hint the notification was built with. */
    fun openFromNotification(opener: String) {
        Log.d(TAG, "openFromNotification: $opener (session open=${session != null}, opening=$openingSession)")
        // Debug builds only: `adb shell am start ... --es opener "heard:call Rahul"` feeds a line in
        // as if the recognizer heard it, so tool flows can be exercised on-device without speaking.
        val heard = opener.removePrefix(DEBUG_HEARD_PREFIX).takeIf { BuildConfig.DEBUG && it != opener }
        if (heard != null) {
            session?.let { live -> viewModelScope.launch { live.sendText(heard) } }
                ?: startTalking(opener = heard, openerIsSpeech = true)
            return
        }
        startTalking(opener = opener)
    }

    /** "Hey EMO" — opens a conversation the moment the wake word fires. */
    private fun watchWakeWord() {
        viewModelScope.launch {
            wakeWord.detections().collect {
                Log.d(TAG, "wake word detected (session open=${session != null}, on screen=${isOnScreen()})")
                // A conversation opened off screen can't hear anything — see watchAppVisibility.
                if (!shouldAnswerWakeWord(transient.value.wakeWordMuted, isOnScreen(), session != null)) return@collect
                val woke = emoBrain.onInteraction()
                startTalking(opener = if (woke) WAKE_UP_OPENER else null)
            }
        }
    }

    /**
     * EMO's own emotional state — see [EmoBrain]. Two consumers: the face (via [transient]), and
     * the model, which is told the mood as ambient context so its *voice* follows the face.
     * Without the second half the face would sulk while the voice stayed chipper, which reads as
     * a glitch rather than a character.
     */
    private fun watchEmoBrain() {
        viewModelScope.launch {
            emoBrain.mood.collect { mood ->
                transient.value = transient.value.copy(mood = mood)
                session?.updateContext("Your mood right now: ${mood.voiceHint}.")
            }
        }
        viewModelScope.launch {
            emoBrain.wakeUps.collect {
                transient.value = transient.value.copy(reaction = ReactionEvent(clock.now(), Reaction.YAWN))
            }
        }
    }

    /** A mode switched from the settings screen mid-conversation reaches the model the same way
     *  a spoken one does — [ExecuteCommandUseCase] already tells it via the tool response. */
    private fun watchPersona() {
        viewModelScope.launch {
            personaController.persona.drop(1).collect { persona ->
                session?.updateContext("Drive mode changed. ${persona.promptHint}")
            }
        }
    }

    /**
     * Shared history, announced once and in passing. An unlock is the one moment the app tells
     * the model about the relationship layer at all — as a hint in the usual idiom, so it comes
     * out as "that's our first night drive, by the way" rather than a badge notification.
     */
    private fun watchMilestones() {
        viewModelScope.launch {
            relationship.unlocks.collect { achievement ->
                transient.value = transient.value.copy(reaction = ReactionEvent(clock.now(), Reaction.SPARKLE))
                val hint = "a small shared milestone just happened: \"${achievement.title}\" — " +
                    "${achievement.blurb} Mention it in passing, one warm line, no fanfare"
                session?.sendText("[$hint]")
            }
        }
    }

    /**
     * A one-minute look at trip start, not a running camera — just enough to know how many people
     * are in the car. [cabinActivity] tracks who currently "owns" the camera so this doesn't stop
     * a session that [watchWatchController] started in the meantime, and doesn't start a second
     * one if the driver asks to be watched while this scan is still running.
     */
    private fun runOccupantScan() {
        viewModelScope.launch {
            cabinActivity = CabinActivity.SCANNING
            cabin.start()
            delay(OCCUPANT_SCAN_WINDOW_MS)
            if (cabinActivity == CabinActivity.SCANNING) {
                cabinActivity = CabinActivity.IDLE
                releaseCabinIfUnclaimed()
            }
        }
    }

    /** Cheap: just reading whatever the camera last published, not what drives it. */
    private fun watchCabinSnapshots() {
        viewModelScope.launch {
            cabin.observe().collect { snapshot ->
                if (cabinActivity != CabinActivity.IDLE) occupantCount.value = snapshot.occupantCount
            }
        }
    }

    /**
     * Cabin-member recognition holds no camera of its own while switched on — it opens the camera
     * only for the few frames of each "who's there?" (see
     * [com.amit.emopal.data.perception.MediaPipeCabinPerception.withCameraForLook]). Holding it for
     * as long as the toggle was on kept the status-bar camera icon up all day for nothing.
     */
    private fun watchCabinMemberRecognition() {
        viewModelScope.launch {
            memberRepository.observeRecognitionEnabled().distinctUntilChanged().collect { enabled ->
                if (enabled) {
                    identityPerception.start()
                } else {
                    identityPerception.stop()
                    identifiedOccupantNames.value = emptyList()
                }
            }
        }
        viewModelScope.launch {
            identityPerception.observe().collect { snapshot ->
                identifiedOccupantNames.value = snapshot.identified.map { it.name }.distinct()
            }
        }
    }

    /** The occupant scan and "watch me" can overlap — only release the camera once neither
     *  still wants it, so one ending never yanks the feed out from under the other. */
    private suspend fun releaseCabinIfUnclaimed() {
        if (cabinActivity == CabinActivity.IDLE) cabin.stop()
    }

    /**
     * [MimicryMapper.apply] mirrors a stuck-out tongue into the face every frame, silently — this
     * is the other half, the audible/animated laugh that makes the moment land instead of reading
     * as a glitch. Cooldown-gated the same way [pet] debounces itself: a tongue held out for a
     * few seconds should laugh once, not on every ~166ms cabin frame.
     */
    /**
     * The system prompt states moving/parked once, when the session opens. Without this, a
     * session opened during a (possibly bogus) "moving" reading kept believing the car was moving
     * for its whole life, and argued with the driver who said it had stopped (seen 2026-10-09).
     * Keyed on the coarse state, not speed, so it only speaks up on a real change.
     */
    private fun watchDrivingForSession() {
        viewModelScope.launch {
            vehicle.observe()
                .map { state -> when (state) { is DrivingState.Moving -> "moving"; DrivingState.Parked -> "parked"; else -> "unknown" } }
                .distinctUntilChanged()
                .drop(1)
                .collect { now ->
                    session?.updateContext(
                        when (now) {
                            "moving" -> "The car is now moving."
                            "parked" -> "The car is now parked."
                            else -> "Whether the car is moving isn't measured right now (speed only — location " +
                                "tools still work) — if they tell you, believe them."
                        }
                    )
                }
        }
    }

    /** A card is a parked-only thing (see [DriveModePolicy.screenCardsAllowed]) — the moment the
     *  car moves, whatever is up comes down, a playing video included, rather than just hiding
     *  and popping back at the next red light. */
    private fun watchDrivingForScreenCard() {
        viewModelScope.launch {
            vehicle.observe()
                .map { policy.screenCardsAllowed(it) }
                .distinctUntilChanged()
                .collect { allowed ->
                    if (!allowed && transient.value.screenCard != null) {
                        transient.value = transient.value.copy(screenCard = null)
                    }
                }
        }
    }

    /**
     * Android only lets a speech recognizer hear while the app using it is on screen — folded,
     * screen off or another app in front, Google's recognizer is fed silence (`dumpsys
     * media.audio_policy` "Record Silenced Logs", on-device 2026-10-19). A conversation left open
     * then shows "Listening…" and hears nothing. So leaving the screen ends it and hands back to
     * the wake word, whose own recording keeps working in the background.
     */
    private fun watchAppVisibility() {
        viewModelScope.launch {
            ProcessLifecycleOwner.get().lifecycle.currentStateFlow.collect { state ->
                if (!state.isAtLeast(Lifecycle.State.STARTED) && session != null) {
                    if (clock.now() - lastCommandAt < SELF_LAUNCH_WINDOW_MS) {
                        // EMO itself opened that app (music, Maps) and may still be mid-request:
                        // "ghar le chalo aur Arijit bajao" calls playMusic, then navigateTo after
                        // music already covered the screen (on-device 2026-12-06: Maps never
                        // opened). Let the turn finish; the engine ends it after media anyway.
                        val leaving = session
                        Log.d(TAG, "app left the screen for an app EMO opened — finishing the turn first")
                        launch {
                            delay(SELF_LAUNCH_GRACE_MS)
                            if (session === leaving && !isOnScreen()) {
                                Log.d(TAG, "app still off screen — ending the conversation, back to the wake word")
                                endTalking()
                            }
                        }
                    } else {
                        Log.d(TAG, "app left the screen — ending the conversation, back to the wake word")
                        endTalking()
                    }
                }
            }
        }
    }

    /** When the last tool command ran; an app leaving the screen right after is EMO's own doing. */
    @Volatile private var lastCommandAt = 0L

    private fun isOnScreen(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun watchParkedModeLaughs() {
        viewModelScope.launch {
            combine(cabin.observe(), vehicle.observe()) { snapshot, driving -> snapshot to driving }
                .collect { (snapshot, driving) ->
                    val signal = policy.eligibleFace(snapshot.faces, driving)
                    val now = clock.now()
                    if (policy.faceGameEnabled(driving, passengerPlay.isActive()) &&
                        mimicry.shouldLaugh(signal) &&
                        now - lastLaughAt > LAUGH_COOLDOWN_MS
                    ) {
                        lastLaughAt = now
                        transient.value = transient.value.copy(reaction = ReactionEvent(now, Reaction.GIGGLE))
                    }
                }
        }
    }

    /** Mirrors [CaptureController.countdown] into UI state so [HomeScreen]/[CoverHomeScreen] can
     *  put the 3-2-1 on screen right as [CameraXCaptureController.takePhoto] runs it. */
    private fun watchPhotoCountdown() {
        viewModelScope.launch {
            capture.countdown().collect { n ->
                transient.value = transient.value.copy(photoCountdown = n)
            }
        }
    }

    /**
     * Where a [DrivingEvent] turns into something the pet actually does — the model proposes a
     * command, [ExecuteCommandUseCase] disposes it; a driving event happens, this disposes it.
     * Only [DrivingEvent.DriveStarted] has a reaction wired up so far, per the brief: mood shifts
     * instantly (silent bookkeeping for the face, same path [EmoBrain.reportMood] always uses), a
     * one-shot animation plays alongside it, and a warm opener goes to whichever conversation path
     * is live — mid-chat, it's hidden context via `sendText`; otherwise it opens one, the same
     * "hint, not literal text" idiom [InitiativeEngine.randomOpener] uses, so it comes out in the
     * model's own voice instead of a canned line. The other fourteen events arrive here too and are
     * simply ignored for now — add a branch when there's a behaviour worth attaching.
     */
    private fun watchDrivingEvents() {
        viewModelScope.launch {
            drivingEvents.events.collect { event ->
                when (event) {
                    DrivingEvent.DriveStarted -> onDriveStarted()
                    DrivingEvent.DriveEnded -> onDriveEnded()
                    is DrivingEvent.MusicChanged -> onMusicChanged(event.track)
                    DrivingEvent.DriverAttentionLow -> emoBrain.feel(Mood.CONCERNED)
                    DrivingEvent.DriverAttentionRecovered -> emoBrain.feel(Mood.CONTENT)
                    DrivingEvent.PassengerEntered -> emoBrain.feel(Mood.CURIOUS)
                    is DrivingEvent.EnteredRegion -> onEnteredRegion(event.name)
                    is DrivingEvent.LongDrive -> onLongDrive(event.minutes)
                    DrivingEvent.NavigationApproaching -> onNavigationApproaching()
                    DrivingEvent.Arrived -> onArrived()
                    is DrivingEvent.NearbyPlaceOfInterest -> onNearbyPlace(event.place)
                    DrivingEvent.MealtimeReached -> onMealtimeReached()
                    // Android silences every other app's mic for the length of a call, so an
                    // open conversation would sit there "listening" to nothing.
                    DrivingEvent.PhoneCallStarted -> if (session != null) endTalking()
                    else -> Unit
                }
            }
        }
    }

    /**
     * Reacts to the drive starting — mood and face only. Deliberately does not speak: EMO should
     * listen first, not greet unprompted the instant the car moves. If a conversation is already
     * live, drop the hint in as hidden context so the model can bring it up naturally if it talks
     * next; it never opens a session or speaks on its own strength alone.
     */
    private suspend fun onDriveStarted() {
        driveStartedAt = clock.now()
        relationship.record(RelationshipTracker.Milestone.DriveStarted)
        emoBrain.feel(Mood.EXCITED)
        transient.value = transient.value.copy(reaction = ReactionEvent(clock.now(), Reaction.WAKE_UP))
        session?.sendText("[the drive just started — you can mention it in passing if it fits, no need to lead with it]")
    }

    /**
     * The two location callouts. Both honour a mute and Focus mode the way an unprompted opener
     * would — they're EMO speaking first, just with a better reason than silence — and both go
     * out as hints so the line is the model's own. The long-drive one is the closest thing to a
     * safety feature in here: a break suggestion at the hour, not a lecture.
     */
    private suspend fun onEnteredRegion(name: String) {
        if (muteController.isMuted() || personaController.current() == DrivePersona.FOCUS) return
        emoBrain.feel(Mood.CURIOUS)
        val hint = "you've just entered $name — one short line about it, a welcome or a fun fact, nothing more"
        session?.sendText("[$hint]") ?: startTalking(opener = hint)
    }

    private suspend fun onLongDrive(minutes: Int) {
        if (muteController.isMuted()) return
        val hours = minutes / 60
        val hint = "it's been ${if (hours == 1) "an hour" else "$hours hours"} of driving now — " +
            "say so in one warm line and suggest a chai or stretch break at the next good spot; " +
            "don't insist"
        session?.sendText("[$hint]") ?: startTalking(opener = hint)
    }

    /** Same mute/Focus courtesy as [onEnteredRegion] — this is EMO speaking first, unprompted. */
    private suspend fun onNavigationApproaching() {
        if (muteController.isMuted() || personaController.current() == DrivePersona.FOCUS) return
        val hint = "we're getting close to where they asked to go — one short line, nothing more"
        session?.sendText("[$hint]") ?: startTalking(opener = hint)
    }

    /** Fires alongside the ordinary [onDriveEnded] handling, not instead of it — this only adds
     *  the "this stop was the destination" line on top. */
    private suspend fun onArrived() {
        if (muteController.isMuted()) return
        val hint = "we've just arrived where they were headed — a short, warm arrival line"
        session?.sendText("[$hint]") ?: startTalking(opener = hint)
    }

    private suspend fun onNearbyPlace(place: NearbyPlace) {
        if (muteController.isMuted() || personaController.current() == DrivePersona.FOCUS) return
        emoBrain.feel(Mood.CURIOUS)
        val distance = roundedDistance(place.distanceMeters)
        val hint = "there's a ${place.category.noun} called ${place.name} about $distance away — " +
            "mention it in one short, casual line, nothing more, don't offer to navigate unless asked"
        session?.sendText("[$hint]") ?: startTalking(opener = hint)
    }

    /**
     * The "want me to find somewhere to eat?" moment. [nearbyPlaceFinder] is queried right here,
     * once, rather than kept running like [onNearbyPlace]'s ambient stream — this is a single
     * decision at a single moment, not something to narrate continuously. If a real place turns
     * up, the model gets to ground the offer in it; if not, it still asks, since it's genuinely
     * mealtime either way — the maps app can find something when they say yes either way, same as
     * any other findNearby.
     */
    private suspend fun onMealtimeReached() {
        if (muteController.isMuted() || personaController.current() == DrivePersona.FOCUS) return
        val nearby = nearbyPlaceFinder.findNearest(listOf(PlaceCategory.RESTAURANT, PlaceCategory.CAFE))
        val stopAndWait = "just ask the question in one short line and stop there — don't search " +
            "for anything or call any tool now, only if they clearly say yes to it in their next turn"
        val hint = if (nearby != null) {
            "it's about mealtime and there's ${nearby.name}, a ${nearby.category.noun}, about " +
                "${roundedDistance(nearby.distanceMeters)} away — ask if they want you to find " +
                "somewhere to eat, mentioning that place if it fits naturally; $stopAndWait"
        } else {
            "it's about mealtime and this drive has gone on a while — ask if they want you to " +
                "find somewhere to eat nearby; $stopAndWait"
        }
        session?.sendText("[$hint]") ?: startTalking(opener = hint)
    }

    private suspend fun onDriveEnded() {
        val startedAt = driveStartedAt ?: return
        driveStartedAt = null
        val minutes = ((clock.now() - startedAt) / 60_000L).toInt()
        relationship.record(RelationshipTracker.Milestone.DriveEnded(minutes))
        // A game doesn't outlive the drive it was played on.
        if (gameController.isPlaying()) {
            gameController.end()
            session?.sendText("[the drive just ended — wrap up the game in one line and let it go]")
        }
    }

    /**
     * Two independent things happen on every real track change, per the music-personality brief:
     *
     * 1. **Repeat detection.** Same (title, artist) as last time bumps a counter; enough repeats
     *    in a row, cooldown-gated the same way [watchParkedModeLaughs] debounces itself, earns a
     *    light tease — [DrivingEvent.LongSilence]/[onDriveStarted]'s exact "hint, not literal text"
     *    idiom, so it comes out in the model's own voice.
     * 2. **Ambient context**, via [ConversationSession.updateContext] — the same channel already
     *    documented as "context the model should know without the user saying it" — so "something
     *    like this but more relaxing" can resolve what "this" is without touching the static
     *    system prompt per song.
     *
     * [PendingMusicRequest] decides whether this change gets persisted to [TrackPreferences] at
     * all: only a track EMO itself was just asked to play is remembered — see the plan's privacy
     * note. Music the user plays on their own, having never talked to EMO, is reacted to live but
     * never written down.
     */
    private suspend fun onMusicChanged(track: NowPlayingTrack) {
        val key = track.title to track.artist
        sameTrackRepeatCount = if (key == lastTrackKey) sameTrackRepeatCount + 1 else 1
        lastTrackKey = key

        val now = clock.now()
        if (sameTrackRepeatCount >= REPEAT_THRESHOLD && now - lastRepeatJokeAt > REPEAT_JOKE_COOLDOWN_MS) {
            lastRepeatJokeAt = now
            transient.value = transient.value.copy(reaction = ReactionEvent(now, Reaction.GIGGLE))
            val hint = "this song (\"${track.title}\") has played $sameTrackRepeatCount times in a " +
                "row — react to that lightly and briefly, teasing, like \"again? seriously?\""
            session?.sendText("[$hint]") ?: startTalking(opener = hint)
        }

        session?.updateContext("Now playing: \"${track.title}\" by ${track.artist ?: "unknown artist"}.")

        pendingMusicRequest.consumeIfRecent()?.let { query ->
            trackPreferences.recordPlayed(track, query)
            relationship.record(RelationshipTracker.Milestone.SongTogether)
        }
    }

    /**
     * Attention monitoring is opt-in — running the cabin camera for the whole drive to watch for
     * drowsiness is a real battery cost, so it only happens when the driver actually asks (see
     * [WatchController]). This is what turns the camera on for that window and back off once it
     * expires.
     */
    private fun watchWatchController() {
        viewModelScope.launch {
            kotlinx.coroutines.flow.merge(ticker(), watchController.changes).collect {
                val watching = watchController.isWatching()
                when {
                    watching && cabinActivity != CabinActivity.WATCHING -> {
                        val wasIdle = cabinActivity == CabinActivity.IDLE
                        cabinActivity = CabinActivity.WATCHING
                        if (wasIdle && companionAllowed) cabin.start()
                    }
                    !watching && cabinActivity == CabinActivity.WATCHING -> {
                        cabinActivity = CabinActivity.IDLE
                        releaseCabinIfUnclaimed()
                        val worst = sleepWatch?.coach?.worstLevel ?: SleepinessLevel.ALERT
                        sleepWatch = null
                        Log.i(TAG, "sleepiness watch ended (${if (watchController.stoppedByRequest) "asked" else "time up"}), worst=$worst")
                        // Asked to stop: the model already said "okay". Time up: say so ourselves.
                        if (!watchController.stoppedByRequest) {
                            SleepinessCoach.expiredLine(worst, driverLanguage.current)?.let { speech.say(it, urgent = false) }
                        }
                    }
                }
            }
        }
    }

    /** One watching window's state: fresh when "look after me" starts, dropped when it ends. */
    private class SleepWatch {
        val assessor = DrowsinessAssessor()
        val coach = SleepinessCoach()
        var lastLevel = SleepinessLevel.ALERT
        var lastFrameAt = 0L
        var lastTraceAt = 0L
    }
    private var sleepWatch: SleepWatch? = null

    /**
     * "Neend aa rahi hai, mera dhyan rakhna": while [WatchController] is on and the car is
     * moving, every camera frame goes through [DrowsinessAssessor] (heavy eyes, yawns, nods,
     * microsleeps) and [SleepinessCoach] decides when to speak up and how firmly.
     */
    private fun watchSleepiness() {
        viewModelScope.launch {
            combine(cabin.observe(), vehicle.observe()) { snapshot, driving -> snapshot to driving }
                .collect { (snapshot, driving) ->
                    if (!watchController.isWatching()) return@collect
                    if (!driving.isMoving || driving.isCrawling) return@collect
                    val watch = sleepWatch ?: SleepWatch().also {
                        sleepWatch = it
                        Log.i(TAG, "sleepiness watch started")
                    }
                    if (snapshot.timestamp == watch.lastFrameAt) return@collect
                    watch.lastFrameAt = snapshot.timestamp
                    val now = clock.now()
                    val face = snapshot.watchedFace
                    val assessment = watch.assessor.observe(face, now)
                    if (now - watch.lastTraceAt >= TRACE_EVERY_MS) {
                        watch.lastTraceAt = now
                        Log.d(TAG, "sleepiness trace: " + (face?.let {
                            "face=${it.zone} eyes=%.2f jaw=%.2f pitch=%.0f yaw=%.0f".format(it.eyesOpen, it.jawOpen, it.headPitchDegrees, it.headYawDegrees)
                        } ?: "no face (${snapshot.faces.size} seen)") + " level=${assessment.level} ${assessment.signals}")
                    }
                    if (assessment.cue != null || assessment.level != watch.lastLevel) {
                        Log.i(TAG, "sleepiness ${assessment.level} cue=${assessment.cue} ${assessment.signals}")
                        watch.lastLevel = assessment.level
                    }
                    val prompt = watch.coach.next(assessment, driverLanguage.current, now) ?: return@collect
                    deliverSleepiness(prompt)
                }
        }
    }

    private suspend fun deliverSleepiness(prompt: SleepinessPrompt) {
        lastAttentionAlertAt = clock.now()
        val open = session
        Log.i(TAG, "sleepiness warning ${prompt.level}${if (prompt.lookAway) " look-away" else ""} (urgent=${prompt.urgent}, via=${if (open != null) "gemini" else if (prompt.urgent) "phone" else "new session"})")
        if (prompt.level >= SleepinessLevel.MODERATE && !prompt.lookAway) {
            transient.value = transient.value.copy(reaction = ReactionEvent(clock.now(), Reaction.WAKE_UP))
        }
        when {
            open != null -> {
                // EMO's own voice, in whatever language they speak. If an urgent one isn't being
                // said within a few seconds (EMO mid-sentence, network stalled), the phone says it.
                val sentAt = clock.now()
                // Safety notes are never skipped (not even past the daily cap): the line is the fallback.
                // Never await a safety note: it may queue behind a long turn, and the camera collector that
                // called us must keep assessing frames meanwhile (a SEVERE escalation can't wait).
                if (prompt.urgent) open.sendUrgent("[${prompt.modelHint}]")
                else viewModelScope.launch { open.sendSafety("[${prompt.modelHint}]", prompt.line) }
                if (prompt.urgent) viewModelScope.launch {
                    delay(URGENT_FALLBACK_MS)
                    if (lastEmoAudioAt < sentAt) {
                        Log.w(TAG, "urgent warning not spoken by Gemini in ${URGENT_FALLBACK_MS}ms — phone says it")
                        speech.say(prompt.line, urgent = true)
                    }
                }
            }
            // No conversation open: an urgent warning can't wait for one to connect.
            prompt.urgent -> speech.say(prompt.line, urgent = true)
            else -> startTalking(opener = prompt.modelHint, openerSafetyLine = prompt.line)
        }
    }

    /** When EMO's voice last came out of a conversation, to tell if a warning got said. */
    @Volatile private var lastEmoAudioAt = 0L

    /**
     * Re-evaluated on every driving change *and* on a plain timer — the gates the
     * [InitiativeEngine] checks (quiet-for, cooldowns) are about elapsed time, and nothing about
     * the car needs to change for four minutes of silence to become four minutes and one second.
     */
    private fun watchSilence() {
        viewModelScope.launch {
            combine(vehicle.observe(), ticker()) { driving, _ -> driving }
                .collect { driving ->
                    emoBrain.tick(driving)
                    if (gameController.isStale()) {
                        gameController.end()
                        session?.sendText("[the game quietly ran out of steam a while ago — drop it, no need to mention it]")
                    }
                    val decision = initiativeEngine.evaluate(
                        driving = driving,
                        occupantCount = occupantCount.value,
                        sessionActive = session != null,
                        lastSpeechAt = lastSpeechAt,
                        lastNudgeAt = lastNudgeAt,
                        lastAttentionAlertAt = lastAttentionAlertAt
                    )
                    if (decision is InitiativeEngine.Decision.Allow) {
                        lastNudgeAt = clock.now()
                        drivingEvents.emit(DrivingEvent.LongSilence)
                        session?.sendText("[${decision.hint}]") ?: startTalking(opener = decision.hint)
                    }
                }
        }
    }

    /**
     * A dropped WebSocket doesn't always announce itself — the Gemini Live engine surfaces an
     * orderly server close as [CompanionEvent.Failed], but a connection that just stops
     * delivering frames (backgrounded app, a network blip) looks identical to "nobody's said
     * anything in a while" from here. Left unchecked, [session] stays non-null forever, which
     * silently blocks every future wake word — [watchWakeWord] only opens a new one when
     * `session == null`. If nothing at all has come through for a long stretch, treat it as dead.
     */
    private fun watchSessionHealth() {
        viewModelScope.launch {
            ticker().collect {
                // While watching, the conversation stays open so warnings come in EMO's own voice
                // at once (on-device 2026-12-06: it closed mid-watch and the phone voice took over).
                if (session != null && clock.now() - lastSpeechAt > SESSION_IDLE_TIMEOUT && !watchController.isWatching()) {
                    endTalking(message = "Lost connection — say \"Hey EMO\" to reconnect.")
                }
            }
        }
    }

    private fun ticker() = flow {
        while (true) {
            emit(Unit)
            delay(TICK_INTERVAL)
        }
    }

    /**
     * [opener] is set only when the [InitiativeEngine] is the one starting this, not the user.
     * [openerSafetyLine]: the opener is a safety note, said as this fixed line when no model may.
     */
    private fun startTalking(opener: String? = null, openerIsSpeech: Boolean = false, openerSafetyLine: String? = null) {
        if (session != null || openingSession || !companionAllowed) return
        openingSession = true
        viewModelScope.launch {
            try {
                // The mic can only belong to one listener at a time — the wake-word spotter has
                // to let go of it before the Live session's own audio pipeline can grab it.
                wakeWord.stop()
                val driving = vehicle.observe().first()
                val live = openSession(driving, occupantCount.value)
                if (!companionAllowed) {
                    // Access was revoked while the session was opening.
                    openingSession = false
                    runCatching { live.close() }
                    return@launch
                }
                session = live
                emoBrain.onSessionStarted()
                relationship.record(RelationshipTracker.Milestone.Conversation)
                openingSession = false
                lastSpeechAt = clock.now()
                transient.value = transient.value.copy(
                    listening = true,
                    conversationStatus = ConversationStatus.LISTENING
                )
                // Launched, not inline: sendText suspends until the model's turn completes, and a tool
                // call in that turn emits CompanionEvent.Requested — which only reaches us once the
                // collect below is subscribed. Inline, a tool-calling opener just timed out.
                if (opener != null) viewModelScope.launch {
                    val text = if (openerIsSpeech) opener else "[$opener]"
                    if (openerSafetyLine != null) live.sendSafety(text, openerSafetyLine) else live.sendText(text)
                }
                viewModelScope.launch { checkCarIdentity() }
                live.events.collect(::onCompanionEvent)
            } catch (e: CancellationException) {
                openingSession = false
                throw e
            } catch (e: Exception) {
                // Swallowed into a UI message below on purpose — but silently, this is the one
                // failure mode with no other trace anywhere (a 403 from an unregistered App Check
                // debug token looks identical to a dead network from the UI's side).
                Log.e(TAG, "Failed to open companion session", e)
                openingSession = false
                session = null
                transient.value = transient.value.copy(
                    listening = false,
                    conversationStatus = null,
                    message = "Couldn't connect — try again."
                )
                if (companionAllowed) wakeWord.start()
            }
        }
    }

    /**
     * A beat after *any* conversation starts, not only a car-connect-triggered one — even a
     * manually opened session in an unrecognized car is worth a beat of curiosity. Gated on
     * [CarConnectionState.isConnectedToCar] so a pair of Bluetooth headphones during an ordinary
     * at-home session never gets mistaken for a car; [ConnectedCarDetector] is the one remaining
     * Bluetooth touchpoint in this app, and only runs once that gate is already true.
     *
     * This is deliberately a *second*, separate hint from the greeting — EMO says hello first,
     * then gets curious, rather than cramming both into one instruction and hoping the model
     * paces it. Same "hint, not literal text" idiom as everywhere else: the actual question EMO
     * asks (and the eventual `nameThisCar` answer) is entirely the model's own words.
     */
    private suspend fun checkCarIdentity() {
        delay(CAR_IDENTITY_CHECK_DELAY_MS)
        if (!carConnectionState.isConnectedToCar()) return
        val address = connectedCarDetector.currentCarAddress() ?: return
        if (carMemory.findByAddress(address) != null) return
        pendingCarIdentification.set(address)
        emoBrain.feel(Mood.CURIOUS)
        val hint = "you're curious whose car this is — ask casually and briefly, like you just " +
            "noticed, e.g. wondering if it's someone's new car"
        session?.sendText("[$hint]")
    }

    private suspend fun onCompanionEvent(event: CompanionEvent) {
        when (event) {
            is CompanionEvent.Said -> {
                lastSpeechAt = clock.now()
                transient.value = transient.value.copy(transcript = event.text)
            }
            is CompanionEvent.Speaking -> {
                lastEmoAudioAt = clock.now()
                transient.value = transient.value.copy(conversationStatus = ConversationStatus.SPEAKING)
            }
            is CompanionEvent.Heard -> {
                lastSpeechAt = clock.now()
                driverLanguage.heard(event.text)
                transient.value = transient.value.copy(conversationStatus = ConversationStatus.LISTENING)
                emoBrain.onInteraction()
                emoBrain.onFaceSignal(cabin.observe().first().faces.firstOrNull())
            }
            is CompanionEvent.Requested -> {
                lastCommandAt = clock.now()
                if (event.command is PetCommand.TakePhoto) {
                    // EMO only speaks once the tool answers, and the capture (3-2-1 countdown,
                    // shutter) takes ~3.5 s: "say cheese" came after the photo (2026-12-06). Answer
                    // now, take it in the background, and only speak again if it failed.
                    event.respond(
                        "The 3-2-1 countdown has started; the photo is taken in about three seconds. " +
                            "Say one short line now, like \"Say cheese!\" Don't say it's done yet."
                    )
                    val driving = uiState.value.driving
                    viewModelScope.launch {
                        val result = executeCommand(command = event.command, driving = driving, cabin = cabin.observe().first())
                        applyCommandResult(event.command, result)
                        if (result is CommandResult.Failed) {
                            session?.sendText("[the photo didn't get taken: ${result.speakBack} Say so in one short line.]")
                        }
                    }
                    return
                }
                val result = executeCommand(
                    command = event.command,
                    driving = uiState.value.driving,
                    cabin = cabin.observe().first()
                )
                applyCommandResult(event.command, result)
                event.respond(
                    when (result) {
                        is CommandResult.Done -> result.speakBack
                        is CommandResult.BlockedWhileDriving -> result.speakBack
                        is CommandResult.Failed -> result.speakBack
                    }
                )
            }
            is CompanionEvent.Failed ->
                endTalking(message = "Session ended — say \"Hey EMO\" to reconnect.")
            CompanionEvent.Idle -> refreshCapped()
            CompanionEvent.Dismissed -> endTalking()
        }
    }

    /** What a finished command changes on screen: reaction, card, settings prompt, route back up. */
    private fun applyCommandResult(command: PetCommand, result: CommandResult) {
        if (result is CommandResult.Done && (command is PetCommand.PlayMusic || command is PetCommand.PlayMyUsual)) {
            // "Ghar le chalo aur Arijit bajao": music opens on top of the route. The road
            // matters more than the player, so put the map back once the song has started.
            viewModelScope.launch {
                delay(MUSIC_SETTLE_MS)
                navigation.bringRouteToFront(withinMs = ROUTE_RECENT_MS)
            }
        }
        if (result is CommandResult.Done && result.reaction != null) {
            transient.value = transient.value.copy(
                reaction = ReactionEvent(clock.now(), result.reaction)
            )
        }
        if (result is CommandResult.Done && result.systemSettingsRequest != null) {
            transient.value = transient.value.copy(
                systemSettingsRequest = result.systemSettingsRequest
            )
        }
        if (result is CommandResult.Done && (result.card != null || result.closeCard)) {
            transient.value = transient.value.copy(screenCard = result.card)
        }
    }

    private fun endTalking(message: String? = null) {
        val closing = session
        session = null
        // A game only makes sense inside the conversation that's hosting it — without this, a
        // session that dies mid-game (a recovery, an idle timeout, anything short of endGame
        // itself) leaves GameController's state orphaned: the score UI keeps showing a game
        // nobody can actually play anymore, with no live session left to call endGame on.
        if (gameController.isPlaying()) gameController.end()
        viewModelScope.launch {
            runCatching { closing?.close() }
            transient.value = transient.value.copy(
                listening = false,
                transcript = null,
                conversationStatus = null,
                message = message
            )
            if (companionAllowed) wakeWord.start()
        }
    }

    /**
     * The one interaction left besides talking: a tap brightens the face for a few seconds. No
     * cooldown, no rejection, nothing tracked — there's no state left to gate it on or log it to.
     */
    private fun pet() {
        viewModelScope.launch { relationship.record(RelationshipTracker.Milestone.Pet) }
        emoBrain.feel(Mood.DELIGHTED)
        transient.value = transient.value.copy(reaction = ReactionEvent(clock.now(), Reaction.HEART))
    }

    override fun onCleared() {
        speech.stop()
        // The activity went away with a conversation open (Back, or the system finishing it): end
        // it. Left open, it kept answering every utterance alongside the next screen's session.
        // viewModelScope is already cancelled here, so the close gets a scope of its own.
        val closing = session
        session = null
        if (closing != null) {
            CoroutineScope(Dispatchers.Main + NonCancellable).launch { runCatching { closing.close() } }
        }
        super.onCleared()
    }

    /** Who currently has the camera on, and why — see [runOccupantScan] and [watchWatchController]. */
    private enum class CabinActivity { IDLE, SCANNING, WATCHING }

    private data class TransientState(
        val mood: Mood = Mood.CONTENT,
        val reaction: ReactionEvent? = null,
        val message: String? = null,
        val listening: Boolean = false,
        val transcript: String? = null,
        val conversationStatus: ConversationStatus? = null,
        val systemSettingsRequest: SystemSettingsRequest? = null,
        val photoCountdown: Int? = null,
        val screenCard: ScreenCard? = null,
        val wakeWordMuted: Boolean = false
    )

    private companion object {
        const val DEBUG_HEARD_PREFIX = "heard:"
        const val TAG = "HomeViewModel"
        const val WAKE_UP_OPENER = "you were dozing and they just woke you — a groggy, slightly " +
            "startled \"oh… you're back\" kind of line, then perk up"
        const val TICK_INTERVAL = 30_000L
        const val OCCUPANT_SCAN_WINDOW_MS = 60_000L
        const val SESSION_IDLE_TIMEOUT = 90_000L
        /** How long EMO keeps listening after a card is closed by hand, before going back to
         *  the wake word — long enough to ask the next thing, short enough not to sit there. */
        const val CLOSE_LISTEN_WINDOW_MS = 8_000L
        const val LAUGH_COOLDOWN_MS = 2_500L
        const val SELF_LAUNCH_WINDOW_MS = 5_000L
        const val SELF_LAUNCH_GRACE_MS = 10_000L
        const val MUSIC_SETTLE_MS = 2_500L
        const val TRACE_EVERY_MS = 5_000L
        const val URGENT_FALLBACK_MS = 3_000L
        const val ROUTE_RECENT_MS = 60_000L
        /** Fires on the *second* repeat (third play in a row) — one accidental loop of a short
         *  song shouldn't earn a tease. */
        const val REPEAT_THRESHOLD = 2
        const val REPEAT_JOKE_COOLDOWN_MS = 5 * 60_000L
        /** Long enough for the greeting to land first — this is a follow-up beat of curiosity,
         *  not part of the same breath. */
        const val CAR_IDENTITY_CHECK_DELAY_MS = 5_000L
    }
}
