package com.amit.emopal.data.ai

import android.content.Context
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.metrics.LiveCostModel
import com.amit.emopal.domain.metrics.LivePrices
import com.amit.emopal.domain.metrics.LiveTurn
import com.amit.emopal.domain.metrics.LiveTurnTracker
import com.amit.emopal.domain.metrics.Percentiles
import com.amit.emopal.domain.metrics.ToolOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the debug timing readout on the home screen shows. */
data class LiveHud(
    val model: String,
    val route: String,
    val echoCancelling: Boolean,
    val turns: Int,
    val lastLatencyMs: Long?,
    val p50LatencyMs: Long?,
    val p90LatencyMs: Long?,
    val lastInterruptMs: Long?,
    val interruptions: Int,
    val falseInterruptions: Int,
    val toolCalls: Int,
    val toolFailures: Int,
    val estCostUsd: Double
)

/**
 * The proof harness the judges asked for ("prove sub-second Hinglish barge-in", "validate fleet
 * unit economics"), recorded from real sessions rather than estimated:
 *
 * - `live_turns.csv`: one row per exchange: speech end → first audio, interrupt → silence,
 *   false interruptions, tool outcomes (and, in debug builds only, both transcripts, for scoring
 *   the Hinglish test sheet).
 * - `live_sessions.csv`: one row per session: tokens by modality, audio seconds, cost.
 * - The same session row (numbers only, never audio or text) goes to the proxy's
 *   `/v1/telemetry` → BigQuery, for the fleet cost dashboard.
 *
 * Files are in the app's external files dir: `adb pull /sdcard/Android/data/com.amit.emopal/files/metrics`.
 */
