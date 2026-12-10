package com.amit.emopal.data.billing

import android.content.Context
import android.content.SharedPreferences
import android.app.Activity
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.account.PurchaseAccount
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.domain.ports.PlanOffer
import com.amit.emopal.domain.ports.PurchaseLaunch
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The Play adapter [ServerEntitlements] wraps: it also reports the subscription tokens Play holds. */
interface PlaySource : Entitlements {
    /** Tokens of the PURCHASED subscriptions Play last reported. */
    val purchasedTokens: StateFlow<List<String>>
}

/** Play tokens the backend has already accepted, remembered per account. */
interface VerifiedTokens {
    fun has(uid: String, token: String): Boolean
    fun add(uid: String, token: String)
}

class PrefsVerifiedTokens(private val prefs: SharedPreferences) : VerifiedTokens {
    override fun has(uid: String, token: String) = token in tokens(uid)

    override fun add(uid: String, token: String) {
        prefs.edit().putStringSet(key(uid), tokens(uid) + token).apply()
    }

    private fun tokens(uid: String): Set<String> = prefs.getStringSet(key(uid), emptySet()).orEmpty().toSet()
    private fun key(uid: String) = "verified:$uid"
}

/**
 * The plan the backend says the account is on. Play only supplies purchase tokens, which are
 * verified server-side; the answer (`/v1/me`) is the authority, offline cache included. Debug
 * builds let [DebugPlanOverride] win.
 */
@Singleton
class ServerEntitlements(
    private val play: PlaySource,
    private val account: PurchaseAccount,
    private val debugOverride: DebugPlanOverride,
    private val verified: VerifiedTokens,
    private val debugBuild: Boolean,
    scope: CoroutineScope,
) : Entitlements {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        play: PlayBillingEntitlements,
        account: AccountRepository,
        debugOverride: DebugPlanOverride,
    ) : this(
        play, account, debugOverride,
        PrefsVerifiedTokens(context.getSharedPreferences("verified_purchases", Context.MODE_PRIVATE)),
        BuildConfig.DEBUG,
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private val verifyLock = Mutex()
    /** Tokens the backend refused as another account's: not retried for that uid in this run. */
    private val rejected = mutableSetOf<Pair<String, String>>()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    override val purchaseMessages: SharedFlow<String> = _messages

    override val plan: StateFlow<Plan> =
        combine(account.state, debugOverride.override) { state, override -> planOf(state, override) }
            .stateIn(scope, SharingStarted.Eagerly, planOf(account.state.value, debugOverride.override.value))

    override val billedYearly: Boolean? get() = play.billedYearly

    init {
        // A purchase made in the app: Play reports the new token, the backend then verifies it.
        scope.launch { play.purchasedTokens.collect { verifyNew() } }
    }

    private fun planOf(state: AccountState, override: Plan?): Plan = when {
        debugBuild && override != null -> override
        state is AccountState.Active -> Plan.fromServer(state.me.plan)
        else -> Plan.FREE
    }

    override suspend fun refresh() {
        play.refresh()
        verifyNew()
        account.refresh(force = true)
    }

    override suspend fun products(): List<PlanOffer> = play.products()

    override suspend fun launchPurchase(activity: Activity, offer: PlanOffer): PurchaseLaunch =
        play.launchPurchase(activity, offer)

    /** Sends each Play token this account hasn't had verified; an Ok answer updates the account state. */
    private suspend fun verifyNew() = verifyLock.withLock {
        val uid = (account.state.value as? AccountState.Active)?.me?.user?.uid ?: return@withLock
        for (token in play.purchasedTokens.value) {
            if (verified.has(uid, token) || (uid to token) in rejected) continue
            when (val result = account.verifyPurchase(token)) {
                is ApiResult.Ok -> verified.add(uid, token)
                is ApiResult.Unavailable -> if (result.cause == OWNED_BY_ANOTHER) {
                    rejected += uid to token
                    _messages.tryEmit(OWNED_BY_ANOTHER_MESSAGE)
                } // other failures: retried on the next refresh
                else -> Unit
            }
        }
    }

    private companion object {
        const val OWNED_BY_ANOTHER = "PURCHASE_OWNED_BY_ANOTHER_ACCOUNT"
        const val OWNED_BY_ANOTHER_MESSAGE = "This purchase belongs to another EMO account"
    }
}
