package com.amit.emopal.data.ai

import android.util.Log
import com.amit.emopal.data.media.CareLine
import com.amit.emopal.data.media.FillerCopy
import com.amit.emopal.domain.billing.LiveBudget
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.billing.FeatureGate
import com.amit.emopal.domain.billing.Gate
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
 * A reader failure falls back to the phone's voice; a persona turn with no audio falls back to
 * the Lite path. App notes (`[...]` lines from the app) are EMO's own initiative and are recorded
 * as shortcut turns (their spend counts, the driver's daily turns don't): an ordinary note goes to
 * flash-lite only, with no filler, and is skipped at the cap; an urgent one (a safety warning) is
 * exempt from the cap and may use Live, and is still recorded SHORTCUT even when Live says it
 * (so it adds to the month's spend, never to the day's turns or Live turns). A non-urgent safety
 * note (one with a fixed line) is never skipped: past the cap the reader says its line.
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
    /** How many places are saved, for the plan's saved-places limit. */
    private val savedPlaceCount: suspend () -> Int = { 0 },
    private val audioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Where an expired voice is reopened ahead of the next turn; null: reopened on next use. */
    backgroundScope: CoroutineScope? = null
) {
    val stats = HybridStats()

    /** Set when this turn started music, a video or a mute: the session hands back to the wake word. */
    @Volatile var startedMedia = false
        private set

    /** Barge-in landed on this turn. */
    @Volatile private var cut = false
    @Volatile private var webAnswer = false
    /** This turn is a safety warning from the app (exempt from caps). */
    @Volatile private var urgentTurn = false

    /**
     * Commands the app already ran this turn, with their results. A persona that dies after a
     * tool call hands the same text to flash-lite, which would ask for the same command again.
     */
    private val executed = HashMap<PetCommand, String?>()

    /** Context from the app, folded into the next model turn's text rather than sent as its own. */
    private val ambientLock = Any()
    private var ambient = ""

    /** Last few exchanges, to brief a persona that had to be reopened. */
    private val recent = ArrayDeque<Pair<String, String>>()

    private var lastSpokenText = ""
    private var lastDetectedLanguage: String? = null

    private val persona = VoiceSlot("persona", backgroundScope) {
        openPersona().also { fresh ->
            for ((user, model) in synchronized(recent) { recent.toList() }) fresh.appendContext(user, model)
        }
    }
    private val reader = VoiceSlot("reader", backgroundScope, openReader)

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

    /**
     * One turn. [urgent]: a safety note from the app (`sendUrgent`); it is exempt from the cap
     * and may use Live. Other app notes (`[...]`) never use Live and are skipped at the cap,
     * unless they carry a [safetyLine] (a sleepiness check-in): that one is said past the cap too,
     * and stands in for flash-lite's reply if flash-lite can't give one.
     */
    suspend fun run(text: String, urgent: Boolean = false, safetyLine: String? = null) {
        cut = false
        startedMedia = false
        webAnswer = false
        urgentTurn = urgent
        synchronized(executed) { executed.clear() }
        val appNote = urgent || safetyLine != null || text.trimStart().startsWith("[")
        if (!appNote) {
            lastSpokenText = text
            lastDetectedLanguage = recognizerLanguage()
        }
        val language = (if (appNote) null else DriverLanguage.detect(text)) ?: heardLanguage()
        val limits = limits()
        val usage = ledger.today()
        val spent = ledger.monthSpentInr()
        val date = today()
        // App notes are EMO's own initiative: recorded as shortcut turns (their spend counts
        // toward the budget, but they never use the driver's daily turns), with no filler.
        if (urgent) {
            val useLive = LiveBudget.allowLive(limits, usage, spent, date.dayOfMonth, date.lengthOfMonth())
            if (useLive) live(text, takeAmbient(text), language, charged = false)
            else lite(text, takeAmbient(text), category = null, language, charged = false)
            return
        }
        if (appNote) {
            if (!LiveBudget.turnAllowed(limits, usage)) {
                if (safetyLine != null) return safetyAtCap(safetyLine)
                Log.d(TAG, "capped: skipping app note ${text.take(60)}")
                return
            }
            lite(text, takeAmbient(text), category = null, language, charged = false, safetyLine = safetyLine)
            return
        }
        val route = planner.route(text, limits, usage, spent, date, knownPlaces)
        Log.i(TAG, "route=$route plan turns=${usage.turns}/${limits.dailyTurns} live=${usage.liveTurns}/${limits.liveTurnsPerDay}")
        when (route) {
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

    /** Safety past the cap: no model writes it, the reader says the fixed line. Never a daily turn. */
    private suspend fun safetyAtCap(line: String) {
        stats.shortcut()
        onSaid(line)
        val costs = speakReply(line)
        ledger.record(TurnEngine.SHORTCUT, costs)
        stats.add(costs)
    }

    private suspend fun capped(language: DriverLanguage) {
        stats.capped()
        val clip = clips.capReached(language)
        if (clip != null) play(clip) else speech.say(FillerCopy.lines.getValue(FillerCopy.CAP to language))
    }

    /**
     * [category] null: no filler (app notes). [charged] false: recorded as a shortcut turn.
     * [earlier]: what a failed persona attempt at this turn already cost. [safetyLine]: said in
     * place of an apology (or silence) when flash-lite gives no reply to a safety note.
     */
    private suspend fun lite(
        userText: String,
        prompt: String,
        category: FillerCategory?,
        language: DriverLanguage,
        charged: Boolean,
        earlier: List<TurnCost> = emptyList(),
        safetyLine: String? = null
    ): Unit = coroutineScope {
        Log.d(TAG, "lite turn: ${userText.take(40)}")
        stats.lite()
        val clip = category?.let { clips.filler(it, language) }
        val sentAt = System.currentTimeMillis()
        val filler = clip?.let { launch(audioDispatcher) { play(it) } }
        if (clip != null) Log.i(TAG, "filler ${category} started ${System.currentTimeMillis() - sentAt}ms after the turn (${clip.size / 48} ms of audio)")
        val costs = earlier.toMutableList()
        val checkpoint = chat.checkpoint()
        try {
            val asked = askChat(prompt, costs, apologise = !prompt.trimStart().startsWith("["))
            val outcome = if (asked.reply == null && !asked.capped && safetyLine != null) ChatOutcome(reply = safetyLine) else asked
            filler?.join()
            if (outcome.capped) {
                // Same as the daily cap, but safety is never silenced: a note's own line is read,
                // an urgent warning with none gets a fixed phrase on the phone voice, an ordinary
                // app note is skipped, and a driver's turn gets the capped clip.
                when {
                    safetyLine != null -> safetyAtCap(safetyLine)
                    urgentTurn -> speech.say(CareLine.forLanguage(language))
                    category != null -> capped(language)
                }
                return@coroutineScope
            }
            outcome.apology?.let { speech.say(it) }
            outcome.reply?.let { reply ->
                onSaid(reply)
                costs += speakReply(reply)
                // Cut off while being read: as if never asked, for both models.
                if (cut) chat.rollbackTo(checkpoint) else shareWithPersona(prompt, reply)
            }
        } catch (e: AccountSuspendedException) {
            // Nothing more is said: stop the filler before the driver hears it.
            filler?.cancel()
            clipSink.stopNow()
            chat.rollbackTo(checkpoint)
            throw e
        } catch (e: CancellationException) {
            chat.rollbackTo(checkpoint)
            throw e
        } finally {
            // Nothing billed means no model answered (an apology was said): not a turn.
            if (costs.isNotEmpty()) {
                ledger.record(if (charged) TurnEngine.LITE else TurnEngine.SHORTCUT, costs, webAnswer)
                stats.add(costs)
            }
        }
    }

    private suspend fun live(userText: String, prompt: String, language: DriverLanguage, charged: Boolean) {
        val engine = if (charged) TurnEngine.LIVE else TurnEngine.SHORTCUT
        val session = try {
            persona.get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountSuspendedException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "persona couldn't open, answering with flash-lite", e)
            null
        }
        var earlier = emptyList<TurnCost>()
        if (session != null) {
            val reply = try {
                session.say(prompt, ::executeTool)
            } catch (e: CancellationException) {
                // Cut off mid-reply: still a Live turn. What it cost so far stays with the
                // session and is billed with its next turn.
                stats.live()
                ledger.record(engine, emptyList(), webAnswer)
                throw e
            } catch (e: AccountSuspendedException) {
                persona.drop(session)
                throw e
            } catch (e: Exception) {
                // LiveNetworkException: socket closed (1006/1011) or went quiet mid-turn.
                Log.w(TAG, "persona dropped mid-turn, answering with flash-lite", e)
                persona.drop(session)
                earlier = (e as? LiveNetworkException)?.costs.orEmpty()
                null
            }
            if (reply != null) {
                Log.i(TAG, "live reply: first audio ${reply.firstAudioMs}ms cut=$cut")
                if (!cut && reply.firstAudioMs == null) {
                    // Nothing heard: answer with flash-lite rather than leave the driver in silence.
                    Log.w(TAG, "persona said nothing, answering with flash-lite")
                    persona.drop(session)
                    return liteFallback(userText, prompt, language, charged, reply.costs)
                }
                stats.live()
                stats.add(reply.costs)
                ledger.record(engine, reply.costs, webAnswer)
                // Cut off: the transcript runs ahead of what was heard, so nothing goes to history.
                if (!cut && reply.transcript.isNotBlank()) {
                    chat.appendHistory(prompt, reply.transcript)
                    remember(prompt, reply.transcript)
                    onSaid(reply.transcript)
                }
                return
            }
        }
        liteFallback(userText, prompt, language, charged, earlier)
    }

    /** The same turn, answered by flash-lite after the persona failed it: never silence. */
    private suspend fun liteFallback(
        userText: String,
        prompt: String,
        language: DriverLanguage,
        charged: Boolean,
        earlier: List<TurnCost>
    ) {
        val category = (OnDeviceIntents.classify(userText) as? TurnKind.Command)?.category ?: FillerCategory.GENERIC
        lite(userText, prompt, if (prompt.trimStart().startsWith("[")) null else category, language, charged, earlier)
    }

    // ── Pieces ──

    /** What flash-lite came back with: a reply to read out, or an apology to say (after the filler). */
    private class ChatOutcome(val reply: String? = null, val apology: String? = null, val capped: Boolean = false)

    /** flash-lite's function-calling loop. Throws only on cancellation or [AccountSuspendedException]. */
    private suspend fun askChat(prompt: String, costs: MutableList<TurnCost>, apologise: Boolean): ChatOutcome {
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
            if (reply.isNotEmpty()) return ChatOutcome(reply = reply)
            if (rounds == 0 && apologise) {
                Log.w(TAG, "empty reply again (finishReason=${response.finishReason})")
                return ChatOutcome(apology = "Sorry, I didn't catch that — say it again?")
            }
        } catch (e: GeminiTimeoutException) {
            Log.w(TAG, "flash-lite timed out", e)
            return ChatOutcome(apology = "Sorry, that's taking too long — try asking again.")
        } catch (e: AccountSuspendedException) {
            // The gate shows Suspended; the session ends with nothing said.
            chat.rollbackTo(checkpoint)
            throw e
        } catch (e: MonthlyLimitException) {
            // Past the month's ceiling: the same capped clip as the daily cap, never silence.
            Log.w(TAG, "monthly limit reached")
            chat.rollbackTo(checkpoint)
            return ChatOutcome(capped = true)
        } catch (e: GeminiBusyException) {
            Log.w(TAG, "flash-lite busy", e)
            return ChatOutcome(apology = "I'm a bit swamped right now — try asking again in a moment.")
        } catch (e: CancellationException) {
            // Interrupted: as if this turn never happened (see GeminiChat.rollbackTo).
            chat.rollbackTo(checkpoint)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "flash-lite failed", e)
            return ChatOutcome(apology = "Sorry, I didn't catch that — try asking again.")
        }
        return ChatOutcome()
    }

    /**
     * The reader reads [text] in EMO's voice; one more try on a fresh reader if it fails mid-read
     * (a session the server just dropped), then the phone's voice.
     */
    private suspend fun speakReply(text: String): List<TurnCost> {
        if (cut) return emptyList()
        val costs = mutableListOf<TurnCost>()
        for (attempt in 1..READER_ATTEMPTS) {
            val voice = try {
                reader.get()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AccountSuspendedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "reader couldn't open", e)
                break
            }
            try {
                val reply = voice.say(text, ::noTools)
                costs += reply.costs
                Log.i(TAG, "reader: first audio ${reply.firstAudioMs}ms cut=$cut")
                if (reply.firstAudioMs != null || cut) {
                    stats.read()
                    return costs
                }
                Log.w(TAG, "reader said nothing, using the phone's voice")
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: AccountSuspendedException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "reader failed (try $attempt of $READER_ATTEMPTS)", e)
                costs += (e as? LiveNetworkException)?.costs.orEmpty()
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
        synchronized(executed) {
            if (command in executed) {
                Log.d(TAG, "$command already ran this turn, reusing its result")
                return executed[command]
            }
        }
        val gate = FeatureGate.check(command, limits(), ledger.today(), savedPlaceCount())
        if (gate is Gate.Denied) {
            Log.d(TAG, "$command denied by plan")
            return gate.toolResult
        }
        if (command is PetCommand.WebSearch) webAnswer = true
        return requestCommand(command).also { result -> synchronized(executed) { executed[command] = result } }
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

    /** Priced at the rates of the model that answered (the priority chain can fall through). */
    private fun GenerateContentResponse.liteCosts(): List<TurnCost> {
        val usage = usageMetadata ?: return emptyList()
        val prompt = usage.promptTokenCount ?: 0
        val cached = usage.cachedContentTokenCount ?: 0
        val output = (usage.candidatesTokenCount ?: 0) + (usage.thoughtsTokenCount ?: 0)
        val inr = TurnPricing.textInr(chat.lastModel, prompt, cached, output)
        return listOf(TurnCost(TurnEngine.LITE, prompt, cached, output, 0, 0, inr))
    }

    private companion object {
        const val TAG = "HybridTurn"
        const val MAX_FUNCTION_ROUNDS = 4
        const val RECENT_EXCHANGES = 6
        const val READER_ATTEMPTS = 2
        val DEVANAGARI = Regex("[\\u0900-\\u097F]")
    }
}
