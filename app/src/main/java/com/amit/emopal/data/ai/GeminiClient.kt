package com.amit.emopal.data.ai

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.ports.ProxyAuth
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * The one and only way this app talks to Gemini. Kotlin port of the backend's `gemini_client.py`
 * ("resilient Gemini client with automatic model fallback"), calling the Gemini REST API directly
 * with an API key — the same direct integration google-genai does, no Firebase in between.
 *
 * **Every Gemini call goes through here** — one-shot prompts ([generate], [generateJson],
 * [generateWithImage]), multi-turn chat with tools ([startChat]) and native-voice synthesis
 * ([generateAudio]). The `checkGeminiCallSites` task in `app/build.gradle.kts` fails the build if
 * anything else talks to a Gemini endpoint or pulls Firebase back in. A new Gemini feature adds a
 * method here (or reuses [generate] with a prompt) instead of making its own requests.
 *
 * **Backend and auth** — the script's `_build_client_kwargs`, read from `local.properties` under
 * the script's own env-var names:
 * - `GOOGLE_GENAI_USE_VERTEXAI=true` (or `GOOGLE_GENAI_USE_ENTERPRISE`) + `GOOGLE_API_KEY` →
 *   **Vertex AI, API-key mode** (`aiplatform.googleapis.com`).
 * - `GOOGLE_API_KEY` (or `GEMINI_API_KEY`) alone → **Gemini Developer API**
 *   (`generativelanguage.googleapis.com`).
 * - The script's third mode, Vertex with project/location + ADC, needs gcloud credentials a
 *   phone doesn't have, so it isn't offered; Vertex here is API-key mode only.
 * The key ships inside the APK. Every request carries `X-Android-Package` / `X-Android-Cert`, so a
 * key restricted to this app's package + signing cert in Cloud Console is useless to anyone who
 * extracts it.
 *
 * What it keeps from the Python original, deliberately:
 * - **Fallback chain** ([MODEL_FALLBACKS]): a quota/rate-limit/overload/missing-model error on
 *   one model moves on to the next; anything else (bad request, blocked prompt, auth) is
 *   rethrown immediately, since another model wouldn't fix it.
 * - **Thinking off, or as low as the model allows** ([thinkingConfigFor]) — billed as output
 *   tokens, and here it's also latency the driver sits through.
 * - **Two layers of deadline**: a per-attempt transport timeout (OkHttp `callTimeout`) plus a
 *   coroutine [withTimeout] guard that cancels the HTTP call, and a total budget across the chain
 *   so several hung models can't cost several full timeouts in series.
 * - **Busy backoff**: when a whole pass failed *only* on capacity, wait (exponential, jittered)
 *   and walk the chain again, bounded by [GeminiCallPolicy.busyRetryRounds] and the budget.
 * - **Cancellation passes straight through** — a cancelled caller never costs another model call.
 * - **Usage tracking** per model ([usage]).
 *
 * What it drops: the Cloud Logging writer (server-only) — debug events go to Logcat, metadata
 * only, never prompt or reply text.
 */
