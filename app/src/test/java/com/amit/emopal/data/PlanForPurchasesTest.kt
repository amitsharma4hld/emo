package com.amit.emopal.data

import com.amit.emopal.data.billing.OwnedSub
import com.amit.emopal.data.billing.planFor
import com.amit.emopal.domain.billing.Plan
import com.android.billingclient.api.Purchase
import org.junit.Assert.assertEquals
import org.junit.Test

class PlanForPurchasesTest {
    private val purchased = Purchase.PurchaseState.PURCHASED
    private val pending = Purchase.PurchaseState.PENDING
    private val hour = 3_600_000L
    private val now = 1_000 * hour

    private fun sub(id: String, state: Int = purchased) = OwnedSub(id, state, acknowledged = true)

    @Test
    fun `plus purchased gives PLUS`() {
        assertEquals(Plan.PLUS, planFor(listOf(sub("emo_plus")), null, null, now, false))
    }

    @Test
    fun `highest purchased plan wins`() {
        assertEquals(Plan.PRO, planFor(listOf(sub("emo_plus"), sub("emo_pro")), null, null, now, false))
    }

    @Test
    fun `pending never grants`() {
        assertEquals(Plan.FREE, planFor(listOf(sub("emo_max", pending)), null, null, now, false))
    }

    @Test
    fun `unknown products never grant`() {
        assertEquals(Plan.FREE, planFor(listOf(sub("something_else")), null, null, now, false))
    }

    @Test
    fun `no subscriptions is FREE when refresh worked`() {
        assertEquals(Plan.FREE, planFor(emptyList(), Plan.PRO, now - hour, now, false))
    }

    @Test
    fun `failed refresh holds the cached plan inside 72 hours`() {
        assertEquals(Plan.PRO, planFor(emptyList(), Plan.PRO, now - 71 * hour, now, true))
    }

    @Test
    fun `failed refresh falls to FREE after 72 hours`() {
        assertEquals(Plan.FREE, planFor(emptyList(), Plan.PRO, now - 73 * hour, now, true))
    }

    @Test
    fun `failed refresh with no cache is FREE`() {
        assertEquals(Plan.FREE, planFor(emptyList(), null, null, now, true))
    }
}
