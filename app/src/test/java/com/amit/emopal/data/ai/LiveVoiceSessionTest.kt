package com.amit.emopal.data.ai

import com.amit.emopal.data.usage.inr
import com.amit.emopal.domain.metrics.TurnEngine
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

class LiveVoiceSessionTest {

    /** Scripted server: [onTurn] runs when a turn is sent, [onToolResponse] when tool answers arrive. */
    private class FakeTransport : LiveTransport {
        val incoming = Channel<LiveServerMessage>(Channel.UNLIMITED)
        override val messages: ReceiveChannel<LiveServerMessage> get() = incoming
        val texts = mutableListOf<Pair<String, Boolean>>()
        val contexts = mutableListOf<Pair<String, String>>()
        val toolResponses = mutableListOf<FunctionResponsePart>()
        var onTurn: () -> Unit = {}
        var onToolResponse: () -> Unit = {}
        var closed = false

        fun deliver(vararg messages: LiveServerMessage) = messages.forEach { incoming.trySend(it) }

        override fun sendText(text: String, turnComplete: Boolean): Boolean {
            texts += text to turnComplete
            if (turnComplete) onTurn()
            return true
        }

        override fun sendText(user: String, model: String, turnComplete: Boolean): Boolean {
            contexts += user to model
            return true
        }

        override fun sendToolResponses(responses: List<FunctionResponsePart>): Boolean {
            toolResponses += responses
            onToolResponse()
            return true
        }

        override fun close(reason: String) {
            closed = true
            incoming.close()
        }
    }

    private class FakeSink : VoiceSink {
        val written = mutableListOf<ByteArray>()
        var stops = 0
        override fun write(pcm: ByteArray) { written += pcm }
        override suspend fun drain() = Unit
        override fun stopNow() { stops++ }
        override fun release() = Unit
    }

    private val pcm = byteArrayOf(1, 2, 3, 4)
    private val pcmBase64 = Base64.getEncoder().encodeToString(pcm)

    private fun usage(prompt: Int, audioOut: Int) = LiveServerMessage.Usage(
        LiveUsage(promptTokens = prompt, responseTokens = audioOut, promptTextTokens = prompt, responseAudioTokens = audioOut)
    )

    private val opened = mutableListOf<LiveVoiceSession>()

    @After
    fun closeSessions() = opened.forEach { it.close() }

    private fun TestScope.session(transport: LiveTransport, sink: VoiceSink, engine: TurnEngine = TurnEngine.LIVE) =
        LiveVoiceSession(
            transport = transport,
            sink = sink,
            engine = engine,
            audioDispatcher = StandardTestDispatcher(testScheduler),
            decodeAudio = { Base64.getDecoder().decode(it) },
            clock = { testScheduler.currentTime }
        ).also { opened += it }

    private fun call(id: String) = FunctionCallPart("setFace", JsonObject(mapOf("mood" to JsonPrimitive("happy"))), id)
    private fun answer(call: FunctionCallPart) =
        FunctionResponsePart(call.name, JsonObject(mapOf("result" to JsonPrimitive("ok"))), call.id)

    @Test
    fun `transcript artifacts are stripped`() {
        assertEquals(
            "अभी हम बत्तीस की रफ़्तार पर चल रहे हैं।",
            LiveVoiceSession.cleanTranscript("🧠[hi]<not en>अभी हम बत्तीस की रफ़्तार पर चल रहे हैं।✨")
        )
        assertEquals("", LiveVoiceSession.cleanTranscript("<no speech>{pause}"))
        assertEquals("Chalo, gaana bajata hoon.", LiveVoiceSession.cleanTranscript("Chalo, gaana bajata hoon. <tool_code>print(playMusic(query='x'))"))
        assertEquals("Haan bilkul.", LiveVoiceSession.cleanTranscript("  Haan   bilkul.  "))
    }

