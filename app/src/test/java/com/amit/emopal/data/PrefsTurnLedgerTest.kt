package com.amit.emopal.data

import android.content.SharedPreferences
import com.amit.emopal.core.Clock
import com.amit.emopal.data.usage.PrefsTurnLedger
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.metrics.TurnEngine
import com.amit.emopal.domain.metrics.TurnPricing
import com.amit.emopal.domain.ports.DayUsage
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsTurnLedgerTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private var nowMs = 0L
    private val clock = object : Clock { override fun now() = nowMs }
    private val prefs = MemoryPrefs()
    private val ledger = PrefsTurnLedger(prefs, clock, zone)

    private fun at(m: Int, d: Int, h: Int, min: Int, year: Int = 2026) {
        nowMs = ZonedDateTime.of(year, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
    }

    private fun cost(engine: TurnEngine, inr: Double) = TurnCost(engine, 0, 0, 0, 0, 0, inr)
    private val liveInr = TurnPricing.liveInr(1000, 2000, 500, 30)

    @Test
    fun `usage resets at local midnight`() {
        at(12, 9, 23, 59)
        ledger.record(TurnEngine.LITE, listOf(cost(TurnEngine.LITE, 0.5)))
        at(12, 10, 0, 1)
        ledger.record(TurnEngine.LIVE, listOf(cost(TurnEngine.LIVE, liveInr)))
        assertEquals(DayUsage(1, 1, 0, liveInr), ledger.today())
    }

    @Test
    fun `a shortcut turn is not counted`() {
        at(12, 9, 10, 0)
        ledger.record(TurnEngine.SHORTCUT, emptyList())
        assertEquals(0, ledger.today().turns)
    }

    @Test
    fun `web answers and costs accumulate in a day`() {
        at(12, 9, 10, 0)
        ledger.record(TurnEngine.LITE, listOf(cost(TurnEngine.LITE, 0.25), cost(TurnEngine.LITE, 0.5)), webAnswer = true)
        ledger.record(TurnEngine.READER, listOf(cost(TurnEngine.READER, 1.0)))
        assertEquals(DayUsage(2, 0, 1, 1.75), ledger.today())
    }

    @Test
    fun `last month's spend is not in this month`() {
        at(11, 30, 12, 0)
        ledger.record(TurnEngine.LIVE, listOf(cost(TurnEngine.LIVE, 40.0)))
        assertEquals(40.0, ledger.monthSpentInr(), 1e-9)
        at(12, 1, 9, 0)
        assertEquals(0.0, ledger.monthSpentInr(), 1e-9)
        ledger.record(TurnEngine.LITE, listOf(cost(TurnEngine.LITE, 2.0)))
        at(12, 9, 9, 0)
        ledger.record(TurnEngine.LITE, listOf(cost(TurnEngine.LITE, 3.0)))
        assertEquals(5.0, ledger.monthSpentInr(), 1e-9)
    }

    @Test
    fun `entries older than 62 days are dropped on write`() {
        at(9, 1, 9, 0)
        ledger.record(TurnEngine.LITE, listOf(cost(TurnEngine.LITE, 1.0)))
        at(10, 31, 9, 0) // 60 days later: kept
        ledger.record(TurnEngine.LITE, emptyList())
        assertTrue("2026-09-01" in prefs.all.keys)
        at(11, 1, 9, 0) // 61 days later: still within the 62 days kept (today counts as one)
        ledger.record(TurnEngine.LITE, emptyList())
        assertTrue("2026-09-01" in prefs.all.keys)
        at(11, 2, 9, 0) // 62 days later: dropped
        ledger.record(TurnEngine.LITE, emptyList())
        assertTrue("2026-09-01" !in prefs.all.keys)
    }
}

/** Just enough of SharedPreferences for the ledger: strings only, applied immediately. */
private class MemoryPrefs : SharedPreferences {
    private val map = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
    override fun getString(key: String?, defValue: String?) = map[key] as? String ?: defValue

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val puts = linkedMapOf<String, Any?>()
        private val removes = mutableSetOf<String>()
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun apply() { removes.forEach(map::remove); map.putAll(puts) }
        override fun commit(): Boolean { apply(); return true }
        override fun clear() = apply { map.clear() }
        override fun putStringSet(key: String, values: MutableSet<String>?) = this
        override fun putInt(key: String, value: Int) = this
        override fun putLong(key: String, value: Long) = this
        override fun putFloat(key: String, value: Float) = this
        override fun putBoolean(key: String, value: Boolean) = this
    }

    override fun contains(key: String?) = key in map
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String?, defValue: Int) = defValue
    override fun getLong(key: String?, defValue: Long) = defValue
    override fun getFloat(key: String?, defValue: Float) = defValue
    override fun getBoolean(key: String?, defValue: Boolean) = defValue
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
}
