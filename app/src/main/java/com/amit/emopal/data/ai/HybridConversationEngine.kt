package com.amit.emopal.data.ai

import android.media.AudioAttributes
import android.util.Log
import com.amit.emopal.data.media.AndroidSpeechRecognition
import com.amit.emopal.data.media.AudioFocusController
import com.amit.emopal.data.media.CommunicationAudioRoute
import com.amit.emopal.data.media.FillerLibrary
import com.amit.emopal.data.media.LiveMicrophone
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.billing.PlanLimitsSource
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.metrics.TurnPricing
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.ports.CompanionEvent
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.SessionContext
import com.amit.emopal.domain.ports.SpeechOutput
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.PlaceMemory
import com.amit.emopal.domain.ports.TurnLedger
import com.amit.emopal.domain.service.DriverLanguageTracker
import com.amit.emopal.domain.service.FillerCategory
import com.amit.emopal.domain.service.TurnPlanner
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The cloud conversation engine: the phone's speech recognizer hears the driver, and each turn is
 * routed per turn ([TurnPlanner], run by [HybridTurnRunner]) between an on-device shortcut, the
 * daily-cap clip, flash-lite (commands; a filler clip, then the reply read by a Live "reader")
 * and a Live "persona" session (conversation, while the plan's monthly budget allows it). The
 * driver hears one voice throughout and never learns which model answered.
 *
 * Replaces the text engine (flash-lite text + ElevenLabs/platform TTS): this session loop (STT,
 * follow-up window, one turn at a time, media hand-back to the wake word, interrupt) is that
 * engine's, unchanged. The phone's own TTS is now only the fallback voice.
 *
 * Audio goes out like the Live engine's: communication audio route (the car's hands-free link
 * when connected) and voice-communication usage, for persona, reader and clips alike.
 */
