package com.amit.emopal.domain.ports

import android.app.Activity
import com.amit.emopal.domain.billing.Plan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** A purchasable plan. [formattedPrice] is Play's own string for the user's locale. */
data class PlanOffer(val plan: Plan, val yearly: Boolean, val formattedPrice: String, val offerToken: String)

/** How [Entitlements.launchPurchase] went: Play's sheet opened, the driver backed out, or it failed. */
enum class PurchaseLaunch { OPENED, CANCELLED, FAILED }

/** The plan the user is on right now. */
interface Entitlements {
    val plan: StateFlow<Plan>

    /** One-shot messages about a purchase (e.g. it belongs to another account); the Plans screen shows them. */
    val purchaseMessages: Flow<String> get() = emptyFlow()

    /** Whether the current paid plan is billed yearly; null when not known (or on Free). */
    val billedYearly: Boolean? get() = null

    /** Re-reads the user's Play purchases and updates [plan]. */
    suspend fun refresh()

    /** What can be bought, with Play-formatted prices. Empty when Play is unavailable. */
    suspend fun products(): List<PlanOffer>

    /**
     * Opens Play's purchase sheet for [offer]. When a plan is already owned this replaces it
     * (upgrade, downgrade or billing-period switch) rather than buying a second subscription.
     */
    suspend fun launchPurchase(activity: Activity, offer: PlanOffer): PurchaseLaunch
}
