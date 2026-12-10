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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.collectLatest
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
    /** Tokens the backend refused as another account's (409); never resent for that uid. */
    fun isRejected(uid: String, token: String): Boolean
    fun reject(uid: String, token: String)
}

class PrefsVerifiedTokens(private val prefs: SharedPreferences) : VerifiedTokens {
    override fun has(uid: String, token: String) = token in tokens("verified:$uid")
    override fun add(uid: String, token: String) = put("verified:$uid", token)
    override fun isRejected(uid: String, token: String) = token in tokens("rejected:$uid")
    override fun reject(uid: String, token: String) = put("rejected:$uid", token)

    private fun put(key: String, token: String) {
        prefs.edit().putStringSet(key, tokens(key) + token).apply()
    }

    private fun tokens(key: String): Set<String> = prefs.getStringSet(key, emptySet()).orEmpty().toSet()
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
    private val _messages = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)
    override val purchaseMessages: SharedFlow<String> = _messages

    /** True while the signed-in account has a PURCHASED Play token the backend hasn't accepted or refused. */
    private val unverified = MutableStateFlow(computeUnverified())

    override val plan: StateFlow<Plan> =
        combine(account.state, debugOverride.override, play.plan, unverified) { state, override, playPlan, pending ->
            planOf(state, override, playPlan, pending)
        }.stateIn(
            scope, SharingStarted.Eagerly,
            planOf(account.state.value, debugOverride.override.value, play.plan.value, unverified.value)
        )

    override val billedYearly: Boolean? get() = play.billedYearly

    init {
        // A purchase made in the app: Play reports the new token, the backend then verifies it.
        scope.launch { play.purchasedTokens.collect { verifyNew() } }
        scope.launch { account.state.collect { unverified.value = computeUnverified() } }
        // Still unverified (backend unreachable): retry with backoff until none remain or the account leaves Active.
        scope.launch {
            combine(account.state, unverified) { state, pending -> state is AccountState.Active && pending }
                .distinctUntilChanged()
                .collectLatest { retrying ->
                    if (!retrying) return@collectLatest
                    var wait = RETRY_START_MS
                    while (true) {
                        delay(wait)
                        verifyNew()
                        wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
                    }
                }
        }
    }

    private fun activeUid(): String? = (account.state.value as? AccountState.Active)?.me?.user?.uid

    private fun computeUnverified(): Boolean {
        val uid = activeUid() ?: return false
        return play.purchasedTokens.value.any { !verified.has(uid, it) && !verified.isRejected(uid, it) }
    }

    /**
     * The backend's plan, except that Play fills in while the backend can't have the last word: the
     * account is offline, or a purchase on this account is still waiting to be verified.
     */
    private fun planOf(state: AccountState, override: Plan?, playPlan: Plan, pending: Boolean): Plan = when {
        debugBuild && override != null -> override
        state is AccountState.Active -> {
            val server = Plan.fromServer(state.me.plan)
            if (state.offline || pending) maxOf(server, playPlan) else server
        }
        else -> Plan.FREE
    }

    override suspend fun refresh() {
        play.refresh()
        verifyNew()
        // Runs inside the session-open timeout: the usual 10 s dedupe applies.
        account.refresh(force = false)
    }

    override suspend fun products(): List<PlanOffer> = play.products()

    override suspend fun launchPurchase(activity: Activity, offer: PlanOffer): PurchaseLaunch =
        play.launchPurchase(activity, offer)

    /** Sends each Play token this account hasn't had verified; an Ok answer updates the account state. */
    private suspend fun verifyNew() = verifyLock.withLock {
        val uid = activeUid() ?: return@withLock
        for (token in play.purchasedTokens.value) {
            if (verified.has(uid, token) || verified.isRejected(uid, token)) continue
            when (val result = account.verifyPurchase(uid, token)) {
                is ApiResult.Ok -> verified.add(uid, token)
                is ApiResult.Unavailable -> if (result.cause == OWNED_BY_ANOTHER) {
                    verified.reject(uid, token)
                    _messages.tryEmit(OWNED_BY_ANOTHER_MESSAGE)
                } // other failures: retried with backoff and on the next refresh
                else -> Unit
            }
        }
        unverified.value = computeUnverified()
    }

    private companion object {
        const val RETRY_START_MS = 30_000L
        const val RETRY_MAX_MS = 300_000L
        const val OWNED_BY_ANOTHER = "PURCHASE_OWNED_BY_ANOTHER_ACCOUNT"
        const val OWNED_BY_ANOTHER_MESSAGE = "This purchase belongs to another EMO account"
    }
}
