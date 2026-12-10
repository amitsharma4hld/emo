package com.amit.emopal.data.billing

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.PlanOffer
import com.amit.emopal.domain.ports.PurchaseLaunch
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
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.withContext

/**
 * [Entitlements] from the user's Google Play subscriptions. The decision lives in [planFor]; this is
 * the thin BillingClient glue around it. Debug builds let [DebugPlanOverride] win over Play.
 */
@Singleton
class PlayBillingEntitlements @Inject constructor(
    @ApplicationContext private val context: Context,
    private val debugOverride: DebugPlanOverride
) : PlaySource {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val connectLock = Mutex()
    private val refreshLock = Mutex()

    /** Cold start: the last plan Play granted, until a refresh answers (the 72 h grace is for failed ones). */
    private val playPlan = MutableStateFlow(initialPlan(cachedPlan()))

    private val _purchasedTokens = MutableStateFlow<List<String>>(emptyList())
    /** Tokens of the PURCHASED subscriptions Play reported last; the backend verifies them. */
    override val purchasedTokens: StateFlow<List<String>> = _purchasedTokens

    /** The offer whose purchase sheet is open, to remember its billing period once bought. */
    @Volatile private var pendingOffer: PlanOffer? = null

    override val plan: StateFlow<Plan> = combine(playPlan, debugOverride.override) { play, override ->
        if (BuildConfig.DEBUG && override != null) override else play
    }.stateIn(scope, SharingStarted.Eagerly, playPlan.value)

    private val client: BillingClient = BillingClient.newBuilder(context)
        .setListener(PurchasesUpdatedListener { result, purchases -> onPurchasesUpdated(result, purchases) })
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    override val billedYearly: Boolean?
        get() = prefs.getString(KEY_PERIOD_PLAN, null)
            ?.takeIf { it == playPlan.value.name && playPlan.value != Plan.FREE }
            ?.let { prefs.getBoolean(KEY_PERIOD_YEARLY, false) }

    override suspend fun refresh() = refreshLock.withLock {
        val now = System.currentTimeMillis()
        val subs = try {
            queryOwned()
        } catch (e: CancellationException) {
            // A caller's timeout, not Play being unreachable: keep the plan as it is.
            throw e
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
            _purchasedTokens.value = subs
                .filter { it.state == Purchase.PurchaseState.PURCHASED && it.productId in PRODUCT_PLAN && it.token.isNotEmpty() }
                .map { it.token }.distinct()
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
            // Base plans only: a promotional offer (offerId set) would show its own intro price.
            details.subscriptionOfferDetails.orEmpty().filter { it.offerId == null }.mapNotNull { offer ->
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

    override suspend fun launchPurchase(activity: Activity, offer: PlanOffer): PurchaseLaunch {
        if (!connect()) return PurchaseLaunch.FAILED
        val productId = PRODUCT_PLAN.entries.firstOrNull { it.value == offer.plan }?.key ?: return PurchaseLaunch.FAILED
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(productId).setProductType(BillingClient.ProductType.SUBS).build()
            )).build()
        val query = client.queryProductDetails(params)
        if (query.billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
            Log.w(TAG, "product details ${query.billingResult.responseCode}: ${query.billingResult.debugMessage}")
            return PurchaseLaunch.FAILED
        }
        val details = query.productDetailsList?.firstOrNull() ?: return PurchaseLaunch.FAILED
        // What's owned now, read fresh: a plan change must replace it, not add a second subscription.
        val owned = try {
            activeSub(queryOwned())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "can't read owned subscriptions before a purchase: ${e.message}")
            return PurchaseLaunch.FAILED
        }
        val flow = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(
                BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(details).setOfferToken(offer.offerToken).build()
            ))
        if (owned != null) {
            val from = PRODUCT_PLAN.getValue(owned.productId)
            flow.setSubscriptionUpdateParams(
                BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                    .setOldPurchaseToken(owned.token)
                    .setSubscriptionReplacementMode(replacementMode(from, billedYearly, offer.plan, offer.yearly))
                    .build()
            )
        }
        pendingOffer = offer
        // The billing flow must be launched on the main thread.
        val result = withContext(Dispatchers.Main) { client.launchBillingFlow(activity, flow.build()) }
        return when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> PurchaseLaunch.OPENED
            BillingClient.BillingResponseCode.USER_CANCELED -> PurchaseLaunch.CANCELLED
            else -> {
                Log.w(TAG, "launchBillingFlow ${result.responseCode}: ${result.debugMessage}")
                PurchaseLaunch.FAILED
            }
        }
    }

    private fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            pendingOffer?.let { offer ->
                val productId = PRODUCT_PLAN.entries.firstOrNull { it.value == offer.plan }?.key
                if (purchases.any { productId in it.products }) {
                    prefs.edit().putString(KEY_PERIOD_PLAN, offer.plan.name).putBoolean(KEY_PERIOD_YEARLY, offer.yearly).apply()
                }
            }
            pendingOffer = null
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
            purchase.products.map { OwnedSub(it, purchase.purchaseState, purchase.isAcknowledged, purchase.purchaseToken) }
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
        /** The plan and billing period last bought through this app (Play's purchase doesn't say the period). */
        const val KEY_PERIOD_PLAN = "period_plan"
        const val KEY_PERIOD_YEARLY = "period_yearly"
    }
}
