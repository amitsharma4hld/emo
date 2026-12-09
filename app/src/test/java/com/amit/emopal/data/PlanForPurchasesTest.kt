package com.amit.emopal.data

import com.amit.emopal.data.billing.OwnedSub
import com.amit.emopal.data.billing.activeSub
import com.amit.emopal.data.billing.initialPlan
import com.amit.emopal.data.billing.planFor
import com.amit.emopal.data.billing.replacementMode
import com.amit.emopal.domain.billing.Plan
import com.android.billingclient.api.BillingFlowParams.SubscriptionUpdateParams.ReplacementMode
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

    @Test
    fun `a paying driver starts on the cached plan however long ago it was read`() {
        assertEquals(Plan.PRO, initialPlan(Plan.PRO))
        assertEquals(Plan.FREE, initialPlan(null))
    }

    @Test
    fun `the active subscription is the highest purchased one, with its token`() {
        val subs = listOf(
            OwnedSub("emo_plus", purchased, true, token = "t-plus"),
            OwnedSub("emo_max", pending, true, token = "t-max"),
            OwnedSub("emo_pro", purchased, true, token = "t-pro")
        )
        assertEquals("t-pro", activeSub(subs)?.token)
        assertEquals(null, activeSub(listOf(sub("emo_max", pending))))
    }

    @Test
    fun `upgrades charge the prorated difference now, downgrades wait for renewal`() {
        assertEquals(ReplacementMode.CHARGE_PRORATED_PRICE, replacementMode(Plan.PLUS, false, Plan.PRO, false))
        assertEquals(ReplacementMode.CHARGE_PRORATED_PRICE, replacementMode(Plan.PRO, true, Plan.MAX, true))
        assertEquals(ReplacementMode.DEFERRED, replacementMode(Plan.MAX, false, Plan.PLUS, false))
        assertEquals(ReplacementMode.DEFERRED, replacementMode(Plan.PRO, true, Plan.PLUS, false))
    }

    @Test
    fun `an upgrade that also changes the billing period, or from an unknown one, is time-prorated`() {
        assertEquals(ReplacementMode.WITH_TIME_PRORATION, replacementMode(Plan.PLUS, false, Plan.PRO, true))
        assertEquals(ReplacementMode.WITH_TIME_PRORATION, replacementMode(Plan.PLUS, null, Plan.PRO, false))
    }

    @Test
    fun `switching the same plan to yearly is time-prorated now, to monthly at renewal`() {
        assertEquals(ReplacementMode.WITH_TIME_PRORATION, replacementMode(Plan.PRO, false, Plan.PRO, true))
        assertEquals(ReplacementMode.DEFERRED, replacementMode(Plan.PRO, true, Plan.PRO, false))
    }
}
