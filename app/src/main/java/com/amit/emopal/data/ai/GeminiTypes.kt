package com.amit.emopal.data.ai

import android.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * The slice of the Gemini REST API (`generateContent`, identical on the Developer API and Vertex)
 * this app uses, as plain Kotlin types — what `google.genai.types` is to the Python script. Wire
 * format is the API's own camelCase JSON. Names mirror the shapes the engines were already written
 * against, so call sites read the same as before.
 */

/** One turn of a conversation: "user" (prompts and function responses) or "model". */
class Content(val role: String, val parts: List<Part>) {
    fun toJson(): JsonObject = buildJsonObject {
        put("role", role)
        put("parts", JsonArray(parts.map { it.toJson() }))
    }

    class Builder(private val role: String) {
        private val parts = mutableListOf<Part>()
        fun text(text: String) = apply { parts += TextPart(text) }
        fun inlineData(bytes: ByteArray, mimeType: String) = apply { parts += InlineDataPart(bytes, mimeType) }
        fun part(part: Part) = apply { parts += part }
        fun build() = Content(role, parts.toList())
    }

    companion object {
        /** Parses a model turn exactly as returned, so it round-trips unchanged into history. */
        fun fromJson(json: JsonObject): Content = Content(
            role = json["role"]?.jsonPrimitive?.contentOrNull ?: "model",
            parts = json["parts"]?.jsonArray?.map { Part.fromJson(it.jsonObject) }.orEmpty()
        )
    }
}

fun content(role: String = "user", init: Content.Builder.() -> Unit): Content =
    Content.Builder(role).apply(init).build()

sealed class Part {
    abstract fun toJson(): JsonObject

    companion object {
        fun fromJson(json: JsonObject): Part {
            val signature = json["thoughtSignature"]?.jsonPrimitive?.contentOrNull
            json["functionCall"]?.jsonObject?.let { call ->
                return FunctionCallPart(
                    name = call["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    args = call["args"]?.jsonObject ?: JsonObject(emptyMap()),
                    id = call["id"]?.jsonPrimitive?.contentOrNull,
                    raw = json
                )
            }
            json["inlineData"]?.jsonObject?.let { data ->
                return InlineDataPart(
                    inlineData = Base64.decode(data["data"]?.jsonPrimitive?.contentOrNull.orEmpty(), Base64.DEFAULT),
                    mimeType = data["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    raw = json
                )
            }
            json["text"]?.jsonPrimitive?.contentOrNull?.let { text ->
                return TextPart(
                    text = text,
                    isThought = json["thought"]?.jsonPrimitive?.booleanOrNull == true,
                    thoughtSignature = signature,
                    raw = json
                )
            }
            return OpaquePart(json)
        }
    }
}

/**
 * Every part parsed from a response keeps its [raw] JSON and is sent back verbatim. That's what
 * carries `thoughtSignature` (and anything else the API adds later) back into history — Gemini 3
 * rejects a function-calling history that's lost them.
 */
class TextPart(
    val text: String,
    val isThought: Boolean = false,
    val thoughtSignature: String? = null,
    private val raw: JsonObject? = null
) : Part() {
    override fun toJson(): JsonObject = raw ?: buildJsonObject { put("text", text) }
}

class InlineDataPart(
    val inlineData: ByteArray,
    val mimeType: String,
    private val raw: JsonObject? = null
) : Part() {
    override fun toJson(): JsonObject = raw ?: buildJsonObject {
        put("inlineData", buildJsonObject {
            put("mimeType", mimeType)
            put("data", Base64.encodeToString(inlineData, Base64.NO_WRAP))
        })
    }
}

class FunctionCallPart(
    val name: String,
    val args: Map<String, JsonElement>,
    val id: String? = null,
    private val raw: JsonObject? = null
) : Part() {
    override fun toJson(): JsonObject = raw ?: buildJsonObject {
        put("functionCall", buildJsonObject {
            put("name", name)
            put("args", JsonObject(args))
            id?.let { put("id", it) }
        })
    }
}

/** The app's answer to a [FunctionCallPart]; [id] echoes the call's own when it had one. */
class FunctionResponsePart(
    val name: String,
    val response: JsonObject,
    val id: String? = null
) : Part() {
    override fun toJson(): JsonObject = buildJsonObject {
        put("functionResponse", buildJsonObject {
            put("name", name)
            put("response", response)
            id?.let { put("id", it) }
        })
    }
}

/** A part type this app doesn't model, kept only so it can be echoed back untouched. */
class OpaquePart(private val raw: JsonObject) : Part() {
    override fun toJson(): JsonObject = raw
}

// ── Tools ─────────────────────────────────────────────────────────────────────────────────────

class Schema private constructor(private val json: JsonObject) {
    fun toJson(): JsonObject = json

    companion object {
        fun string(description: String) = Schema(buildJsonObject {
            put("type", "STRING"); put("description", description)
        })
        fun integer(description: String) = Schema(buildJsonObject {
            put("type", "INTEGER"); put("description", description)
        })
    }
}

/** Every parameter is required unless named in [optionalParameters]. */
class FunctionDeclaration(
    val name: String,
    val description: String,
    val parameters: Map<String, Schema>,
    val optionalParameters: List<String> = emptyList()
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        if (parameters.isNotEmpty()) {
            put("parameters", buildJsonObject {
                put("type", "OBJECT")
                put("properties", JsonObject(parameters.mapValues { it.value.toJson() }))
                put("required", buildJsonArray {
                    parameters.keys.filterNot { it in optionalParameters }.forEach { add(JsonPrimitive(it)) }
                })
            })
        }
    }
}

class Tool private constructor(private val json: JsonObject) {
    fun toJson(): JsonObject = json

