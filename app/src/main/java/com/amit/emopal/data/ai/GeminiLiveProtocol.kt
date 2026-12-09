package com.amit.emopal.data.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/*
 * The Gemini Live wire protocol as this app uses it. Pure Kotlin on kotlinx.serialization, no
 * Android types (audio stays base64 here and is decoded by the engine), so it's covered by plain
 * JVM tests in GeminiLiveProtocolTest.
 */

/** Everything a server frame can carry. One frame can hold several (e.g. content + usage). */
sealed interface LiveServerMessage {
    data object SetupComplete : LiveServerMessage

    data class Content(
        /** Base64 16-bit PCM chunks at [OUTPUT_SAMPLE_RATE], in order. */
        val audioBase64: List<String> = emptyList(),
        val inputTranscript: String? = null,
        val outputTranscript: String? = null,
        /** The server's voice-activity detection heard the user over EMO: stop playback now. */
        val interrupted: Boolean = false,
        val generationComplete: Boolean = false,
        val turnComplete: Boolean = false
    ) : LiveServerMessage

    data class ToolCall(val calls: List<FunctionCallPart>) : LiveServerMessage

    /** The calls with these ids are void (usually because the user barged in): don't answer them. */
    data class ToolCallCancellation(val ids: List<String>) : LiveServerMessage

    /** The server will drop this connection soon; reconnect with the latest resumption handle. */
    data class GoAway(val timeLeft: String?) : LiveServerMessage

    data class ResumptionUpdate(val handle: String?, val resumable: Boolean) : LiveServerMessage

    data class Usage(val usage: LiveUsage) : LiveServerMessage

    /** Socket closed by the server or failed. Never sent for the client's own [GeminiLiveConnection.close]. */
    data class Closed(val code: Int, val reason: String, val error: Throwable?) : LiveServerMessage

    companion object {
        const val OUTPUT_SAMPLE_RATE = 24_000

        fun parse(json: JsonObject): List<LiveServerMessage> = buildList {
            if (json.containsKey("setupComplete")) add(SetupComplete)
            json.obj("serverContent")?.let { content ->
                val audio = content.obj("modelTurn")?.get("parts")?.let { it as? JsonArray }.orEmpty()
                    .mapNotNull { part ->
                        val data = (part as? JsonObject)?.obj("inlineData") ?: return@mapNotNull null
                        val mime = data.str("mimeType").orEmpty()
                        if (mime.isEmpty() || mime.startsWith("audio/")) data.str("data") else null
                    }
                add(
                    Content(
                        audioBase64 = audio,
                        inputTranscript = content.obj("inputTranscription")?.str("text"),
                        outputTranscript = content.obj("outputTranscription")?.str("text"),
                        interrupted = content.bool("interrupted"),
                        generationComplete = content.bool("generationComplete"),
                        turnComplete = content.bool("turnComplete")
                    )
                )
            }
            json.obj("toolCall")?.let { toolCall ->
                val calls = toolCall["functionCalls"]?.let { it as? JsonArray }.orEmpty().mapNotNull { raw ->
                    val call = raw as? JsonObject ?: return@mapNotNull null
                    FunctionCallPart(
                        name = call.str("name").orEmpty(),
                        args = call.obj("args") ?: JsonObject(emptyMap()),
                        id = call.str("id")
                    )
                }
                if (calls.isNotEmpty()) add(ToolCall(calls))
            }
            json.obj("toolCallCancellation")?.let { cancel ->
                val ids = cancel["ids"]?.let { it as? JsonArray }.orEmpty()
                    .mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                add(ToolCallCancellation(ids))
            }
            json.obj("goAway")?.let { add(GoAway(it.str("timeLeft"))) }
            json.obj("sessionResumptionUpdate")?.let {
                add(ResumptionUpdate(it.str("newHandle"), it.bool("resumable")))
            }
            json.obj("usageMetadata")?.let { add(Usage(LiveUsage.fromJson(it))) }
        }

        private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
        private fun JsonObject.str(key: String): String? =
            runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
        private fun JsonObject.bool(key: String): Boolean =
            runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull() == true
    }
}

