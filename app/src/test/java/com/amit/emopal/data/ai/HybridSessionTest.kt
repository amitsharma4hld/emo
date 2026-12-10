package com.amit.emopal.data.ai

import com.amit.emopal.data.media.FillerCopy
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine
import com.amit.emopal.domain.metrics.TurnPricing
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.ports.DayUsage
import com.amit.emopal.domain.ports.SpeechOutput
import com.amit.emopal.domain.ports.TurnLedger
import com.amit.emopal.domain.service.FillerCategory
import com.amit.emopal.domain.service.TurnPlanner
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridSessionTest {

    private val dispatcher = StandardTestDispatcher()
    private val log = mutableListOf<String>()

    // ── Fakes ──

    private inner class FakeVoice(
        private val name: String,
        var answer: suspend (String, suspend (FunctionCallPart) -> FunctionResponsePart) -> LiveReply
    ) : SpokenTurns {
        val said = mutableListOf<String>()
        val contexts = mutableListOf<Pair<String, String>>()
        var closed = false
        override suspend fun say(text: String, onToolCall: suspend (FunctionCallPart) -> FunctionResponsePart): LiveReply {
            log += "$name:$text"
            said += text
            return answer(text, onToolCall)
        }
        override suspend fun appendContext(user: String, model: String) {
            log += "$name.context:$user|$model"
            contexts += user to model
        }
        override fun stopNow() = Unit
        override fun close() { closed = true }
        var alive = true
        var expiredListener: (() -> Unit)? = null
        override val healthy: Boolean get() = alive && !closed
        override fun onExpired(listener: () -> Unit) { expiredListener = listener }
    }

    private inner class FakeSink : VoiceSink {
        val written = mutableListOf<ByteArray>()
        val firstWrite = CompletableDeferred<Unit>()
        override fun write(pcm: ByteArray) {
            log += "clip"
            written += pcm
            firstWrite.complete(Unit)
        }
        override suspend fun drain() = Unit
        override fun stopNow() = Unit
        override fun release() = Unit
    }

    private inner class FakeSpeech : SpeechOutput {
        val said = mutableListOf<String>()
        override suspend fun say(text: String, urgent: Boolean) {
            log += "tts:$text"
            said += text
        }
        override fun stop() = Unit
    }

    private class FakeLedger(var today: DayUsage = DayUsage(0, 0, 0, 0.0)) : TurnLedger {
        val records = mutableListOf<Pair<TurnEngine, List<TurnCost>>>()
        val webAnswers = mutableListOf<Boolean>()
        override fun record(turn: TurnEngine, costs: List<TurnCost>, webAnswer: Boolean) {
            records += turn to costs
            webAnswers += webAnswer
        }
        override fun today(): DayUsage = today
        override fun monthSpentInr(): Double = today.inr
    }

    private val fillerPcm = byteArrayOf(1, 1, 1, 1)
    private val capPcm = byteArrayOf(9, 9, 9, 9)
    private val clips = object : TurnClips {
        override fun filler(category: FillerCategory, language: DriverLanguage) = fillerPcm
        override fun capReached(language: DriverLanguage) = capPcm
    }

    private fun cost(engine: TurnEngine) = TurnCost(engine, 10, 0, 5, 0, 5, 0.01)

    private val sink = FakeSink()
    private val speech = FakeSpeech()
    private val ledger = FakeLedger()
    private val commands = mutableListOf<PetCommand>()
    private var personaOpens = 0
    private val personas = mutableListOf<FakeVoice>()
    private var nextPersona: () -> FakeVoice = {
        FakeVoice("persona") { _, _ -> LiveReply("Arre, kya hua?", listOf(cost(TurnEngine.LIVE)), 300) }
    }
    private val reader = FakeVoice("reader") { text, _ -> LiveReply(text, listOf(cost(TurnEngine.READER)), 350) }
    private val chatRequests = mutableListOf<List<Content>>()
    /** What flash-lite answers; runs inside the chat call. */
    private var liteAnswer: suspend () -> String = { "Chalaata hoon." }
    /** Scripted model turns (e.g. a function call), used before [liteAnswer]. */
    private val liteTurns = ArrayDeque<Content>()
    private var answeringModel = "gemini-3.5-flash-lite"

    private val chat = GeminiChat(
        generate = { contents, _ ->
            chatRequests += contents.toList()
            val turn = liteTurns.removeFirstOrNull() ?: Content("model", listOf(TextPart(liteAnswer())))
            log += "chat returned"
            answeringModel to GenerateContentResponse(
                content = turn,
                finishReason = "STOP",
                blockReason = null,
                usageMetadata = UsageMetadata(100, 5, 105, null, 80)
            )
        },
        chain = GeminiClient.LITE_CHAIN
    )

    private fun runner(plan: Plan = Plan.PRO, limits: PlanLimits = PlanDefaults.of(plan)) = HybridTurnRunner(
        chat = chat,
        openPersona = { personaOpens++; nextPersona().also { personas += it } },
        openReader = { reader },
        clips = clips,
        clipSink = sink,
        speech = speech,
        ledger = ledger,
        planner = TurnPlanner(),
        limits = { limits },
        today = { LocalDate.of(2026, 12, 1) },
        knownPlaces = emptyList(),
        heardLanguage = { DriverLanguage.HINGLISH },
        recognizerLanguage = { null },
        requestCommand = { command -> commands += command; appResult(command) },
        onSaid = {},
        audioDispatcher = dispatcher
    )

    /** What ExecuteCommandUseCase answers: text for a model to rephrase. */
    private fun appResult(command: PetCommand) = when (command) {
        is PetCommand.WatchMe -> "Watching for ${command.minutes} minutes: eyes, yawns, head nodding and where " +
            "they're looking. Tell them you're keeping an eye on them and to just say when to stop."
        else -> "Done."
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest(dispatcher) { body() }

    private fun Content.text() = parts.filterIsInstance<TextPart>().joinToString("") { it.text }

    // ── Lite ──

    @Test
    fun `lite route plays the filler while flash-lite thinks, then the reader speaks the reply`() = test {
        liteAnswer = {
            // Finishes only once the filler is playing: a filler played after the reply would time out here.
            withTimeout(5_000) { sink.firstWrite.await() }
            "Kishore Kumar chala raha hoon."
        }
        val r = runner()
        r.warmUp(persona = true)
        r.run("Play a video of Kishore Kumar")

        assertEquals(
            listOf(
                "clip",
                "chat returned",
                "reader:Kishore Kumar chala raha hoon.",
                "persona.context:Play a video of Kishore Kumar|Kishore Kumar chala raha hoon."
            ),
            log
        )
        assertArrayEquals(fillerPcm, sink.written.single())
        val (engine, costs) = ledger.records.single()
        assertEquals(TurnEngine.LITE, engine)
        assertEquals(listOf(TurnEngine.LITE, TurnEngine.READER), costs.map { it.engine })
        assertEquals(80, costs.first().cachedTokens)
    }

    // ── Live ──

    @Test
    fun `live route answers through the persona and shares the exchange with flash-lite`() = test {
        nextPersona = {
            FakeVoice("persona") { _, onToolCall ->
                onToolCall(FunctionCallPart("pauseMedia", JsonObject(emptyMap()), "c1"))
                LiveReply("Arre, kya hua? Batao.", listOf(cost(TurnEngine.LIVE)), 300)
            }
        }
        val r = runner(Plan.PRO)
        r.run("आज मेरा दिन बहुत खराब निकला।")

        assertEquals(listOf("persona:आज मेरा दिन बहुत खराब निकला।"), log)
        assertEquals(listOf<PetCommand>(PetCommand.PauseMedia), commands)
        val (engine, costs) = ledger.records.single()
        assertEquals(TurnEngine.LIVE, engine)
        assertEquals(listOf(TurnEngine.LIVE), costs.map { it.engine })

        // The next flash-lite request carries the Live exchange first.
        r.run("Play a video of Kishore Kumar")
        val history = chatRequests.single()
        assertEquals("आज मेरा दिन बहुत खराब निकला।", history[0].text())
        assertEquals("model", history[1].role)
        assertEquals("Arre, kya hua? Batao.", history[1].text())
    }

    @Test
    fun `persona dropping mid-turn is answered by flash-lite in the same turn and reopened next time`() = test {
        var first = true
        nextPersona = {
            if (first) {
                first = false
                FakeVoice("persona") { _, _ -> throw LiveNetworkException("Live closed mid-turn: 1011") }
            } else {
                FakeVoice("persona2") { _, _ -> LiveReply("Haan, sun raha hoon.", listOf(cost(TurnEngine.LIVE)), 300) }
            }
        }
        liteAnswer = { "Koi baat nahi, kal behtar hoga." }
        val r = runner(Plan.PRO)
        val chatText = "आज मेरा दिन बहुत खराब निकला।"
        r.run(chatText)

        assertEquals(chatText, chatRequests.single().last().text())
        assertTrue(log.contains("reader:Koi baat nahi, kal behtar hoga."))
        assertTrue(personas.single().closed)
        assertEquals(TurnEngine.LITE, ledger.records.single().first)
        assertEquals(1, personaOpens)

        r.run(chatText)
        assertEquals(2, personaOpens)
        assertTrue(log.last().startsWith("persona2:"))
        assertEquals(TurnEngine.LIVE, ledger.records.last().first)
    }

    // ── Cap ──

    @Test
    fun `at the cap the cap clip plays and no model is called, but a shortcut still runs`() = test {
        val free = PlanDefaults.of(Plan.FREE)
        ledger.today = DayUsage(turns = free.dailyTurns, liveTurns = 0, webAnswers = 0, inr = 2.0)
        val r = runner(Plan.FREE)

        r.run("आज मेरा दिन बहुत खराब निकला।")
        assertArrayEquals(capPcm, sink.written.single())
        assertTrue(chatRequests.isEmpty())
        assertTrue(reader.said.isEmpty())
        assertEquals(0, personaOpens)
        assertTrue(ledger.records.isEmpty())

        r.run("मुझे नींद आ रही है")
        assertEquals(listOf<PetCommand>(PetCommand.WatchMe(15)), commands)
        // Capped: the confirmation goes through the phone's voice, not a model.
        assertEquals(1, speech.said.size)
        assertTrue(reader.said.isEmpty())
        assertTrue(chatRequests.isEmpty())
        assertEquals(TurnEngine.SHORTCUT, ledger.records.single().first)
    }

    @Test
    fun `cap message falls back to the phone's voice when the clip isn't recorded yet`() = test {
        val free = PlanDefaults.of(Plan.FREE)
        ledger.today = DayUsage(turns = free.dailyTurns, liveTurns = 0, webAnswers = 0, inr = 2.0)
        val r = HybridTurnRunner(
            chat = chat, openPersona = { error("no") }, openReader = { reader },
            clips = object : TurnClips {
                override fun filler(category: FillerCategory, language: DriverLanguage): ByteArray? = null
                override fun capReached(language: DriverLanguage): ByteArray? = null
            },
            clipSink = sink, speech = speech, ledger = ledger, planner = TurnPlanner(),
            limits = { free }, today = { LocalDate.of(2026, 12, 1) }, knownPlaces = emptyList(),
            heardLanguage = { DriverLanguage.HINGLISH }, recognizerLanguage = { null },
            requestCommand = { "Done." }, onSaid = {}, audioDispatcher = dispatcher
        )
        r.run("Aaj ka din bahut kharab tha yaar")
        assertEquals(listOf(FillerCopy.lines.getValue(FillerCopy.CAP to DriverLanguage.HINGLISH)), speech.said)
    }

    // ── Reader failure ──

    @Test
    fun `reader failing falls back to the phone's voice`() = test {
        reader.answer = { _, _ -> throw LiveNetworkException("reader closed") }
        val r = runner(Plan.FREE)
        r.run("Play a video of Kishore Kumar")

        assertEquals(listOf("Chalaata hoon."), speech.said)
        assertEquals(listOf(TurnEngine.LITE), ledger.records.single().second.map { it.engine })
    }

    @Test
    fun `a shortcut is confirmed by the reader in the driver's language`() = test {
        val r = runner(Plan.PLUS)
        r.run("मुझे नींद आ रही है")
        assertEquals(listOf<PetCommand>(PetCommand.WatchMe(15)), commands)
        val line = reader.said.single()
        assertTrue(line, line.any { it in 'ऀ'..'ॿ' })
        assertTrue(line, "Tell them" !in line)
        assertEquals(TurnEngine.SHORTCUT, ledger.records.single().first)
    }

    @Test
    fun `a tool result tells the model which language to answer in`() = test {
        var toolReply: FunctionResponsePart? = null
        nextPersona = {
            FakeVoice("persona") { _, onToolCall ->
                toolReply = onToolCall(FunctionCallPart("pauseMedia", JsonObject(emptyMap()), "c1"))
                LiveReply("Ruk gaya.", emptyList(), 100)
            }
        }
        runner(Plan.PRO).run("आज मेरा दिन बहुत खराब निकला।")
        val response = toolReply!!.response
        assertEquals(JsonPrimitive("Done."), response["result"])
        assertTrue(response.containsKey("replyIn"))
    }

    // ── Plan gates ──

    private fun webSearchTurn(): suspend () -> FunctionResponsePart? {
        var reply: FunctionResponsePart? = null
        nextPersona = {
            FakeVoice("persona") { _, onToolCall ->
                reply = onToolCall(FunctionCallPart("webSearch", JsonObject(mapOf("query" to JsonPrimitive("weather"))), "w1"))
                LiveReply("Okay.", emptyList(), 100)
            }
        }
        return { reply }
    }

    @Test
    fun `a web search over the daily allowance is denied and never reaches the app`() = test {
        ledger.today = DayUsage(turns = 0, liveTurns = 0, webAnswers = 5, inr = 0.0)
        val reply = webSearchTurn()
        runner(Plan.PLUS).run("आज मेरा दिन बहुत खराब निकला।")
        assertTrue(commands.isEmpty())
        assertEquals(
            JsonPrimitive("Daily web answers are used up for today. Tell the driver kindly; they reset at midnight."),
            reply()!!.response["result"]
        )
        assertEquals(listOf(false), ledger.webAnswers)
    }

    @Test
    fun `a web search within the allowance runs and is recorded as a web answer`() = test {
        val reply = webSearchTurn()
        runner(Plan.PLUS).run("आज मेरा दिन बहुत खराब निकला।")
        assertEquals(listOf<PetCommand>(PetCommand.WebSearch("weather")), commands)
        assertEquals(listOf(true), ledger.webAnswers)
        assertEquals(JsonPrimitive("Done."), reply()!!.response["result"])
    }

    // ── Review round 1 ──

    private fun cappedFree(): Plan {
        ledger.today = DayUsage(turns = PlanDefaults.of(Plan.FREE).dailyTurns, liveTurns = 0, webAnswers = 0, inr = 2.0)
        return Plan.FREE
    }

    @Test
    fun `a monthly-limit answer from the proxy plays the cap clip like the daily cap`() = test {
        liteAnswer = { throw MonthlyLimitException() }
        val r = runner(Plan.PLUS)
        r.run("Play a video of Kishore Kumar")

        assertEquals(1, r.stats.cappedTurns)
        assertTrue(sink.written.any { it.contentEquals(capPcm) })
        assertTrue(speech.said.isEmpty())
        assertTrue(ledger.records.isEmpty())
    }

    @Test
    fun `a suspended account ends the turn without any speech`() = test {
        liteAnswer = { throw AccountSuspendedException() }
        val r = runner(Plan.PLUS)
        try {
            r.run("Play a video of Kishore Kumar")
            org.junit.Assert.fail("expected AccountSuspendedException")
        } catch (e: AccountSuspendedException) { /* the engine ends the session */ }
        assertTrue(speech.said.isEmpty())
        assertTrue(reader.said.isEmpty())
        assertTrue(sink.written.isEmpty())
    }

    @Test
    fun `a suspended reader does not fall back to the phone voice`() = test {
        reader.answer = { _, _ -> throw AccountSuspendedException() }
        liteAnswer = { "Chalaata hoon." }
        val r = runner(Plan.PLUS)
        try {
            r.run("Play a video of Kishore Kumar")
            org.junit.Assert.fail("expected AccountSuspendedException")
        } catch (e: AccountSuspendedException) { /* expected */ }
        assertTrue(speech.said.isEmpty())
    }

    @Test
    fun `at the monthly limit a note with a safety line says the line`() = test {
        liteAnswer = { throw MonthlyLimitException() }
        val r = runner(Plan.PLUS)
        r.run("[The driver looks drowsy.]", safetyLine = "Please take a break soon.")
        assertEquals(listOf("Please take a break soon."), reader.said)
        assertTrue(sink.written.none { it.contentEquals(capPcm) })
    }

    @Test
    fun `at the monthly limit an urgent note without a line says the fixed phrase on the phone voice`() = test {
        liteAnswer = { throw MonthlyLimitException() }
        val r = runner(Plan.FREE)
        r.run("[The driver looks drowsy. Warn them now.]", urgent = true)
        assertEquals(listOf("Dhyaan se chalana, main yahin hoon."), speech.said)
        assertTrue(reader.said.isEmpty())
    }

    @Test
    fun `at the monthly limit an ordinary app note is skipped`() = test {
        liteAnswer = { throw MonthlyLimitException() }
        val r = runner(Plan.PLUS)
        r.run("[You've just entered Jaipur. Mention it if it fits.]")
        assertTrue(speech.said.isEmpty())
        assertTrue(sink.written.isEmpty())
    }

    @Test
    fun `a Live turn that says nothing is answered by flash-lite`() = test {
        nextPersona = { FakeVoice("persona") { _, _ -> LiveReply("", listOf(cost(TurnEngine.LIVE)), null) } }
        liteAnswer = { "Haan, bataiye." }
        val r = runner(Plan.PRO)
        r.run("आज मेरा दिन बहुत खराब निकला।")

        assertEquals(1, chatRequests.size)
        assertEquals(listOf("Haan, bataiye."), reader.said)
        assertTrue(personas.single().closed)
        val (engine, costs) = ledger.records.single()
        assertEquals(TurnEngine.LITE, engine)
        assertEquals(listOf(TurnEngine.LIVE, TurnEngine.LITE, TurnEngine.READER), costs.map { it.engine })
    }

    @Test
    fun `at the cap an app note is skipped entirely`() = test {
        val r = runner(cappedFree())
        r.run("[You've just entered Jaipur. Mention it if it fits.]")

        assertTrue(chatRequests.isEmpty())
        assertTrue(speech.said.isEmpty())
        assertTrue(reader.said.isEmpty())
        assertTrue(sink.written.isEmpty())
        assertTrue(ledger.records.isEmpty())
    }

    @Test
    fun `at the cap an urgent warning is still spoken`() = test {
        liteAnswer = { "Aankhein bhaari lag rahi hain, thoda ruk jaiye." }
        val r = runner(cappedFree())
        r.run("[The driver looks drowsy. Warn them now.]", urgent = true)

        assertEquals(1, chatRequests.size)
        assertEquals(listOf("Aankhein bhaari lag rahi hain, thoda ruk jaiye."), reader.said)
        assertEquals(TurnEngine.SHORTCUT, ledger.records.single().first)
    }

    @Test
    fun `an app note goes to flash-lite with no filler, never Live, and uses no daily turn`() = test {
        val r = runner(Plan.PRO)
        r.warmUp(persona = true)
        r.run("[You've just entered Jaipur. Mention it if it fits.]")

        assertEquals(1, chatRequests.size)
        assertTrue(personas.single().said.isEmpty())
        assertTrue(sink.written.isEmpty())
        assertEquals(TurnEngine.SHORTCUT, ledger.records.single().first)
    }

    @Test
    fun `a command the dead persona already ran is not run again by flash-lite`() = test {
        nextPersona = {
            FakeVoice("persona") { _, onToolCall ->
                onToolCall(FunctionCallPart("pauseMedia", JsonObject(emptyMap()), "c1"))
                throw LiveNetworkException("Live closed mid-turn: 1006")
            }
        }
        liteTurns += Content("model", listOf(FunctionCallPart("pauseMedia", JsonObject(emptyMap()), "c2")))
        liteAnswer = { "Rok diya." }
        runner(Plan.PRO).run("आज मेरा दिन बहुत खराब निकला।")

        assertEquals(listOf<PetCommand>(PetCommand.PauseMedia), commands)
        assertEquals(listOf("Rok diya."), reader.said)
    }

    @Test
    fun `an apology waits for the filler to finish`() = test {
        liteAnswer = { throw GeminiTimeoutException("slow") }
        runner(Plan.PRO).run("Play a video of Kishore Kumar")

        assertEquals(listOf("clip", "tts:Sorry, that's taking too long — try asking again."), log)
    }

    @Test
    fun `a lite reply cut off while being read is dropped from the history`() = test {
        val r = runner(Plan.PRO)
        reader.answer = { text, _ ->
            r.stopAll()
            LiveReply(text, listOf(cost(TurnEngine.READER)), 350)
        }
        r.run("Play a video of Kishore Kumar")
        reader.answer = { text, _ -> LiveReply(text, listOf(cost(TurnEngine.READER)), 350) }
        r.run("Play a video of Kishore Kumar")

        assertEquals(1, chatRequests.last().size)
    }

    @Test
    fun `a reply from the priority fallback model is priced at its own rates`() = test {
        answeringModel = "gemini-3.8-flash"
        runner(Plan.PRO).run("Play a video of Kishore Kumar")

        val lite = ledger.records.single().second.first()
        assertEquals(TurnPricing.textInr("gemini-3.8-flash", 100, 80, 5), lite.inr, 1e-12)
        assertTrue(lite.inr > TurnPricing.liteInr(100, 80, 5))
    }

    // ── Final review: safety ──

    @Test
    fun `at the cap a non-urgent sleepiness warning is still spoken, at no daily turn`() = test {
        val line = "Aapko neend aa rahi hai. Agli safe jagah par gaadi rok lijiye."
        val r = runner(cappedFree())
        r.run("[camera, sleepiness watch: the driver is getting sleepy]", safetyLine = line)

        assertTrue(chatRequests.isEmpty())
        assertEquals(listOf(line), reader.said)
        assertEquals(TurnEngine.SHORTCUT, ledger.records.single().first)
    }

    @Test
    fun `a sleepiness warning flash-lite can't answer is said from its fixed line`() = test {
        val line = "Bit of a yawn there. Let some fresh air in."
        liteAnswer = { throw GeminiTimeoutException("slow") }
        runner(Plan.PRO).run("[camera, sleepiness watch: a little tired]", safetyLine = line)

        assertEquals(listOf(line), reader.said)
        assertTrue(speech.said.isEmpty())
    }

    // ── Final review: Live robustness ──

    @Test
    fun `a Live turn cut off mid-reply is still recorded as a Live turn`() = test {
        val started = CompletableDeferred<Unit>()
        nextPersona = {
            FakeVoice("persona") { _, _ -> started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        }
        val r = runner(Plan.PRO)
        val turn = launch { r.run("आज मेरा दिन बहुत खराब निकला।") }
        started.await()
        r.stopAll()
        turn.cancel()
        turn.join()

        assertEquals(listOf(TurnEngine.LIVE), ledger.records.map { it.first })
    }

    @Test
    fun `a persona that drops mid-turn has its cost billed with the flash-lite answer`() = test {
        nextPersona = {
            FakeVoice("persona") { _, _ ->
                throw LiveNetworkException("Live closed mid-turn: 1011", costs = listOf(cost(TurnEngine.LIVE)))
            }
        }
        runner(Plan.PRO).run("आज मेरा दिन बहुत खराब निकला।")

        val (engine, costs) = ledger.records.single()
        assertEquals(TurnEngine.LITE, engine)
        assertEquals(listOf(TurnEngine.LIVE, TurnEngine.LITE, TurnEngine.READER), costs.map { it.engine })
    }

    @Test
    fun `a reader that expired between turns is replaced, not swapped for the phone's voice`() = test {
        val readers = mutableListOf<FakeVoice>()
        val r = HybridTurnRunner(
            chat = chat, openPersona = { error("no") },
            openReader = {
                FakeVoice("reader${readers.size + 1}") { text, _ -> LiveReply(text, listOf(cost(TurnEngine.READER)), 350) }
                    .also { readers += it }
            },
            clips = clips, clipSink = sink, speech = speech, ledger = ledger, planner = TurnPlanner(),
            limits = { PlanDefaults.of(Plan.FREE) }, today = { LocalDate.of(2026, 12, 1) }, knownPlaces = emptyList(),
            heardLanguage = { DriverLanguage.HINGLISH }, recognizerLanguage = { null },
            requestCommand = { "Done." }, onSaid = {}, audioDispatcher = dispatcher,
            backgroundScope = backgroundScope
        )
        r.run("Play a video of Kishore Kumar")
        // The server sends the reader away between turns.
        readers.single().alive = false
        readers.single().expiredListener!!.invoke()
        testScheduler.runCurrent()
        assertTrue(readers.first().closed)
        r.run("Play a video of Kishore Kumar")

        assertEquals(2, readers.size)
        assertEquals(listOf("Chalaata hoon."), readers[1].said)
        assertTrue(speech.said.isEmpty())
    }

    @Test
    fun `a reader that fails mid-read is retried once on a fresh reader before the phone's voice`() = test {
        val readers = mutableListOf<FakeVoice>()
        val r = HybridTurnRunner(
            chat = chat, openPersona = { error("no") },
            openReader = {
                val n = readers.size + 1
                FakeVoice("reader$n") { text, _ ->
                    if (n == 1) throw LiveNetworkException("reader closed") else LiveReply(text, emptyList(), 350)
                }.also { readers += it }
            },
            clips = clips, clipSink = sink, speech = speech, ledger = ledger, planner = TurnPlanner(),
            limits = { PlanDefaults.of(Plan.FREE) }, today = { LocalDate.of(2026, 12, 1) }, knownPlaces = emptyList(),
            heardLanguage = { DriverLanguage.HINGLISH }, recognizerLanguage = { null },
            requestCommand = { "Done." }, onSaid = {}, audioDispatcher = dispatcher
        )
        r.run("Play a video of Kishore Kumar")

        assertEquals(listOf("Chalaata hoon."), readers[1].said)
        assertTrue(speech.said.isEmpty())
    }
}