    companion object {
        fun functionDeclarations(declarations: List<FunctionDeclaration>) = Tool(buildJsonObject {
            put("functionDeclarations", JsonArray(declarations.map { it.toJson() }))
        })

        /** Google Search grounding — the answer cites the pages it came from, see
         *  [GenerateContentResponse.groundingSources]. Can't share a request with function
         *  declarations. */
        fun googleSearch() = Tool(buildJsonObject { put("googleSearch", JsonObject(emptyMap())) })
    }
}

// ── Response ──────────────────────────────────────────────────────────────────────────────────

class UsageMetadata(
    val promptTokenCount: Int?,
    val candidatesTokenCount: Int?,
    val totalTokenCount: Int?,
    val thoughtsTokenCount: Int?,
    val cachedContentTokenCount: Int?
)

class GenerateContentResponse(
    /** The first candidate's turn, null when the model returned nothing (e.g. blocked). */
    val content: Content?,
    val finishReason: String?,
    val blockReason: String?,
    val usageMetadata: UsageMetadata?,
    /** (title, url) of each web page a [Tool.googleSearch] answer was grounded in, in order. */
    val groundingSources: List<Pair<String, String>> = emptyList()
) {
    private val parts: List<Part> get() = content?.parts.orEmpty()

    /** All non-thought text, joined — what `response.text` is in google-genai. Null if none. */
    val text: String?
        get() = parts.filterIsInstance<TextPart>().filterNot { it.isThought }
            .takeIf { it.isNotEmpty() }?.joinToString("") { it.text }

    val functionCalls: List<FunctionCallPart> get() = parts.filterIsInstance<FunctionCallPart>()

    val inlineDataParts: List<InlineDataPart> get() = parts.filterIsInstance<InlineDataPart>()

    companion object {
        fun fromJson(json: JsonObject): GenerateContentResponse {
            val candidate = json["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            val usage = json["usageMetadata"]?.jsonObject
            fun usageInt(key: String) = usage?.get(key)?.jsonPrimitive?.intOrNull
            return GenerateContentResponse(
                content = candidate?.get("content")?.jsonObject?.let { Content.fromJson(it) },
                finishReason = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull,
                blockReason = json["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.contentOrNull,
                groundingSources = candidate?.get("groundingMetadata")?.jsonObject
                    ?.get("groundingChunks")?.jsonArray
                    ?.mapNotNull { chunk ->
                        val web = (chunk as? JsonObject)?.get("web")?.jsonObject ?: return@mapNotNull null
                        val uri = web["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        (web["title"]?.jsonPrimitive?.contentOrNull ?: uri) to uri
                    }
                    .orEmpty(),
                usageMetadata = usage?.let {
                    UsageMetadata(
                        promptTokenCount = usageInt("promptTokenCount"),
                        candidatesTokenCount = usageInt("candidatesTokenCount"),
                        totalTokenCount = usageInt("totalTokenCount"),
                        thoughtsTokenCount = usageInt("thoughtsTokenCount"),
                        cachedContentTokenCount = usageInt("cachedContentTokenCount")
                    )
                }
            )
        }
    }
}
