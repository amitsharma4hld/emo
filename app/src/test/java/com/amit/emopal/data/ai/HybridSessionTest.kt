package com.amit.emopal.data.ai

import com.amit.emopal.data.media.FillerCopy
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.ports.DayUsage
import com.amit.emopal.domain.ports.SpeechOutput
import com.amit.emopal.domain.ports.TurnLedger
import com.amit.emopal.domain.service.FillerCategory
import com.amit.emopal.domain.service.TurnPlanner
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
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
        override fun record(turn: TurnEngine, costs: List<TurnCost>, webAnswer: Boolean) {
            records += turn to costs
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

    private val chat = GeminiChat(
        generate = { contents, _ ->
            chatRequests += contents
            val text = liteAnswer()
            log += "chat returned"
            "gemini-3.5-flash-lite" to GenerateContentResponse(
                content = Content("model", listOf(TextPart(text))),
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
}
