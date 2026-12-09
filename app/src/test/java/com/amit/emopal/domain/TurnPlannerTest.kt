package com.amit.emopal.domain

import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.ports.DayUsage
import com.amit.emopal.domain.service.FillerCategory
import com.amit.emopal.domain.service.TurnPlanner
import com.amit.emopal.domain.service.TurnRoute
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnPlannerTest {

    private val planner = TurnPlanner()
    private val day1 = LocalDate.of(2026, 12, 1)
    private val fresh = DayUsage(turns = 0, liveTurns = 0, webAnswers = 0, inr = 0.0)

    private fun route(text: String, plan: Plan, today: DayUsage = fresh, spent: Double = 0.0) =
        planner.route(text, PlanDefaults.of(plan), today, spent, day1, knownPlaces = emptyList())

    @Test
    fun `shortcuts beat the cap`() {
        val capped = fresh.copy(turns = PlanDefaults.of(Plan.FREE).dailyTurns)
        assertEquals(TurnRoute.Shortcut(PetCommand.WatchMe(15)), route("मुझे नींद आ रही है", Plan.FREE, capped))
    }

    @Test
    fun `a command goes to lite with its filler`() {
        assertEquals(TurnRoute.Lite(FillerCategory.MUSIC), route("Play a video of Kishore Kumar", Plan.PRO))
    }

    @Test
    fun `conversation goes to Live while the plan allows it`() {
        val chat = "आज मेरा दिन बहुत खराब निकला।"
        assertEquals(TurnRoute.Live, route(chat, Plan.PRO))
        assertEquals(TurnRoute.Lite(FillerCategory.GENERIC), route(chat, Plan.FREE))
        assertEquals(TurnRoute.Capped, route(chat, Plan.PRO, fresh.copy(turns = PlanDefaults.of(Plan.PRO).dailyTurns)))
    }

    @Test
    fun `conversation falls back to lite once the day's Live budget is gone`() {
        val today = fresh.copy(turns = 3, liveTurns = 2)
        assertEquals(TurnRoute.Lite(FillerCategory.GENERIC), route("आज मेरा दिन बहुत खराब निकला।", Plan.PLUS, today))
    }
}