@Singleton
class GeminiClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val proxyAuth: ProxyAuth
) {

    /** Tests point the client at a MockWebServer. */
    @Volatile internal var backendOverride: GeminiBackend? = null

    /** Tests: package name and cert in place of the Context's. */
    @Volatile internal var identityOverride: Pair<String, String?>? = null

    private val backend: GeminiBackend get() = backendOverride ?: resolvedBackend

    private val resolvedBackend: GeminiBackend by lazy {
        resolveBackend(
            apiKey = BuildConfig.GOOGLE_API_KEY.ifBlank { BuildConfig.GEMINI_API_KEY },
            useVertex = BuildConfig.GOOGLE_GENAI_USE_VERTEXAI,
            proxyUrl = BuildConfig.VERTEX_PROXY_URL,
            proxyKey = BuildConfig.VERTEX_PROXY_KEY
        ).also { Log.i(TAG, "Gemini client initialized using ${it.description}") }
    }

    private val androidCert: String? by lazy { signingCertSha1(context) }

    private val http = OkHttpClient()

    private val usageLock = Any()
    private val usageByModel = mutableMapOf<String, ModelUsage>()

    /** Which backend the configured key resolved to — `describe_llm_backend()` from the script. */
    fun describeBackend(): String = runCatching { backend.description }
        .getOrElse { "unconfigured (${it.message})" }

    // ── One-shot prompts ──────────────────────────────────────────────────────────────────────

    /** `generate()` from the script: a prompt in, text out, with model fallback. */
    suspend fun generate(
        prompt: String,
        systemInstruction: String? = null,
        temperature: Float = 0.3f,
        maxTokens: Int = 4096,
        responseMimeType: String? = null,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "unknown"
    ): String = generateContent(
        contents = listOf(content { text(prompt) }),
        systemInstruction = systemInstruction,
        temperature = temperature,
        maxTokens = maxTokens,
        responseMimeType = responseMimeType,
        policy = policy,
        caller = caller
    ).text.orEmpty()

    /** `generate_json()` from the script: JSON only, with any stray markdown fences stripped. */
    suspend fun generateJson(
        prompt: String,
        systemInstruction: String? = null,
        temperature: Float = 0.1f,
        maxTokens: Int = 4096,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "unknown"
    ): String {
        val jsonSystem = (systemInstruction.orEmpty()) +
            "\nIMPORTANT: Return ONLY valid JSON. No markdown fences, no explanation, no preamble."
        val raw = generate(prompt, jsonSystem, temperature, maxTokens, "application/json", policy, caller)
        return raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    }

    /** `generate_with_image()` from the script: a PNG plus a prompt, non-lite models first. */
    suspend fun generateWithImage(
        prompt: String,
        image: Bitmap,
        systemInstruction: String? = null,
        temperature: Float = 0.1f,
        maxTokens: Int = 1000,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "unknown"
    ): String {
        val png = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val vision = MODEL_FALLBACKS.filterNot { "lite" in it } + MODEL_FALLBACKS.filter { "lite" in it }
        return generateContent(
            contents = listOf(content { inlineData(png, "image/png"); text(prompt) }),
            systemInstruction = systemInstruction,
            temperature = temperature,
            maxTokens = maxTokens,
            chain = vision,
            policy = policy,
            caller = caller
        ).text.orEmpty()
    }

    // ── Chat with tools ───────────────────────────────────────────────────────────────────────

    /** A multi-turn conversation whose every turn goes through the same fallback chain. */
    fun startChat(
        systemInstruction: String,
        tools: List<Tool>? = null,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "chat",
        chain: List<String> = MODEL_FALLBACKS,
        /** Turns placed before the conversation (e.g. the session facts), kept out of the system
         *  instruction so that stays identical across sessions and its cache prefix is shared. */
        preamble: List<Content> = emptyList(),
        /** Start each turn at the model that last answered (see [GeminiChat]); false: always at the head. */
        stickyChain: Boolean = true
    ): GeminiChat = GeminiChat(
        generate = { contents, chainNow ->
            generateContentOnChain(
                contents = contents,
                systemInstruction = systemInstruction,
                tools = tools,
                chain = chainNow,
                policy = policy,
                caller = caller
            )
        },
        chain = chain,
        preamble = preamble,
        stickyChain = stickyChain
    )

    // ── Gemini Live (native audio over a WebSocket) ───────────────────────────────────────────

    /** Whether this backend can open a Live session at all (Vertex API-key mode can't). */
    fun supportsLive(): Boolean = runCatching { backend.liveEndpoint() != null }.getOrDefault(false)

    /**
     * Opens a Gemini Live session: connects, sends the setup [setupFor] builds for each model in
     * turn, and returns the first connection whose setup the server accepted. A model the backend
     * doesn't serve fails as a closed socket during setup, not a clear error, so that's treated
     * like the REST chain treats a 404: try the next one. [GeminiLiveUnavailableException] once
     * every attempt has failed, which the router turns into a fallback to the hybrid engine.
     *
     * [resumeModel] pins a reconnect to the model the session was already on: a resumption
     * handle is only valid for the model that issued it.
     */
    suspend fun openLive(
        setupFor: (attempt: LiveAttempt, wireModelName: String) -> JsonObject,
        resumeModel: String? = null,
        caller: String = "live"
    ): GeminiLiveConnection {
        val endpoint = backend.liveEndpoint()
            ?: throw GeminiLiveUnavailableException("${backend.description} has no Live endpoint")
        val attempts = if (resumeModel != null) {
            endpoint.attempts.filter { it.model == resumeModel }.ifEmpty { listOf(LiveAttempt(resumeModel, extras = false)) }
        } else endpoint.attempts
        var lastError: Throwable? = null
        var refreshedOnce = false
        var forceNextToken = false
        var index = 0
        while (index < attempts.size) {
            val attempt = attempts[index]
            val started = System.nanoTime()
            val forceToken = forceNextToken
            forceNextToken = false
            try {
                val connection = GeminiLiveConnection.connect(
                    client = liveHttp,
                    url = endpoint.url,
                    headers = liveHeaders(endpoint, forceRefresh = forceToken) + androidHeaders(),
                    model = attempt.model,
                    setup = setupFor(attempt, endpoint.wireModelName(attempt.model)),
                    setupTimeoutMs = LIVE_SETUP_TIMEOUT_MS
                )
                Log.i(TAG, "$caller: Live session on ${attempt.model} (extras=${attempt.extras}) ready in ${(System.nanoTime() - started) / 1_000_000}ms via ${backend.description}")
                return connection
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is LiveUpgradeRejectedException && backend is GeminiBackend.VertexProxy) {
                    // The upgrade refusal carries no body; the proxy's gate gives each status one meaning.
                    when (e.code) {
                        // Suspended only if the account confirms it; otherwise an ordinary failure (fallback).
                        403 -> if (proxyAuth.confirmSuspended()) throw AccountSuspendedException() else {
                            Log.w(TAG, "$caller: Live upgrade got 403 but the account isn't suspended; falling back")
                            lastError = e
                            break // the proxy's gate refuses every model alike
                        }
                        429 -> throw MonthlyLimitException()
                        401 -> if (!refreshedOnce) {
                            // One retry with a refreshed token on the same model: it doesn't use up an attempt.
                            refreshedOnce = true
                            forceNextToken = true
                            Log.i(TAG, "$caller: Live upgrade got 401, retrying with a refreshed token")
                            continue
                        }
                    }
                }
                Log.w(TAG, "$caller: Live setup failed on ${attempt.model} (extras=${attempt.extras}): ${e.message}")
                lastError = e
                // On-device 2026-12-06, after a Wi-Fi switch: three 8 s timeouts in a row kept the
                // driver waiting 24 s for the fallback. A dead network fails every model alike.
                if (e is LiveNetworkException) break
            }
            index++
        }
        throw GeminiLiveUnavailableException("No Live model accepted the session", lastError)
    }

    /**
     * One row of fleet telemetry (counts and timings only) to the proxy's `/v1/telemetry`, which
     * streams it into BigQuery. Best-effort: false with no proxy configured or on any failure.
     */
    suspend fun postTelemetry(row: JsonObject): Boolean {
        val proxy = runCatching { backend }.getOrNull() as? GeminiBackend.VertexProxy ?: return false
        val bearer = runCatching { proxyBearer() }.getOrNull()
        if (bearer == null && !proxyAuth.allowKeyOnly) return false
        val first = sendTelemetry(proxy, row, bearer)
        if (first != 401) return first == 200
        val fresh = runCatching { proxyAuth.bearer(forceRefresh = true) }.getOrNull() ?: return false
        return sendTelemetry(proxy, row, fresh) == 200
    }

    /** One telemetry POST: the HTTP status, or null on any failure. */
    private suspend fun sendTelemetry(proxy: GeminiBackend.VertexProxy, row: JsonObject, bearer: String?): Int? {
        val request = Request.Builder()
            .url(proxy.telemetryUrl())
            .header(proxy.authHeader, proxy.apiKey)
            .apply { bearer?.let { header("Authorization", "Bearer $it") } }
            .post(row.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return runCatching {
            suspendCancellableCoroutine<Int?> { cont ->
                val call = http.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
                    override fun onResponse(call: Call, response: Response) {
                        response.use { if (cont.isActive) cont.resume(it.code) }
                    }
                })
            }
        }.getOrNull()
    }

    /**
     * The proxy's remote plan-limit overrides (`/v1/plan-limits`) as raw JSON; null with no proxy
     * configured, on a non-200, or on any failure.
     */
    suspend fun fetchPlanLimits(): String? {
        val proxy = runCatching { backend }.getOrNull() as? GeminiBackend.VertexProxy ?: return null
        val request = Request.Builder()
            .url(proxy.planLimitsUrl())
            .header(proxy.authHeader, proxy.apiKey)
            .get()
            .build()
        return runCatching {
            suspendCancellableCoroutine<String?> { cont ->
                val call = http.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
                    override fun onResponse(call: Call, response: Response) {
                        response.use {
                            val body = if (it.code == 200) runCatching { it.body?.string() }.getOrNull() else null
                            if (cont.isActive) cont.resume(body)
                        }
                    }
                })
            }
        }.getOrNull()
    }

    private fun androidHeaders(): Map<String, String> = buildMap {
        put("X-Android-Package", identityOverride?.first ?: context.packageName)
        (identityOverride?.second ?: if (identityOverride == null) androidCert else null)?.let { put("X-Android-Cert", it) }
    }

    /**
     * The ID token for a proxy request. Null only in the debug bypass (key-only requests); signed
     * out otherwise throws [NotSignedInException] before anything is sent. Never logged.
     */
    private suspend fun proxyBearer(forceRefresh: Boolean = false): String? {
        val token = proxyAuth.bearer(forceRefresh)
        if (token == null && !proxyAuth.allowKeyOnly) throw NotSignedInException()
        return token
    }

    /** The Live upgrade's headers: the endpoint's own plus, on the proxy, the bearer token. */
    internal suspend fun liveHeaders(endpoint: LiveEndpoint, forceRefresh: Boolean): Map<String, String> {
        if (backend !is GeminiBackend.VertexProxy) return endpoint.headers
        val token = proxyBearer(forceRefresh) ?: return endpoint.headers
        return endpoint.headers + ("Authorization" to "Bearer $token")
    }

    /** No read timeout: a Live socket sits quiet between turns. Pings keep NAT and Cloud Run's
     *  idle tracking from dropping it, and surface a dead network within ~2 intervals. */
    private val liveHttp: OkHttpClient by lazy {
        http.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    // ── Native voice ──────────────────────────────────────────────────────────────────────────

    /**
     * Speaks [text] in Gemini's own voice: 16-bit mono 24kHz PCM, or null if no model produced
     * audio. Only [AUDIO_MODEL_FALLBACKS] — the Flash-Lite and 2.0 models in the main chain
     * can't return audio, so falling back to them would only spend the budget.
     */
    suspend fun generateAudio(
        text: String,
        voice: String,
        languageCode: String? = null,
        systemInstruction: String? = null,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "speech"
    ): ByteArray? = generateContent(
        contents = listOf(content { text(text) }),
        systemInstruction = systemInstruction,
        audioVoice = voice,
        audioLanguageCode = languageCode,
        chain = AUDIO_MODEL_FALLBACKS,
        policy = policy,
        caller = caller
    ).inlineDataParts.firstOrNull { it.mimeType.startsWith("audio/") }?.inlineData

    // ── Core ──────────────────────────────────────────────────────────────────────────────────

    /**
     * The one place a request is actually sent. Everything above funnels into this. A non-null
     * [audioVoice] asks for an AUDIO response in that prebuilt voice instead of text.
     */
    suspend fun generateContent(
        contents: List<Content>,
        systemInstruction: String? = null,
        tools: List<Tool>? = null,
        temperature: Float? = null,
        maxTokens: Int? = null,
        responseMimeType: String? = null,
        audioVoice: String? = null,
        audioLanguageCode: String? = null,
        chain: List<String> = MODEL_FALLBACKS,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "unknown"
    ): GenerateContentResponse = generateContentOnChain(
        contents, systemInstruction, tools, temperature, maxTokens, responseMimeType,
        audioVoice, audioLanguageCode, chain, policy, caller
    ).second

    /** [generateContent], plus which model in [chain] actually answered. */
    internal suspend fun generateContentOnChain(
        contents: List<Content>,
        systemInstruction: String? = null,
        tools: List<Tool>? = null,
        temperature: Float? = null,
        maxTokens: Int? = null,
        responseMimeType: String? = null,
        audioVoice: String? = null,
        audioLanguageCode: String? = null,
        chain: List<String> = MODEL_FALLBACKS,
        policy: GeminiCallPolicy = GeminiCallPolicy(),
        caller: String = "unknown"
    ): Pair<String, GenerateContentResponse> {
        val backend = backend
        val callId = UUID.randomUUID().toString().take(12)
        Log.d(TAG, "[$callId] $caller: request started on ${backend.description}, chain=$chain")
        return runWithFallback(chain, policy, callId) { modelName, timeoutMs ->
            val started = System.nanoTime()
            val body = buildRequestBody(
                modelName, contents, systemInstruction, tools, temperature, maxTokens,
                responseMimeType, audioVoice, audioLanguageCode
            )
            val response = GenerateContentResponse.fromJson(post(backend, modelName, body, timeoutMs))
            recordUsage(modelName, response)
            val usage = response.usageMetadata
            Log.d(
                TAG,
                "[$callId] $caller: ok on $modelName in ${(System.nanoTime() - started) / 1_000_000}ms, " +
                    "tokens in=${usage?.promptTokenCount} out=${usage?.candidatesTokenCount} " +
                    "thoughts=${usage?.thoughtsTokenCount}"
            )
            modelName to response
        }
    }

    /** POST `:generateContent`; on the proxy a 401 refreshes the ID token and retries once. */
    private suspend fun post(backend: GeminiBackend, modelName: String, body: JsonObject, timeoutMs: Long): JsonObject {
        val bearer = if (backend is GeminiBackend.VertexProxy) proxyBearer() else null
        try {
            return postOnce(backend, modelName, body, timeoutMs, bearer)
        } catch (e: GeminiApiException) {
            if (backend !is GeminiBackend.VertexProxy || e.code != 401) throw e
            val fresh = proxyAuth.bearer(forceRefresh = true) ?: throw e
            return postOnce(backend, modelName, body, timeoutMs, fresh)
        }
    }

    /** One POST, cancelling the HTTP call if the coroutine is cancelled. */
    private suspend fun postOnce(
        backend: GeminiBackend,
        modelName: String,
        body: JsonObject,
        timeoutMs: Long,
        bearer: String?
    ): JsonObject {
        val requestBuilder = Request.Builder()
            .url(backend.generateContentUrl(modelName))
            .header(backend.authHeader, backend.apiKey)
            .header("X-Android-Package", identityOverride?.first ?: context.packageName)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
        bearer?.let { requestBuilder.header("Authorization", "Bearer $it") }
        androidHeaders()["X-Android-Cert"]?.let { requestBuilder.header("X-Android-Cert", it) }
        val call = http.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
            .newCall(requestBuilder.build())

        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            val text = it.body?.string().orEmpty()
                            if (!it.isSuccessful) throw apiError(backend, it.code, text)
                            Json.parseToJsonElement(text).jsonObject
                        }
                    }
                    result.fold(cont::resume, cont::resumeWithException)
                }
            })
        }
    }

    /** The proxy's account answers get their own exceptions; everything else is an ordinary API error. */
    private fun apiError(backend: GeminiBackend, code: Int, body: String): Exception {
        if (backend is GeminiBackend.VertexProxy) {
            val proxyCode = runCatching { Json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            Log.w(TAG, "proxy answered $code ${proxyCode.orEmpty()}")
            if (code == 403 && proxyCode == "ACCOUNT_SUSPENDED") {
                proxyAuth.onSuspended()
                return AccountSuspendedException()
            }
            if (code == 429 && proxyCode == "MONTHLY_LIMIT") return MonthlyLimitException()
        }
        return GeminiApiException.from(code, body)
    }

    /** Per-model token totals for successful calls since process start. */
    fun usage(): Map<String, ModelUsage> = synchronized(usageLock) { usageByModel.toMap() }

    private fun recordUsage(modelName: String, response: GenerateContentResponse) {
        val meta = response.usageMetadata
        synchronized(usageLock) {
            val prev = usageByModel[modelName] ?: ModelUsage()
            usageByModel[modelName] = prev.copy(
                requests = prev.requests + 1,
                promptTokens = prev.promptTokens + (meta?.promptTokenCount ?: 0),
                candidateTokens = prev.candidateTokens + (meta?.candidatesTokenCount ?: 0),
                thoughtsTokens = prev.thoughtsTokens + (meta?.thoughtsTokenCount ?: 0),
                cachedTokens = prev.cachedTokens + (meta?.cachedContentTokenCount ?: 0)
            )
        }
    }

    companion object {
        private const val TAG = "GeminiClient"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Flash and Flash-Lite only, explicit versions only — same rule as the script (no Pro: ~7x
         * the cost and its thinking can't be switched off; no `-latest` alias: its price and
         * thinking controls could change without a release). The script's order, minus what the
         * configured key can't reach, plus the app's former primary as a last resort. Probed
         * 2026-10-09 against Vertex API-key mode:
         * - `gemini-2.5-flash` leads, as in the script: ~1s for a real voice turn on-device.
         * - `gemini-3.1-flash-lite-preview` is now plain `gemini-3.1-flash-lite`.
         * - `gemini-3.8-flash` works but took 25–60s+ on a full-size (7.7k-token) request in the
         *   key's region, so it's last — never where a driver waits on it first.
         * - 2.5-flash-lite / 2.0-flash / 2.0-flash-lite all 404 (retired or not served there);
         *   listing them only added dead round trips.
         */
        /** The command/text engine: thinking off, cheap, cache-friendly. No fallback to a slow model. */
        val LITE_CHAIN = listOf("gemini-3.5-flash-lite")

        /** Lite first, then a full flash when lite is out of capacity. */
        val PRIORITY_CHAIN = listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")

        val MODEL_FALLBACKS = listOf(
            "gemini-2.5-flash",
            "gemini-3.1-flash-lite",
            "gemini-3.8-flash",
        )

        /**
         * Models that can answer with AUDIO. On Vertex, `gemini-3.8-flash` rejects AUDIO (400);
         * only the dedicated TTS model works, at ~15s a line (measured 2026-10-09) — too slow
         * for a voice turn, which is why the conversation engine speaks through ElevenLabs.
         * Kept for anything that can afford the wait.
         */
        val AUDIO_MODEL_FALLBACKS = listOf("gemini-2.5-flash-tts")

        /**
         * Live models on Vertex, checked against the Vertex Live API overview on 2026-12-05:
         * `gemini-3.8-live` is GA, served in asia-south1 (where the proxy points Live), and
         * includes proactive audio. `gemini-live-2.5-flash-native-audio` is GA too and is the only
         * one that needs affective dialog and proactive audio switched on in setup ([LiveAttempt.extras]);
         * one localized docs page lists its retirement as 2026-12-13, so it's the fallback, not
         * the primary. Its extras are tried first and dropped if setup rejects them.
         */
        val VERTEX_LIVE_ATTEMPTS = listOf(
            LiveAttempt("gemini-3.8-live", extras = false),
            LiveAttempt("gemini-live-2.5-flash-native-audio", extras = true),
            LiveAttempt("gemini-live-2.5-flash-native-audio", extras = false),
        )

        /** Developer API names for the same two generations (direct API-key mode only). */
        val DEVELOPER_LIVE_ATTEMPTS = listOf(
            LiveAttempt("gemini-3.8-live", extras = false),
            LiveAttempt("gemini-3.1-flash-live-preview", extras = false),
            LiveAttempt("gemini-2.5-flash-native-audio-preview-12-2025", extras = false),
        )

        /** `GEMINI_LIVE_MODEL` in local.properties goes ahead of the built-in chain. */
        internal fun liveAttempts(builtIn: List<LiveAttempt>, pinned: String): List<LiveAttempt> =
            if (pinned.isBlank()) builtIn
            else listOf(LiveAttempt(pinned, extras = false)) + builtIn.filterNot { it.model == pinned }

        const val LIVE_SETUP_TIMEOUT_MS = 5_000L // setup takes 0.3–0.7 s when healthy

        /**
         * Thinking is switched off differently in each Gemini generation:
         * 2.0 has none; 2.5 turns it off with budget 0; 3.x can't turn it off fully, so LOW.
         * Not MINIMAL as in the script: gemini-3.8-flash rejects it on Vertex ("Thinking level is
         * unsupported: THINKING_LEVEL_MINIMAL", seen on-device 2026-10-09), which silently pushed
         * every turn onto the fallback model. LOW is accepted across 3.x. Anything unrecognised
         * gets LOW too, never the model's default dynamic thinking.
         */
        fun thinkingConfigFor(modelName: String): JsonObject? {
            val name = modelName.trim().lowercase()
            return when {
                name.startsWith("gemini-2.0") -> null
                name.startsWith("gemini-2.5") -> buildJsonObject { put("thinkingBudget", 0) }
                // 3.5 flash-lite accepts a zero budget (measured 2026-12-09); other 3.x can't.
                name.startsWith("gemini-3.5-flash-lite") -> buildJsonObject { put("thinkingBudget", 0) }
                else -> buildJsonObject { put("thinkingLevel", "LOW") }
            }
        }

        /**
         * Gemini 3 rejects a function-calling history whose model turns carry no thought
         * signature ("Function call is missing a thought_signature") — which is every turn a
         * 2.5 model (thinking budget 0) answered. Google's documented placeholder for history
         * that came from elsewhere is accepted instead (verified against Vertex 2026-10-09), so a
         * chat can fall from 2.5 to a 3.x model mid-conversation without its tool history
         * turning into a 400. Only the first function call of a turn carries a signature.
         */
        internal const val PLACEHOLDER_THOUGHT_SIGNATURE = "skip_thought_signature_validator"

        private fun Content.toJsonWithSignatures(): JsonObject {
            val json = toJson()
            if (role != "model") return json
            val parts = json["parts"] as? JsonArray ?: return json
            val calls = parts.withIndex().filter { (_, p) -> p.jsonObject.containsKey("functionCall") }
            if (calls.isEmpty() || calls.any { (_, p) -> p.jsonObject.containsKey("thoughtSignature") }) return json
            val first = calls.first().index
            val patched = parts.mapIndexed { i, p ->
                if (i != first) p else JsonObject(p.jsonObject + ("thoughtSignature" to JsonPrimitive(PLACEHOLDER_THOUGHT_SIGNATURE)))
            }
            return JsonObject(json + ("parts" to JsonArray(patched)))
        }

        /** The script's `_build_client_kwargs`, minus the ADC mode a phone can't use. */
        internal fun resolveBackend(
            apiKey: String,
            useVertex: Boolean,
            proxyUrl: String = "",
            proxyKey: String = ""
        ): GeminiBackend {
            if (proxyUrl.isNotBlank()) {
                if (proxyKey.isBlank()) throw GeminiConfigException("VERTEX_PROXY_URL is set but VERTEX_PROXY_KEY is blank")
                return GeminiBackend.VertexProxy(proxyUrl.trim().trimEnd('/'), proxyKey.trim())
            }
            val key = apiKey.trim()
            if (useVertex) {
                if (key.isNotEmpty()) return GeminiBackend.VertexApiKey(key)
                throw GeminiConfigException(
                    "Vertex AI mode is enabled but no usable auth was found. Set GOOGLE_API_KEY " +
                        "in local.properties for Vertex AI API-key mode."
                )
            }
            if (key.isNotEmpty()) return GeminiBackend.DeveloperApi(key)
            throw GeminiConfigException(
                "No Gemini/Vertex auth configured. Set GOOGLE_API_KEY in local.properties for the " +
                    "Gemini Developer API, or also set GOOGLE_GENAI_USE_VERTEXAI=true for Vertex AI."
            )
        }

        /** The `generateContent` request JSON — `config` in the script's terms. */
        internal fun buildRequestBody(
            modelName: String,
            contents: List<Content>,
            systemInstruction: String? = null,
            tools: List<Tool>? = null,
            temperature: Float? = null,
            maxTokens: Int? = null,
            responseMimeType: String? = null,
            audioVoice: String? = null,
            audioLanguageCode: String? = null
        ): JsonObject = buildJsonObject {
            val needsSignatures = thinkingConfigFor(modelName)?.containsKey("thinkingLevel") == true
            put("contents", JsonArray(contents.map { if (needsSignatures) it.toJsonWithSignatures() else it.toJson() }))
            systemInstruction?.let { put("systemInstruction", content { text(it) }.toJson()) }
            if (!tools.isNullOrEmpty()) put("tools", JsonArray(tools.map { it.toJson() }))
            put("generationConfig", buildJsonObject {
                temperature?.let { put("temperature", it) }
                maxTokens?.let { put("maxOutputTokens", it) }
                responseMimeType?.let { put("responseMimeType", it) }
                if (audioVoice != null) {
                    put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", audioVoice) })
                        })
                        audioLanguageCode?.let { put("languageCode", it) }
                    })
                } else {
                    // Audio output is its own generation mode; leave thinking at its default there.
                    thinkingConfigFor(modelName)?.let { put("thinkingConfig", it) }
                }
            })
        }

        /**
         * SHA-1 of the APK's signing cert, uppercase hex without colons — the `X-Android-Cert`
         * value Google APIs check against a key's Android-app restriction.
         */
        @Suppress("DEPRECATION")
        private fun signingCertSha1(context: Context): String? = runCatching {
            val pm = context.packageManager
            val signature = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners?.firstOrNull()
            } else {
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
            } ?: return null
            MessageDigest.getInstance("SHA-1").digest(signature.toByteArray())
                .joinToString("") { "%02X".format(it) }
        }.getOrNull()

        /** Errors that move on to the next model. Matched against the message, like the script. */
        internal val FALLBACK_ERRORS = listOf(
            "429", "503", "resource_exhausted", "quota", "rate limit", "overloaded", "unavailable",
            "high demand", "model not found", "was not found", "thinking_level", "thinking_budget",
            "thinking level", "thought_signature",
        )

        /** The subset that means "too much traffic right now" — the only ones worth waiting out. */
        internal val CAPACITY_ERRORS = listOf(
            "429", "503", "resource_exhausted", "quota", "rate limit", "overloaded", "unavailable",
            "high demand",
        )

        internal fun shouldFallback(error: Throwable): Boolean =
            error is GeminiTimeoutException || error is InterruptedIOException ||
                isCapacityError(error) || error.matchesAny(FALLBACK_ERRORS)

        internal fun isCapacityError(error: Throwable): Boolean =
            (error is GeminiApiException && (error.code == 429 || error.code == 503)) ||
                error.matchesAny(CAPACITY_ERRORS)

        private fun Throwable.matchesAny(triggers: List<String>): Boolean {
            val msg = generateSequence(this) { it.cause }.take(4)
                .joinToString(" ") { it.message.orEmpty() }.lowercase()
            return triggers.any { it in msg }
        }

        /**
         * The chain walk itself, independent of HTTP so it can be unit-tested. [attempt] gets
         * the model name and the transport timeout to use for it.
         */
        internal suspend fun <T> runWithFallback(
            chain: List<String>,
            policy: GeminiCallPolicy,
            callId: String = "test",
            nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
            jitter: () -> Double = { Random.nextDouble(0.75, 1.25) },
            attempt: suspend (modelName: String, timeoutMs: Long) -> T
        ): T {
            require(chain.isNotEmpty()) { "Empty model chain" }
            val deadline = nowMs() + policy.totalTimeoutMs
            var lastError: Throwable? = null
            // Every failure in the latest pass was a capacity error — the only case where waiting
            // and walking the chain again can help.
            var capacityOnly = false
            var deadlineHit = false

            for (round in 0..policy.busyRetryRounds) {
                if (round > 0) {
                    if (!capacityOnly || deadlineHit) break
                    val delayMs = (policy.busyBackoffMs * (1L shl (round - 1)) * jitter()).toLong()
                    // Leave room for at least one real attempt after the wait.
                    if (delayMs >= deadline - nowMs() - MIN_ATTEMPT_AFTER_BACKOFF_MS) break
                    Log.w(TAG, "[$callId] every model rate limited; backing off ${delayMs}ms (retry $round/${policy.busyRetryRounds})")
                    runCatching { policy.onBusy?.invoke(round, delayMs) }
                        .onFailure { if (it is CancellationException) throw it }
                    delay(delayMs)
                }
                capacityOnly = true
                for (modelName in chain) {
                    val remaining = deadline - nowMs()
                    if (remaining <= MIN_ATTEMPT_MS) {
                        lastError = lastError ?: GeminiTimeoutException(
                            "exhausted the ${policy.totalTimeoutMs}ms budget for this call"
                        )
                        deadlineHit = true
                        break
                    }
                    val attemptTimeout = minOf(policy.callTimeoutMs, remaining)
                    try {
                        val result = try {
                            withTimeout(attemptTimeout + WALL_CLOCK_GRACE_MS) { attempt(modelName, attemptTimeout) }
                        } catch (e: TimeoutCancellationException) {
                            // Our own guard fired — a timeout, not the caller cancelling.
                            throw GeminiTimeoutException("$modelName did not respond within ${attemptTimeout}ms", e)
                        }
                        if (modelName != chain.first()) Log.i(TAG, "[$callId] succeeded with fallback model $modelName")
                        return result
                    } catch (e: CancellationException) {
                        // The caller went away; another model would be spending on nobody.
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        if (!shouldFallback(e)) {
                            Log.e(TAG, "[$callId] non-retriable error from $modelName", e)
                            throw e
                        }
                        if (!isCapacityError(e)) capacityOnly = false
                        Log.w(TAG, "[$callId] $modelName unavailable (${e.javaClass.simpleName}: ${e.message?.take(120)}), trying next")
                    }
                }
            }

            if (lastError is GeminiTimeoutException) {
                throw GeminiTimeoutException("Every model in the fallback chain timed out. Last error: ${lastError.message}", lastError)
            }
            if (capacityOnly && lastError != null) {
                throw GeminiBusyException(
                    "All ${chain.size} models are rate limited or overloaded " +
                        "(after ${policy.busyRetryRounds} backoff round(s)). Last error: ${lastError.message}",
                    lastError
                )
            }
            throw GeminiExhaustedException(
                "All ${chain.size} models in the fallback chain are exhausted or unavailable. Last error: ${lastError?.message}",
                lastError
            )
        }

        private const val WALL_CLOCK_GRACE_MS = 5_000L
        private const val MIN_ATTEMPT_MS = 1_000L
        private const val MIN_ATTEMPT_AFTER_BACKOFF_MS = 5_000L
    }
}

