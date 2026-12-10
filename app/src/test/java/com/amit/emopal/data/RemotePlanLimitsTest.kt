package com.amit.emopal.data

import com.amit.emopal.core.Clock
import com.amit.emopal.data.billing.DebugPlanOverride
import com.amit.emopal.data.billing.RemotePlanLimits
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RemotePlanLimitsTest {
    private var nowMs = 1_000_000_000L
    private val clock = object : Clock { override fun now() = nowMs }
    private val prefs = FakePrefs()
    private var body: String? = null
    private var calls = 0
    private fun source() = RemotePlanLimits(prefs, clock) { calls++; body }

    @Test
    fun `a partial override merges over the defaults`() = runBlocking {
        body = """{"PLUS":{"liveTurnsPerDay":3}}"""
        val s = source()
        s.refresh()
        assertEquals(PlanDefaults.of(Plan.PLUS).copy(liveTurnsPerDay = 3), s.limits(Plan.PLUS))
        assertEquals(PlanDefaults.of(Plan.PRO), s.limits(Plan.PRO))
    }

    @Test
    fun `unknown keys and wrongly typed fields are ignored`() = runBlocking {
        body = """{"NOPE":{"dailyTurns":1},"PRO":{"bogus":5,"dailyTurns":"x","priority":false,"monthlyBudgetInr":400,"savedPlaces":99999999999}}"""
        val s = source()
        s.refresh()
        assertEquals(
            PlanDefaults.of(Plan.PRO).copy(priority = false, monthlyBudgetInr = 400.0, savedPlaces = Int.MAX_VALUE),
            s.limits(Plan.PRO)
        )
    }

    @Test
    fun `object and array valued fields are ignored and never throw`() = runBlocking {
        body = """{"PLUS":{"dailyTurns":{"a":1},"priority":[true],"monthlyBudgetInr":-5,"liveTurnsPerDay":3}}"""
        val s = source()
        s.refresh()
        assertEquals(PlanDefaults.of(Plan.PLUS).copy(liveTurnsPerDay = 3, monthlyBudgetInr = 0.0), s.limits(Plan.PLUS))
        assertEquals(3, source().limits(Plan.PLUS).liveTurnsPerDay) // from the persisted cache
    }

    @Test
    fun `malformed JSON keeps the last cached values`() = runBlocking {
        body = """{"PLUS":{"dailyTurns":41}}"""
        source().refresh()
        nowMs += 7 * 3_600_000L
        body = "{not json"
        val s = source()
        assertEquals(41, s.limits(Plan.PLUS).dailyTurns) // restored from prefs
        s.refresh()
        assertEquals(41, s.limits(Plan.PLUS).dailyTurns)
        body = "[1,2]"
        nowMs += 7 * 3_600_000L
        s.refresh()
        assertEquals(41, s.limits(Plan.PLUS).dailyTurns)
    }

    @Test
    fun `no cache and a failing network gives the defaults`() = runBlocking {
        body = null
        val s = source()
        s.refresh()
        Plan.values().forEach { assertEquals(PlanDefaults.of(it), s.limits(it)) }
    }

    @Test
    fun `refresh is throttled to once per 6 hours`() = runBlocking {
        body = """{"PLUS":{"dailyTurns":41}}"""
        val s = source()
        s.refresh()
        nowMs += 5 * 3_600_000L
        s.refresh()
        assertEquals(1, calls)
        nowMs += 2 * 3_600_000L
        s.refresh()
        assertEquals(2, calls)
    }

    @Test
    fun `a failed fetch is retried at the next refresh`() = runBlocking {
        body = null
        val s = source()
        s.refresh()
        body = """{"PLUS":{"dailyTurns":41}}"""
        s.refresh()
        assertEquals(41, s.limits(Plan.PLUS).dailyTurns)
    }

    @Test
    fun `debug plan override defaults to none and persists`() {
        val first = DebugPlanOverride(prefs)
        assertEquals(null, first.override.value)
        first.set(Plan.PRO)
        assertEquals(Plan.PRO, first.override.value)
        assertEquals(Plan.PRO, DebugPlanOverride(prefs).override.value)
        first.set(null)
        assertEquals(null, DebugPlanOverride(prefs).override.value)
    }

    @Test
    fun `an active account's own limits win for its plan, other plans still use the public table`() = runBlocking {
        body = """{"PLUS":{"dailyTurns":1}}"""
        val mine = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"dailyTurns":77,"cabinMembers":2147483647}""").let { it as kotlinx.serialization.json.JsonObject }
        val s = RemotePlanLimits(prefs, clock, { Plan.PRO to mine }) { calls++; body }
        s.refresh()
        assertEquals(1, calls)
        assertEquals(PlanDefaults.of(Plan.PRO).copy(dailyTurns = 77, cabinMembers = Int.MAX_VALUE), s.limits(Plan.PRO))
        assertEquals(PlanDefaults.of(Plan.PLUS).copy(dailyTurns = 1), s.limits(Plan.PLUS))
    }
}
