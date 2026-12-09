package com.amit.emopal.data.billing

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.PlanOffer
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [Entitlements] from the user's Google Play subscriptions. The decision lives in [planFor]; this is
 * the thin BillingClient glue around it. Debug builds let [DebugPlanOverride] win over Play.
 */
@Singleton
class PlayBillingEntitlements @Inject constructor(
    @ApplicationContext private val context: Context,
    private val debugOverride: DebugPlanOverride
) : Entitlements {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val connectLock = Mutex()
    private val refreshLock = Mutex()

    private val playPlan = MutableStateFlow(
        // Cold start: whatever was cached holds for the 72 h grace until the first refresh answers.
        planFor(emptyList(), cachedPlan(), cachedAt(), System.currentTimeMillis(), refreshFailed = true)
    )

    override val plan: StateFlow<Plan> = combine(playPlan, debugOverride.override) { play, override ->
        if (BuildConfig.DEBUG && override != null) override else play
    }.stateIn(scope, SharingStarted.Eagerly, playPlan.value)

    private val client: BillingClient = BillingClient.newBuilder(context)
        .setListener(PurchasesUpdatedListener { result, purchases -> onPurchasesUpdated(result, purchases) })
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    override suspend fun refresh() = refreshLock.withLock {
        val now = System.currentTimeMillis()
        val subs = try {
            queryOwned()
        } catch (e: Exception) {
            Log.w(TAG, "Play purchases unavailable: ${e.message}")
            null
        }
        if (subs == null) {
            playPlan.value = planFor(emptyList(), cachedPlan(), cachedAt(), now, refreshFailed = true)
        } else {
            val plan = planFor(subs, null, null, now, refreshFailed = false)
            prefs.edit().putString(KEY_PLAN, plan.name).putLong(KEY_AT, now).apply()
            playPlan.value = plan
        }
    }

    override suspend fun products(): List<PlanOffer> {
        if (!connect()) return emptyList()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(PRODUCT_PLAN.keys.map {
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(it).setProductType(BillingClient.ProductType.SUBS).build()
            }).build()
        val result = client.queryProductDetails(params)
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) return emptyList()
        return result.productDetailsList.orEmpty().flatMap { details ->
            val plan = PRODUCT_PLAN[details.productId] ?: return@flatMap emptyList()
            details.subscriptionOfferDetails.orEmpty().mapNotNull { offer ->
                val yearly = when (offer.basePlanId) {
                    "monthly" -> false
                    "yearly" -> true
                    else -> return@mapNotNull null
                }
                val price = offer.pricingPhases.pricingPhaseList.lastOrNull()?.formattedPrice ?: return@mapNotNull null
                PlanOffer(plan, yearly, price, offer.offerToken)
            }
        }
    }

    override fun launchPurchase(activity: Activity, offer: PlanOffer) {
        scope.launch {
            if (!connect()) return@launch
            val productId = PRODUCT_PLAN.entries.firstOrNull { it.value == offer.plan }?.key ?: return@launch
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(productId).setProductType(BillingClient.ProductType.SUBS).build()
                )).build()
            val details = client.queryProductDetails(params).productDetailsList?.firstOrNull() ?: return@launch
            val flow = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details).setOfferToken(offer.offerToken).build()
                )).build()
            // The billing flow must be launched on the main thread.
            kotlinx.coroutines.withContext(Dispatchers.Main) { client.launchBillingFlow(activity, flow) }
        }
    }

    private fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            scope.launch {
                purchases.forEach { acknowledgeIfNeeded(it) }
                refresh()
            }
        }
    }

    private suspend fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED || purchase.isAcknowledged) return
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build())
    }

    /** Owned subscriptions, with unacknowledged PURCHASED ones acknowledged. Throws when Play can't be read. */
    private suspend fun queryOwned(): List<OwnedSub> {
        check(connect()) { "Play billing not connected" }
        val result = client.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        )
        check(result.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
            "queryPurchases ${result.billingResult.responseCode}"
        }
        return result.purchasesList.flatMap { purchase ->
            acknowledgeIfNeeded(purchase)
            purchase.products.map { OwnedSub(it, purchase.purchaseState, purchase.isAcknowledged) }
        }
    }

    /** Connects if needed. Reconnection after a drop is automatic; this also covers the first connect. */
    private suspend fun connect(): Boolean = connectLock.withLock {
        if (client.isReady) return true
        suspendCancellableCoroutine { cont ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (cont.isActive) cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
                }

                override fun onBillingServiceDisconnected() {
                    if (cont.isActive) cont.resume(false)
                }
            })
        }
    }

    private fun cachedPlan(): Plan? =
        prefs.getString(KEY_PLAN, null)?.let { name -> Plan.values().firstOrNull { it.name == name } }

    private fun cachedAt(): Long? = if (prefs.contains(KEY_AT)) prefs.getLong(KEY_AT, 0L) else null

    private companion object {
        const val TAG = "PlayBilling"
        const val PREFS = "play_entitlements"
        const val KEY_PLAN = "plan"
        const val KEY_AT = "cached_at"
    }
}