@Singleton
class HybridConversationEngine @Inject constructor(
    private val gemini: GeminiClient,
    private val stt: AndroidSpeechRecognition,
    private val speech: SpeechOutput,
    private val audioFocus: AudioFocusController,
    private val audioRoute: CommunicationAudioRoute,
    private val deviceAudio: DeviceAudioState,
    private val ledger: TurnLedger,
    private val entitlements: Entitlements,
    private val planLimits: PlanLimitsSource,
    private val fillers: FillerLibrary,
    private val driverLanguage: DriverLanguageTracker,
    private val metrics: LiveMetricsRecorder,
    private val planner: TurnPlanner,
    private val places: PlaceMemory
) : ConversationEngine {

    override val id: String = "hybrid"

    /** Outlives sessions: clip recording isn't tied to one conversation. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun limits(): PlanLimits = planLimits.limits(entitlements.plan.value)

    /**
     * The open session, if any. The recognizer is app-wide, so every session still open collects
     * every utterance: a session left open (its ViewModel cleared with a conversation running)
     * answered each question a second time alongside the new one (on-device 2026-12-14: two
     * Bitcoin and two XRP price answers). Only one session may be open; opening closes the last.
     */
    private var current: HybridSession? = null
    private val openLock = Mutex()

    override suspend fun open(context: SessionContext): ConversationSession = openLock.withLock {
        Log.d(TAG, "open()")
        current?.let { stale ->
            Log.w(TAG, "previous session was never closed: closing it before opening a new one")
            stale.close()
        }
        // Tools, model chain and persona are fixed from the plan for the whole session: read it
        // fresh if Play answers quickly, else go with the last known plan.
        withTimeoutOrNull(ENTITLEMENT_REFRESH_MS) { entitlements.refresh() }
            ?: Log.w(TAG, "plan refresh took over ${ENTITLEMENT_REFRESH_MS}ms, using ${entitlements.plan.value}")
        val plan = entitlements.plan.value
        val limits = planLimits.limits(plan)
        val chain = if (limits.priority) GeminiClient.PRIORITY_CHAIN else GeminiClient.LITE_CHAIN
        val chat = gemini.startChat(
            systemInstruction = PersonaPrompt.static(webSearch = limits.allTools),
            tools = listOf(PetTools.toolFor(limits)),
            policy = TURN_POLICY,
            caller = "hybrid-lite",
            chain = chain,
            // Every turn tries flash-lite first: a busy moment mustn't make the rest of the session
            // run on the dearer fallback.
            stickyChain = false,
            // Session facts as the first user turn, so the system instruction + tools prefix is
            // identical across sessions and users and stays cached.
            preamble = listOf(content { text(PersonaPrompt.session(context)) })
        )
        if (!fillers.isComplete()) background.launch { fillers.ensureRecorded() }
        audioFocus.request()
        val route = audioRoute.enter()
        // Same plan-trimmed prompt as the lite chat: no webSearch talk where it isn't declared.
        val instruction = PersonaPrompt.build(context, webSearch = limits.allTools) +
            GeminiLiveConversationEngine.LIVE_VOICE_NOTES
        val session = HybridSession(
            chat, context, plan, limits, chain.first(), route.label,
            driving = context.driving is DrivingState.Moving,
            instruction = instruction
        )
        current = session
        session.start(warmPersona = limits.liveTurnsPerDay > 0)
        session
    }

    private inner class HybridSession(
        chat: GeminiChat,
        private val context: SessionContext,
        private val plan: Plan,
        /** The limits at open: the persona's tool declaration is fixed for the session. */
        private val openLimits: PlanLimits,
        private val model: String,
        private val routeLabel: String,
        private val driving: Boolean,
        instruction: String
    ) : ConversationSession {

        private val _events = MutableSharedFlow<CompanionEvent>(extraBufferCapacity = 32)
        override val events: Flow<CompanionEvent> = _events.asSharedFlow()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var listenJob: Job? = null
        private var followUpJob: Job? = null
        private val startedAt = System.currentTimeMillis()
        private var closed = false

        private val turns = TurnSequencer(
            scope = scope,
            turn = { text, urgent, safetyLine -> turn(text, urgent, safetyLine) },
            fold = { text ->
                Log.d(TAG, "turn in progress, folding into context: $text")
                runner.addContext(text)
            },
            stopVoices = {
                Log.d(TAG, "interrupted: dropping this turn, listening fresh")
                runner.stopAll()
            },
            onInterrupted = { _events.tryEmit(CompanionEvent.Idle) }
        )

        /** When EMO last finished a turn (or the session opened): the start of the follow-up window. */
        @Volatile private var lastTurnEndedAt = System.currentTimeMillis()

        /**
         * Whether music was playing just before the recognizer last took the mic; see
         * [isOutsideFollowUp]. Sampled then because once it's listening, the recognizer holds
         * exclusive audio focus and the music app pauses (on-device 2026-10-19).
         */
        @Volatile private var musicBeforeListening = false

        @Volatile private var lastSpeakingEventAt = 0L

        /**
         * EMO's audio out (persona, reader, clips), on the Live engine's route and usage. Each
         * write tells the screen EMO is speaking: the face animates, and an urgent warning
         * counts as said instead of the phone repeating it.
         */
        private fun voiceSink(): VoiceSink = SpeakingSink(SpeakerVoiceSink(AudioAttributes.USAGE_VOICE_COMMUNICATION))

        private inner class SpeakingSink(private val speaker: VoiceSink) : VoiceSink by speaker {
            override fun write(pcm: ByteArray) {
                val now = System.currentTimeMillis()
                if (now - lastSpeakingEventAt > SPEAKING_EVENT_INTERVAL_MS) {
                    lastSpeakingEventAt = now
                    val amplitude = (LiveMicrophone.rms(pcm, pcm.size) / 8_000f).coerceIn(0.1f, 1f)
                    _events.tryEmit(CompanionEvent.Speaking(amplitude))
                }
                speaker.write(pcm)
            }
        }

        private val runner = HybridTurnRunner(
            chat = chat,
            openPersona = { LiveVoiceSession.openPersona(gemini, instruction, listOf(PetTools.toolFor(openLimits)), voiceSink()) },
            openReader = { LiveVoiceSession.openReader(gemini, voiceSink()) },
            clips = object : TurnClips {
                override fun filler(category: FillerCategory, language: DriverLanguage) = fillers.filler(category, language)
                override fun capReached(language: DriverLanguage) = fillers.capReached(language)
            },
            clipSink = voiceSink(),
            speech = speech,
            ledger = ledger,
            planner = planner,
            limits = ::limits,
            today = { LocalDate.now() },
            knownPlaces = context.knownPlaces,
            heardLanguage = { driverLanguage.current },
            recognizerLanguage = { stt.detectedLanguage },
            requestCommand = ::requestCommand,
            onSaid = { said -> _events.tryEmit(CompanionEvent.Said(said)) },
            savedPlaceCount = { places.all().size },
            backgroundScope = scope
        )

        fun start(warmPersona: Boolean) {
            Log.d(TAG, "session start, language=${context.language}, plan=$plan")
            scope.launch { runner.warmUp(persona = warmPersona) }
            musicBeforeListening = deviceAudio.isMusicPlaying()
            stt.start(context.language)
            listenJob = scope.launch {
                stt.utterances().collect { heard ->
                    if (isOutsideFollowUp()) {
                        // Music is playing and nobody's been talking to EMO for a while: almost
                        // certainly a lyric. The wake word is how to get EMO back.
                        Log.d(TAG, "ignored (music playing, outside follow-up): $heard")
                        stt.listenAgain()
                        return@collect
                    }
                    Log.d(TAG, "heard: $heard")
                    _events.tryEmit(CompanionEvent.Heard(heard))
                    turns.run(heard)
                }
            }
            scheduleFollowUpEnd()
        }

        override suspend fun sendText(text: String) = turns.send(text)

        /** Cuts off whatever EMO is saying and says the warning now (exempt from the daily cap). */
        override suspend fun sendUrgent(text: String) = turns.sendUrgent(text)

        /** Said even past the daily cap (its fixed line, if no model may answer); queued, never folded. */
        override suspend fun sendSafety(hint: String, line: String) = turns.sendSafety(hint, line)

        override suspend fun interrupt() = turns.interrupt()

        /** Mic off for the whole turn, back on only once it's fully done, success or failure. */
        private suspend fun turn(text: String, urgent: Boolean, safetyLine: String?) {
            stt.pause()
            var handBack = false
            try {
                runner.run(text, urgent, safetyLine)
                handBack = runner.startedMedia
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: AccountSuspendedException) {
                // The account gate shows Suspended and stops the service: end the session, say nothing.
                Log.w(TAG, "account suspended: ending the session")
                handBack = true
            } catch (e: Exception) {
                // A bad turn says nothing about the next one: log it, keep the session.
                Log.w(TAG, "turn failed", e)
                runCatching { speech.say("Sorry, I didn't catch that — try asking again.") }
            } finally {
                lastTurnEndedAt = System.currentTimeMillis()
                _events.tryEmit(CompanionEvent.Idle)
                if (handBack) {
                    // A recognizer rearm takes exclusive transient focus and pauses the song we
                    // just started (on-device 2026-10-15): hand back to the wake word instead.
                    Log.d(TAG, "media started: back to wake word without reopening the mic")
                    _events.tryEmit(CompanionEvent.Dismissed)
                } else {
                    musicBeforeListening = deviceAudio.isMusicPlaying()
                    stt.listenAgain()
                    scheduleFollowUpEnd()
                }
            }
        }

        /**
         * With music playing, an open mic transcribes the song. So while music plays, speech only
         * counts for [FOLLOW_UP_MS] after EMO opens or finishes a turn.
         */
        private fun isOutsideFollowUp(): Boolean =
            System.currentTimeMillis() - lastTurnEndedAt > FOLLOW_UP_MS &&
                (musicBeforeListening || deviceAudio.isMusicPlaying())

        private fun scheduleFollowUpEnd() {
            followUpJob?.cancel()
            followUpJob = scope.launch {
                delay(FOLLOW_UP_MS)
                if (!turns.busy && isOutsideFollowUp()) {
                    Log.d(TAG, "music playing and follow-up window over: back to wake word")
                    _events.tryEmit(CompanionEvent.Dismissed)
                }
            }
        }

        /** The app is the one door for commands: [CompanionEvent.Requested] out, its text back. */
        private suspend fun requestCommand(command: PetCommand): String? {
            val result = CompletableDeferred<String>()
            _events.emit(CompanionEvent.Requested(command) { reply -> result.complete(reply) })
            return withTimeoutOrNull(CALL_TIMEOUT_MS) { result.await() }
        }

        override suspend fun updateContext(summary: String) = runner.setContext(summary)

        override suspend fun close() {
            if (closed) return
            closed = true
            if (current === this) current = null
            stt.stop()
            listenJob?.cancel()
            followUpJob?.cancel()
            runner.close()
            audioRoute.exit()
            audioFocus.abandon()
            sendTelemetry()
            scope.cancel()
        }

        /** Numbers only, never audio or text: the Task 4 plan fields plus the shared session columns. */
        private fun sendTelemetry() {
            val s = runner.stats
            val durationS = (System.currentTimeMillis() - startedAt) / 1000.0
            metrics.sendSessionRow(buildJsonObject {
                put("session_id", UUID.randomUUID().toString())
                put("engine", id)
                put("model", model)
                put("route", routeLabel)
                put("started_at", iso(startedAt))
                put("duration_s", durationS)
                put("drive_minutes", if (driving) durationS / 60.0 else 0.0)
                put("turns", s.liteTurns + s.liveTurns + s.shortcutTurns + s.cappedTurns)
                put("prompt_tokens", s.promptTokens)
                put("response_tokens", s.outputTokens)
                put("total_tokens", s.promptTokens + s.outputTokens)
                put("input_audio_tokens", s.audioInTokens)
                put("output_audio_tokens", s.audioOutTokens)
                put("tool_calls", s.toolCalls)
                put("interruptions", s.interruptions)
                put("est_cost_usd", s.costInr / TurnPricing.USD_INR)
                put("plan", plan.name)
                put("lite_turns", s.liteTurns)
                put("live_turns", s.liveTurns)
                put("reader_turns", s.readerTurns)
                put("shortcut_turns", s.shortcutTurns)
                put("capped_turns", s.cappedTurns)
                put("cached_tokens", s.cachedTokens)
                put("cost_inr", s.costInr)
            })
        }
    }

    private companion object {
        const val TAG = "HybridEngine"
        const val FOLLOW_UP_MS = 10_000L
        const val CALL_TIMEOUT_MS = 15_000L
        const val SPEAKING_EVENT_INTERVAL_MS = 200L
        const val ENTITLEMENT_REFRESH_MS = 2_000L
        const val RESPONSE_TIMEOUT_MS = 25_000L
        // The whole fallback walk for one turn: the primary's full RESPONSE_TIMEOUT_MS plus a
        // quick try on the next model (PRIORITY_CHAIN).
        const val TURN_BUDGET_MS = 35_000L
        val TURN_POLICY = GeminiCallPolicy(
            callTimeoutMs = RESPONSE_TIMEOUT_MS,
            totalTimeoutMs = TURN_BUDGET_MS,
            busyRetryRounds = 1,
            busyBackoffMs = 2_000L
        )

        fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
    }
}
