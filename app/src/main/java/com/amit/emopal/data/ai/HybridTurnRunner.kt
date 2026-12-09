package com.amit.emopal.data.ai

import android.util.Log
import com.amit.emopal.data.media.FillerCopy
import com.amit.emopal.domain.billing.LiveBudget
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine
import com.amit.emopal.domain.metrics.TurnPricing
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.ports.SpeechOutput
import com.amit.emopal.domain.ports.TurnLedger
import com.amit.emopal.domain.service.FillerCategory
import com.amit.emopal.domain.service.OnDeviceIntents
import com.amit.emopal.domain.service.TurnKind
import com.amit.emopal.domain.service.TurnPlanner
import com.amit.emopal.domain.service.TurnRoute
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Pre-recorded clips in EMO's voice (raw 24 kHz PCM); null when not recorded yet. */
interface TurnClips {
    fun filler(category: FillerCategory, language: DriverLanguage): ByteArray?
    fun capReached(language: DriverLanguage): ByteArray?
}

/** One session's totals, for its telemetry row. */
class HybridStats {
    var liteTurns = 0; private set
    var liveTurns = 0; private set
    var readerTurns = 0; private set
    var shortcutTurns = 0; private set
    var cappedTurns = 0; private set
    var toolCalls = 0; private set
    var interruptions = 0; private set
    var promptTokens = 0L; private set
    var cachedTokens = 0L; private set
    var outputTokens = 0L; private set
    var audioInTokens = 0L; private set
    var audioOutTokens = 0L; private set
    var costInr = 0.0; private set

    @Synchronized fun lite() { liteTurns++ }
    @Synchronized fun live() { liveTurns++ }
    @Synchronized fun read() { readerTurns++ }
    @Synchronized fun shortcut() { shortcutTurns++ }
    @Synchronized fun capped() { cappedTurns++ }
    @Synchronized fun tool() { toolCalls++ }
    @Synchronized fun interrupted() { interruptions++ }

    @Synchronized fun add(costs: List<TurnCost>) = costs.forEach {
        promptTokens += it.promptTokens
        cachedTokens += it.cachedTokens
        outputTokens += it.outputTokens
        audioInTokens += it.audioInTokens
        audioOutTokens += it.audioOutTokens
        costInr += it.inr
    }
}

/**
 * One Live session, opened on first use (or early by [warmUp]) and reopened after it fails.
 * Never throws from [warmUp]; [get] throws whatever opening threw.
 */
internal class VoiceSlot(private val name: String, private val open: suspend () -> SpokenTurns) {
    private val mutex = Mutex()
    @Volatile private var session: SpokenTurns? = null
    @Volatile private var closed = false

    /** The open session, if any, without opening one. */
    val current: SpokenTurns? get() = session

    suspend fun get(): SpokenTurns = session ?: mutex.withLock {
        session ?: open().also {
            if (closed) {
                it.close()
                throw CancellationException("$name opened after the session closed")
            }
            session = it
        }
    }

    suspend fun warmUp() {
        try {
            get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$name didn't open; will retry when needed", e)
        }
    }

    /** [failed] is unusable: close it, and open a fresh one on the next [get]. */
    fun drop(failed: SpokenTurns) {
        if (session === failed) session = null
        failed.close()
    }

    fun close() {
        closed = true
        session?.close()
        session = null
    }

    private companion object {
        const val TAG = "VoiceSlot"
    }
}

/**
 * One driver turn, routed by [TurnPlanner] and run end to end, always in EMO's one voice:
 *
 * - **Shortcut**: the app runs the command; a fixed line ([ShortcutReplies]) is read by the reader
 *   (or the phone's voice when capped, so a capped driver costs nothing).
 * - **Capped**: the recorded cap clip, no model.
 * - **Lite**: the filler clip starts at once while flash-lite answers (tools included); the reader
 *   then reads the reply. The persona is told about the exchange ([SpokenTurns.appendContext]).
 * - **Live**: the persona answers in audio, calling tools itself; flash-lite's history gets the
 *   exchange. If the persona's socket dies, the same text is answered by the Lite path in the
 *   same turn (never silence) and the persona reopens on the next Live turn.
 *
 * A reader failure falls back to the phone's voice. App notes (`[...]` lines from the app, e.g. a
 * sleepiness warning) skip shortcuts and the cap and are recorded as shortcut turns, so they never
 * use up the driver's daily turns (safety must work on every plan).
 *
 * Barge-in ([stopAll]): whatever was cut off is not added to the other model's history. The
 * persona's own transcript may include words that were never heard, and the lite chat rolls back.
 */