/**
 * One `usageMetadata` report. Live sends these per model turn; [promptTokens] counts the whole
 * context the model read for that turn, which is why history size, not talk time, dominates cost.
 */
data class LiveUsage(
    val promptTokens: Int = 0,
    val responseTokens: Int = 0,
    val totalTokens: Int = 0,
    val promptAudioTokens: Int = 0,
    val promptTextTokens: Int = 0,
    val responseAudioTokens: Int = 0,
    val responseTextTokens: Int = 0,
    /** gemini-3.8-live thinks 50–450 tokens a turn (can't be turned down on this project, see
     *  LiveSetup). Not billed: the Vertex bill for 5–6 Dec 2026 charged reply text only. */
    val thoughtsTokens: Int = 0
) {
    operator fun plus(other: LiveUsage) = LiveUsage(
        promptTokens + other.promptTokens,
        responseTokens + other.responseTokens,
        totalTokens + other.totalTokens,
        promptAudioTokens + other.promptAudioTokens,
        promptTextTokens + other.promptTextTokens,
        responseAudioTokens + other.responseAudioTokens,
        responseTextTokens + other.responseTextTokens,
        thoughtsTokens + other.thoughtsTokens
    )

    companion object {
        fun fromJson(json: JsonObject): LiveUsage {
            fun int(key: String) = runCatching { json[key]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 0
            fun byModality(key: String): Map<String, Int> =
                (json[key] as? JsonArray).orEmpty().mapNotNull { raw ->
                    val o = raw as? JsonObject ?: return@mapNotNull null
                    val modality = runCatching { o["modality"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: return@mapNotNull null
                    modality to (runCatching { o["tokenCount"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 0)
                }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
            val prompt = byModality("promptTokensDetails")
            val response = byModality("responseTokensDetails").ifEmpty { byModality("candidatesTokensDetails") }
            val promptTokens = int("promptTokenCount")
            val responseTokens = int("responseTokenCount").takeIf { it > 0 } ?: int("candidatesTokenCount")
            return LiveUsage(
                promptTokens = promptTokens,
                responseTokens = responseTokens,
                totalTokens = int("totalTokenCount"),
                promptAudioTokens = prompt["AUDIO"] ?: 0,
                // Without a breakdown, treat the prompt as text: it's mostly history and instructions.
                promptTextTokens = prompt["TEXT"] ?: if (prompt.isEmpty()) promptTokens else 0,
                responseAudioTokens = response["AUDIO"] ?: if (response.isEmpty()) responseTokens else 0,
                responseTextTokens = response["TEXT"] ?: 0,
                thoughtsTokens = int("thoughtsTokenCount")
            )
        }
    }
}

/** Voice-activity tuning for the car: see [LiveSetup.build]. */
data class LiveVadConfig(
    /** LOW: road and AC noise must be clearly speech-like before it counts as the driver talking. */
    val startSensitivity: String = "START_SENSITIVITY_LOW",
    /** HIGH: end the driver's turn promptly, which is most of the speech-end-to-first-sound time. */
    val endSensitivity: String = "END_SENSITIVITY_HIGH",
    val prefixPaddingMs: Int = 160,
    /** Long enough for a mid-sentence Hinglish pause ("matlab... ghar ka route"), short enough to feel quick. */
    val silenceDurationMs: Int = 550
)

object LiveSetup {
    /** Compress history past this many tokens down to [TARGET_TOKENS]: the biggest cost lever. */
    const val TRIGGER_TOKENS = 24_000
    const val TARGET_TOKENS = 12_000

    /**
     * The first frame of every Live session.
     *
     * - Native audio both ways, one prebuilt voice; no `languageCode`, so the model follows the
     *   speaker across Hindi, English and Hinglish instead of being pinned to one.
     * - Barge-in on: `START_OF_ACTIVITY_INTERRUPTS`, with [LiveVadConfig] tuned for cabin noise.
     *   Safe now because the mic runs through the platform's echo canceller (see
     *   [com.amit.emopal.data.media.LiveMicrophone]); without one, the engine gates the mic
     *   while EMO talks instead.
     * - Both transcriptions on: the face UI shows what was heard and said, and the proof
     *   harness logs them per turn.
     * - Context-window compression and session resumption, so a long drive neither hits the
     *   15-minute audio-session cap nor rereads an ever-growing history every turn.
     * - [extras]: affective dialog and proactive audio, which only the 2.5 native-audio model
     *   needs requested (`gemini-3.8-live` has proactive audio built in).
     */
    fun build(
        wireModelName: String,
        systemInstruction: String,
        tools: List<Tool>,
        voice: String,
        resumptionHandle: String?,
        extras: Boolean,
        vad: LiveVadConfig = LiveVadConfig()
    ): JsonObject = buildJsonObject {
        put("setup", buildJsonObject {
            put("model", wireModelName)
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("AUDIO")) })
                put("speechConfig", buildJsonObject {
                    put("voiceConfig", buildJsonObject {
                        put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voice) })
                    })
                })
                if (extras) put("enableAffectiveDialog", true)
                // No thinkingConfig: Vertex rejects it for gemini-3.8-live on this project
                // ("not allowlisted to customize the thinking level", close 1007, 2026-12-05).
            })
            if (extras) put("proactivity", buildJsonObject { put("proactiveAudio", true) })
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", systemInstruction) }) })
            })
            if (tools.isNotEmpty()) put("tools", JsonArray(tools.map { it.toJson() }))
            put("realtimeInputConfig", buildJsonObject {
                put("automaticActivityDetection", buildJsonObject {
                    put("disabled", false)
                    put("startOfSpeechSensitivity", vad.startSensitivity)
                    put("endOfSpeechSensitivity", vad.endSensitivity)
                    put("prefixPaddingMs", vad.prefixPaddingMs)
                    put("silenceDurationMs", vad.silenceDurationMs)
                })
                put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
            })
            put("inputAudioTranscription", JsonObject(emptyMap()))
            put("outputAudioTranscription", JsonObject(emptyMap()))
            put("sessionResumption", buildJsonObject { resumptionHandle?.let { put("handle", it) } })
            put("contextWindowCompression", buildJsonObject {
                put("triggerTokens", TRIGGER_TOKENS)
                put("slidingWindow", buildJsonObject { put("targetTokens", TARGET_TOKENS) })
            })
        })
    }

    /**
     * Setup for a Live session driven by text (the phone's recogniser hears the driver), that
     * answers in audio: [LiveVoiceSession]. Same as [build] but with no mic: no
     * `realtimeInputConfig` and no `inputAudioTranscription`. Output transcription stays on, as
     * the record of what EMO said. Compression is per session: the reader keeps almost no history.
     */
    fun buildTextVoice(
        wireModelName: String,
        systemInstruction: String,
        tools: List<Tool>,
        voice: String,
        triggerTokens: Int,
        targetTokens: Int
    ): JsonObject = buildJsonObject {
        put("setup", buildJsonObject {
            put("model", wireModelName)
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("AUDIO")) })
                put("speechConfig", buildJsonObject {
                    put("voiceConfig", buildJsonObject {
                        put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voice) })
                    })
                })
            })
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", systemInstruction) }) })
            })
            if (tools.isNotEmpty()) put("tools", JsonArray(tools.map { it.toJson() }))
            put("outputAudioTranscription", JsonObject(emptyMap()))
            put("contextWindowCompression", buildJsonObject {
                put("triggerTokens", triggerTokens)
                put("slidingWindow", buildJsonObject { put("targetTokens", targetTokens) })
            })
        })
    }
}
