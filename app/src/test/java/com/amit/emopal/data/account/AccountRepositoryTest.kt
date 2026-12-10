package com.amit.emopal.data.account

import android.app.Activity
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.CachedMe
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountRepositoryTest {
    private class FakeAuth(uid: String? = "u1", override val configured: Boolean = true) : AuthSession {
        override val uid = MutableStateFlow(uid)
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled
        override suspend fun idToken(forceRefresh: Boolean): String? = "t"
        override suspend fun signOut() { uid.value = null }
    }

    private class FakeBackend(val answers: ArrayDeque<ApiResult<Me>> = ArrayDeque()) : AccountBackend {
        var calls = 0
        override suspend fun signIn(): ApiResult<Me> {
            calls++
            return if (answers.size > 1) answers.removeFirst() else answers.first()
        }
    }

    private class MemoryStore : AccountStore {
        var cached: CachedMe? = null
        var suspendedUid: String? = null
        override fun loadCached() = cached
        override fun saveCached(cached: CachedMe) { this.cached = cached }
        override fun isSuspended(uid: String) = suspendedUid == uid
        override fun setSuspended(uid: String, suspended: Boolean) {
            if (suspended) suspendedUid = uid else if (suspendedUid == uid) suspendedUid = null
        }
    }

    private fun me() = Me(user = MeUser(uid = "u1"), plan = "free", planSource = "none")

    private fun TestScope.repo(
        auth: AuthSession, backend: AccountBackend, store: AccountStore, debug: Boolean = false,
    ) = AccountRepository(
        auth, backend, store, CoroutineScopeOf(this), { testScheduler.currentTime }, debug
    )

    @Suppress("FunctionName")
    private fun CoroutineScopeOf(scope: TestScope) = scope.backgroundScope

    @Test fun okMakesActiveAndCaches() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me())))), store)
        runCurrent()
        assertEquals(AccountState.Active(me(), offline = false), r.state.value)
        assertEquals("u1", store.cached?.uid)
    }

    @Test fun suspendedAnswerPersistsAcrossRestartUntilLaterOk() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val first = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me())))), store)
        runCurrent()
        first.reportSuspended()
        assertEquals(AccountState.Suspended, first.state.value)

        // "Restart": a new repository over the same store, backend unreachable.
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Unavailable("io"))))
        val second = repo(FakeAuth(), backend, store)
        assertEquals(AccountState.Suspended, second.state.value)
        runCurrent()
        assertEquals(AccountState.Suspended, second.state.value)

        backend.answers.clear(); backend.answers.add(ApiResult.Ok(me()))
        advanceTimeBy(10_001)
        second.refresh()
        assertEquals(AccountState.Active(me(), offline = false), second.state.value)
        assertEquals(null, store.suspendedUid)
    }

    @Test fun suspendedFromBackendIsStored() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Suspended))), store)
        runCurrent()
        assertEquals(AccountState.Suspended, r.state.value)
        assertEquals("u1", store.suspendedUid)
    }

    @Test fun offlineWithCacheStartsActiveOffline() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore().also { it.cached = CachedMe("u1", me(), 0) }
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Unavailable("io")))), store)
        assertEquals(AccountState.Active(me(), offline = true), r.state.value)
        runCurrent()
        assertEquals(AccountState.Active(me(), offline = true), r.state.value)
    }

    @Test fun noCacheRetriesWithBackoffThenRecovers() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(
            ApiResult.Unavailable("io"), ApiResult.Unavailable("io"), ApiResult.Ok(me())
        )))
        val r = repo(FakeAuth(), backend, MemoryStore())
        runCurrent()
        assertEquals(AccountState.Checking, r.state.value)
        assertEquals(1, backend.calls)
        advanceTimeBy(5_001); runCurrent()
        assertEquals(2, backend.calls)
        assertEquals(AccountState.Checking, r.state.value)
        advanceTimeBy(10_001); runCurrent() // second wait doubled to 10 s
        assertEquals(3, backend.calls)
        assertEquals(AccountState.Active(me(), offline = false), r.state.value)
        advanceTimeBy(200_000); runCurrent()
        assertEquals(3, backend.calls) // retry loop stopped once Active
    }

    @Test fun notFoundSignsInAgain() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.NotFound, ApiResult.Ok(me()))))
        val r = repo(FakeAuth(), backend, MemoryStore())
        runCurrent()
        assertEquals(2, backend.calls)
        assertTrue(r.state.value is AccountState.Active)
    }

    @Test fun signedOutAndNotConfigured() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        assertEquals(AccountState.SignedOut, repo(FakeAuth(uid = null), backend, MemoryStore()).state.value)
        assertEquals(AccountState.NotConfigured, repo(FakeAuth(uid = null, configured = false), backend, MemoryStore()).state.value)
    }

    @Test fun debugBypassOnlyInDebugBuilds() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val debug = repo(FakeAuth(uid = null, configured = false), backend, MemoryStore(), debug = true)
        debug.continueWithoutAccount()
        assertEquals(AccountState.DebugBypass, debug.state.value)
        val release = repo(FakeAuth(uid = null, configured = false), backend, MemoryStore(), debug = false)
        release.continueWithoutAccount()
        assertEquals(AccountState.NotConfigured, release.state.value)
    }

    @Test fun signOutDropsToSignedOut() = runTest(StandardTestDispatcher()) {
        val auth = FakeAuth()
        val r = repo(auth, FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me())))), MemoryStore())
        runCurrent()
        r.signOut(); runCurrent()
        assertEquals(AccountState.SignedOut, r.state.value)
    }

    @Test fun staleRefreshResultAfterSignOutIsDropped() = runTest(StandardTestDispatcher()) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val backend = object : AccountBackend {
            override suspend fun signIn(): ApiResult<Me> { gate.await(); return ApiResult.Suspended }
        }
        val store = MemoryStore()
        val auth = FakeAuth()
        val r = repo(auth, backend, store)
        runCurrent()
        auth.signOut(); runCurrent()
        assertEquals(AccountState.SignedOut, r.state.value)
        gate.complete(Unit); runCurrent()
        assertEquals(AccountState.SignedOut, r.state.value)
        assertEquals(null, store.suspendedUid)
    }

    @Test fun refreshesWithinTenSecondsAreDeduped() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(FakeAuth(), backend, MemoryStore())
        runCurrent()
        r.refresh(); r.refresh()
        assertEquals(1, backend.calls)
        advanceTimeBy(10_001)
        r.refresh()
        assertEquals(2, backend.calls)
    }

    @Test fun notFoundWithCacheStaysActiveOffline() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore().also { it.cached = CachedMe("u1", me(), 0) }
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.NotFound))), store)
        runCurrent()
        assertEquals(AccountState.Active(me(), offline = true), r.state.value)
    }

    @Test fun failedRefreshIsNotDeduped() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Unavailable("io"))))
        val r = repo(FakeAuth(), backend, MemoryStore().also { it.cached = CachedMe("u1", me(), 0) })
        runCurrent()
        r.refresh()
        assertEquals(2, backend.calls)
    }
}
