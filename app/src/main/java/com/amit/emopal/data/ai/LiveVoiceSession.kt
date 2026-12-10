package com.amit.emopal.data.ai

import android.media.AudioAttributes
import android.util.Base64
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.media.StreamingPcmPlayer
import com.amit.emopal.data.usage.inr
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One spoken turn: what EMO said (cleaned), what it cost, and how fast the first audio came. */
data class LiveReply(
    val transcript: String,
    /** One entry per Live `usageMetadata` report (see [LiveVoiceSession.say]). */
    val costs: List<TurnCost>,
    /** From sending the text to the first audio chunk arriving; null if nothing was spoken. */
    val firstAudioMs: Long?
)

object LiveVoices {
    const val READER_INSTRUCTION = "You are a voice. Read the user's message aloud exactly, word for word, warmly and naturally. Never add, drop or answer anything."
    const val READER_TRIGGER = 4_000
    const val READER_TARGET = 1_000
}

/** What the hybrid engine uses of a Live voice session; [LiveVoiceSession] in the app. */
interface SpokenTurns {
    suspend fun say(text: String, onToolCall: suspend (FunctionCallPart) -> FunctionResponsePart): LiveReply
    suspend fun appendContext(user: String, model: String)
    fun stopNow()
    fun close()

    /** False once the server has closed the session or said it is going away: use a fresh one. */
    val healthy: Boolean get() = true

    /** [listener] runs once, between turns, when this session stops being [healthy]. */
    fun onExpired(listener: () -> Unit) = Unit
}

/** Where a session's 24 kHz 16-bit mono PCM goes: the speaker, or a recorder (filler clips). */
interface VoiceSink {
    /** Blocking: called from the session's audio thread, may pace the stream. */
    fun write(pcm: ByteArray)

    /** Suspends until everything written has been heard. Cancellable. */
    suspend fun drain()

    /** Silence now (barge-in). Later [write]s start fresh. Safe from any thread. */
    fun stopNow()

    fun release()
}

/** [VoiceSink] over [StreamingPcmPlayer]. A player is spent after `stopNow()`, so the next write opens a new one. */
class SpeakerVoiceSink(
    /** The player's own default (ducks music, like turn-by-turn). The mic-driven Live engine uses
     *  voice-communication usage only together with its communication audio route. */
    private val usage: Int = AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
) : VoiceSink {
    private val lock = Any()
    private var player: StreamingPcmPlayer? = null
    /** Stopped by [stopNow]; released on the audio thread once its blocked write has returned. */
    private var stale: StreamingPcmPlayer? = null

    override fun write(pcm: ByteArray) {
        val p = synchronized(lock) {
            stale?.release()
            stale = null
            player ?: StreamingPcmPlayer(LiveServerMessage.OUTPUT_SAMPLE_RATE, usage).also { player = it }
        }
        p.write(pcm, pcm.size)
    }

    override suspend fun drain() {
        synchronized(lock) { player }?.awaitDrained()
    }

    override fun stopNow() = synchronized(lock) {
        player?.let { it.stopNow(); stale = it }
        player = null
    }

    override fun release() = synchronized(lock) {
        player?.release()
        stale?.release()
        player = null
        stale = null
    }
}

/**
 * Gemini Live driven by text, answering in audio. The phone's recogniser hears the driver; this
 * only speaks. Two uses, same class:
 *
 * - **persona** ([openPersona]): EMO's full prompt and tools, for conversation turns.
 * - **reader** ([openReader]): no tools, [LiveVoices.READER_INSTRUCTION]; reads another model's
 *   reply aloud word for word in the same voice (first audio 0.33–0.47 s, replay 2026-12-09).
 *
 * One turn at a time: [say] holds a mutex. [stopNow] is barge-in. Costs: one [TurnCost] per Live
 * `usageMetadata` report, labelled [engine]; a turn with a tool call has two generations and so
 * usually two entries, and the turn's cost is their sum. A report that arrives after [say] has
 * returned is counted in the next turn's costs rather than lost, and so is what a cancelled [say]
 * had cost. A failed one throws [LiveNetworkException] carrying its costs so far.
 *
 * A GoAway or a close from the server makes the session not [healthy]; [onExpired] hears of it
 * between turns, so a fresh session can be opened before the next one is needed.
 */
