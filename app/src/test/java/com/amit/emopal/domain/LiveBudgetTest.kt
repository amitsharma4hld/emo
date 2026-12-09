package com.amit.emopal.domain

import com.amit.emopal.domain.billing.LiveBudget
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.ports.DayUsage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBudgetTest {

    private val nothing = DayUsage(turns = 0, liveTurns = 0, webAnswers = 0, inr = 0.0)

    @Test
    fun `plus on day 1 with nothing spent may use Live`() {
        assertTrue(LiveBudget.allowLive(PlanDefaults.of(Plan.PLUS), nothing, monthSpentInr = 0.0, dayOfMonth = 1, daysInMonth = 30))
    }

    @Test
    fun `plus stops at its daily Live turns`() {
        val today = nothing.copy(turns = 2, liveTurns = 2, inr = 1.9)
        assertFalse(LiveBudget.allowLive(PlanDefaults.of(Plan.PLUS), today, monthSpentInr = 1.9, dayOfMonth = 1, daysInMonth = 30))
    }

    @Test
    fun `plus on day 10 with 100 rupees spent has too little allowance left`() {
        // (110 − 100) / 21 days left = ₹0.48 a day, under one Live turn's ₹0.95.
        assertFalse(LiveBudget.allowLive(PlanDefaults.of(Plan.PLUS), nothing, monthSpentInr = 100.0, dayOfMonth = 10, daysInMonth = 30))
    }

    @Test
    fun `free never uses Live`() {
        val free = PlanDefaults.of(Plan.FREE)
        assertFalse(LiveBudget.allowLive(free, nothing, 0.0, 1, 30))
        assertFalse(LiveBudget.allowLive(free, nothing, 0.0, 30, 30))
    }

    @Test
    fun `today's own spend is counted against today's allowance, not twice`() {
        // Pro day 1 of 30: (360 − (5 − 5)) / 30 = ₹12 for today; ₹5 spent today leaves room.
        val today = nothing.copy(turns = 5, liveTurns = 1, inr = 5.0)
        assertTrue(LiveBudget.allowLive(PlanDefaults.of(Plan.PRO), today, monthSpentInr = 5.0, dayOfMonth = 1, daysInMonth = 30))
        val spent = today.copy(inr = 11.5)
        assertFalse(LiveBudget.allowLive(PlanDefaults.of(Plan.PRO), spent, monthSpentInr = 11.5, dayOfMonth = 1, daysInMonth = 30))
    }

    @Test
    fun `no more turns at the daily cap`() {
        val plus = PlanDefaults.of(Plan.PLUS)
        assertTrue(LiveBudget.turnAllowed(plus, nothing.copy(turns = plus.dailyTurns - 1)))
        assertFalse(LiveBudget.turnAllowed(plus, nothing.copy(turns = plus.dailyTurns)))
    }
}
