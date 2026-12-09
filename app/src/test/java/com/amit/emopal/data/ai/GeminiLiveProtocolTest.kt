package com.amit.emopal.data.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveProtocolTest {

    private fun parse(raw: String) = LiveServerMessage.parse(Json.parseToJsonElement(raw).jsonObject)

    @Test
    fun `setupComplete is recognised`() {
        assertEquals(listOf(LiveServerMessage.SetupComplete), parse("""{"setupComplete":{}}"""))
    }

    @Test
    fun `server content carries audio, transcripts and flags`() {
        val msgs = parse(
            """{"serverContent":{
                "modelTurn":{"parts":[
                  {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AAEC"}},
                  {"inlineData":{"mimeType":"image/png","data":"zzz"}},
                  {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AwQF"}}]},
                "inputTranscription":{"text":"ghar le chalo"},
                "outputTranscription":{"text":"Chalo, "},
                "turnComplete":true}}"""
        )
        val content = msgs.single() as LiveServerMessage.Content
        assertEquals(listOf("AAEC", "AwQF"), content.audioBase64)
        assertEquals("ghar le chalo", content.inputTranscript)
        assertEquals("Chalo, ", content.outputTranscript)
        assertTrue(content.turnComplete)
        assertFalse(content.interrupted)
    }

    @Test
    fun `interrupted flag is read`() {
        val content = parse("""{"serverContent":{"interrupted":true}}""").single() as LiveServerMessage.Content
        assertTrue(content.interrupted)
        assertTrue(content.audioBase64.isEmpty())
    }

    @Test
    fun `tool calls keep id, name and args`() {
        val call = (parse(
            """{"toolCall":{"functionCalls":[{"id":"c1","name":"playMusic","args":{"query":"Arijit"}}]}}"""
        ).single() as LiveServerMessage.ToolCall).calls.single()
        assertEquals("c1", call.id)
        assertEquals("playMusic", call.name)
        assertEquals("Arijit", call.args["query"]!!.jsonPrimitive.content)
    }

    @Test
    fun `tool call cancellation lists ids`() {
        assertEquals(
            LiveServerMessage.ToolCallCancellation(listOf("c1", "c2")),
            parse("""{"toolCallCancellation":{"ids":["c1","c2"]}}""").single()
        )
    }

    @Test
    fun `goAway and resumption update`() {
        assertEquals(LiveServerMessage.GoAway("10s"), parse("""{"goAway":{"timeLeft":"10s"}}""").single())
        assertEquals(
            LiveServerMessage.ResumptionUpdate("h-123", resumable = true),
            parse("""{"sessionResumptionUpdate":{"newHandle":"h-123","resumable":true}}""").single()
        )
        val notResumable = parse("""{"sessionResumptionUpdate":{"resumable":false}}""").single() as LiveServerMessage.ResumptionUpdate
        assertNull(notResumable.handle)
    }

    @Test
    fun `one frame can hold content and usage`() {
        val msgs = parse(
            """{"serverContent":{"turnComplete":true},
                "usageMetadata":{"promptTokenCount":1200,"responseTokenCount":300,"totalTokenCount":1500,
                  "promptTokensDetails":[{"modality":"TEXT","tokenCount":1000},{"modality":"AUDIO","tokenCount":200}],
                  "responseTokensDetails":[{"modality":"AUDIO","tokenCount":300}]}}"""
        )
        assertEquals(2, msgs.size)
        val usage = (msgs[1] as LiveServerMessage.Usage).usage
        assertEquals(LiveUsage(1200, 300, 1500, promptAudioTokens = 200, promptTextTokens = 1000, responseAudioTokens = 300, responseTextTokens = 0), usage)
    }

    @Test
    fun `usage without a modality breakdown is not lost`() {
        val usage = LiveUsage.fromJson(
            Json.parseToJsonElement("""{"promptTokenCount":800,"responseTokenCount":120,"totalTokenCount":920}""").jsonObject
        )
        assertEquals(800, usage.promptTextTokens)
        assertEquals(120, usage.responseAudioTokens)
    }

    @Test
    fun `unknown frames parse to nothing`() {
        assertTrue(parse("""{"somethingNew":{}}""").isEmpty())
    }

    @Test
    fun `setup asks for audio, barge-in, transcripts, compression and resumption`() {
        val setup = LiveSetup.build(
            wireModelName = "gemini-3.8-live",
            systemInstruction = "be EMO",
            tools = listOf(PetTools.tool),
            voice = "Puck",
            resumptionHandle = "h-1",
            extras = false
        )["setup"]!!.jsonObject
        assertEquals("gemini-3.8-live", setup["model"]!!.jsonPrimitive.content)
        val gen = setup["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", gen["responseModalities"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("Puck", gen["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content)
        assertFalse(gen.containsKey("enableAffectiveDialog"))
        assertFalse(setup.containsKey("proactivity"))
        val rt = setup["realtimeInputConfig"]!!.jsonObject
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", rt["activityHandling"]!!.jsonPrimitive.content)
        assertEquals("START_SENSITIVITY_LOW", rt["automaticActivityDetection"]!!.jsonObject["startOfSpeechSensitivity"]!!.jsonPrimitive.content)
        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertEquals("h-1", setup["sessionResumption"]!!.jsonObject["handle"]!!.jsonPrimitive.content)
        assertEquals(LiveSetup.TRIGGER_TOKENS, setup["contextWindowCompression"]!!.jsonObject["triggerTokens"]!!.jsonPrimitive.int)
        assertTrue(setup["tools"]!!.jsonArray.single().jsonObject.containsKey("functionDeclarations"))
    }

    @Test
    fun `extras switch on affective dialog and proactive audio`() {
        val setup = LiveSetup.build("m", "s", emptyList(), "Puck", null, extras = true)["setup"]!!.jsonObject
        assertTrue(setup["generationConfig"]!!.jsonObject["enableAffectiveDialog"]!!.jsonPrimitive.boolean)
        assertTrue(setup["proactivity"]!!.jsonObject["proactiveAudio"]!!.jsonPrimitive.boolean)
        assertEquals(JsonObject(emptyMap()), setup["sessionResumption"])
        assertFalse(setup.containsKey("tools"))
    }

    @Test
    fun `client frames match the protocol`() {
        val audio = LiveClientMessages.audio("AAEC")["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        val text = LiveClientMessages.text("[hint]", turnComplete = false)["clientContent"]!!.jsonObject
        assertFalse(text["turnComplete"]!!.jsonPrimitive.boolean)
        val responses = LiveClientMessages.toolResponse(
            listOf(FunctionResponsePart("playMusic", JsonObject(mapOf("result" to kotlinx.serialization.json.JsonPrimitive("ok"))), "c1"))
        )["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray.single().jsonObject
        assertEquals("c1", responses["id"]!!.jsonPrimitive.content)
        assertEquals("playMusic", responses["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `text-voice setup has no mic config, transcribes output, compresses at the given tokens`() {
        val setup = LiveSetup.buildTextVoice(
            wireModelName = "gemini-3.8-live",
            systemInstruction = LiveVoices.READER_INSTRUCTION,
            tools = emptyList(),
            voice = "Puck",
            triggerTokens = LiveVoices.READER_TRIGGER,
            targetTokens = LiveVoices.READER_TARGET
        )["setup"]!!.jsonObject
        assertFalse(setup.containsKey("realtimeInputConfig"))
        assertFalse(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertFalse(setup.containsKey("tools"))
        val compression = setup["contextWindowCompression"]!!.jsonObject
        assertEquals(4000, compression["triggerTokens"]!!.jsonPrimitive.int)
        assertEquals(1000, compression["slidingWindow"]!!.jsonObject["targetTokens"]!!.jsonPrimitive.int)
        val gen = setup["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", gen["responseModalities"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("Puck", gen["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content)
        assertEquals(
            LiveVoices.READER_INSTRUCTION,
            setup["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun `two-turn text frame carries a user turn then a model turn`() {
        val content = LiveClientMessages.text("kitna door hai?", "Bas das minute.", turnComplete = false)["clientContent"]!!.jsonObject
        assertFalse(content["turnComplete"]!!.jsonPrimitive.boolean)
        val turns = content["turns"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "model"), turns.map { it["role"]!!.jsonPrimitive.content })
        assertEquals(
            listOf("kitna door hai?", "Bas das minute."),
            turns.map { it["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content }
        )
    }

    @Test
    fun `pinned live model goes first without duplicates`() {
        val chain = GeminiClient.liveAttempts(GeminiClient.VERTEX_LIVE_ATTEMPTS, "gemini-live-2.5-flash-native-audio")
        assertEquals("gemini-live-2.5-flash-native-audio", chain.first().model)
        assertEquals(listOf("gemini-live-2.5-flash-native-audio", "gemini-3.8-live"), chain.map { it.model })
        assertEquals(GeminiClient.VERTEX_LIVE_ATTEMPTS, GeminiClient.liveAttempts(GeminiClient.VERTEX_LIVE_ATTEMPTS, ""))
    }

    @Test
    fun `tool code the model spoke is cut from the transcript`() {
        val leaked = "गाड़ी चल रही है, पर गाने बजा देता हूँ।\n\n<tools>\n<tool_code>\nprint(playMusic(query='Kishore Kumar'))\n</tool_code>\n</tools>"
        assertEquals("गाड़ी चल रही है, पर गाने बजा देता हूँ।", GeminiLiveConversationEngine.spokenOnly(leaked))
        assertEquals("Chalo, ghar chalte hain!", GeminiLiveConversationEngine.spokenOnly("Chalo, ghar chalte hain! "))
        assertEquals("", GeminiLiveConversationEngine.spokenOnly("print(navigateTo(destination='home'))"))
    }
}
