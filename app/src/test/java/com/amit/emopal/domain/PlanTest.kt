package com.amit.emopal.domain

import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.billing.PlanDefaults
import com.amit.emopal.domain.billing.PlanLimits
import org.junit.Assert.assertEquals
import org.junit.Test

class PlanTest {
    private val max = Int.MAX_VALUE

    @Test
    fun `defaults match the plans table`() {
        assertEquals(PlanLimits(10, 0, 50.0, 0, 1, 2, false, false, false), PlanDefaults.of(Plan.FREE))
        assertEquals(PlanLimits(40, 2, 110.0, 5, 4, max, true, false, true), PlanDefaults.of(Plan.PLUS))
        assertEquals(PlanLimits(150, 8, 360.0, 30, 8, max, true, true, true), PlanDefaults.of(Plan.PRO))
        assertEquals(PlanLimits(400, 400, 1400.0, 100, max, max, true, true, true, fullLive = true), PlanDefaults.of(Plan.MAX))
    }
}