class LiveVoiceSession(
    private val transport: LiveTransport,
    private val sink: VoiceSink,
    /** What this session's turns are billed as: [TurnEngine.LIVE] for the persona, [TurnEngine.READER] for the reader. */
    private val engine: TurnEngine,
    audioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val decodeAudio: (String) -> ByteArray = { Base64.decode(it, Base64.DEFAULT) },
    /** Monotonic milliseconds. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) : SpokenTurns {
    private sealed interface Event {
        class Server(val message: LiveServerMessage) : Event
        class ToolDone(val key: String, val response: FunctionResponsePart) : Event
        data object Stop : Event
    }

    private val scope = CoroutineScope(SupervisorJob() + audioDispatcher)
    private val inbox = Channel<Event>(Channel.UNLIMITED)
    private val playback = Channel<Pair<Int, ByteArray>>(Channel.UNLIMITED)
    private val queuedChunks = AtomicInteger(0)
    /** Bumped by [stopNow]: queued audio of an older generation is dropped, never played. */
    private val generation = AtomicInteger(0)
    private val mutex = Mutex()
    private val closed = AtomicBoolean(false)
    @Volatile private var dead = false
    private var toolSeq = 0
    /**
     * The last turn ended on our side (stop grace expired, or gave up waiting for a tool's spoken
     * answer) without the server ending it: its tail may still arrive. The next turn drops
     * Content and tool calls up to and including the first turnComplete/interrupted (the new
     * text interrupts the old generation), keeping only usage.
     */
    private var previousTurnOpen = false
    /** Usage of a turn cancelled mid-way, billed with the next turn. Guarded by [mutex]. */
    private val cancelledCosts = mutableListOf<TurnCost>()
    /** The server closed the socket or sent GoAway: finish the turn in hand, then use a fresh session. */
    @Volatile private var expiring = false
    private val expiredNotified = AtomicBoolean(false)
    @Volatile private var expiredListener: (() -> Unit)? = null

    override val healthy: Boolean get() = !dead && !expiring && !closed.get()

    override fun onExpired(listener: () -> Unit) {
        expiredListener = listener
        if (expiring) notifyExpired()
    }

    init {
        scope.launch {
            for (message in transport.messages) {
                inbox.trySend(Event.Server(message))
                if (message is LiveServerMessage.GoAway || message is LiveServerMessage.Closed) markExpiring()
            }
            markExpiring()
        }
        scope.launch {
            for ((gen, pcm) in playback) {
                if (gen == generation.get()) {
                    runCatching { sink.write(pcm) }.onFailure { Log.w(TAG, "playback write failed", it) }
                }
                queuedChunks.decrementAndGet()
            }
        }
    }

    /**
     * Sends [text] as one complete user turn and plays the spoken answer. Returns once the
     * server ends the turn and the audio has been heard, or soon after [stopNow].
     *
     * Tool calls go to [onToolCall] (which should bound its own time) and their results back to
     * the server, unless the server cancelled them first. If a tool was answered and nothing has
     * been spoken since, a `turnComplete` (the first generation's) doesn't end the turn: it waits
     * for the spoken answer, up to [TOOL_REPLY_WAIT_MS] of quiet.
     *
     * @throws LiveNetworkException if the socket closes before the turn ends, or the server goes
     *   quiet for [IDLE_TIMEOUT_MS] while no tool is running. The session is unusable after that.
     *   Tools are bounded by [TOOL_TIMEOUT_MS] each (answered with an error past that).
     */
    override suspend fun say(
        text: String,
        onToolCall: suspend (FunctionCallPart) -> FunctionResponsePart
    ): LiveReply = mutex.withLock {
        val costs = mutableListOf<TurnCost>()
        costs += cancelledCosts
        cancelledCosts.clear()
        try {
            takeLeftovers(costs, throwIfClosed = true)
            converse(text, onToolCall, costs)
        } catch (e: CancellationException) {
            // Cut off by the caller (barge-in, an urgent warning) with no stop grace: what it cost
            // so far is billed with the next turn.
            silence()
            cancelledCosts += costs
            throw e
        } catch (e: LiveNetworkException) {
            throw LiveNetworkException(e.message.orEmpty(), e.cause, costs.toList())
        } finally {
            if (expiring) notifyExpired()
        }
    }

    /** One turn of [say], under its lock. Adds every usage report to [costs]. */
    private suspend fun converse(
        text: String,
        onToolCall: suspend (FunctionCallPart) -> FunctionResponsePart,
        costs: MutableList<TurnCost>
    ): LiveReply {
        val gen = generation.get()
        val said = StringBuilder()
        var firstAudioMs: Long? = null
        var stopped = false
        var stopDeadline = 0L
        val started = clock()
        if (!transport.sendText(text, turnComplete = true)) {
            dead = true
            throw LiveNetworkException("Live session is closed")
        }
        var discardingOldTurn = previousTurnOpen
        previousTurnOpen = false
        /**
         * A turnComplete or interrupted of this turn has arrived. Until then, a turn we leave (stop
         * grace over, or cancelled) still owes us its end frame, and its tail must be dropped by
         * the next turn. After one, nothing more is owed for certain (a tool's second generation
         * may never come), and waiting on it would swallow the next reply.
         */
        var sawEnd = false
        try {
            coroutineScope {
                val toolJobs = HashMap<String, Job>()
                var responseSent = false
                var spokeAfterResponse = false
                /** A turnComplete came but the turn isn't over: tools still running, or their answer unspoken. */
                var endPending = false
                turn@ while (true) {
                    val waitingForToolReply = endPending && toolJobs.isEmpty()
                    val timeout = when {
                        stopped -> (stopDeadline - clock()).coerceAtLeast(0)
                        waitingForToolReply -> TOOL_REPLY_WAIT_MS
                        // A running tool is bounded by TOOL_TIMEOUT_MS itself; the server is quiet meanwhile.
                        toolJobs.isNotEmpty() -> Long.MAX_VALUE
                        else -> IDLE_TIMEOUT_MS
                    }
                    val received = withTimeoutOrNull(timeout) { inbox.receiveCatching() }
                    if (received == null) {
                        if (stopped) {
                            previousTurnOpen = !sawEnd
                            break@turn
                        }
                        if (waitingForToolReply) {
                            // The first generation's turnComplete is in: no end frame is owed (see sawEnd).
                            Log.d(TAG, "no spoken answer ${TOOL_REPLY_WAIT_MS}ms after the tool — ending the turn")
                            break@turn
                        }
                        dead = true
                        throw LiveNetworkException("no reply from Live for ${IDLE_TIMEOUT_MS}ms")
                    }
                    val event = received.getOrNull() ?: run {
                        dead = true
                        throw LiveNetworkException("Live session closed")
                    }
                    when (event) {
                        Event.Stop -> if (!stopped) {
                            stopped = true
                            stopDeadline = clock() + STOP_GRACE_MS
                        }
                        is Event.ToolDone -> if (toolJobs.remove(event.key) != null) {
                            transport.sendToolResponses(listOf(event.response))
                            responseSent = true
                            spokeAfterResponse = false
                        }
                        is Event.Server -> when (val m = event.message) {
                            is LiveServerMessage.Content -> if (discardingOldTurn) {
                                // The previous turn's tail; its end (or our text interrupting it) closes it.
                                if (m.turnComplete || m.interrupted) discardingOldTurn = false
                            } else {
                                if (!stopped && m.audioBase64.isNotEmpty()) {
                                    if (firstAudioMs == null) firstAudioMs = clock() - started
                                    if (responseSent) spokeAfterResponse = true
                                    for (chunk in m.audioBase64) {
                                        queuedChunks.incrementAndGet()
                                        if (playback.trySend(gen to decodeAudio(chunk)).isFailure) queuedChunks.decrementAndGet()
                                    }
                                }
                                if (!stopped) m.outputTranscript?.let { said.append(it) }
                                if (m.interrupted || m.turnComplete) sawEnd = true
                                if (m.interrupted) {
                                    silence()
                                    break@turn
                                }
                                if (m.turnComplete) {
                                    if (stopped || (toolJobs.isEmpty() && (!responseSent || spokeAfterResponse))) break@turn
                                    endPending = true
                                }
                            }
                            is LiveServerMessage.ToolCall -> if (!stopped && !discardingOldTurn) {
                                for (call in m.calls) {
                                    val key = call.id ?: "${call.name}#${toolSeq++}"
                                    toolJobs[key] = launch {
                                        inbox.trySend(Event.ToolDone(key, runTool(call, onToolCall)))
                                    }
                                }
                            }
                            is LiveServerMessage.ToolCallCancellation -> {
                                m.ids.forEach { id -> toolJobs.remove(id)?.cancel() }
                                // Nothing left to answer and nothing answered: the turn is already over.
                                if (endPending && toolJobs.isEmpty() && !responseSent) break@turn
                            }
                            is LiveServerMessage.Usage -> costs += m.usage.toTurnCost()
                            is LiveServerMessage.Closed -> {
                                dead = true
                                throw LiveNetworkException("Live closed mid-turn: ${m.code} ${m.reason}", m.error)
                            }
                            is LiveServerMessage.GoAway -> Log.w(TAG, "server going away in ${m.timeLeft}")
                            else -> Unit
                        }
                    }
                }
                toolJobs.values.forEach { it.cancel() }
            }
        } catch (e: CancellationException) {
            previousTurnOpen = !sawEnd
            throw e
        }
        if (!stopped) awaitHeard(gen)
        takeLeftovers(costs, throwIfClosed = false)
        return LiveReply(cleanTranscript(said.toString()), costs, firstAudioMs)
    }

    /**
     * Adds a user turn and the model's answer to the session's history without asking for a
     * reply (e.g. a turn the reader spoke, so the persona knows it happened). Call between turns:
     * client content sent while the model is talking interrupts it.
     */
    override suspend fun appendContext(user: String, model: String): Unit = mutex.withLock {
        if (!transport.sendText(user, model, turnComplete = false)) Log.w(TAG, "appendContext: session closed")
    }

    /** Barge-in: silence now, drop queued audio, and let a running [say] return. */
    override fun stopNow() {
        silence()
        inbox.trySend(Event.Stop)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        dead = true
        silence()
        transport.close("session closed")
        inbox.close()
        playback.close()
        scope.cancel()
        sink.release()
    }

    private fun markExpiring() {
        if (expiring) return
        expiring = true
        // Between turns: say so now. Mid-turn: say's finally does, once the turn is over.
        if (!mutex.isLocked) notifyExpired()
    }

    private fun notifyExpired() {
        val listener = expiredListener ?: return
        if (expiredNotified.compareAndSet(false, true)) listener()
    }

    private fun silence() {
        generation.incrementAndGet()
        sink.stopNow()
    }

    /** Until this turn's audio has played out; returns early if [stopNow] cuts it. */
    private suspend fun awaitHeard(gen: Int) = coroutineScope {
        while (queuedChunks.get() > 0 && generation.get() == gen) delay(POLL_MS)
        if (generation.get() != gen) return@coroutineScope
        val drained = launch { sink.drain() }
        while (drained.isActive && generation.get() == gen) delay(POLL_MS)
        drained.cancel()
    }

    /**
     * Whatever is queued from before: late usage reports are kept, a close is fatal before a turn
     * (and just noted after one), the rest (a previous turn's stragglers, a stale stop) is dropped.
     */
    private fun takeLeftovers(costs: MutableList<TurnCost>, throwIfClosed: Boolean) {
        while (true) {
            val result = inbox.tryReceive()
            if (result.isClosed) {
                dead = true
                break
            }
            val event = result.getOrNull() ?: break
            val message = (event as? Event.Server)?.message ?: continue
            when (message) {
                is LiveServerMessage.Usage -> costs += message.usage.toTurnCost()
                is LiveServerMessage.Content -> if (message.turnComplete || message.interrupted) previousTurnOpen = false
                is LiveServerMessage.Closed -> {
                    dead = true
                    Log.w(TAG, "Live closed between turns: ${message.code} ${message.reason}")
                }
                else -> Unit
            }
        }
        if (dead && throwIfClosed) throw LiveNetworkException("Live session is closed")
    }

    private suspend fun runTool(
        call: FunctionCallPart,
        onToolCall: suspend (FunctionCallPart) -> FunctionResponsePart
    ): FunctionResponsePart = try {
        withTimeoutOrNull(TOOL_TIMEOUT_MS) { onToolCall(call) } ?: run {
            Log.w(TAG, "tool ${call.name} timed out")
            FunctionResponsePart(call.name, JsonObject(mapOf("error" to JsonPrimitive("Timed out"))), call.id)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "tool ${call.name} failed", e)
        FunctionResponsePart(call.name, JsonObject(mapOf("error" to JsonPrimitive(e.message ?: "failed"))), call.id)
    }

    private fun LiveUsage.toTurnCost() = TurnCost(
        engine = engine,
        promptTokens = promptTokens,
        cachedTokens = 0,
        outputTokens = responseTokens,
        audioInTokens = promptAudioTokens,
        audioOutTokens = responseAudioTokens,
        inr = inr()
    )

    companion object {
        private const val TAG = "LiveVoiceSession"
        /** After a tool was answered, how long to wait in silence for the spoken answer. */
        const val TOOL_REPLY_WAIT_MS = 6_000L
        /** After [stopNow], how long to wait for the server to end the cut-off turn. */
        const val STOP_GRACE_MS = 1_500L
        /** No message at all for this long mid-turn, with no tool running: the connection is gone. */
        const val IDLE_TIMEOUT_MS = 20_000L
        /** One tool call's bound, as in the mic-driven engine. */
        const val TOOL_TIMEOUT_MS = 15_000L
        private const val POLL_MS = 20L

        private val TAGS = Regex("""\[[^\]\n]*\]|<[^>\n]*>|\{[^\}\n]*\}""") // every ] and } escaped: Android ICU rejects bare ones
        /** Emoji and other pictographs (🧠, ✨), skin-tone modifiers, variation selector 16. */
        private val SYMBOLS = Regex("""[\p{So}\x{1F3FB}-\x{1F3FF}\x{FE0F}]""")
        private val SPACES = Regex("""\s{2,}""")

        /**
         * What EMO actually said, from Live's output transcription: drops the markers it mixes in
         * (`🧠[hi]`, `<not en>`, `<no speech>`, `{pause}`, `✨`) and any tool code the model spoke
         * instead of calling (see [GeminiLiveConversationEngine.CODE_LEAK]).
         */
        fun cleanTranscript(raw: String): String =
            GeminiLiveConversationEngine.spokenOnly(raw)
                .replace(TAGS, "")
                .replace(SYMBOLS, "")
                .replace(SPACES, " ")
                .trim()

        /** EMO in conversation: [instruction] is the full persona prompt, [tools] its functions. */
        suspend fun openPersona(
            gemini: GeminiClient,
            instruction: String,
            tools: List<Tool>,
            sink: VoiceSink = SpeakerVoiceSink()
        ): LiveVoiceSession = open(
            gemini, instruction, tools, LiveSetup.TRIGGER_TOKENS, LiveSetup.TARGET_TOKENS,
            TurnEngine.LIVE, sink, caller = "live-persona"
        )

        /** Reads text aloud word for word, in the persona's voice. */
        suspend fun openReader(
            gemini: GeminiClient,
            sink: VoiceSink = SpeakerVoiceSink()
        ): LiveVoiceSession = open(
            gemini, LiveVoices.READER_INSTRUCTION, emptyList(), LiveVoices.READER_TRIGGER, LiveVoices.READER_TARGET,
            TurnEngine.READER, sink, caller = "live-reader"
        )

        private suspend fun open(
            gemini: GeminiClient,
            instruction: String,
            tools: List<Tool>,
            triggerTokens: Int,
            targetTokens: Int,
            engine: TurnEngine,
            sink: VoiceSink,
            caller: String
        ): LiveVoiceSession {
            val voice = BuildConfig.GEMINI_LIVE_VOICE.ifBlank { "Puck" }
            val connection = gemini.openLive(
                setupFor = { _, wire -> LiveSetup.buildTextVoice(wire, instruction, tools, voice, triggerTokens, targetTokens) },
                caller = caller
            )
            return LiveVoiceSession(connection, sink, engine)
        }
    }
}