    @Test
    fun `a tool turn answers the call, plays the audio and returns the cleaned transcript and cost`() = runTest {
        val transport = FakeTransport()
        val sink = FakeSink()
        val toolCall = call("c1")
        transport.onTurn = { transport.deliver(LiveServerMessage.ToolCall(listOf(toolCall))) }
        transport.onToolResponse = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "✨Ho gaya, "),
                LiveServerMessage.Content(outputTranscript = "khush hoon!<no speech>"),
                usage(prompt = 1_000, audioOut = 50),
                LiveServerMessage.Content(turnComplete = true)
            )
        }
        val s = session(transport, sink)
        var toolCalls = 0
        val reply = s.say("smile karo") { c -> toolCalls++; answer(c) }

        assertEquals(listOf("smile karo" to true), transport.texts)
        assertEquals(1, toolCalls)
        assertEquals(listOf("c1"), transport.toolResponses.map { it.id })
        assertEquals("Ho gaya, khush hoon!", reply.transcript)
        assertEquals(TurnEngine.LIVE, reply.costs.single().engine)
        assertEquals(1_000, reply.costs.single().promptTokens)
        assertEquals(50, reply.costs.single().audioOutTokens)
        assertTrue(reply.costs.single().inr > 0.0)
        assertNotNull(reply.firstAudioMs)
        assertArrayEquals(pcm, sink.written.single())
    }

    @Test
    fun `a tool turn's two generations give two costs that sum to the turn`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = {
            transport.deliver(LiveServerMessage.ToolCall(listOf(call("c1"))), usage(prompt = 1_000, audioOut = 0))
        }
        transport.onToolResponse = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Ho gaya."),
                usage(prompt = 1_200, audioOut = 60),
                LiveServerMessage.Content(turnComplete = true)
            )
        }
        val reply = session(transport, FakeSink()).say("smile") { answer(it) }
        assertEquals(listOf(1_000, 1_200), reply.costs.map { it.promptTokens })
        val expected = usage(1_000, 0).usage.inr() + usage(1_200, 60).usage.inr()
        assertEquals(expected, reply.costs.sumOf { it.inr }, 1e-12)
    }

    @Test
    fun `after a barge-in the old reply's tail is not taken for the next turn`() = runTest {
        val transport = FakeTransport()
        val sink = FakeSink()
        val oldPcm = byteArrayOf(9, 9)
        val newPcm = byteArrayOf(7, 7)
        var turns = 0
        transport.onTurn = {
            turns++
            if (turns == 1) {
                transport.deliver(LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Ek baar"))
            } else {
                // The old generation's tail, cut off by the new text, then the new answer.
                transport.deliver(
                    LiveServerMessage.Content(audioBase64 = listOf(Base64.getEncoder().encodeToString(oldPcm)), outputTranscript = " ki baat"),
                    LiveServerMessage.Content(interrupted = true),
                    LiveServerMessage.Content(audioBase64 = listOf(Base64.getEncoder().encodeToString(newPcm)), outputTranscript = "Theek hai."),
                    LiveServerMessage.Content(turnComplete = true)
                )
            }
        }
        val s = session(transport, sink)
        val first = async { s.say("kahani sunao") { answer(it) } }
        runCurrent()
        s.stopNow()
        first.await() // no turnComplete: returns after the stop grace
        val second = s.say("ruko") { answer(it) }
        assertEquals("Theek hai.", second.transcript)
        assertArrayEquals(newPcm, sink.written.last())
        assertTrue(sink.written.none { it.contentEquals(oldPcm) })
        assertEquals(0L, second.firstAudioMs)
    }

    @Test
    fun `say on a dead session throws at once`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = { transport.deliver(LiveServerMessage.Closed(1011, "internal", null)) }
        val s = session(transport, FakeSink())
        assertTrue(runCatching { s.say("hi") { answer(it) } }.exceptionOrNull() is LiveNetworkException)
        transport.texts.clear()
        assertTrue(runCatching { s.say("again") { answer(it) } }.exceptionOrNull() is LiveNetworkException)
        assertTrue(transport.texts.isEmpty())
    }

    @Test
    fun `a hung tool is answered with an error at its own bound, not failed by the idle timeout`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = { transport.deliver(LiveServerMessage.ToolCall(listOf(call("c1")))) }
        transport.onToolResponse = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Mil gaya."),
                LiveServerMessage.Content(turnComplete = true)
            )
        }
        val reply = session(transport, FakeSink()).say("search karo") { kotlinx.coroutines.awaitCancellation() }
        assertEquals("Mil gaya.", reply.transcript)
        val response = transport.toolResponses.single()
        assertEquals("c1", response.id)
        assertTrue(response.toJson().toString().contains("Timed out"))
        assertTrue(testScheduler.currentTime in LiveVoiceSession.TOOL_TIMEOUT_MS until LiveVoiceSession.IDLE_TIMEOUT_MS)
    }

    @Test
    fun `turnComplete before the tool reply waits for the spoken answer`() = runTest {
        val transport = FakeTransport()
        val sink = FakeSink()
        val toolCall = call("c1")
        transport.onTurn = {
            transport.deliver(LiveServerMessage.ToolCall(listOf(toolCall)), LiveServerMessage.Content(turnComplete = true))
        }
        transport.onToolResponse = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Done."),
                LiveServerMessage.Content(turnComplete = true)
            )
        }
        val reply = session(transport, sink).say("smile") { answer(it) }
        assertEquals("Done.", reply.transcript)
        assertEquals(1, sink.written.size)
    }

    @Test
    fun `no spoken answer after a tool ends the turn after the wait`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = {
            transport.deliver(LiveServerMessage.ToolCall(listOf(call("c1"))), LiveServerMessage.Content(turnComplete = true))
        }
        val reply = session(transport, FakeSink()).say("smile") { answer(it) }
        assertEquals("", reply.transcript)
        assertEquals(1, transport.toolResponses.size)
        assertTrue(testScheduler.currentTime >= LiveVoiceSession.TOOL_REPLY_WAIT_MS)
    }

    @Test
    fun `cancelled tool calls get no response`() = runTest {
        val transport = FakeTransport()
        val release = CompletableDeferred<Unit>()
        transport.onTurn = {
            transport.deliver(
                LiveServerMessage.ToolCall(listOf(call("c1"))),
                LiveServerMessage.ToolCallCancellation(listOf("c1")),
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Okay."),
                LiveServerMessage.Content(turnComplete = true)
            )
        }
        val reply = session(transport, FakeSink()).say("smile") { c -> release.await(); answer(c) }
        assertEquals("Okay.", reply.transcript)
        assertTrue(transport.toolResponses.isEmpty())
    }

    @Test
    fun `reader turns are labelled READER`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Das minute."),
                LiveServerMessage.Content(turnComplete = true),
                usage(prompt = 40, audioOut = 30)
            )
        }
        val s = session(transport, FakeSink(), TurnEngine.READER)
        val reply = s.say("Das minute.") { error("reader has no tools") }
        assertEquals("Das minute.", reply.transcript)
        // Usage in the same frame as turnComplete (parsed after it) still belongs to this turn.
        assertEquals(TurnEngine.READER, reply.costs.single().engine)
    }

    @Test
    fun `a socket drop mid-turn throws LiveNetworkException`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Chal"),
                LiveServerMessage.Closed(1006, "abnormal", null)
            )
        }
        val result = runCatching { session(transport, FakeSink()).say("hi") { answer(it) } }
        assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is LiveNetworkException)
    }

    @Test
    fun `stopNow silences the turn and say returns promptly`() = runTest {
        val transport = FakeTransport()
        val sink = FakeSink()
        transport.onTurn = {
            transport.deliver(LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Ek baar ki baat"))
        }
        val s = session(transport, sink)
        val reply = async { s.say("kahani sunao") { answer(it) } }
        runCurrent()
        s.stopNow()
        transport.deliver(LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = " hai"))
        val r = reply.await()
        assertEquals(1, sink.stops)
        assertEquals(1, sink.written.size)
        assertEquals("Ek baar ki baat", r.transcript) // nothing after the stop was heard
        assertTrue(testScheduler.currentTime <= LiveVoiceSession.STOP_GRACE_MS)
    }

    @Test
    fun `appendContext sends a user and a model turn without completing`() = runTest {
        val transport = FakeTransport()
        session(transport, FakeSink()).appendContext("kitna door?", "Das minute.")
        assertEquals(listOf("kitna door?" to "Das minute."), transport.contexts)
        assertTrue(transport.texts.isEmpty())
    }

    // ── Final review ──

    @Test
    fun `a turn cancelled mid-reply leaves its tail out of the next turn and bills its usage there`() = runTest {
        val transport = FakeTransport()
        val sink = FakeSink()
        val oldPcm = byteArrayOf(9, 9)
        val newPcm = byteArrayOf(7, 7)
        var turns = 0
        transport.onTurn = {
            turns++
            if (turns == 1) {
                transport.deliver(
                    LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Ek baar"),
                    usage(prompt = 500, audioOut = 20)
                )
            } else {
                transport.deliver(
                    LiveServerMessage.Content(audioBase64 = listOf(Base64.getEncoder().encodeToString(oldPcm)), outputTranscript = " ki baat"),
                    LiveServerMessage.Content(interrupted = true),
                    LiveServerMessage.Content(audioBase64 = listOf(Base64.getEncoder().encodeToString(newPcm)), outputTranscript = "Theek hai."),
                    LiveServerMessage.Content(turnComplete = true)
                )
            }
        }
        val s = session(transport, sink)
        val first = async { s.say("kahani sunao") { answer(it) } }
        runCurrent()
        // Barge-in as TurnSequencer.interrupt does it: stop, then cancel at once (no stop grace).
        s.stopNow()
        first.cancel()
        runCurrent()
        val second = s.say("ruko") { answer(it) }
        assertEquals("Theek hai.", second.transcript)
        assertTrue(sink.written.none { it.contentEquals(oldPcm) })
        assertArrayEquals(newPcm, sink.written.last())
        assertEquals(listOf(500), second.costs.map { it.promptTokens })
    }

    @Test
    fun `after giving up on a tool's spoken answer the next turn's reply comes promptly`() = runTest {
        val transport = FakeTransport()
        var turns = 0
        transport.onTurn = {
            turns++
            if (turns == 1) {
                transport.deliver(LiveServerMessage.ToolCall(listOf(call("c1"))), LiveServerMessage.Content(turnComplete = true))
            } else {
                transport.deliver(
                    LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Haan ji."),
                    LiveServerMessage.Content(turnComplete = true)
                )
            }
        }
        val s = session(transport, FakeSink())
        s.say("smile") { answer(it) }
        val gaveUpAt = testScheduler.currentTime
        val second = s.say("kaise ho") { answer(it) }
        assertEquals("Haan ji.", second.transcript)
        assertTrue(testScheduler.currentTime - gaveUpAt < LiveVoiceSession.STOP_GRACE_MS)
    }

    @Test
    fun `a session the server closes or sends away between turns reports itself expired`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = {
            transport.deliver(
                LiveServerMessage.Content(audioBase64 = listOf(pcmBase64), outputTranscript = "Haan."),
                LiveServerMessage.Content(turnComplete = true)
            )
        }
        val s = session(transport, FakeSink())
        var expired = 0
        s.onExpired { expired++ }
        s.say("hi") { answer(it) }
        assertTrue(s.healthy)
        transport.deliver(LiveServerMessage.GoAway("10s"))
        runCurrent()
        assertTrue(!s.healthy)
        assertEquals(1, expired)
        transport.deliver(LiveServerMessage.Closed(1000, "bye", null))
        runCurrent()
        assertEquals(1, expired)
    }

    @Test
    fun `a socket drop mid-turn carries what the turn cost so far`() = runTest {
        val transport = FakeTransport()
        transport.onTurn = {
            transport.deliver(usage(prompt = 700, audioOut = 10), LiveServerMessage.Closed(1006, "abnormal", null))
        }
        val error = runCatching { session(transport, FakeSink()).say("hi") { answer(it) } }.exceptionOrNull()
        assertEquals(listOf(700), (error as LiveNetworkException).costs.map { it.promptTokens })
    }
}
