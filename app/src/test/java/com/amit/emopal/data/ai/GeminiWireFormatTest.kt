package com.amit.emopal.data.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GeminiWireFormatTest {

    @Test
    fun `a configured proxy wins and authenticates with the app key`() {
        val proxy = GeminiClient.resolveBackend("k", useVertex = true, proxyUrl = "https://p.run.app/", proxyKey = "s")
        assertTrue(proxy is GeminiBackend.VertexProxy)
        assertEquals("https://p.run.app/v1/models/gemini-2.5-flash:generateContent", proxy.generateContentUrl("gemini-2.5-flash"))
        assertEquals("x-emo-key", proxy.authHeader)
        assertEquals("x-goog-api-key", GeminiClient.resolveBackend("k", useVertex = true).authHeader)
    }

    @Test
    fun `backend selection follows the script's client modes`() {
        assertTrue(GeminiClient.resolveBackend("k", useVertex = false) is GeminiBackend.DeveloperApi)
        assertTrue(GeminiClient.resolveBackend("k", useVertex = true) is GeminiBackend.VertexApiKey)
        assertEquals(
            "https://aiplatform.googleapis.com/v1beta1/publishers/google/models/gemini-2.5-flash:generateContent",
            GeminiBackend.VertexApiKey("k").generateContentUrl("gemini-2.5-flash")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            GeminiBackend.DeveloperApi("k").generateContentUrl("gemini-2.5-flash")
        )
        for (vertex in listOf(true, false)) {
            try {
                GeminiClient.resolveBackend("  ", useVertex = vertex)
                fail("blank key must not resolve (vertex=$vertex)")
            } catch (e: GeminiConfigException) {
                assertFalse(GeminiClient.shouldFallback(e))
            }
        }
    }

    @Test
    fun `thinking config is chosen per model generation`() {
        fun thinking(model: String) =
            GeminiClient.buildRequestBody(model, listOf(content { text("hi") }))["generationConfig"]!!
                .jsonObject["thinkingConfig"]?.jsonObject
        assertNull(thinking("gemini-2.0-flash"))
        assertEquals("0", thinking("gemini-2.5-flash")!!["thinkingBudget"]!!.jsonPrimitive.content)
        assertEquals("LOW", thinking("gemini-3.8-flash")!!["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals("0", thinking("gemini-3.5-flash-lite")!!["thinkingBudget"]!!.jsonPrimitive.content)
        assertNull(thinking("gemini-3.5-flash-lite")!!["thinkingLevel"])
        assertEquals("LOW", thinking("gemini-3.1-flash-lite")!!["thinkingLevel"]!!.jsonPrimitive.content)
    }

    @Test
    fun `appended history follows the preamble at the head of the next request`() = kotlinx.coroutines.test.runTest {
        val sent = mutableListOf<List<Content>>()
        val chat = GeminiChat(
            generate = { contents, _ ->
                sent += contents
                "m" to GenerateContentResponse.fromJson(
                    Json.parseToJsonElement(
                        """{"candidates":[{"content":{"role":"model","parts":[{"text":"ok"}]}}]}"""
                    ).jsonObject
                )
            },
            chain = GeminiClient.LITE_CHAIN,
            preamble = listOf(content { text("THIS SESSION notes") })
        )
        chat.appendHistory("hi", "hello")
        chat.send("next")
        val body = GeminiClient.buildRequestBody("gemini-3.5-flash-lite", sent.single())
        val turns = body["contents"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "user", "model", "user"), turns.map { it["role"]!!.jsonPrimitive.content })
        assertEquals(
            listOf("THIS SESSION notes", "hi", "hello", "next"),
            turns.map { it["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content }
        )
    }

    @Test
    fun `lite chains`() {
        assertEquals(listOf("gemini-3.5-flash-lite"), GeminiClient.LITE_CHAIN)
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash"), GeminiClient.PRIORITY_CHAIN)
    }

    @Test
    fun `an audio request asks for the voice and leaves thinking alone`() {
        val config = GeminiClient.buildRequestBody(
            "gemini-3.8-flash", listOf(content { text("hi") }),
            audioVoice = "Puck", audioLanguageCode = "hi-IN"
        )["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", config["responseModalities"]!!.jsonArray.single().jsonPrimitive.content)
        val speech = config["speechConfig"]!!.jsonObject
        assertEquals("hi-IN", speech["languageCode"]!!.jsonPrimitive.content)
        assertEquals(
            "Puck",
            speech["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        )
        assertNull(config["thinkingConfig"])
    }

    @Test
    fun `tools declare every parameter as required and omit empty parameters`() {
        val tool = Tool.functionDeclarations(
            listOf(
                FunctionDeclaration("play", "Play", mapOf("query" to Schema.string("What"))),
                FunctionDeclaration("pause", "Pause", emptyMap())
            )
        )
        val body = GeminiClient.buildRequestBody("gemini-2.5-flash", listOf(content { text("x") }), tools = listOf(tool))
        val decls = body["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!.jsonArray
        val play = decls[0].jsonObject["parameters"]!!.jsonObject
        assertEquals("OBJECT", play["type"]!!.jsonPrimitive.content)
        assertEquals("STRING", play["properties"]!!.jsonObject["query"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("query"), play["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertNull(decls[1].jsonObject["parameters"])
    }

    @Test
    fun `a function call round-trips into history with its thought signature intact`() {
        val raw = """
            {"candidates":[{"content":{"role":"model","parts":[
              {"functionCall":{"name":"playMusic","args":{"query":"lofi"},"id":"c1"},"thoughtSignature":"sig=="}
            ]},"finishReason":"STOP"}],
             "usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3,"totalTokenCount":13,"thoughtsTokenCount":2}}
        """.trimIndent()
        val response = GenerateContentResponse.fromJson(Json.parseToJsonElement(raw).jsonObject)
        val call = response.functionCalls.single()
        assertEquals("playMusic", call.name)
        assertEquals("lofi", call.args["query"]!!.jsonPrimitive.content)
        assertEquals("c1", call.id)
        assertNull(response.text)
        assertEquals(2, response.usageMetadata!!.thoughtsTokenCount)

        val echoed = response.content!!.toJson()["parts"]!!.jsonArray.single().jsonObject
        assertEquals("sig==", echoed["thoughtSignature"]!!.jsonPrimitive.content)

        val reply = FunctionResponsePart(call.name, JsonObject(mapOf("result" to JsonPrimitive("ok"))), call.id).toJson()
        assertEquals("c1", reply["functionResponse"]!!.jsonObject["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `reply text skips thought parts`() {
        val raw = """{"candidates":[{"content":{"role":"model","parts":[
            {"text":"thinking...","thought":true},{"text":"Hello"},{"text":" there"}]}}]}"""
        assertEquals("Hello there", GenerateContentResponse.fromJson(Json.parseToJsonElement(raw).jsonObject).text)
    }

    @Test
    fun `API errors carry code and status so the fallback rules match them`() {
        val busy = GeminiApiException.from(429, """{"error":{"code":429,"message":"Quota exceeded","status":"RESOURCE_EXHAUSTED"}}""")
        assertEquals("429 RESOURCE_EXHAUSTED: Quota exceeded", busy.message)
        assertTrue(GeminiClient.isCapacityError(busy))

        val missing = GeminiApiException.from(404, """{"error":{"code":404,"message":"Publisher Model `x` was not found","status":"NOT_FOUND"}}""")
        assertTrue(GeminiClient.shouldFallback(missing))
        assertFalse(GeminiClient.isCapacityError(missing))

        val bad = GeminiApiException.from(400, """{"error":{"code":400,"message":"Invalid JSON payload","status":"INVALID_ARGUMENT"}}""")
        assertFalse(GeminiClient.shouldFallback(bad))

        val auth = GeminiApiException.from(403, """{"error":{"code":403,"message":"API key not valid","status":"PERMISSION_DENIED"}}""")
        assertFalse(GeminiClient.shouldFallback(auth))
    }

    @Test
    fun `tool history without signatures gets the placeholder for 3x models only`() {
        val history = listOf(
            content { text("play lofi") },
            Content("model", listOf(FunctionCallPart("playMusic", mapOf("query" to JsonPrimitive("lofi"))))),
            content { part(FunctionResponsePart("playMusic", JsonObject(mapOf("result" to JsonPrimitive("ok"))))) }
        )
        fun modelPart(model: String) = GeminiClient.buildRequestBody(model, history)["contents"]!!.jsonArray[1]
            .jsonObject["parts"]!!.jsonArray.single().jsonObject
        assertEquals(
            GeminiClient.PLACEHOLDER_THOUGHT_SIGNATURE,
            modelPart("gemini-3.1-flash-lite")["thoughtSignature"]!!.jsonPrimitive.content
        )
        assertNull(modelPart("gemini-2.5-flash")["thoughtSignature"])
    }
}
