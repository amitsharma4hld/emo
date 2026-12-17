package com.amit.emopal.domain.billing

import com.amit.emopal.domain.ports.DayUsage
import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FullLiveSessionTest {
    private val date = LocalDate.of(2026, 12, 18)
    private val fresh = DayUsage(turns = 0, liveTurns = 0, webAnswers = 0, inr = 0.0)

    @Test
    fun `only Max is full Live`() {
        assertTrue(PlanDefaults.of(Plan.MAX).fullLive)
        for (p in listOf(Plan.FREE, Plan.PLUS, Plan.PRO)) assertFalse(p.name, PlanDefaults.of(p).fullLive)
    }

    @Test
    fun `Max with budget left talks on Live`() {
        assertTrue(FullLiveSession.allowed(PlanDefaults.of(Plan.MAX), fresh, monthSpentInr = 0.0, date = date))
    }

    @Test
    fun `Max falls back once today's share of the budget is spent`() {
        // ₹1,400 with ₹1,000 gone before today leaves ₹400 over 14 days: ~₹28.6 a day.
        val spentToday = DayUsage(turns = 30, liveTurns = 30, webAnswers = 0, inr = 28.0)
        assertFalse(FullLiveSession.allowed(PlanDefaults.of(Plan.MAX), spentToday, monthSpentInr = 1_028.0, date = date))
    }

    @Test
    fun `Max falls back when the day's turns are used up`() {
        val capped = DayUsage(turns = 400, liveTurns = 0, webAnswers = 0, inr = 0.0)
        assertFalse(FullLiveSession.allowed(PlanDefaults.of(Plan.MAX), capped, monthSpentInr = 0.0, date = date))
    }

    @Test
    fun `other plans never get a full Live session`() {
        assertFalse(FullLiveSession.allowed(PlanDefaults.of(Plan.PRO), fresh, monthSpentInr = 0.0, date = date))
    }
}