/**
 * Deadlines and backoff for one logical call (a whole fallback-chain walk). The defaults are the
 * script's, sized for work nobody is waiting on in real time; a voice turn passes tighter ones.
 */
data class GeminiCallPolicy(
    val callTimeoutMs: Long = 90_000L,
    val totalTimeoutMs: Long = 210_000L,
    val busyRetryRounds: Int = 2,
    val busyBackoffMs: Long = 4_000L,
    /** Told about a backoff before it happens, e.g. to say "one moment". Never fails the call. */
    val onBusy: (suspend (round: Int, delayMs: Long) -> Unit)? = null
)

data class ModelUsage(
    val requests: Int = 0,
    val promptTokens: Long = 0,
    val candidateTokens: Long = 0,
    val thoughtsTokens: Long = 0,
    val cachedTokens: Long = 0
)

/** Where requests go and with which key — the script's three client modes, minus ADC. */
sealed class GeminiBackend(
    val apiKey: String,
    val description: String,
    val authHeader: String = "x-goog-api-key"
) {
    abstract fun generateContentUrl(modelName: String): String

    /** Where a Live session connects, or null if this backend can't host one. */
    open fun liveEndpoint(): LiveEndpoint? = null

    /**
     * Vertex AI via server/vertex-proxy on Cloud Run, which calls the project endpoint
     * (`locations/global`) as its own service account — no Google credential in the APK, only a
     * revocable app key. ~1-3s per short turn where express mode took ~14s (measured from India,
     * 2026-10-15). Same request/response JSON and error bodies as Vertex itself.
     */
    class VertexProxy(private val baseUrl: String, appKey: String) :
        GeminiBackend(appKey, "Vertex AI (Cloud Run proxy)", authHeader = "x-emo-key") {
        override fun generateContentUrl(modelName: String) = "$baseUrl/v1/models/$modelName:generateContent"

        fun telemetryUrl() = "$baseUrl/v1/telemetry"

        fun planLimitsUrl() = "$baseUrl/v1/plan-limits"

        /** The proxy relays to Vertex Live and expands the bare model id to the project's
         *  resource name, so the app sends just the id. */
        override fun liveEndpoint() = LiveEndpoint(
            url = baseUrl.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/v1/live",
            headers = mapOf(authHeader to apiKey),
            attempts = GeminiClient.liveAttempts(GeminiClient.VERTEX_LIVE_ATTEMPTS, BuildConfig.GEMINI_LIVE_MODEL),
            wireModelName = { it }
        )
    }

    /** Vertex AI with an API key ("express mode"); same models, Vertex billing and quotas. */
    class VertexApiKey(apiKey: String) : GeminiBackend(apiKey, "Vertex AI (API key mode)") {
        override fun generateContentUrl(modelName: String) =
            "https://aiplatform.googleapis.com/v1beta1/publishers/google/models/$modelName:generateContent"
    }

    class DeveloperApi(apiKey: String) : GeminiBackend(apiKey, "Gemini Developer API") {
        override fun generateContentUrl(modelName: String) =
            "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent"

        override fun liveEndpoint() = LiveEndpoint(
            url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            headers = mapOf(authHeader to apiKey),
            attempts = GeminiClient.liveAttempts(GeminiClient.DEVELOPER_LIVE_ATTEMPTS, BuildConfig.GEMINI_LIVE_MODEL),
            wireModelName = { "models/$it" }
        )
    }
}

