package com.amit.emopal.data.billing

import android.app.Activity
import com.amit.emopal.data.FakePrefs
import com.amit.emopal.data.account.PurchaseAccount
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import com.amit.emopal.domain.billing.Plan
import com.amit.emopal.domain.ports.PlanOffer
import com.amit.emopal.domain.ports.PurchaseLaunch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import kotlinx.coroutines.launch
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerEntitlementsTest {
    private fun me(plan: String) = Me(user = MeUser(uid = "u1"), plan = plan, planSource = "play")

    private class FakePlay : PlaySource {
        val tokens = MutableStateFlow<List<String>>(emptyList())
        var refreshes = 0
        override val purchasedTokens: StateFlow<List<String>> = tokens
        override val plan: StateFlow<Plan> = MutableStateFlow(Plan.FREE)
        override suspend fun refresh() { refreshes++ }
        override suspend fun products(): List<PlanOffer> = emptyList()
        override suspend fun launchPurchase(activity: Activity, offer: PlanOffer) = PurchaseLaunch.FAILED
    }

    private class FakeAccount(initial: AccountState) : PurchaseAccount {
        override val state = MutableStateFlow(initial)
        val verified = mutableListOf<String>()
        var refreshes = 0
        var answer: (String) -> ApiResult<Me> = { ApiResult.Unavailable("io") }
        override suspend fun refresh(force: Boolean) { refreshes++ }
        override suspend fun verifyPurchase(token: String): ApiResult<Me> {
            verified += token
            return answer(token).also { r -> if (r is ApiResult.Ok) state.value = AccountState.Active(r.value, false) }
        }
    }

    private class MemoryTokens : VerifiedTokens {
        val set = mutableSetOf<Pair<String, String>>()
        override fun has(uid: String, token: String) = (uid to token) in set
        override fun add(uid: String, token: String) { set += uid to token }
    }

    private fun TestScope.build(
        account: FakeAccount, play: FakePlay = FakePlay(), debug: Boolean = false,
        override: Plan? = null, tokens: VerifiedTokens = MemoryTokens(),
    ): ServerEntitlements {
        val dbg = DebugPlanOverride(FakePrefs()).also { it.set(override) }
        return ServerEntitlements(play, account, dbg, tokens, debug, CoroutineScopeOf(this))
    }

    private fun CoroutineScopeOf(scope: TestScope) =
        kotlinx.coroutines.CoroutineScope(scope.backgroundScope.coroutineContext + UnconfinedTestDispatcher(scope.testScheduler))

    @Test fun activeProIsProWithoutAnyPlayPurchase() = runTest {
        val e = build(FakeAccount(AccountState.Active(me("PRO"), offline = false)))
        assertEquals(Plan.PRO, e.plan.value)
    }

    @Test fun offlineCachedAccountStillGivesItsPlan() = runTest {
        val e = build(FakeAccount(AccountState.Active(me("MAX"), offline = true)))
        assertEquals(Plan.MAX, e.plan.value)
    }

    @Test fun unknownPlanStringIsFree() = runTest {
        assertEquals(Plan.FREE, build(FakeAccount(AccountState.Active(me("GOLD"), false))).plan.value)
    }

    @Test fun signedOutAndBypassAreFree() = runTest {
        assertEquals(Plan.FREE, build(FakeAccount(AccountState.SignedOut)).plan.value)
        assertEquals(Plan.FREE, build(FakeAccount(AccountState.DebugBypass)).plan.value)
    }

    @Test fun debugOverrideWinsInDebugBuildOnly() = runTest {
        val active = AccountState.Active(me("PLUS"), false)
        assertEquals(Plan.MAX, build(FakeAccount(active), debug = true, override = Plan.MAX).plan.value)
        assertEquals(Plan.PLUS, build(FakeAccount(active), debug = false, override = Plan.MAX).plan.value)
        assertEquals(Plan.PRO, build(FakeAccount(AccountState.DebugBypass), debug = true, override = Plan.PRO).plan.value)
    }

    @Test fun planFollowsAccountStateChanges() = runTest {
        val account = FakeAccount(AccountState.Active(me("FREE"), false))
        val e = build(account)
        account.state.value = AccountState.Active(me("PLUS"), false)
        assertEquals(Plan.PLUS, e.plan.value)
    }

    @Test fun newPurchasedTokenIsVerifiedOnceAndNotAgain() = runTest {
        val account = FakeAccount(AccountState.Active(me("FREE"), false))
        account.answer = { ApiResult.Ok(me("PRO")) }
        val play = FakePlay().also { it.tokens.value = listOf("tok1") }
        val e = build(account, play)
        e.refresh()
        e.refresh()
        assertEquals(listOf("tok1"), account.verified)
        assertEquals(Plan.PRO, e.plan.value)
        assertEquals(2, play.refreshes)
        assertEquals(2, account.refreshes)
    }

    @Test fun purchaseFromPlayCallbackIsVerifiedWithoutRefresh() = runTest {
        val account = FakeAccount(AccountState.Active(me("FREE"), false))
        account.answer = { ApiResult.Ok(me("PLUS")) }
        val play = FakePlay()
        val e = build(account, play)
        play.tokens.value = listOf("fresh")
        assertEquals(listOf("fresh"), account.verified)
        assertEquals(Plan.PLUS, e.plan.value)
    }

    @Test fun verifiedTokensAreRememberedPerUid() = runTest {
        val tokens = MemoryTokens().also { it.add("u1", "tok1") }
        val account = FakeAccount(AccountState.Active(me("PLUS"), false))
        val play = FakePlay().also { it.tokens.value = listOf("tok1") }
        build(account, play, tokens = tokens).refresh()
        assertEquals(emptyList<String>(), account.verified)
    }

    @Test fun unavailableIsRetriedOnTheNextRefresh() = runTest {
        val account = FakeAccount(AccountState.Active(me("FREE"), false))
        val play = FakePlay()
        val e = build(account, play)
        play.tokens.value = listOf("tok1")
        assertEquals(1, account.verified.size)
        e.refresh()
        assertEquals(2, account.verified.size)
        e.refresh()
        assertEquals(3, account.verified.size)
    }

    @Test fun tokenOwnedByAnotherAccountIsNotRetriedAndSaysSo() = runTest {
        val account = FakeAccount(AccountState.Active(me("FREE"), false))
        account.answer = { ApiResult.Unavailable("PURCHASE_OWNED_BY_ANOTHER_ACCOUNT") }
        val play = FakePlay()
        val e = build(account, play)
        val messages = mutableListOf<String>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { e.purchaseMessages.collect { messages += it } }
        play.tokens.value = listOf("tok1")
        e.refresh()
        e.refresh()
        job.cancel()
        assertEquals(listOf("tok1"), account.verified)
        assertEquals(listOf("This purchase belongs to another EMO account"), messages)
        assertEquals(Plan.FREE, e.plan.value)
    }

    @Test fun nothingIsVerifiedWhileNotActive() = runTest {
        val account = FakeAccount(AccountState.SignedOut)
        val play = FakePlay().also { it.tokens.value = listOf("tok1") }
        build(account, play).refresh()
        assertEquals(emptyList<String>(), account.verified)
    }
}
