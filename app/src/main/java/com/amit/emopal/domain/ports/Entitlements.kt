package com.amit.emopal.domain.ports

import android.app.Activity
import com.amit.emopal.domain.billing.Plan
import kotlinx.coroutines.flow.StateFlow

/** A purchasable plan. [formattedPrice] is Play's own string for the user's locale. */
data class PlanOffer(val plan: Plan, val yearly: Boolean, val formattedPrice: String, val offerToken: String)

/** The plan the user is on right now. */
interface Entitlements {
    val plan: StateFlow<Plan>

    /** Re-reads the user's Play purchases and updates [plan]. */
    suspend fun refresh()

    /** What can be bought, with Play-formatted prices. Empty when Play is unavailable. */
    suspend fun products(): List<PlanOffer>

    fun launchPurchase(activity: Activity, offer: PlanOffer)
}
