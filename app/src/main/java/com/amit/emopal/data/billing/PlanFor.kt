package com.amit.emopal.data.billing

import com.amit.emopal.domain.billing.Plan
import com.android.billingclient.api.Purchase

/** One subscription product the Play account owns. [state] is a [Purchase.PurchaseState]. */
data class OwnedSub(val productId: String, val state: Int, val acknowledged: Boolean)

/** How long a cached plan keeps holding when Play can't be reached. */
const val OFFLINE_GRACE_MS = 72L * 60 * 60 * 1000

/** Play subscription product id for each paid plan. */
val PRODUCT_PLAN: Map<String, Plan> = mapOf(
    "emo_plus" to Plan.PLUS,
    "emo_pro" to Plan.PRO,
    "emo_max" to Plan.MAX
)

/**
 * The plan these purchases grant. The highest PURCHASED subscription wins; pending or unknown ones
 * never grant. When Play couldn't be reached ([refreshFailed]) the cached plan holds for 72 hours.
 */
fun planFor(subs: List<OwnedSub>, cachedPlan: Plan?, cachedAt: Long?, now: Long, refreshFailed: Boolean): Plan {
    if (refreshFailed) {
        return if (cachedPlan != null && cachedAt != null && now - cachedAt < OFFLINE_GRACE_MS) cachedPlan else Plan.FREE
    }
    return subs
        .filter { it.state == Purchase.PurchaseState.PURCHASED }
        .mapNotNull { PRODUCT_PLAN[it.productId] }
        .maxOrNull() ?: Plan.FREE
}
