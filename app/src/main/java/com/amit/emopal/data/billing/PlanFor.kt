package com.amit.emopal.data.billing

import com.amit.emopal.domain.billing.Plan
import com.android.billingclient.api.BillingFlowParams.SubscriptionUpdateParams.ReplacementMode
import com.android.billingclient.api.Purchase

/** One subscription product the Play account owns. [state] is a [Purchase.PurchaseState]. */
data class OwnedSub(val productId: String, val state: Int, val acknowledged: Boolean, val token: String = "")

/** How long a cached plan keeps holding when Play can't be reached. */
const val OFFLINE_GRACE_MS = 72L * 60 * 60 * 1000

/** Play subscription product id for each paid plan. */
val PRODUCT_PLAN: Map<String, Plan> = mapOf(
    "emo_plus" to Plan.PLUS,
    "emo_pro" to Plan.PRO,
    "emo_max" to Plan.MAX
)

/**
 * The plan to start on before Play has answered: the last plan Play granted, however old. The
 * 72 h grace applies only once a refresh has actually failed ([planFor]), so a paying driver back
 * after a long break isn't shown Free while Play is still being asked.
 */
fun initialPlan(cachedPlan: Plan?): Plan = cachedPlan ?: Plan.FREE

/** The subscription that grants the plan: the highest PURCHASED one; pending or unknown ones never do. */
fun activeSub(subs: List<OwnedSub>): OwnedSub? = subs
    .filter { it.state == Purchase.PurchaseState.PURCHASED && it.productId in PRODUCT_PLAN }
    .maxByOrNull { PRODUCT_PLAN.getValue(it.productId) }

/**
 * The plan these purchases grant. The highest PURCHASED subscription wins; pending or unknown ones
 * never grant. When Play couldn't be reached ([refreshFailed]) the cached plan holds for 72 hours.
 */
fun planFor(subs: List<OwnedSub>, cachedPlan: Plan?, cachedAt: Long?, now: Long, refreshFailed: Boolean): Plan {
    if (refreshFailed) {
        return if (cachedPlan != null && cachedAt != null && now - cachedAt < OFFLINE_GRACE_MS) cachedPlan else Plan.FREE
    }
    return activeSub(subs)?.let { PRODUCT_PLAN.getValue(it.productId) } ?: Plan.FREE
}

/**
 * How Play replaces the owned subscription ([from], billed yearly per [fromYearly], null if not
 * known) with [to]:
 *
 * - Upgrade, same billing period: CHARGE_PRORATED_PRICE (now, the difference for the rest of the
 *   period). Play allows it only when the price per unit of time goes up, true for every
 *   upgrade at the spec's prices, but a period change can break that, so:
 * - Upgrade with a period change, or from an unknown period: WITH_TIME_PRORATION (now, the
 *   unused time credited), which Play accepts in every case.
 * - Downgrade: DEFERRED (at renewal; the driver keeps what they paid for until then).
 * - Same plan, other period: to yearly is WITH_TIME_PRORATION (now); to monthly is DEFERRED.
 */
fun replacementMode(from: Plan, fromYearly: Boolean?, to: Plan, toYearly: Boolean): Int = when {
    to > from -> if (fromYearly == toYearly) ReplacementMode.CHARGE_PRORATED_PRICE else ReplacementMode.WITH_TIME_PRORATION
    to < from -> ReplacementMode.DEFERRED
    toYearly -> ReplacementMode.WITH_TIME_PRORATION
    else -> ReplacementMode.DEFERRED
}
