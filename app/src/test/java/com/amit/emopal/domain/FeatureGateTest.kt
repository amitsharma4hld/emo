package com.amit.emopal.domain

import com.amit.emopal.data.ai.PetTools
import com.amit.emopal.domain.billing.FeatureGate
import com.amit.emopal.domain.billing.Gate
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.ports.DayUsage
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureGateTest {
    private val free = PlanDefaults.of(Plan.FREE)
    private val plus = PlanDefaults.of(Plan.PLUS)
    private val max = PlanDefaults.of(Plan.MAX)
    private fun usage(web: Int = 0) = DayUsage(turns = 0, liveTurns = 0, webAnswers = web, inr = 0.0)

    private fun names(tool: com.amit.emopal.data.ai.Tool) =
        tool.toJson()["functionDeclarations"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    @Test fun `free declares exactly the free tools`() {
        assertEquals(PetTools.FREE_TOOL_NAMES, names(PetTools.toolFor(free)).toSet())
        assertEquals(PetTools.FREE_TOOL_NAMES.size, names(PetTools.toolFor(free)).size)
    }

    @Test fun `plus declares all 41 tools`() {
        assertEquals(41, names(PetTools.toolFor(plus)).size)
    }

    @Test fun `web answers used up are denied with the exact text`() {
        assertEquals(
            Gate.Denied("Daily web answers are used up for today. Tell the driver kindly; they reset at midnight."),
            FeatureGate.check(PetCommand.WebSearch("x"), plus, usage(web = 5), 0)
        )
        assertEquals(Gate.Allowed, FeatureGate.check(PetCommand.WebSearch("x"), plus, usage(web = 4), 0))
    }

    @Test fun `free saved places cap`() {
        val save = PetCommand.SavePlace("home", "12 Sector 45")
        assertEquals(
            Gate.Denied("Saved places are full on this plan. Tell the driver kindly."),
            FeatureGate.check(save, free, usage(), 2)
        )
        assertEquals(Gate.Allowed, FeatureGate.check(save, free, usage(), 1))
        assertEquals(Gate.Allowed, FeatureGate.check(save, plus, usage(), 500))
    }

    @Test fun `memory writes are denied without full memory`() {
        val pref = PetCommand.RememberPreference(MemoryCategory.entries.first(), "likes tea")
        assertTrue(FeatureGate.check(pref, free, usage(), 0) is Gate.Denied)
        assertTrue(FeatureGate.check(PetCommand.RememberFact("Asha", "likes tea"), free, usage(), 0) is Gate.Denied)
        assertEquals(Gate.Allowed, FeatureGate.check(pref, plus, usage(), 0))
    }

    @Test fun `safety is never gated`() {
        assertEquals(Gate.Allowed, FeatureGate.check(PetCommand.WatchMe(15), free, usage(web = 99), 99))
        assertEquals(Gate.Allowed, FeatureGate.check(PetCommand.StopWatching, free, usage(web = 99), 99))
    }

    @Test fun `cabin enrollment cap`() {
        assertFalse(FeatureGate.canEnroll(plus, 4))
        assertTrue(FeatureGate.canEnroll(plus, 3))
        assertTrue(FeatureGate.canEnroll(max, 1000))
        assertFalse(FeatureGate.canEnroll(free, 1))
    }
}
