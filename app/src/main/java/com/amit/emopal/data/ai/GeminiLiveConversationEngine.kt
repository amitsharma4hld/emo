package com.amit.emopal.data.ai

import android.media.AudioAttributes
import android.util.Base64
import android.util.Log
import com.amit.emopal.data.usage.inr
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.media.AudioFocusController
import com.amit.emopal.data.media.CommunicationAudioRoute
import com.amit.emopal.data.media.LiveMicrophone
import com.amit.emopal.data.media.StreamingPcmPlayer
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.metrics.ToolOutcome
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.CompanionEvent
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.SessionContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Cloud path, primary: Gemini Live native audio, one WebSocket, Gemini's own voice both ways.
 * This replaces the three-hop STT → Gemini text → ElevenLabs pipeline
 * (the text engine, since replaced by [HybridConversationEngine]) as the judges asked.
 *
 * **Why it's back, and why the old bug shouldn't be.** The first Live engine (removed 2026-10-09,
 * copy in `_to_delete/`) ran on Firebase's `startAudioConversation()`, which logged "tool
 * cancellation is not supported" whenever the server cancelled a tool call, so the model kept
 * re-issuing it. This one speaks the protocol itself ([GeminiLiveConnection]): a
 * `toolCallCancellation` cancels the matching in-flight tool job and its answer is never sent,
 * which is what the server expects. The suspected trigger, EMO hearing its own voice as an
 * interruption, is handled at the source: the mic runs on the platform echo canceller with EMO's
 * voice on the communication path as its reference ([LiveMicrophone], [CommunicationAudioRoute]),
 * or over the car's hands-free link. Where neither is available the mic is gated while EMO
 * talks (the plan's fallback), so a speaker without echo cancelling can't false-trigger.
 * The stuck-loop guard from the old engine stays as a backstop.
 *
 * **What stays the same.** Every tool call still goes through [PetTools.parse] and out as a
 * [CompanionEvent.Requested], so `ExecuteCommandUseCase` and `DriveModePolicy` remain the one
 * door: Gemini proposes, the app decides. Session events are the same ones the text engine
 * emits, so `HomeViewModel` doesn't know which engine it's talking to. Music behaviour matches
 * the text engine: a turn that starts music hands back to the wake word, and with music playing
 * the session closes after [FOLLOW_UP_MS] of nobody talking to EMO, so lyrics aren't answered.
 *
 * **Barge-in.** Server-side voice-activity detection with `START_OF_ACTIVITY_INTERRUPTS`
 * ([LiveSetup]); on `interrupted` playback stops within one audio buffer ([silence]) and
 * everything still queued is dropped by generation number.
 *
 * **Long drives.** Context-window compression keeps the history (and the per-turn cost) bounded;
 * `sessionResumptionUpdate` handles are kept and used to reconnect transparently on `goAway` or a
 * dropped socket ([reconnect]).
 *
 * Every turn is timed by [LiveMetricsRecorder] (speech end → first audio, talk-over → silence,
 * false interruptions, tools, tokens).
 */
@Singleton
class GeminiLiveConversationEngine @Inject constructor(
    private val gemini: GeminiClient,
    private val audioRoute: CommunicationAudioRoute,
    private val audioFocus: AudioFocusController,
    private val deviceAudio: DeviceAudioState,
    private val metrics: LiveMetricsRecorder,
    private val ledger: com.amit.emopal.domain.ports.TurnLedger
) : ConversationEngine {

    override val id: String = "gemini-live"

    /** Switched on in local.properties (default) and reachable on this backend. */
    fun isAvailable(): Boolean = BuildConfig.GEMINI_LIVE && gemini.supportsLive()

    override suspend fun open(context: SessionContext): ConversationSession {
        val instruction = PersonaPrompt.build(context) + LIVE_VOICE_NOTES
        val connection = gemini.openLive(
            setupFor = { attempt, wire -> setup(wire, instruction, null, attempt.extras) },
            caller = "gemini-live"
        )
        // Pause music rather than duck it: over the car's hands-free mic, ducked lyrics were heard
        // as speech and answered ("Te amo" → "You're making me blush", drive 2026-12-06).
        audioFocus.request(pauseOthers = true)
        val route = audioRoute.enter()
        val session = LiveSession(connection, instruction, route, context.driving is DrivingState.Moving)
        try {
            session.start()
        } catch (e: Exception) {
            session.close()
            throw e
        }
        return session
    }

    private fun setup(wire: String, instruction: String, handle: String?, extras: Boolean) = LiveSetup.build(
        wireModelName = wire,
        systemInstruction = instruction,
        tools = listOf(PetTools.tool),
        voice = BuildConfig.GEMINI_LIVE_VOICE.ifBlank { "Puck" },
        resumptionHandle = handle,
        extras = extras
    )

    private inner class LiveSession(
        @Volatile private var connection: GeminiLiveConnection,
        private val instruction: String,
        private val route: CommunicationAudioRoute.Route,
        driving: Boolean
    ) : ConversationSession {

        private val _events = MutableSharedFlow<CompanionEvent>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        override val events: Flow<CompanionEvent> = _events.asSharedFlow()

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val mic = LiveMicrophone()
        private var record: LiveMetricsRecorder.Session? = null

        // ── Playback ──
        /** Bumped on every interruption; queued chunks from an older generation are dropped. */
        private val generation = AtomicInteger(0)
        private val playback = Channel<Pair<Int, ByteArray>>(Channel.UNLIMITED)
        private val queuedChunks = AtomicInteger(0)
        @Volatile private var player: StreamingPcmPlayer? = null
        @Volatile private var playerGeneration = -1
        /** After EMO's audio ends, the room still rings for a moment: keep treating it as audible. */
        @Volatile private var audibleUntil = 0L
        @Volatile private var lastSpeakingEventAt = 0L

        // ── Turn state ──
        @Volatile private var modelTurnActive = false
        /** Set by [interrupt]: drop the rest of this model turn's audio. */
        @Volatile private var dropUntilTurnEnd = false
        @Volatile private var startedMedia = false
        @Volatile private var lastActivityAt = System.currentTimeMillis()
        private val heard = StringBuilder()
        @Volatile private var heardEmitted = false
        private val said = StringBuilder()
        @Volatile private var lastSpokenText = ""
        private val pendingContext = StringBuilder()
        private val contextLock = Any()
        private val toolJobs = ConcurrentHashMap<String, Job>()
        private val recentCalls = ArrayDeque<Pair<String, Long>>()
        private var followUpJob: Job? = null
        /**
         * A tool was called and EMO hasn't spoken since. Vertex Live ends the tool-calling step
         * with its own `turnComplete` (measured 2026-12-05: ~30 ms after the `toolCall`, before
         * any tool response), and the spoken answer comes as a second model turn. Treating that
         * first one as the end of the exchange closed a "play music" session before EMO said
         * anything. While this is set, `turnComplete` is intermediate; see [onTurnComplete].
         */
        @Volatile private var awaitingToolReply = false
        private var toolReplyWatchdog: Job? = null

        // ── Mic gate (no echo cancelling available) ──
        private val echoSafe: Boolean get() = route.echoSafe || mic.echoCancelling
        @Volatile private var gated = false

        // ── Connection ──
        @Volatile private var resumptionHandle: String? = null
        private val reconnectLock = Mutex()
        @Volatile private var closing = false

        private val isDriving = driving

        fun start() {
            mic.start(::onMicFrame)
            record = metrics.startSession(connection.model, route.label, echoSafe, isDriving)
            Log.i(TAG, "session on ${connection.model}, route=${route.label}, aec=${mic.echoCancelling}, " +
                "ns=${mic.noiseSuppression}, bargeIn=${if (echoSafe) "full-duplex" else "mic gated while EMO talks"}")
            receive(connection)
            scope.launch(Dispatchers.IO) { playbackLoop() }
            scheduleFollowUpEnd()
        }

        // ── Mic → server ─────────────────────────────────────────────────────────────────────

        private fun onMicFrame(pcm: ByteArray, length: Int, rms: Float) {
            val now = System.currentTimeMillis()
            val audible = player?.isAudible() == true || now < audibleUntil || queuedChunks.get() > 0
            record?.onMicFrame(rms, length, audible)
            val conn = connection
            if (!echoSafe && audible) {
                if (!gated) { gated = true; conn.sendAudioStreamEnd() }
                return
            }
            gated = false
            // A stalled network shouldn't build seconds of stale audio: the driver has moved on.
            if (conn.queuedBytes > MAX_QUEUED_BYTES) return
            conn.sendAudio(Base64.encodeToString(pcm, 0, length, Base64.NO_WRAP))
        }

        // ── Server → app ─────────────────────────────────────────────────────────────────────

        private fun receive(conn: GeminiLiveConnection) {
            scope.launch {
                for (message in conn.messages) {
                    if (conn !== connection) break
                    try {
                        handle(message)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "failed handling $message", e)
                    }
                }
            }
        }

        private suspend fun handle(message: LiveServerMessage) {
            when (message) {
                is LiveServerMessage.Content -> onContent(message)
                is LiveServerMessage.ToolCall -> {
                    awaitingToolReply = true
                    message.calls.forEach(::startTool)
                }
                is LiveServerMessage.ToolCallCancellation -> message.ids.forEach { id ->
                    toolJobs.remove(id)?.let {
                        Log.d(TAG, "tool call $id cancelled by server")
                        it.cancel()
                        record?.onTool(ToolOutcome.CANCELLED)
                    }
                }
                is LiveServerMessage.GoAway -> {
                    Log.i(TAG, "goAway (timeLeft=${message.timeLeft}) — reconnecting with resumption")
                    scope.launch { reconnect(planned = true) }
                }
                is LiveServerMessage.ResumptionUpdate ->
                    if (message.resumable && message.handle != null) resumptionHandle = message.handle
                is LiveServerMessage.Usage -> {
                    record?.onUsage(message.usage)
                    // Counts against the plan's daily turns and monthly budget, so a Max driver on
                    // full Live falls back to the hybrid pipeline once today's share is spent.
                    val u = message.usage
                    runCatching {
                        ledger.record(
                            com.amit.emopal.domain.metrics.TurnEngine.LIVE,
                            listOf(com.amit.emopal.domain.metrics.TurnCost(
                                com.amit.emopal.domain.metrics.TurnEngine.LIVE, u.promptTokens, 0, u.responseTokens,
                                u.promptAudioTokens, u.responseAudioTokens, u.inr()
                            ))
                        )
                    }.onFailure { Log.w(TAG, "couldn't record Live usage", it) }
                }
                is LiveServerMessage.Closed -> if (!closing) {
                    Log.w(TAG, "socket closed: ${message.code} ${message.reason}", message.error)
                    scope.launch { reconnect(planned = false) }
                }
                LiveServerMessage.SetupComplete -> Unit
            }
        }

        private fun onContent(content: LiveServerMessage.Content) {
            content.inputTranscript?.takeIf { it.isNotEmpty() }?.let { text ->
                lastActivityAt = System.currentTimeMillis()
                synchronized(heard) { heard.append(text); lastSpokenText = heard.toString().trim() }
                record?.onInputTranscript(text)
            }
            if (content.interrupted) {
                awaitingToolReply = false
                toolReplyWatchdog?.cancel()
                Log.d(TAG, "interrupted by the driver — silencing")
                val silencedAt = silence()
                record?.onInterrupted(silencedAt)
                modelTurnActive = false
                dropUntilTurnEnd = false
                // Tools the model called for the turn that just got cut off are void too.
                toolJobs.values.forEach { it.cancel() }
                toolJobs.clear()
                synchronized(said) { said.setLength(0) }
            }
            if ((content.audioBase64.isNotEmpty() || !content.outputTranscript.isNullOrEmpty()) && !dropUntilTurnEnd) {
                awaitingToolReply = false
                toolReplyWatchdog?.cancel()
            }
            if (content.audioBase64.isNotEmpty() && !dropUntilTurnEnd) {
                if (!modelTurnActive) {
                    modelTurnActive = true
                    emitHeardIfAny()
                }
                lastActivityAt = System.currentTimeMillis()
                val gen = generation.get()
                for (chunk in content.audioBase64) {
                    val bytes = Base64.decode(chunk, Base64.DEFAULT)
                    queuedChunks.incrementAndGet()
                    playback.trySend(gen to bytes)
                }
            }
            content.outputTranscript?.takeIf { it.isNotEmpty() && !dropUntilTurnEnd }?.let { text ->
                val full = synchronized(said) { said.append(text).toString() }
                if (CODE_LEAK.containsMatchIn(full)) Log.w(TAG, "model spoke tool code instead of calling it: ${full.trim()}")
                val clean = spokenOnly(full)
                record?.onOutputTranscript(text.takeUnless { CODE_LEAK.containsMatchIn(full) }.orEmpty())
                if (clean.isNotEmpty()) _events.tryEmit(CompanionEvent.Said(clean))
            }
            if (content.turnComplete) onTurnComplete()
        }

        private fun emitHeardIfAny() {
            if (heardEmitted) return
            val text = synchronized(heard) { heard.toString().trim() }
            if (text.isEmpty()) return
            heardEmitted = true
            Log.d(TAG, "heard: $text")
            _events.tryEmit(CompanionEvent.Heard(text))
        }

        private fun onTurnComplete() {
            if (awaitingToolReply) {
                Log.d(TAG, "turnComplete after a tool call — waiting for the spoken reply")
                toolReplyWatchdog?.cancel()
                toolReplyWatchdog = scope.launch {
                    // Tools first (bounded by CALL_TIMEOUT_MS each), then the model's answer.
                    while (toolJobs.isNotEmpty()) delay(100)
                    delay(TOOL_REPLY_WAIT_MS)
                    if (awaitingToolReply) {
                        // The model chose not to speak after the tool (allowed with proactive
                        // audio). Close the exchange so music hand-off and timing still happen.
                        Log.d(TAG, "no spoken reply ${TOOL_REPLY_WAIT_MS}ms after tools — closing the turn")
                        awaitingToolReply = false
                        onTurnComplete()
                    }
                }
                return
            }
            emitHeardIfAny()
            val reply = synchronized(said) { said.toString().trim().also { said.setLength(0) } }
            if (reply.isNotEmpty()) Log.d(TAG, "said: $reply")
            synchronized(heard) { heard.setLength(0) }
            heardEmitted = false
            modelTurnActive = false
            dropUntilTurnEnd = false
            record?.onTurnComplete()
            _events.tryEmit(CompanionEvent.Idle)
            flushPendingContext()
            val mediaStarted = startedMedia
            startedMedia = false
            scope.launch {
                awaitPlaybackDrained()
                lastActivityAt = System.currentTimeMillis()
                if (mediaStarted) {
                    // Same reason as the text engine: an open mic over a song EMO just started
                    // would hear the lyrics. Back to the wake word.
                    Log.d(TAG, "media started or muted — back to wake word")
                    _events.tryEmit(CompanionEvent.Dismissed)
                } else {
                    scheduleFollowUpEnd()
                }
            }
        }

        // ── Playback ─────────────────────────────────────────────────────────────────────────

        private suspend fun playbackLoop() {
            for ((gen, bytes) in playback) {
                queuedChunks.decrementAndGet()
                if (gen != generation.get()) continue
                val p = player?.takeIf { playerGeneration == gen } ?: run {
                    player?.release()
                    StreamingPcmPlayer(LiveServerMessage.OUTPUT_SAMPLE_RATE, AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .also { player = it; playerGeneration = gen }
                }
                val frames = bytes.size / 2
                record?.onModelAudio(frames)
                val now = System.currentTimeMillis()
                if (now - lastSpeakingEventAt > SPEAKING_EVENT_INTERVAL_MS) {
                    lastSpeakingEventAt = now
                    _events.tryEmit(CompanionEvent.Speaking(amplitude = (LiveMicrophone.rms(bytes, bytes.size) / 8_000f).coerceIn(0.1f, 1f)))
                }
                runCatching { p.write(bytes, bytes.size) }
                    .onFailure { Log.w(TAG, "playback write failed", it) }
                audibleUntil = System.currentTimeMillis() + ECHO_TAIL_MS
            }
        }

        /** Stops EMO's voice now and drops anything still queued. Returns when it went quiet. */
        private fun silence(): Long {
            generation.incrementAndGet()
            player?.stopNow()
            audibleUntil = 0L
            return System.currentTimeMillis()
        }

        private suspend fun awaitPlaybackDrained() {
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline &&
                (queuedChunks.get() > 0 || player?.isAudible() == true)
            ) delay(50)
        }

        // ── Tools ────────────────────────────────────────────────────────────────────────────

        private fun startTool(call: FunctionCallPart) {
            val id = call.id ?: "${call.name}-${System.nanoTime()}"
            if (isStuckLoop(call)) {
                Log.w(TAG, "repeating tool call ${call.name}(${call.args}) — ending the session")
                _events.tryEmit(CompanionEvent.Failed(IllegalStateException("Stuck repeating ${call.name}")))
                return
            }
            // Lazy, so it's in toolJobs before it can finish (or be cancelled by the server).
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val response = executeTool(call)
                if (toolJobs.remove(id) != null) connection.sendToolResponses(listOf(response))
            }
            toolJobs[id] = job
            job.start()
        }

        private suspend fun executeTool(call: FunctionCallPart): FunctionResponsePart {
            Log.d(TAG, "tool: ${call.name} ${call.args}")
            val command = PetTools.parse(call) ?: run {
                record?.onTool(ToolOutcome.FAILED)
                return FunctionResponsePart(call.name, JsonObject(mapOf("error" to JsonPrimitive("Unknown function"))), call.id)
            }
            if (command is PetCommand.PlayMusic || command is PetCommand.PlayVideo || command is PetCommand.PlayMyUsual) {
                startedMedia = true
            }
            // "Be quiet for a while": with Live's always-open mic EMO kept answering whoever was
            // talking in the cabin (on-device 2026-12-05, a child's homework). Say the reply,
            // then hand back to the wake word, same as after starting music.
            if (command is PetCommand.Mute) startedMedia = true
            val result = CompletableDeferred<String>()
            _events.emit(CompanionEvent.Requested(command) { reply -> result.complete(reply) })
            val reply = withTimeoutOrNull(CALL_TIMEOUT_MS) { result.await() } ?: run {
                record?.onTool(ToolOutcome.FAILED)
                return FunctionResponsePart(call.name, JsonObject(mapOf("error" to JsonPrimitive("Timed out"))), call.id)
            }
            Log.d(TAG, "tool result: ${call.name} -> $reply")
            record?.onTool(ToolOutcome.OK)
            return FunctionResponsePart(
                call.name,
                JsonObject(mapOf("result" to JsonPrimitive(reply), "replyIn" to JsonPrimitive(replyLanguageNote()))),
                call.id
            )
        }

        /** Tool results are English app text; this keeps the spoken answer in the driver's language. */
        private fun replyLanguageNote(): String {
            val said = lastSpokenText
            return if (said.isBlank()) "The language they last spoke in, whatever language this result is in."
            else "The language of what they just said (\"${said.take(120)}\") — Hindi, English or Hinglish. " +
                "This result is English app data; translate it, never let it pick the language."
        }

        /** Backstop from the old engine: the same call 3× in 15 s means the turn is stuck. */
        private fun isStuckLoop(call: FunctionCallPart): Boolean = synchronized(recentCalls) {
            val now = System.currentTimeMillis()
            val signature = "${call.name}(${call.args})"
            while (recentCalls.isNotEmpty() && now - recentCalls.first().second > LOOP_WINDOW_MS) recentCalls.removeFirst()
            recentCalls.addLast(signature to now)
            recentCalls.count { it.first == signature } >= LOOP_THRESHOLD
        }

        // ── App → model text ─────────────────────────────────────────────────────────────────

        /**
         * App hints ("[you've entered Jaipur]") and the opener. While EMO is mid-answer or a tool
         * is running, a hint is folded into context instead, like the text engine does: a client
         * turn now would cut EMO off mid-sentence.
         */
        override suspend fun sendText(text: String) {
            if (modelTurnActive || awaitingToolReply || toolJobs.isNotEmpty()) {
                Log.d(TAG, "turn in progress, folding into context: $text")
                synchronized(contextLock) { if (pendingContext.isNotEmpty()) pendingContext.append('\n'); pendingContext.append(text) }
                return
            }
            lastActivityAt = System.currentTimeMillis()
            if (!text.trimStart().startsWith("[")) {
                synchronized(heard) { heard.append(text); lastSpokenText = text }
                record?.onInputTranscript(text)
            }
            connection.sendText(text, turnComplete = true)
        }

        /**
         * A safety warning can't queue behind EMO's current sentence (on-device 2026-12-06:
         * "pull over" came 6–7 s late, folded into context until the turn ended). Silence what's
         * playing and send it now; new client content makes the server drop its current reply.
         */
        override suspend fun sendUrgent(text: String) {
            if (modelTurnActive || player?.isAudible() == true) {
                Log.d(TAG, "urgent: cutting EMO off for $text")
                silence()
            }
            lastActivityAt = System.currentTimeMillis()
            connection.sendText(text, turnComplete = true)
        }

        /** Background facts the model should know without answering them: added to context
         *  without completing a turn, so they ride along with whatever the driver says next. */
        override suspend fun updateContext(summary: String) {
            synchronized(contextLock) { pendingContext.setLength(0); pendingContext.append("[background, don't reply to this] $summary") }
            if (!modelTurnActive && !awaitingToolReply && toolJobs.isEmpty()) flushPendingContext()
        }

        private fun flushPendingContext() {
            val text = synchronized(contextLock) { pendingContext.toString().also { pendingContext.setLength(0) } }
            if (text.isNotBlank()) connection.sendText(text, turnComplete = false)
        }

        /**
         * The on-screen "stop" (closing a card). Live has no client "cancel" message, but client
         * content interrupts the model's current generation; a non-completing note does that
         * without asking for a new answer. Local playback stops immediately either way.
         */
        override suspend fun interrupt() {
            if (!modelTurnActive && player?.isAudible() != true) return
            Log.d(TAG, "interrupted from the app — silencing and listening")
            dropUntilTurnEnd = true
            awaitingToolReply = false
            toolReplyWatchdog?.cancel()
            val silencedAt = silence()
            record?.onInterrupted(silencedAt)
            toolJobs.values.forEach { it.cancel() }
            toolJobs.clear()
            startedMedia = false
            connection.sendText("[they cut you off — stop and listen]", turnComplete = false)
            _events.tryEmit(CompanionEvent.Idle)
        }

        // ── Lifecycle ────────────────────────────────────────────────────────────────────────

        /**
         * Swaps in a new connection, resuming the server-side session when a handle is known
         * (planned `goAway` or a dropped socket), so the drive's conversation carries on.
         * Fails the session only after [RECONNECT_ATTEMPTS] tries.
         */
        private suspend fun reconnect(planned: Boolean) {
            if (closing) return
            if (reconnectLock.isLocked) return
            reconnectLock.withLock {
                val old = connection
                for (attempt in 1..RECONNECT_ATTEMPTS) {
                    if (closing) return
                    try {
                        val handle = resumptionHandle
                        val fresh = gemini.openLive(
                            setupFor = { a, wire -> setup(wire, instruction, handle, a.extras) },
                            resumeModel = old.model,
                            caller = "gemini-live-reconnect"
                        )
                        if (closing) { fresh.close(); return }
                        silence()
                        toolJobs.values.forEach { it.cancel() }
                        toolJobs.clear()
                        modelTurnActive = false
                        connection = fresh
                        receive(fresh)
                        old.close("replaced")
                        record?.onReconnect()
                        Log.i(TAG, "reconnected (${if (planned) "goAway" else "drop"}, resumed=${handle != null}) on attempt $attempt")
                        return
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "reconnect attempt $attempt failed", e)
                        delay(500L * attempt)
                    }
                }
                _events.tryEmit(CompanionEvent.Failed(IllegalStateException("Live connection lost")))
            }
        }

        /** With music playing, an open mic hears lyrics: close once nobody's talked to EMO for a while. */
        private fun scheduleFollowUpEnd() {
            followUpJob?.cancel()
            followUpJob = scope.launch {
                delay(FOLLOW_UP_MS)
                if (!modelTurnActive && !awaitingToolReply && toolJobs.isEmpty() &&
                    System.currentTimeMillis() - lastActivityAt >= FOLLOW_UP_MS &&
                    deviceAudio.isMusicPlaying()
                ) {
                    Log.d(TAG, "music playing and follow-up window over — back to wake word")
                    _events.tryEmit(CompanionEvent.Dismissed)
                }
            }
        }

        override suspend fun close() {
            if (closing) return
            closing = true
            mic.stop()
            toolJobs.values.forEach { it.cancel() }
            toolJobs.clear()
            silence()
            playback.close()
            player?.release()
            player = null
            runCatching { connection.sendAudioStreamEnd() }
            connection.close()
            scope.cancel()
            audioRoute.exit()
            audioFocus.abandon()
            record?.finish()
        }
    }

    internal companion object {
        const val TAG = "GeminiLiveEngine"
        const val FOLLOW_UP_MS = 10_000L
        const val CALL_TIMEOUT_MS = 15_000L
        const val LOOP_THRESHOLD = 3
        const val LOOP_WINDOW_MS = 15_000L
        const val RECONNECT_ATTEMPTS = 3
        /** ~2 s of 16 kHz audio as base64 JSON: past this the network is stalled, drop frames. */
        const val MAX_QUEUED_BYTES = 96_000L
        const val ECHO_TAIL_MS = 250L
        const val SPEAKING_EVENT_INTERVAL_MS = 200L
        /** After every tool has answered, how long to wait for EMO to speak before closing the turn. */
        const val TOOL_REPLY_WAIT_MS = 8_000L

        /**
         * Native-audio models sometimes "write" a tool call as text instead of making it
         * (on-device 2026-12-05: `<tools><tool_code>print(playMusic(query='Kishore Kumar'))`).
         * Never shown on screen.
         */
        val CODE_LEAK = Regex("""<\s*/?\s*tool|tool_code|print\(\s*[a-zA-Z]+\(""")

        fun spokenOnly(text: String): String {
            val cut = CODE_LEAK.find(text)?.range?.first ?: return text.trim()
            return text.substring(0, cut).trim()
        }

        /** Voice-only rules on top of the shared persona prompt. */
        const val LIVE_VOICE_NOTES = """

VOICE (you are speaking out loud, live, in a moving car):
- Keep answers short and spoken: one or two sentences unless they ask for more. No lists, no markdown.
- You may be cut off mid-sentence. If that happens, drop what you were saying and answer what they say next.
- Road, AC and music noise is normal. If you only heard noise or half a word, say nothing rather than guessing.
- You hear the driver through noise cancelling: road noise and music are filtered out before they
  reach you. So you can't tell how noisy the cabin is or recognise a song by ear. If asked, say so
  honestly; never claim the cabin is quiet. (What's playing on the phone, you're told separately.)
- When a function does what they asked (a face, music, a route), say your line once. Don't deny
  you can do it, and don't repeat the same sentence after the result comes back.
- Lines in [square brackets] are notes from the app, never speech. Never read them aloud. If a note says
  not to reply, stay silent; otherwise act on it naturally in your own words.
- Speak the way the driver speaks: Hindi, English or Hinglish, switching when they switch.
- To do something (music, navigation, anything), make the actual function call. Never say, spell out
  or write code, function names, arguments, or tags like <tool_code> — the driver hears every word.
  If you offer an alternative ("I'll play the songs instead"), call that function in the same turn."""
    }
}