@Singleton
class LiveMetricsRecorder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gemini: GeminiClient,
    private val usageLog: com.amit.emopal.data.usage.UsageLog
) {
    private val _hud = MutableStateFlow<LiveHud?>(null)
    val hud: StateFlow<LiveHud?> = _hud.asStateFlow()

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir: File? get() = context.getExternalFilesDir("metrics")

    private val installId: String by lazy {
        val prefs = context.getSharedPreferences("live_metrics", Context.MODE_PRIVATE)
        prefs.getString("install_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("install_id", it).apply()
        }
    }

    fun startSession(model: String, route: String, echoCancelling: Boolean, driving: Boolean) =
        Session(model, route, echoCancelling, driving)

    /**
     * A session row built by another engine (the hybrid engine) to fleet telemetry, with this
     * install's id and the app version added. Not written to the Live-only CSV or usage log.
     */
    fun sendSessionRow(row: JsonObject) {
        val full = JsonObject(row + mapOf("install_id" to JsonPrimitive(installId), "app_version" to JsonPrimitive(BuildConfig.VERSION_NAME)))
        Log.i(TAG, "session ${row["session_id"]}: $full")
        io.launch {
            val stored = gemini.postTelemetry(full)
            Log.d(TAG, "telemetry ${if (stored) "sent" else "not sent (no proxy or failed)"}")
        }
    }

    inner class Session internal constructor(
        val model: String,
        private val route: String,
        private val echoCancelling: Boolean,
        private val driving: Boolean
    ) {
        val id: String = UUID.randomUUID().toString()
        private val startedAt = System.currentTimeMillis()
        private val lock = Any()
        private val tracker = LiveTurnTracker(trustSpeechDuringPlayback = echoCancelling)
        private val turns = mutableListOf<LiveTurn>()
        private var usage = LiveUsage()
        private var micBytes = 0L
        private var speakerFrames = 0L
        private var reconnects = 0
        @Volatile private var lastLatency: Long? = null
        @Volatile private var lastInterrupt: Long? = null
        private var finished = false

        private fun now() = System.currentTimeMillis()

        fun onMicFrame(rms: Float, bytes: Int, modelAudible: Boolean) = synchronized(lock) {
            micBytes += bytes
            tracker.onMicFrame(rms, now(), modelAudible)
        }

        fun onInputTranscript(text: String) = synchronized(lock) { tracker.onInputTranscript(text, now()) }
        fun onOutputTranscript(text: String) = synchronized(lock) { tracker.onOutputTranscript(text, now()) }

        fun onModelAudio(frames: Int) = synchronized(lock) {
            speakerFrames += frames
            tracker.onModelAudio(now())?.let { lastLatency = it; Log.d(TAG, "speech end → first audio: ${it}ms") }
        }

        fun onTool(outcome: ToolOutcome) = synchronized(lock) { tracker.onTool(outcome, now()) }
        fun onUsage(u: LiveUsage) = synchronized(lock) { usage += u }
        fun onReconnect() = synchronized(lock) { reconnects++ }

        fun onInterrupted(silencedAt: Long) {
            synchronized(lock) { tracker.onInterrupted(silencedAt) }?.let { turn ->
                turn.interruptToSilenceMs?.let { lastInterrupt = it }
                Log.d(TAG, "interrupted: talk-over → silence ${turn.interruptToSilenceMs}ms")
            }
            publish()
        }

        fun onTurnComplete() {
            synchronized(lock) { tracker.onTurnComplete(now()) }
            publish()
        }

        private fun publish(flushAll: Boolean = false) {
            val fresh = synchronized(lock) { tracker.drain(now(), flushAll).also { turns += it } }
            if (fresh.isNotEmpty()) io.launch { appendTurns(fresh) }
            _hud.value = hudNow()
        }

        private fun hudNow(): LiveHud = synchronized(lock) {
            val latencies = turns.mapNotNull { it.latencyMs ?: it.transcriptLatencyMs }
            LiveHud(
                model = model,
                route = route,
                echoCancelling = echoCancelling,
                turns = turns.size,
                lastLatencyMs = lastLatency,
                p50LatencyMs = Percentiles.of(latencies, 50.0),
                p90LatencyMs = Percentiles.of(latencies, 90.0),
                lastInterruptMs = lastInterrupt,
                interruptions = turns.count { it.interrupted },
                falseInterruptions = turns.count { it.falseInterruption },
                toolCalls = turns.sumOf { it.toolCalls },
                toolFailures = turns.sumOf { it.toolFailures },
                estCostUsd = cost()
            )
        }

        private fun cost(): Double = LiveCostModel.costUsd(
            LivePrices.forModel(model),
            usage.promptAudioTokens.toLong(),
            usage.promptTextTokens.toLong(),
            usage.responseAudioTokens.toLong(),
            usage.responseTextTokens.toLong()
        )

        /** Writes the session row and sends telemetry. Safe to call twice. */
        fun finish() {
            synchronized(lock) { if (finished) return; finished = true }
            publish(flushAll = true)
            val hud = hudNow()
            val durationS = (now() - startedAt) / 1000.0
            val interruptTimes = synchronized(lock) { turns.mapNotNull { it.interruptToSilenceMs } }
            val row = buildJsonObject {
                put("session_id", id)
                put("install_id", installId)
                put("engine", "gemini-live")
                put("model", model)
                put("route", route)
                put("started_at", iso(startedAt))
                put("duration_s", durationS)
                put("drive_minutes", if (driving) durationS / 60.0 else 0.0)
                put("turns", hud.turns)
                put("input_audio_s", micBytes / 2.0 / 16_000)
                put("output_audio_s", speakerFrames / LiveServerMessage.OUTPUT_SAMPLE_RATE.toDouble())
                put("prompt_tokens", usage.promptTokens)
                put("response_tokens", usage.responseTokens)
                put("total_tokens", usage.totalTokens)
                put("input_audio_tokens", usage.promptAudioTokens)
                put("output_audio_tokens", usage.responseAudioTokens)
                put("input_text_tokens", usage.promptTextTokens)
                // Billed text out only; thinking isn't charged (see LiveCostModel).
                put("output_text_tokens", usage.responseTextTokens)
                put("tool_calls", hud.toolCalls)
                put("tool_failures", hud.toolFailures)
                put("tool_cancellations", synchronized(lock) { turns.sumOf { it.toolCancellations } })
                put("interruptions", hud.interruptions)
                put("false_interruptions", hud.falseInterruptions)
                hud.p50LatencyMs?.let { put("latency_p50_ms", it.toDouble()) }
                hud.p90LatencyMs?.let { put("latency_p90_ms", it.toDouble()) }
                Percentiles.of(interruptTimes, 50.0)?.let { put("interrupt_p50_ms", it.toDouble()) }
                put("reconnects", reconnects)
                put("est_cost_usd", hud.estCostUsd)
                put("app_version", BuildConfig.VERSION_NAME)
            }
            Log.i(TAG, "session $id: $row")
            io.launch {
                usageLog.append(row)
                // Fixed columns, empty when unknown: rows used to drop absent latency columns and
                // shift everything after them (on-device 2026-12-06: 26, 28 and 29 columns).
                appendCsv(
                    "live_sessions.csv",
                    SESSION_COLUMNS.joinToString(","),
                    SESSION_COLUMNS.joinToString(",") { key -> csv(row[key]?.toString()?.trim('"').orEmpty()) }
                )
                val stored = gemini.postTelemetry(row)
                Log.d(TAG, "telemetry ${if (stored) "sent" else "not sent (no proxy or failed)"}")
            }
        }

        private fun appendTurns(fresh: List<LiveTurn>) {
            for (t in fresh) {
                appendCsv(
                    "live_turns.csv",
                    "session_id,model,route,aec,turn,started_at,latency_ms,transcript_latency_ms,interrupted," +
                        "interrupt_to_silence_ms,false_interruption,tool_calls,tool_failures,tool_cancellations,user_text,emo_text",
                    listOf(
                        id, model, route, echoCancelling, t.index, iso(t.startedAt), t.latencyMs ?: "",
                        t.transcriptLatencyMs ?: "", t.interrupted, t.interruptToSilenceMs ?: "", t.falseInterruption,
                        t.toolCalls, t.toolFailures, t.toolCancellations,
                        if (BuildConfig.DEBUG) t.userText else "", if (BuildConfig.DEBUG) t.emoText else ""
                    ).joinToString(",") { csv(it.toString()) }
                )
            }
        }
    }

    private fun appendCsv(name: String, header: String, line: String) {
        val folder = dir ?: return
        runCatching {
            val file = File(folder, name)
            // A file started with other columns is set aside rather than mixed with these.
            if (file.exists() && file.bufferedReader().use { it.readLine() } != header) {
                file.renameTo(File(folder, name.removeSuffix(".csv") + "_v1.csv"))
            }
            if (!file.exists()) file.writeText(header + "\n")
            file.appendText(line + "\n")
        }.onFailure { Log.w(TAG, "couldn't write $name", it) }
    }

    private companion object {
        const val TAG = "LiveMetrics"

        val SESSION_COLUMNS = listOf(
            "session_id", "install_id", "engine", "model", "route", "started_at", "duration_s",
            "drive_minutes", "turns", "input_audio_s", "output_audio_s", "prompt_tokens",
            "response_tokens", "total_tokens", "input_audio_tokens", "output_audio_tokens",
            "input_text_tokens", "output_text_tokens", "tool_calls", "tool_failures",
            "tool_cancellations", "interruptions", "false_interruptions", "latency_p50_ms",
            "latency_p90_ms", "interrupt_p50_ms", "reconnects", "est_cost_usd", "app_version"
        )

        fun csv(value: String): String =
            if (value.any { it == ',' || it == '"' || it == '\n' }) "\"" + value.replace("\"", "\"\"").replace('\n', ' ') + "\""
            else value

        fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
    }
}