/** One model to try for a Live session; [extras] switches on affective dialog + proactive audio,
 *  which only `gemini-live-2.5-flash-native-audio` needs set explicitly. */
data class LiveAttempt(val model: String, val extras: Boolean)

class LiveEndpoint(
    val url: String,
    val headers: Map<String, String>,
    val attempts: List<LiveAttempt>,
    val wireModelName: (String) -> String
)

/** No Live model could be reached: the router falls back to the hybrid engine. */
class GeminiLiveUnavailableException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** No usable key / mode in local.properties. Not retriable: no model can fix configuration. */
class GeminiConfigException(message: String) : IllegalStateException(message)

/**
 * A non-2xx from the API. The message is "<code> <STATUS>: <message>", so the script's
 * string-matched [GeminiClient.FALLBACK_ERRORS] ("429", "RESOURCE_EXHAUSTED", ...) apply as-is.
 */
class GeminiApiException(val code: Int, val status: String?, message: String) :
    IOException("$code ${status.orEmpty()}: $message") {
    companion object {
        fun from(code: Int, body: String): GeminiApiException {
            val error = runCatching { Json.parseToJsonElement(body).jsonObject["error"]?.jsonObject }.getOrNull()
            return GeminiApiException(
                code = error?.get("code")?.jsonPrimitive?.intOrNull ?: code,
                status = error?.get("status")?.jsonPrimitive?.contentOrNull,
                message = error?.get("message")?.jsonPrimitive?.contentOrNull ?: body.take(500)
            )
        }
    }
}

