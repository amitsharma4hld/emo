package com.amit.emopal.data.usage

import android.content.Context
import android.content.SharedPreferences
import com.amit.emopal.core.Clock
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine
import com.amit.emopal.domain.ports.DayUsage
import com.amit.emopal.domain.ports.TurnLedger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * [TurnLedger] in SharedPreferences `turn_ledger`: one JSON value per local date (`yyyy-MM-dd`).
 * Entries older than [KEEP_DAYS] are dropped whenever one is written.
 */
@Singleton
class PrefsTurnLedger(
    private val prefs: SharedPreferences,
    private val clock: Clock,
    private val zone: ZoneId
) : TurnLedger {

    @Inject
    constructor(@ApplicationContext context: Context, clock: Clock) : this(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), clock, ZoneId.systemDefault()
    )

    private val lock = Any()

    override fun record(turn: TurnEngine, costs: List<TurnCost>, webAnswer: Boolean) {
        synchronized(lock) {
            val today = today0()
            val key = today.toString()
            val before = read(key)
            val after = DayUsage(
                turns = before.turns + if (turn == TurnEngine.SHORTCUT) 0 else 1,
                liveTurns = before.liveTurns + if (turn == TurnEngine.LIVE) 1 else 0,
                webAnswers = before.webAnswers + if (webAnswer) 1 else 0,
                inr = before.inr + costs.sumOf { it.inr }
            )
            val edit = prefs.edit().putString(key, encode(after))
            val oldest = today.minusDays(KEEP_DAYS - 1L)
            prefs.all.keys.filter { dateOf(it)?.isBefore(oldest) == true }.forEach { edit.remove(it) }
            edit.apply()
        }
    }

    override fun today(): DayUsage = synchronized(lock) { read(today0().toString()) }

    override fun monthSpentInr(): Double = synchronized(lock) {
        val month = YearMonth.from(today0())
        prefs.all.keys
            .filter { dateOf(it)?.let(YearMonth::from) == month }
            .sumOf { read(it).inr }
    }

    private fun today0(): LocalDate = Instant.ofEpochMilli(clock.now()).atZone(zone).toLocalDate()

    private fun dateOf(key: String): LocalDate? = runCatching { LocalDate.parse(key) }.getOrNull()

    private fun read(key: String): DayUsage {
        val o = prefs.getString(key, null)
            ?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            ?: return DayUsage(0, 0, 0, 0.0)
        return DayUsage(o.int("turns"), o.int("live"), o.int("web"), o["inr"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
    }

    private fun JsonObject.int(key: String) = this[key]?.jsonPrimitive?.intOrNull ?: 0

    private fun encode(d: DayUsage) = buildJsonObject {
        put("turns", d.turns); put("live", d.liveTurns); put("web", d.webAnswers); put("inr", d.inr)
    }.toString()

    companion object {
        const val PREFS = "turn_ledger"
        const val KEEP_DAYS = 62
    }
}