class HybridTurnRunner(
    private val chat: GeminiChat,
    openPersona: suspend () -> SpokenTurns,
    openReader: suspend () -> SpokenTurns,
    private val clips: TurnClips,
    private val clipSink: VoiceSink,
    private val speech: SpeechOutput,
    private val ledger: TurnLedger,
    private val planner: TurnPlanner,
    private val limits: () -> PlanLimits,
    private val today: () -> LocalDate,
    private val knownPlaces: List<String>,
    /** The driver's last language, for clips when this turn's text doesn't say (app notes). */
    private val heardLanguage: () -> DriverLanguage,
    /** The speech recognizer's own language detection for the last utterance, if any. */
    private val recognizerLanguage: () -> String?,
    /** Hands a command to the app and returns its result, or null if it didn't answer in time. */
    private val requestCommand: suspend (PetCommand) -> String?,
    /** What EMO said this turn, for the screen. */
    private val onSaid: (String) -> Unit,
    private val audioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    val stats = HybridStats()

    /** Set when this turn started music, a video or a mute: the session hands back to the wake word. */
    @Volatile var startedMedia = false
        private set

    /** Barge-in landed on this turn. */
    @Volatile private var cut = false
    private var webAnswer = false

    /** Context from the app, folded into the next model turn's text rather than sent as its own. */
    private val ambientLock = Any()
    private var ambient = ""

    /** Last few exchanges, to brief a persona that had to be reopened. */
    private val recent = ArrayDeque<Pair<String, String>>()

    private var lastSpokenText = ""
    private var lastDetectedLanguage: String? = null

    private val persona = VoiceSlot("persona") {
        openPersona().also { fresh ->
            for ((user, model) in synchronized(recent) { recent.toList() }) fresh.appendContext(user, model)
        }
    }
    private val reader = VoiceSlot("reader", openReader)

    /** Opens the reader, and the persona too if the plan has Live turns. Failures wait for first use. */
    suspend fun warmUp(persona: Boolean) = coroutineScope {
        launch { reader.warmUp() }
        if (persona) launch { this@HybridTurnRunner.persona.warmUp() }
    }

    fun setContext(summary: String) = synchronized(ambientLock) { ambient = summary }

    fun addContext(text: String) = synchronized(ambientLock) {
        ambient = listOf(ambient, text).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun takeAmbient(text: String): String = synchronized(ambientLock) {
        val prefixed = if (ambient.isNotBlank()) "$ambient\n$text" else text
        ambient = ""
        prefixed
    }

    suspend fun run(text: String) {
        cut = false
        startedMedia = false
        webAnswer = false
        val appNote = text.trimStart().startsWith("[")
        if (!appNote) {
            lastSpokenText = text
            lastDetectedLanguage = recognizerLanguage()
        }
        val language = (if (appNote) null else DriverLanguage.detect(text)) ?: heardLanguage()
        val limits = limits()
        val usage = ledger.today()
        val spent = ledger.monthSpentInr()
        val date = today()
        if (appNote) {
            val useLive = LiveBudget.allowLive(limits, usage, spent, date.dayOfMonth, date.lengthOfMonth())
            if (useLive) live(text, takeAmbient(text), language, charged = false)
            else lite(text, takeAmbient(text), category = null, language, charged = false)
            return
        }
        when (val route = planner.route(text, limits, usage, spent, date, knownPlaces)) {
            is TurnRoute.Shortcut -> shortcut(text, route.command, capped = !LiveBudget.turnAllowed(limits, usage), language)
            TurnRoute.Capped -> capped(language)
            is TurnRoute.Lite -> lite(text, takeAmbient(text), route.category, language, charged = true)
            TurnRoute.Live -> live(text, takeAmbient(text), language, charged = true)
        }
    }

    /** Barge-in: silence every voice now. The caller cancels the turn. */
    fun stopAll() {
        cut = true
        stats.interrupted()
        persona.current?.stopNow()
        reader.current?.stopNow()
        clipSink.stopNow()
        speech.stop()
    }

    fun close() {
        persona.close()
        reader.close()
        clipSink.release()
    }

    // ── Routes ──

    private suspend fun shortcut(userText: String, command: PetCommand, capped: Boolean, language: DriverLanguage) {
        stats.shortcut()
        val line = ShortcutReplies.line(command, runCommand(command), language)
        onSaid(line)
        val costs = if (capped) emptyList<TurnCost>().also { speech.say(line) } else speakReply(line)
        ledger.record(TurnEngine.SHORTCUT, costs)
        stats.add(costs)
        if (!cut) {
            chat.appendHistory(userText, line)
            shareWithPersona(userText, line)
        }
    }

    private suspend fun capped(language: DriverLanguage) {
        stats.capped()
        val clip = clips.capReached(language)
        if (clip != null) play(clip) else speech.say(FillerCopy.lines.getValue(FillerCopy.CAP to language))
    }

    /** [category] null: no filler (app notes). [charged] false: recorded as a shortcut turn. */
    private suspend fun lite(
        userText: String,
        prompt: String,
        category: FillerCategory?,
        language: DriverLanguage,
        charged: Boolean
    ): Unit = coroutineScope {
        Log.d(TAG, "lite turn: ${userText.take(40)}")
        stats.lite()
        val clip = category?.let { clips.filler(it, language) }
        val filler = clip?.let { launch(audioDispatcher) { play(it) } }
        val costs = mutableListOf<TurnCost>()
        try {
            val reply = askChat(prompt, costs, apologise = !prompt.trimStart().startsWith("["))
            filler?.join()
            if (reply != null) {
                onSaid(reply)
                costs += speakReply(reply)
                if (!cut) shareWithPersona(prompt, reply)
            }
        } finally {
            // Nothing billed means flash-lite never answered (an apology was said): not a turn.
            if (costs.isNotEmpty()) {
                ledger.record(if (charged) TurnEngine.LITE else TurnEngine.SHORTCUT, costs, webAnswer)
                stats.add(costs)
            }
        }
    }

    private suspend fun live(userText: String, prompt: String, language: DriverLanguage, charged: Boolean) {
        val session = try {
            persona.get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "persona couldn't open, answering with flash-lite", e)
            null
        }
        if (session != null) {
            try {
                val reply = session.say(prompt, ::executeTool)
                stats.live()
                stats.add(reply.costs)
                ledger.record(if (charged) TurnEngine.LIVE else TurnEngine.SHORTCUT, reply.costs, webAnswer)
                // Cut off: the transcript runs ahead of what was heard, so nothing goes to history.
                if (!cut && reply.transcript.isNotBlank()) {
                    chat.appendHistory(prompt, reply.transcript)
                    remember(prompt, reply.transcript)
                    onSaid(reply.transcript)
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // LiveNetworkException: socket closed (1006/1011) or went quiet mid-turn.
                Log.w(TAG, "persona dropped mid-turn, answering with flash-lite", e)
                persona.drop(session)
            }
        }
        val category = (OnDeviceIntents.classify(userText) as? TurnKind.Command)?.category ?: FillerCategory.GENERIC
        lite(userText, prompt, if (prompt.trimStart().startsWith("[")) null else category, language, charged)
    }

    // ── Pieces ──

    /** flash-lite's function-calling loop; speaks its own apology on failure. Null: nothing to read out. */
    private suspend fun askChat(prompt: String, costs: MutableList<TurnCost>, apologise: Boolean): String? {
        val checkpoint = chat.checkpoint()
        try {
            var response = chat.send(prompt).also { costs += it.liteCosts() }
            if (response.isEmpty()) {
                // flash models now and then answer with nothing at all, mostly on short or garbled
                // speech; forget the empty exchange and ask once more.
                Log.w(TAG, "empty reply (finishReason=${response.finishReason}), asking again")
                chat.rollbackTo(checkpoint)
                response = chat.send(prompt).also { costs += it.liteCosts() }
            }
            var rounds = 0
            while (response.functionCalls.isNotEmpty() && rounds < MAX_FUNCTION_ROUNDS) {
                rounds++
                val parts = response.functionCalls.map { call -> executeTool(call) }
                response = chat.send(content("user") { for (part in parts) part(part) }).also { costs += it.liteCosts() }
            }
            val reply = response.text?.trim().orEmpty()
            if (reply.isNotEmpty()) return reply
            if (rounds == 0 && apologise) {
                Log.w(TAG, "empty reply again (finishReason=${response.finishReason})")
                speech.say("Sorry, I didn't catch that — say it again?")
            }
        } catch (e: GeminiTimeoutException) {
            Log.w(TAG, "flash-lite timed out", e)
            speech.say("Sorry, that's taking too long — try asking again.")
        } catch (e: GeminiBusyException) {
            Log.w(TAG, "flash-lite busy", e)
            speech.say("I'm a bit swamped right now — try asking again in a moment.")
        } catch (e: CancellationException) {
            // Interrupted: as if this turn never happened (see GeminiChat.rollbackTo).
            chat.rollbackTo(checkpoint)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "flash-lite failed", e)
            speech.say("Sorry, I didn't catch that — try asking again.")
        }
        return null
    }

    /** The reader reads [text] in EMO's voice; the phone's voice if the reader fails or stays silent. */
    private suspend fun speakReply(text: String): List<TurnCost> {
        if (cut) return emptyList()
        val voice = try {
            reader.get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "reader couldn't open", e)
            null
        }
        var costs = emptyList<TurnCost>()
        if (voice != null) {
            try {
                val reply = voice.say(text, ::noTools)
                costs = reply.costs
                if (reply.firstAudioMs != null || cut) {
                    stats.read()
                    return costs
                }
                Log.w(TAG, "reader said nothing, using the phone's voice")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "reader failed, using the phone's voice", e)
                reader.drop(voice)
            }
        }
        speech.say(text)
        return costs
    }

    private suspend fun play(pcm: ByteArray) {
        withContext(audioDispatcher) { clipSink.write(pcm) }
        clipSink.drain()
    }

    private suspend fun shareWithPersona(user: String, model: String) {
        remember(user, model)
        persona.current?.appendContext(user, model)
    }

    private fun remember(user: String, model: String) = synchronized(recent) {
        recent.addLast(user to model)
        while (recent.size > RECENT_EXCHANGES) recent.removeFirst()
    }

    private suspend fun runCommand(command: PetCommand): String? {
        if (command is PetCommand.PlayMusic || command is PetCommand.PlayVideo ||
            command is PetCommand.PlayMyUsual || command is PetCommand.Mute
        ) startedMedia = true
        if (command is PetCommand.WebSearch) webAnswer = true
        return requestCommand(command)
    }

    /** Shared by flash-lite and the persona: a tool call out to the app, its result back. */
    private suspend fun executeTool(call: FunctionCallPart): FunctionResponsePart {
        Log.d(TAG, "tool: ${call.name} ${call.args}")
        stats.tool()
        val command = PetTools.parse(call) ?: return call.error("Unknown function")
        val reply = runCommand(command) ?: return call.error("Timed out")
        Log.d(TAG, "tool result: ${call.name} -> $reply")
        return FunctionResponsePart(
            call.name,
            JsonObject(mapOf("result" to JsonPrimitive(reply), "replyIn" to JsonPrimitive(replyLanguageNote()))),
            call.id
        )
    }

    private suspend fun noTools(call: FunctionCallPart): FunctionResponsePart = call.error("No tools here")

    private fun FunctionCallPart.error(message: String) =
        FunctionResponsePart(name, JsonObject(mapOf("error" to JsonPrimitive(message))), id)

    /**
     * Rides along on every tool result. Tool results are English app text, and a reply composed
     * right after one tended to follow it into English even when the person had just spoken
     * Hindi (on-device 2026-10-09). The persona prompt carries the general rule; this restates it
     * at exactly the point it was being lost.
     */
    private fun replyLanguageNote(): String = when {
        lastDetectedLanguage?.startsWith("en") == true ->
            "English — the recognizer heard them speak English. Reply in English, even if " +
                "earlier turns were Hindi."
        lastDetectedLanguage?.startsWith("hi") == true && DEVANAGARI.containsMatchIn(lastSpokenText) ->
            "Hindi, in Devanagari script — the recognizer heard them speak Hindi. This result " +
                "is English app data; translate it, don't switch languages."
        // Not "Devanagari means Hindi": the recognizer runs in Hindi, so spoken English arrives
        // transliterated ("कैन यू टेल मी…", on-device 2026-10-09); the words decide.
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

    private fun GenerateContentResponse.isEmpty(): Boolean = functionCalls.isEmpty() && text.isNullOrBlank()

    /** Priced as flash-lite; with thinking off, candidates are all billed output. */
    private fun GenerateContentResponse.liteCosts(): List<TurnCost> {
        val usage = usageMetadata ?: return emptyList()
        val prompt = usage.promptTokenCount ?: 0
        val cached = usage.cachedContentTokenCount ?: 0
        val output = usage.candidatesTokenCount ?: 0
        return listOf(TurnCost(TurnEngine.LITE, prompt, cached, output, 0, 0, TurnPricing.liteInr(prompt, cached, output)))
    }

    private companion object {
        const val TAG = "HybridTurn"
        const val MAX_FUNCTION_ROUNDS = 4
        const val RECENT_EXCHANGES = 6
        val DEVANAGARI = Regex("[\\u0900-\\u097F]")
    }
}