/** The proxy refused the account (403 ACCOUNT_SUSPENDED): the session ends with no speech. */
class AccountSuspendedException : RuntimeException("account suspended")

/** The account passed its monthly spend ceiling (429 MONTHLY_LIMIT): handled like the daily cap. */
class MonthlyLimitException : RuntimeException("monthly allowance used up")

/** No ID token (signed out): nothing is sent; treated as the network being unavailable. */
class NotSignedInException : IOException("not signed in")

/** The Live WebSocket upgrade was answered with an HTTP [code] instead of switching protocols. */
class LiveUpgradeRejectedException(val code: Int, cause: Throwable? = null) :
    IllegalStateException("socket failed (HTTP $code): ${cause?.message}", cause)

/** A model call (or the whole chain) ran out of time. */
class GeminiTimeoutException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Every model was rate limited or overloaded, even after backing off — "we're busy", not broken. */
class GeminiBusyException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Every model failed with a fallback-worthy error that wasn't purely capacity. */
class GeminiExhaustedException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Multi-turn chat that keeps its own history instead of using the SDK's `Chat`, which is bound to
 * a single model and so can't fall back. History only grows on success: a failed turn leaves it
 * exactly as it was, so the next attempt (or the next model) sees a consistent conversation.
 * Response contents are stored as returned, so any thought signatures go back with them.
 *
 * Sticky to the model that last answered: each turn starts the chain there, never higher up, so
 * a model that just failed or crawled isn't retried first on every turn. Mixing generations in
 * one history is handled in [GeminiClient.buildRequestBody] (placeholder thought signatures for
 * 3.x), so falling to any model in the chain mid-conversation is safe.
 *
 * Not sticky ([stickyChain] false): every turn starts at the chain's head. For a chain whose head
 * is the model the session is priced and planned around, where one busy moment (a 429) must not
 * move the rest of the session to the dearer fallback.
 */
