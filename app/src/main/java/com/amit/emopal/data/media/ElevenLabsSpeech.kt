package com.amit.emopal.data.media

import android.util.Log
import com.amit.emopal.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * EMO's natural voice: ElevenLabs text-to-speech, replacing Gemini's native audio.
 *
 * Why not Gemini: on Vertex AI, `gemini-3.8-flash` rejects AUDIO output outright (400) and the
 * dedicated `gemini-2.5-flash-tts` took ~15s per short line — measured 2026-10-09, same for both
 * Puck and Aoede — dead air no driver should sit through. The Flash model here is ElevenLabs'
 * low-latency one and speaks Hindi.
 *
 * Returns raw 16-bit mono PCM at [SAMPLE_RATE] (`output_format=pcm_24000`) — the exact format
 * Gemini's audio used, so the caller's existing AudioTrack playback is unchanged. Configured from
 * `local.properties`: `ELEVENLABS_API_KEY` (blank = feature off, caller uses platform TTS) and
 * optionally `ELEVENLABS_VOICE_ID`.
 *
 * Use a **premade** voice unless the account is on a paid plan: free accounts get
 * `402 paid_plan_required` for library voices through the API (hit on-device 2026-10-09 with the
 * first pick, a library voice). A permanent rejection like that (401/402/403/404) switches this
 * off for the rest of the process — retrying it would only add dead air before every reply.
 */
@Singleton
class ElevenLabsSpeech @Inject constructor() {

    private val http = OkHttpClient()

    /** Set after a permanent rejection; see the class doc. */
    @Volatile private var disabledReason: String? = null

    private val voiceId: String get() = BuildConfig.ELEVENLABS_VOICE_ID.ifBlank { DEFAULT_VOICE_ID }

    fun isConfigured(): Boolean = BuildConfig.ELEVENLABS_API_KEY.isNotBlank() && disabledReason == null

    /**
     * Opens the connection (DNS + TLS) ahead of the first reply, so that reply doesn't pay for it
     * inside its synthesis timeout. Reads the voice's metadata — costs no characters — and also
     * surfaces a bad key or unusable voice before the driver is waiting on it.
     */
    fun warmUp() {
        if (!isConfigured()) return
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/voices/$voiceId")
            .header("xi-api-key", BuildConfig.ELEVENLABS_API_KEY)
            .build()
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.w(TAG, "ElevenLabs warm-up failed: $e")
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { if (!it.isSuccessful) disableIfPermanent(it.code, it.body?.string().orEmpty()) }
            }
        })
    }

    private fun disableIfPermanent(code: Int, body: String) {
        if (code in PERMANENT_FAILURES) {
            disabledReason = "HTTP $code"
            Log.e(TAG, "ElevenLabs disabled for this run (HTTP $code): ${body.take(300)}")
        }
    }

    /**
     * Streams PCM for [text] as ElevenLabs generates it, handing each chunk to [onAudio] (called
     * on an IO thread, in order) so playback can start on the first chunk instead of after the
     * whole clip — the reply starts sounding as soon as ~the first 0.3s of audio exists. Returns
     * the total bytes delivered; throws on failure (check how much was delivered before then).
     *
     * [languageCode] is ISO 639-1 ("hi") or null to let ElevenLabs detect it from the text.
     * [firstByteTimeoutMs] bounds the wait between reads, i.e. mostly the wait for audio to start.
     */
    suspend fun stream(
        text: String,
        languageCode: String?,
        firstByteTimeoutMs: Long,
        onAudio: (ByteArray, Int) -> Unit
    ): Long = coroutineScope {
        val body = buildJsonObject {
            put("text", text)
            put("model_id", MODEL_ID)
            languageCode?.let { put("language_code", it) }
        }
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$voiceId/stream?output_format=pcm_$SAMPLE_RATE")
            .header("xi-api-key", BuildConfig.ELEVENLABS_API_KEY)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val call = http.newBuilder()
            .readTimeout(firstByteTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(STREAM_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
            .newCall(request)
        // A blocking read can't see coroutine cancellation; cancelling the call unblocks it.
        val canceller = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    val source = response.body?.byteStream() ?: throw IOException("ElevenLabs returned no body")
                    if (!response.isSuccessful) {
                        val error = source.readBytes().decodeToString()
                        disableIfPermanent(response.code, error)
                        throw IOException("ElevenLabs ${response.code}: ${error.take(300)}")
                    }
                    val buffer = ByteArray(CHUNK_BYTES)
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        if (n > 0) {
                            onAudio(buffer, n)
                            total += n
                        }
                    }
                    if (total == 0L) throw IOException("ElevenLabs returned no audio")
                    total
                }
            }
        } finally {
            canceller.cancel()
        }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val TAG = "ElevenLabsSpeech"
        private const val MODEL_ID = "eleven_flash_v2_5"
        /**
         * "Jessica – Playful, Bright, Warm", a premade voice (works on the free plan). Speaks
         * Hindi through the multilingual Flash model: ~0.4–1.0s for a 4s line, measured
         * 2026-10-09.
         */
        private const val DEFAULT_VOICE_ID = "cgSgspJ2msm6clMCkdW9"
        private val PERMANENT_FAILURES = setOf(401, 402, 403, 404)
        private const val CHUNK_BYTES = 4_800 // 100ms of 24kHz 16-bit mono
        private const val STREAM_CALL_TIMEOUT_MS = 30_000L
        private val DEVANAGARI = Regex("[\\u0900-\\u097F]")

        /**
         * What to tell ElevenLabs a reply is in: "hi" if it's written in Devanagari, otherwise
         * null (auto-detect) — decided from the reply itself, not the app's language setting, so
         * an English reply is never read with Hindi pronunciation (or vice versa).
         */
        fun languageCodeFor(text: String): String? = if (DEVANAGARI.containsMatchIn(text)) "hi" else null
    }
}
