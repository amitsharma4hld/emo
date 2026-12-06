package com.amit.emopal.data.usage

import android.content.Context
import android.util.Log
import com.amit.emopal.domain.metrics.LiveCostModel
import com.amit.emopal.domain.metrics.LivePrices
import com.amit.emopal.domain.usage.UsageSession
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Every Gemini Live conversation's cost, kept on the phone for the Settings → Usage page: one
 * JSON line per session in the app's private storage. Numbers only, never audio or text.
 *
 * Sessions from before this existed are imported once from the metrics CSV
 * ([com.amit.emopal.data.ai.LiveMetricsRecorder]), by column position: those early rows left
 * out empty columns, so only the fixed leading columns are trusted.
 *
 * Cost is worked out here from the token counts, the way Vertex bills them, not taken from the
 * row: rows before 2026-12-06 counted the model's thinking as billed text out, and it isn't.
 * Billed text out is `response_tokens − output_audio_tokens` for every row, old or new.
 */
@Singleton
class UsageLog @Inject constructor(@ApplicationContext private val context: Context) {

    private val file get() = File(context.filesDir, "usage/live_sessions.jsonl")
    private val lock = Any()
    private val _sessions = MutableStateFlow<List<UsageSession>?>(null)
    /** Null until [load] has run. */
    val sessions: StateFlow<List<UsageSession>?> = _sessions.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            importCsvOnce()
            _sessions.value = readAll()
        }
    }

    /** One finished session's telemetry row (see LiveMetricsRecorder.finish). */
    fun append(row: JsonObject) {
        val session = fromRow(row) ?: return
        synchronized(lock) {
            importCsvOnce()
            write(listOf(session))
            _sessions.value?.let { current -> _sessions.value = current + session }
        }
    }

    private fun readAll(): List<UsageSession> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            runCatching { decode(Json.parseToJsonElement(line).jsonObject) }.getOrNull()
        }.distinctBy { it.id }
    }

    private fun write(sessions: List<UsageSession>) {
        file.parentFile?.mkdirs()
        file.appendText(sessions.joinToString("") { encode(it).toString() + "\n" })
    }

    private fun importCsvOnce() {
        val prefs = context.getSharedPreferences("usage_log", Context.MODE_PRIVATE)
        // v2: rebuilt from the CSV with billed text out (2026-12-06). The CSV holds every session.
        if (prefs.getInt("version", 1) < 2) {
            file.delete()
            prefs.edit().putBoolean("csv_imported", false).putInt("version", 2).apply()
        }
        if (prefs.getBoolean("csv_imported", false)) return
        val dir = context.getExternalFilesDir("metrics")
        val rows = listOf("live_sessions_v1.csv", "live_sessions.csv")
            .mapNotNull { name -> dir?.let { File(it, name) }?.takeIf { it.exists() } }
            .flatMap { it.readLines().drop(1) }
            .mapNotNull(::fromCsv)
            .distinctBy { it.id }
        if (rows.isNotEmpty()) write(rows)
        Log.i(TAG, "imported ${rows.size} earlier sessions from the metrics CSV")
        prefs.edit().putBoolean("csv_imported", true).apply()
    }

    companion object {
        private const val TAG = "UsageLog"

        fun fromRow(row: JsonObject): UsageSession? = runCatching {
            fun d(key: String) = row[key]?.jsonPrimitive?.doubleOrNull ?: 0.0
            billed(
                id = row["session_id"]!!.jsonPrimitive.content,
                startedAt = row["started_at"]!!.jsonPrimitive.content,
                model = row["model"]?.jsonPrimitive?.content.orEmpty(),
                durationS = d("duration_s"),
                turns = d("turns").toInt(),
                responseTokens = d("response_tokens").toLong(),
                inputAudioTokens = d("input_audio_tokens").toLong(),
                outputAudioTokens = d("output_audio_tokens").toLong(),
                inputTextTokens = d("input_text_tokens").toLong(),
                toolCalls = d("tool_calls").toInt()
            )
        }.getOrNull()

        /** A metrics CSV row. Columns 0–22 are in place in every layout, early ones included. */
        fun fromCsv(line: String): UsageSession? = runCatching {
            val c = line.split(',')
            if (c.size < 23 || c[2] != "gemini-live") return null
            billed(
                id = c[0],
                startedAt = c[5],
                model = c[3],
                durationS = c[6].toDouble(),
                turns = c[8].toDouble().toInt(),
                responseTokens = c[12].toDouble().toLong(),
                inputAudioTokens = c[14].toDouble().toLong(),
                outputAudioTokens = c[15].toDouble().toLong(),
                inputTextTokens = c[16].toDouble().toLong(),
                toolCalls = c[18].toDouble().toInt()
            )
        }.getOrNull()

        private fun billed(
            id: String, startedAt: String, model: String, durationS: Double, turns: Int,
            responseTokens: Long, inputAudioTokens: Long, outputAudioTokens: Long,
            inputTextTokens: Long, toolCalls: Int
        ): UsageSession {
            val textOut = (responseTokens - outputAudioTokens).coerceAtLeast(0)
            return UsageSession(
                id = id,
                startedAtMs = Instant.parse(startedAt).toEpochMilli(),
                model = model,
                durationS = durationS,
                turns = turns,
                inputAudioTokens = inputAudioTokens,
                outputAudioTokens = outputAudioTokens,
                inputTextTokens = inputTextTokens,
                outputTextTokens = textOut,
                toolCalls = toolCalls,
                costUsd = LiveCostModel.costUsd(
                    LivePrices.forModel(model), inputAudioTokens, inputTextTokens, outputAudioTokens, textOut
                )
            )
        }

        private fun encode(s: UsageSession) = buildJsonObject {
            put("id", s.id); put("t", s.startedAtMs); put("model", s.model); put("dur", s.durationS)
            put("turns", s.turns); put("ai", s.inputAudioTokens); put("ao", s.outputAudioTokens)
            put("ti", s.inputTextTokens); put("to", s.outputTextTokens); put("tools", s.toolCalls)
            put("usd", s.costUsd)
        }

        private fun decode(o: JsonObject) = UsageSession(
            id = o["id"]!!.jsonPrimitive.content,
            startedAtMs = o["t"]!!.jsonPrimitive.long,
            model = o["model"]!!.jsonPrimitive.content,
            durationS = o["dur"]!!.jsonPrimitive.double,
            turns = o["turns"]!!.jsonPrimitive.long.toInt(),
            inputAudioTokens = o["ai"]!!.jsonPrimitive.long,
            outputAudioTokens = o["ao"]!!.jsonPrimitive.long,
            inputTextTokens = o["ti"]!!.jsonPrimitive.long,
            outputTextTokens = o["to"]!!.jsonPrimitive.long,
            toolCalls = o["tools"]!!.jsonPrimitive.long.toInt(),
            costUsd = o["usd"]!!.jsonPrimitive.double
        )
    }
}
