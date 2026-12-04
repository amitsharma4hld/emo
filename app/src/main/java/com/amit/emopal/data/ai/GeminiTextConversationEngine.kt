package com.amit.emopal.data.ai

import com.amit.emopal.data.media.AndroidSpeechRecognition
import com.amit.emopal.data.media.AudioFocusController
import com.amit.emopal.data.media.ElevenLabsSpeech
import com.amit.emopal.data.media.StreamingPcmPlayer
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.ports.CompanionEvent
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.SessionContext
import com.amit.emopal.domain.ports.SpeechOutput
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Cloud path, text + platform TTS: the fallback for the old Gemini Live engine's unresolved
 * tool-cancellation bug (see that class's doc — every session-config lever tried there, including
 * the server-side `activityHandling = NO_INTERRUPT` setting, reproduced the same failure anyway).
 * Plain `generateContent` function-calling is a single request/response per turn with no
 * server-initiated mid-turn cancellation in the protocol at all, so there's no cancellation for the
 * SDK to fail to honour here — this can't hit that bug by construction, not by mitigation.
 *
 * The cost is real and deliberate (user's call, 2026-10-03, after the above was confirmed not
 * fixable): [AndroidSpeechRecognition] → this engine's own function-calling loop → [SpeechOutput]
 * is a three-hop pipeline, not Live's one open socket with native audio both ways. On a healthy
 * backend, replies land in roughly a second to a second and a half instead of a few hundred
 * milliseconds; during a "high demand" stretch on Google's side it can run into several seconds
 * or worse (observed live, 2026-10-04: 24.6s on one turn) — see [TextSession.respondTo]'s own doc
 * for the client-side timeout that bounds the worst case instead of leaving the user guessing.
 *
 * The platform TTS voice was a clear step down from Live's native "Puck" (user's own words,
 * 2026-10-04: "sounds like a robot not human"). [TextSession.speak] closes most of that gap
 * without reopening the Live API: a *second*, plain `generateContent` call per turn, same
 * non-streaming request/response shape as the text call above — just with `responseModalities =
 * [AUDIO]` instead of text — gets the same native "Puck" voice Live uses, because it turns out
 * that's a property of the model's audio output, not of the Live *transport*: `responseModalities`
 * and `speechConfig` are plain `generationConfig` fields on `generateContent` too.
 * Still a single request/response with no server-initiated mid-turn cancellation, so it can't
 * reintroduce the tool-cancellation bug by the same construction argument as the text call.
 *
 * **Superseded 2026-10-09** when the app moved to Vertex AI: Vertex's `gemini-3.8-flash` rejects
 * AUDIO output and its TTS model took ~15s a line, so [TextSession.speak] now uses
 * [ElevenLabsSpeech] (user's call) — same idea, a natural voice layered over a reliable text turn,
 * falling back to the plain platform TTS voice (not silence) if it fails, times out, or has no
 * key configured. Natural voice is a nice-to-have, never a new way for a turn to go quiet.
 *
 * Both calls go through [GeminiClient] (direct REST, model fallback chain, busy backoff) — see
 * that class's doc. [GeminiChat] keeps the history and stays on whichever model last answered, so
 * a "high demand" 503 on the primary falls through to the next model instead of costing the turn.
 */
@Singleton
class GeminiTextConversationEngine @Inject constructor(
    private val gemini: GeminiClient,
    private val voice: ElevenLabsSpeech,
    private val stt: AndroidSpeechRecognition,
    private val speech: SpeechOutput,
    private val audioFocus: AudioFocusController,
    private val deviceAudio: DeviceAudioState
) : ConversationEngine {

    override val id: String = "gemini-text"

    override suspend fun open(context: SessionContext): ConversationSession {
        android.util.Log.d(TAG, "open()")
        val chat = gemini.startChat(
            systemInstruction = PersonaPrompt.build(context),
            tools = listOf(PetTools.tool),
            policy = TURN_POLICY,
            caller = "gemini-text"
        )
        voice.warmUp()
        audioFocus.request()
        return TextSession(chat, context.language).also { it.start() }
    }

    private inner class TextSession(
        private val chat: GeminiChat,
        private val languageTag: String
    ) : ConversationSession {

        private val _events = MutableSharedFlow<CompanionEvent>(extraBufferCapacity = 32)
        override val events: Flow<CompanionEvent> = _events.asSharedFlow()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var listenJob: Job? = null
        /** The turn running now, if any — its own job so [interrupt] can cancel just the turn. */
        @Volatile private var turnJob: Job? = null
        /** The voice playing right now, so [interrupt] can silence it without waiting for the
         *  turn's cancellation to reach [speak]'s cleanup. */
        @Volatile private var playing: StreamingPcmPlayer? = null
        private var followUpJob: Job? = null

        /**
         * One turn at a time. Heard speech and app hints ([sendText]) both start turns, from
         * different coroutines; unguarded, a town callout landing mid-answer meant two replies
         * talking over each other and two interleaved sends on one chat history — the "EMO keeps
         * answering twice" seen on drives, 2026-10-12.
         */
        private val turnLock = Mutex()

        /** When EMO last finished a turn (or the session opened) — the start of the follow-up
         *  window [isOutsideFollowUp] measures. */
        @Volatile private var lastTurnEndedAt = System.currentTimeMillis()

        /**
         * Whether music was playing just before the recognizer last took the mic — see
         * [isOutsideFollowUp]. Sampled then because once it's listening, Google's recognizer holds
         * exclusive audio focus and the music app pauses, so "is music playing?" asked later says
         * no. That's what kept the mic re-arming every 5s over a paused-resumed-paused song
         * (on-device 2026-10-19, `dumpsys audio`: GAIN_TRANSIENT_EXCLUSIVE from the recognizer
         * on every rearm) instead of the follow-up window ever closing.
         */
        @Volatile private var musicBeforeListening = false

        /** Set when this turn asked for music or a video — see [turn]. */
        @Volatile private var startedMedia = false

        /** Set by [updateContext], folded into the next real turn's message instead of sent as
         *  its own — sending it as a separate chat turn risks the model replying to a line nobody
         *  said out loud, the exact thing the old Live engine's `updateContext`'s "do not
         *  reply out loud" instruction exists to prevent there. Prepending text here can't be
         *  misread as its own turn to answer — same approach [OnDeviceConversationEngine] uses. */
        private var ambient: String = ""

        /** Language of the last thing a person actually said — see [replyLanguageNote]. */
        private var lastSpokenText: String = ""
        private var lastDetectedLanguage: String? = null

        fun start() {
            android.util.Log.d(TAG, "TextSession.start(), language=$languageTag")
            musicBeforeListening = deviceAudio.isMusicPlaying()
            stt.start(languageTag)
            listenJob = scope.launch {
                stt.utterances().collect { heard ->
                    if (isOutsideFollowUp()) {
                        // Music is playing and nobody's been talking to EMO for a while: this is
                        // almost certainly a lyric. The wake word is how to get EMO back.
                        android.util.Log.d(TAG, "ignored (music playing, outside follow-up): $heard")
                        stt.listenAgain()
                        return@collect
                    }
                    android.util.Log.d(TAG, "heard: $heard")
                    _events.tryEmit(CompanionEvent.Heard(heard))
                    // respondTo() handles its own failures internally now (see its doc) — nothing
                    // it can throw here should ever end the session.
                    runTurn(heard)
                }
            }
            scheduleFollowUpEnd()
        }

        /**
         * An app hint arriving while a turn is already running is folded into the next turn's
         * context instead of queued as its own: by the time the current reply finishes, "you've
         * entered Jaipur" is stale, and a second unprompted reply right after the first is exactly
         * the double-answer this lock exists to stop.
         */
        override suspend fun sendText(text: String) {
            if (turnLock.isLocked) {
                android.util.Log.d(TAG, "turn in progress, folding into context: $text")
                ambient = listOf(ambient, text).filter { it.isNotBlank() }.joinToString("\n")
                return
            }
            runTurn(text)
        }

        /** [turn] in its own child job, waited for — still one turn at a time, but one that
         *  [interrupt] can cancel without cancelling the listener that started it. */
        private suspend fun runTurn(text: String) {
            scope.launch { turn(text) }.also { turnJob = it }.join()
        }

        override suspend fun interrupt() {
            val job = turnJob?.takeIf { it.isActive } ?: return
            android.util.Log.d(TAG, "interrupted — dropping this turn, listening fresh")
            // Whatever this turn started, the person just asked for quiet and a fresh start — so
            // the turn's own cleanup reopens the mic rather than handing back to the wake word.
            startedMedia = false
            playing?.stopNow()
            speech.stop()
            job.cancel()
            job.join()
            android.util.Log.d(TAG, "interrupt done — turn cancelled")
            _events.tryEmit(CompanionEvent.Idle)
        }

        /** Mic off for the whole turn — see [AndroidSpeechRecognition.pause] — and back on only
         *  once it's fully done, success or failure (see [AndroidSpeechRecognition.listenAgain]
         *  for why it can't just auto-rearm). */
        private suspend fun turn(text: String) = turnLock.withLock {
            stt.pause()
            startedMedia = false
            try {
                respondTo(text)
            } finally {
                lastTurnEndedAt = System.currentTimeMillis()
                android.util.Log.d(TAG, "turn ended, startedMedia=$startedMedia")
                if (startedMedia) {
                    // Every SpeechRecognizer rearm takes exclusive transient audio focus, pausing
                    // the song we just started — and paused music reads as "not playing", so the
                    // follow-up window never closed either (seen on-device 2026-10-15: the track
                    // paused ~4s in, then ERROR_NO_MATCH rearms forever). Hand back to the wake word.
                    android.util.Log.d(TAG, "media started — back to wake word without reopening the mic")
                    _events.tryEmit(CompanionEvent.Dismissed)
                } else {
                    musicBeforeListening = deviceAudio.isMusicPlaying()
                    stt.listenAgain()
                    scheduleFollowUpEnd()
                }
            }
        }

        /**
         * With music playing, an open mic transcribes the song and EMO answers the lyrics. So
         * while music plays, speech only counts for [FOLLOW_UP_MS] after EMO opens or finishes a
         * turn — long enough to answer EMO or ask the next thing — and outside that the session
         * hands back to the wake word, which a lyric is far less likely to trip.
         */
        private fun isOutsideFollowUp(): Boolean =
            System.currentTimeMillis() - lastTurnEndedAt > FOLLOW_UP_MS &&
                (musicBeforeListening || deviceAudio.isMusicPlaying())

        private fun scheduleFollowUpEnd() {
            followUpJob?.cancel()
            followUpJob = scope.launch {
                delay(FOLLOW_UP_MS)
                if (!turnLock.isLocked && isOutsideFollowUp()) {
                    android.util.Log.d(TAG, "music playing and follow-up window over — back to wake word")
                    _events.tryEmit(CompanionEvent.Dismissed)
                }
            }
        }

        /**
         * Failures caught *inside* this function, not left to the caller — on purpose.
         * [com.amit.emopal.domain.ports.CompanionEvent.Failed] means "the session is dead, say the
         * wake word again" to [com.amit.emopal.presentation.home.HomeViewModel.onCompanionEvent],
         * which was true for the old Live engine's one duplex socket but not here: a
         * transient network blip, a timed-out tool call, or the model's own "high demand" 503 on
         * *this* turn says nothing about whether the next one would succeed — [stt] and [chat] are
         * both still perfectly fine. Emitting `Failed` for that tore the whole session down
         * (observed live: one 503 on "how are you" ended the conversation) for a problem that was
         * never session-wide. So: log it, say so out loud instead of leaving dead air, and keep
         * listening — the actual trade this engine exists for ("every turn actually completing")
         * only holds if a *bad* turn completes too, as an apology instead of a silent session death.
         *
         * [TURN_POLICY]'s per-call timeout bounds each model attempt on its own (the policy's total
         * budget bounds a whole fallback walk). Raised from an initial 12s
         * to 25s after watching it backfire live, 2026-10-04: a turn that would have succeeded at
         * 24.6s under a "high demand" stretch got cut off at 12s instead and reported as a timeout
         * — three turns in a row, that night, never got far enough to even try [speak]. Google
         * being slow isn't something a timeout fixes, but a value shorter than its own observed
         * slow-success latency doesn't bound dead air, it just turns "slow" into "guaranteed
         * failure." 25s is still a real bound, just one wide enough not to pre-empt a call that was
         * actually going to come back.
         */
        private suspend fun respondTo(userText: String) {
            // "[...]" lines are the app's own English notes (HomeViewModel hints), not speech.
            if (!userText.trimStart().startsWith("[")) {
                lastSpokenText = userText
                lastDetectedLanguage = stt.detectedLanguage
            }
            val prefixed = if (ambient.isNotBlank()) "$ambient\n$userText" else userText
            ambient = ""
            val checkpoint = chat.checkpoint()
            try {
                var response = chat.send(prefixed)
                if (response.isEmpty()) {
                    // gemini-2.5-flash now and then answers with nothing at all — zero output
                    // tokens, no tool call — mostly on short or garbled speech. Spoken nothing,
                    // that read as EMO ignoring them (on-device 2026-10-19). Forget the empty
                    // exchange and ask once more.
                    android.util.Log.w(TAG, "empty reply (finishReason=${response.finishReason}) — asking again")
                    chat.rollbackTo(checkpoint)
                    response = chat.send(prefixed)
                }
                var rounds = 0
                while (response.functionCalls.isNotEmpty() && rounds < MAX_FUNCTION_ROUNDS) {
                    rounds++
                    // executeTool suspends (it awaits the app's own response to the tool call), so
                    // the parts have to be computed before content{}'s own builder lambda, which
                    // isn't a suspend context.
                    val parts = response.functionCalls.map { call -> executeTool(call) }
                    // Role "user" carrying FunctionResponsePart(s), not "function" — the SDK accepts
                    // "function" too but logs it as deprecated in favour of "user" for this exact case.
                    val replyContent = content("user") {
                        for (responsePart in parts) part(responsePart)
                    }
                    response = chat.send(replyContent)
                }
                val reply = response.text?.trim().orEmpty()
                if (reply.isNotEmpty()) {
                    android.util.Log.d(TAG, "reply: $reply")
                    _events.tryEmit(CompanionEvent.Said(reply))
                    speak(reply)
                } else if (rounds == 0) {
                    // Still nothing, and no tool did anything either — say so rather than leave
                    // them wondering whether EMO heard at all.
                    android.util.Log.w(TAG, "empty reply again (finishReason=${response.finishReason})")
                    speech.say("Sorry, I didn't catch that — say it again?")
                }
            } catch (e: GeminiTimeoutException) {
                android.util.Log.w(TAG, "respondTo timed out", e)
                runCatching { speech.say("Sorry, that's taking too long — try asking again.") }
            } catch (e: GeminiBusyException) {
                android.util.Log.w(TAG, "respondTo: every model busy", e)
                runCatching { speech.say("I'm a bit swamped right now — try asking again in a moment.") }
            } catch (e: CancellationException) {
                // Interrupted: as if this turn never happened — see GeminiChat.rollbackTo.
                chat.rollbackTo(checkpoint)
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "respondTo failed", e)
                runCatching { speech.say("Sorry, I didn't catch that — try asking again.") }
            }
            _events.tryEmit(CompanionEvent.Idle)
        }

        /**
         * Tries the ElevenLabs voice first, [speech]'s platform TTS second — never dead air.
         *
         * Streamed: playback starts on the first chunk ElevenLabs sends instead of after the
         * whole clip has downloaded, which takes most of the synthesis time out of the gap between
         * the reply text arriving and EMO starting to talk. If the stream fails before any audio
         * played, the whole reply goes to platform TTS; if it fails partway, what played stands
         * (repeating the start of a sentence would be worse than a clipped end).
         */
        private fun GenerateContentResponse.isEmpty(): Boolean =
            functionCalls.isEmpty() && text.isNullOrBlank()

        private suspend fun speak(text: String) {
            if (!voice.isConfigured()) {
                speech.say(text)
                return
            }
            val started = System.nanoTime()
            val player = StreamingPcmPlayer(ElevenLabsSpeech.SAMPLE_RATE)
            playing = player
            try {
                voice.stream(text, ElevenLabsSpeech.languageCodeFor(text), AUDIO_SYNTHESIS_TIMEOUT_MS) { bytes, length ->
                    if (player.framesWritten == 0L) {
                        android.util.Log.d(TAG, "ElevenLabs first audio in ${(System.nanoTime() - started) / 1_000_000}ms")
                    }
                    player.write(bytes, length)
                }
                player.awaitDrained()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (player.framesWritten == 0L) {
                    android.util.Log.w(TAG, "ElevenLabs speech failed, falling back to platform TTS", e)
                    speech.say(text)
                } else {
                    android.util.Log.w(TAG, "ElevenLabs stream broke after ${player.framesWritten} frames", e)
                    runCatching { player.awaitDrained() }
                }
            } finally {
                playing = null
                player.release()
            }
        }

        /** Same app-facing bridge the old Live engine's `handleFunctionCall` uses — a
         *  [com.amit.emopal.domain.command.PetCommand] out to the app, a text result back — but
         *  suspending directly instead of Live's `runBlocking` wrapper: Live's handler is a
         *  non-suspend SDK callback forced to bridge into suspend code, this is already inside one. */
        private suspend fun executeTool(call: FunctionCallPart): FunctionResponsePart {
            android.util.Log.d(TAG, "tool: ${call.name} ${call.args}")
            val command = PetTools.parse(call)
                ?: return FunctionResponsePart(
                    call.name,
                    JsonObject(mapOf("error" to JsonPrimitive("Unknown function"))),
                    call.id
                )

            if (command is PetCommand.PlayMusic || command is PetCommand.PlayVideo || command is PetCommand.PlayMyUsual) {
                startedMedia = true
            }
            val result = CompletableDeferred<String>()
            _events.emit(CompanionEvent.Requested(command) { reply -> result.complete(reply) })
            val reply = withTimeoutOrNull(CALL_TIMEOUT_MS) { result.await() }
                ?: return FunctionResponsePart(
                    call.name,
                    JsonObject(mapOf("error" to JsonPrimitive("Timed out"))),
                    call.id
                )
            android.util.Log.d(TAG, "tool result: ${call.name} -> $reply")

            return FunctionResponsePart(
                call.name,
                JsonObject(mapOf("result" to JsonPrimitive(reply), "replyIn" to JsonPrimitive(replyLanguageNote()))),
                call.id
            )
        }

        /**
         * Rides along on every tool result. Tool results are English app text ("About 203.4
         * kilometers..."), and a reply composed right after one tended to follow it into English
         * even when the person had just spoken Hindi — observed on-device 2026-10-09, second turn
         * of a Hindi conversation, the one that used estimateTrip. The persona prompt carries the
         * general rule; this restates it at exactly the point it was being lost.
         */
        private fun replyLanguageNote(): String = when {
            // The recognizer's own detection, when it reports one, beats guessing from text.
            lastDetectedLanguage?.startsWith("en") == true ->
                "English — the recognizer heard them speak English. Reply in English, even if " +
                    "earlier turns were Hindi."
            lastDetectedLanguage?.startsWith("hi") == true && DEVANAGARI.containsMatchIn(lastSpokenText) ->
                "Hindi, in Devanagari script — the recognizer heard them speak Hindi. This result " +
                    "is English app data; translate it, don't switch languages."
            // Not "Devanagari means Hindi": the recognizer runs in Hindi, so spoken English arrives
            // transliterated ("कैन यू टेल मी…", seen on-device 2026-10-09) — the words decide.
            DEVANAGARI.containsMatchIn(lastSpokenText) ->
                "The language of the words they just said: \"$lastSpokenText\". It's written in " +
                    "Devanagari either way — if those words are Hindi, reply in Hindi (Devanagari); " +
                    "if they're English words spelled in Devanagari, reply in English. This result " +
                    "is English app data; translate it as needed, never let it pick the language."
            lastSpokenText.isNotBlank() ->
                "They just spoke in Latin script, not Devanagari — reply in that same language " +
                    "(English; or Hinglish in Latin script if their words were Hindi). Not in Hindi " +
                    "Devanagari, even if earlier turns were."
            else -> "The same language they last spoke in, whatever language this result is in."
        }

        override suspend fun updateContext(summary: String) {
            ambient = summary
        }

        override suspend fun close() {
            stt.stop()
            listenJob?.cancel()
            followUpJob?.cancel()
            audioFocus.abandon()
        }
    }

    private companion object {
        const val TAG = "GeminiTextEngine"
        val DEVANAGARI = Regex("[\\u0900-\\u097F]")
        const val MAX_FUNCTION_ROUNDS = 4
        const val FOLLOW_UP_MS = 10_000L
        const val CALL_TIMEOUT_MS = 15_000L
        const val RESPONSE_TIMEOUT_MS = 25_000L
        // Longest wait for ElevenLabs' first audio (and between chunks). Its Flash model normally
        // starts in well under a second; past this, platform TTS beats waiting for the nicer voice.
        const val AUDIO_SYNTHESIS_TIMEOUT_MS = 6_000L
        // The whole fallback walk for one turn. Room for the primary's full RESPONSE_TIMEOUT_MS
        // plus a quick try on the next model; the script's 210s default is for batch work, not
        // a driver waiting on an answer.
        const val TURN_BUDGET_MS = 35_000L
        val TURN_POLICY = GeminiCallPolicy(
            callTimeoutMs = RESPONSE_TIMEOUT_MS,
            totalTimeoutMs = TURN_BUDGET_MS,
            busyRetryRounds = 1,
            busyBackoffMs = 2_000L
        )
    }
}