class GeminiChat internal constructor(
    private val generate: suspend (contents: List<Content>, chain: List<String>) -> Pair<String, GenerateContentResponse>,
    private var chain: List<String>,
    preamble: List<Content> = emptyList(),
    private val stickyChain: Boolean = true
) {
    private val history = preamble.toMutableList()

    /** The model that answered the last [send] (the chain's head before any): for pricing. */
    @Volatile var lastModel: String = chain.first()
        private set

    suspend fun send(text: String): GenerateContentResponse = send(content { text(text) })

    /** [message] must be role "user" — a plain prompt or a turn of function responses. */
    suspend fun send(message: Content): GenerateContentResponse {
        val (model, response) = generate(history + message, chain)
        lastModel = model
        if (stickyChain) chain = chain.dropWhile { it != model }
        val reply = response.content
        history += message
        if (reply != null) history += reply
        return response
    }

    /** Seeds an exchange that happened elsewhere (e.g. a command the lite engine handled while
     *  Live was the conversation) so the next turn sees it. No model call. */
    fun appendHistory(user: String, model: String) {
        history += content { text(user) }
        history += Content("model", listOf(TextPart(model)))
    }

    /** Where the history stands now — hand it back to [rollbackTo] to undo everything after. */
    fun checkpoint(): Int = history.size

    /** Forgets every message after [checkpoint]. For a turn abandoned partway: a model function
     *  call left without its function response makes Gemini reject the next request outright. */
    fun rollbackTo(checkpoint: Int) {
        while (history.size > checkpoint) history.removeAt(history.lastIndex)
    }
}
