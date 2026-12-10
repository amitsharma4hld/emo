package com.amit.emopal.data.account

import android.app.Activity
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.CachedMe
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import com.amit.emopal.domain.account.LanguageChoice
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
        val patches = mutableListOf<ProfilePatch>()
        var patchAnswer: ApiResult<Me> = ApiResult.Unavailable("io")
        override suspend fun updateProfile(patch: ProfilePatch): ApiResult<Me> {
            patches += patch
            return patchAnswer
        }
        var verifyAnswer: ApiResult<Me> = ApiResult.Unavailable("io")
        val verified = mutableListOf<String>()
        var onVerify: () -> Unit = {}
        override suspend fun verifyPurchase(token: String): ApiResult<Me> {
            verified += token
            onVerify()
            return verifyAnswer
        }
        override suspend fun signIn(): ApiResult<Me> {
            calls++
            return if (answers.size > 1) answers.removeFirst() else answers.first()
        }
    }

    private class MemoryStore : AccountStore {
        var cached: CachedMe? = null
        var suspendedUid: String? = null
        val asked = mutableSetOf<String>()
        val pending = mutableMapOf<String, String>()
        override fun languageAsked(uid: String) = uid in asked
        override fun setLanguageAsked(uid: String) { asked += uid }
        override fun pendingLanguage(uid: String) = pending[uid]
        override fun setPendingLanguage(uid: String, value: String?) {
            if (value == null) pending.remove(uid) else pending[uid] = value
        }
        override fun loadCached() = cached
        override fun saveCached(cached: CachedMe) { this.cached = cached }
        override fun isSuspended(uid: String) = suspendedUid == uid
        override fun setSuspended(uid: String, suspended: Boolean) {
            if (suspended) suspendedUid = uid else if (suspendedUid == uid) suspendedUid = null
        }
    }

    private fun me() = Me(user = MeUser(uid = "u1"), plan = "free", planSource = "none")

    private class FakeLocalLanguage(var value: ConversationLanguage = ConversationLanguage.DEFAULT) : LocalLanguage {
        override fun get() = value
        override fun set(language: ConversationLanguage) { value = language }
    }

    private val local = FakeLocalLanguage()

    /** Records the order of owner checks against the account states seen so far. */
    private class FakeGuard(var owner: String? = null) : LocalOwnerGuard {
        val events = mutableListOf<String>()
        var seen: () -> List<AccountState> = { emptyList() }
        var statesAtWipe: List<AccountState>? = null
        override fun owns(uid: String) = owner == null || owner == uid
        override suspend fun ensureOwner(uid: String) {
            if (owner != null && owner != uid) {
                events += "wipe"
                statesAtWipe = seen()
            }
            owner = uid
        }
        override suspend fun onSignedOut() { events += "signedOut" }
    }

    private fun TestScope.repo(
        auth: AuthSession, backend: AccountBackend, store: AccountStore, debug: Boolean = false,
        guard: LocalOwnerGuard = FakeGuard(), moving: () -> Boolean = { false },
        driveEnds: MutableSharedFlow<Unit> = MutableSharedFlow(),
    ) = AccountRepository(
        auth, backend, store, CoroutineScopeOf(this), { testScheduler.currentTime }, debug, local,
        ownerGuard = guard, moving = moving, driveEnds = driveEnds,
    )

    /** Every state [r] takes, in order (an unconfined collector sees each one). */
    private fun TestScope.statesOf(r: AccountRepository): MutableList<AccountState> {
        val states = mutableListOf<AccountState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.state.collect { states += it } }
        return states
    }

    private fun meOf(uid: String) = Me(user = MeUser(uid = uid), plan = "free", planSource = "none")

    @Test fun anotherAccountsDataIsWipedBeforeTheNewUidIsEverActive() = runTest(StandardTestDispatcher()) {
        val guard = FakeGuard(owner = "A")
        val r = repo(FakeAuth("u1"), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me())))), MemoryStore(), guard = guard)
        val states = statesOf(r)
        guard.seen = { states.toList() }
        runCurrent()
        assertEquals(listOf("wipe"), guard.events)
        assertTrue(guard.statesAtWipe!!.none { it is AccountState.Active })
        assertEquals(AccountState.Active(me(), offline = false), r.state.value)
        assertEquals("u1", guard.owner)
    }

    @Test fun aCachedAccountOverAnotherOwnersDataStartsCheckingNotActive() = runTest(StandardTestDispatcher()) {
        val guard = FakeGuard(owner = "A")
        val store = MemoryStore().also { it.cached = CachedMe("u1", me(), 0) }
        val r = repo(FakeAuth("u1"), FakeBackend(ArrayDeque(listOf(ApiResult.Unavailable("io")))), store, guard = guard)
        val states = statesOf(r)
        guard.seen = { states.toList() }
        assertEquals(AccountState.Checking, r.state.value)
        runCurrent()
        assertEquals(listOf("wipe"), guard.events)
        assertTrue(guard.statesAtWipe!!.none { it is AccountState.Active })
        assertEquals(AccountState.Active(me(), offline = true), r.state.value)
    }

    @Test fun switchingAccountsWipesBeforeTheSecondIsActive() = runTest(StandardTestDispatcher()) {
        val guard = FakeGuard()
        val auth = FakeAuth("u1")
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(auth, backend, MemoryStore(), guard = guard)
        runCurrent()
        assertEquals("u1", guard.owner)
        val states = statesOf(r)
        guard.seen = { states.toList() }
        backend.answers.clear(); backend.answers.add(ApiResult.Ok(meOf("u2")))
        auth.uid.value = "u2"
        runCurrent()
        assertEquals(listOf("wipe"), guard.events)
        assertTrue(guard.statesAtWipe!!.none { it is AccountState.Active && it.me.user.uid == "u2" })
        assertEquals(AccountState.Active(meOf("u2"), offline = false), r.state.value)
    }

    @Test fun firebaseSigningOutOnItsOwnTellsTheOwnerGuard() = runTest(StandardTestDispatcher()) {
        val guard = FakeGuard()
        val auth = FakeAuth("u1")
        val r = repo(auth, FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me())))), MemoryStore(), guard = guard)
        runCurrent()
        assertTrue(guard.events.isEmpty())
        auth.uid.value = null // e.g. the token refresh found the user disabled
        runCurrent()
        assertEquals(AccountState.SignedOut, r.state.value)
        assertEquals(listOf("signedOut"), guard.events)
    }

    @Test fun aStaleCacheHoldsWhileDrivingUntilTheDriveEnds() = runTest(StandardTestDispatcher()) {
        advanceTimeBy(73L * 60 * 60 * 1000) // past the 72 h grace
        val store = MemoryStore().also { it.cached = CachedMe("u1", me(), 0) }
        var driving = true
        val driveEnds = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Unavailable("io")))), store,
            moving = { driving }, driveEnds = driveEnds)
        assertEquals(AccountState.Active(me(), offline = true), r.state.value)
        runCurrent()
        assertEquals(AccountState.Active(me(), offline = true), r.state.value)
        driving = false
        driveEnds.tryEmit(Unit)
        runCurrent()
        assertEquals(AccountState.Checking, r.state.value)
    }

    @Test fun aLanguageTheServerRejectsIsNotRetriedForever() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(meWith(null)))))
        val r = repo(FakeAuth(), backend, store)
        runCurrent()
        backend.patchAnswer = ApiResult.Unavailable("VALIDATION_FAILED", ApiResult.BadRequest())
        r.setLanguage(LanguageChoice.HINDI)
        assertEquals(null, store.pending["u1"])
        assertEquals(ConversationLanguage.HINDI, local.value) // still used on this phone
    }

    @Test fun proxyAuthConfirmsSuspensionOnlyWhenTheBackendSaysSo() = runTest(StandardTestDispatcher()) {
        val auth = FakeAuth()
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(auth, backend, MemoryStore())
        runCurrent()
        val proxy = AccountProxyAuth(auth, r)
        backend.answers.clear(); backend.answers.add(ApiResult.Unavailable("HTTP 403"))
        assertEquals(false, proxy.confirmSuspended())
        assertTrue(r.state.value is AccountState.Active)
        backend.answers.clear(); backend.answers.add(ApiResult.Suspended)
        assertEquals(true, proxy.confirmSuspended())
        assertEquals(AccountState.Suspended, r.state.value)
    }

    private fun meWith(language: String?) = Me(user = MeUser(uid = "u1", language = language), plan = "free", planSource = "none")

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
        auth.signOut(); runCurrent()
        assertEquals(AccountState.SignedOut, r.state.value)
    }

    @Test fun staleRefreshResultAfterSignOutIsDropped() = runTest(StandardTestDispatcher()) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val backend = object : AccountBackend {
            override suspend fun signIn(): ApiResult<Me> { gate.await(); return ApiResult.Suspended }
            override suspend fun updateProfile(patch: ProfilePatch): ApiResult<Me> = ApiResult.Unavailable("x")
            override suspend fun verifyPurchase(token: String): ApiResult<Me> = ApiResult.Unavailable("x")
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

    // ---- language ----

    @Test fun promptDueForActiveWithNoLanguageUntilChosen() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(FakeAuth(), backend, MemoryStore())
        runCurrent()
        assertTrue(r.needsLanguageChoice.value)
        backend.patchAnswer = ApiResult.Ok(meWith("hinglish"))
        r.setLanguage(LanguageChoice.HINGLISH)
        assertEquals(false, r.needsLanguageChoice.value)
    }

    @Test fun promptNotDueWhenServerHasLanguage() = runTest(StandardTestDispatcher()) {
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(meWith("english"))))), MemoryStore())
        runCurrent()
        assertEquals(false, r.needsLanguageChoice.value)
    }

    @Test fun promptNotDueInDebugBypass() = runTest(StandardTestDispatcher()) {
        val r = repo(FakeAuth(configured = false), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me())))), MemoryStore(), debug = true)
        r.continueWithoutAccount()
        assertEquals(false, r.needsLanguageChoice.value)
    }

    @Test fun setLanguageSavesLocallyPatchesAndAppliesReturnedMe() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(FakeAuth(), backend, store)
        runCurrent()
        backend.patchAnswer = ApiResult.Ok(meWith("english"))
        r.setLanguage(LanguageChoice.ENGLISH)
        assertEquals(ConversationLanguage.ENGLISH_INDIA, local.value)
        assertEquals(listOf(ProfilePatch(language = "english")), backend.patches)
        assertEquals(AccountState.Active(meWith("english"), offline = false), r.state.value)
        assertEquals("english", store.cached?.me?.user?.language)
        assertEquals(null, store.pending["u1"])
        assertTrue(store.languageAsked("u1"))
    }

    @Test fun offlineChoiceStaysPendingAndRetriesOnNextRefresh() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(FakeAuth(), backend, store)
        runCurrent()
        r.setLanguage(LanguageChoice.HINDI) // patchAnswer = Unavailable
        assertEquals("hindi", store.pending["u1"])
        assertTrue(store.languageAsked("u1"))
        assertEquals(ConversationLanguage.HINDI, local.value)

        backend.patchAnswer = ApiResult.Ok(meWith("hindi"))
        advanceTimeBy(10_001)
        r.refresh()
        assertEquals(2, backend.patches.size)
        assertEquals(null, store.pending["u1"])
        assertEquals(AccountState.Active(meWith("hindi"), offline = false), r.state.value)
    }

    @Test fun restoreAppliesServerLanguageSilentlyWhenFlagUnset() = runTest(StandardTestDispatcher()) {
        local.value = ConversationLanguage.HINDI
        val store = MemoryStore()
        val r = repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(meWith("english"))))), store)
        runCurrent()
        assertEquals(ConversationLanguage.ENGLISH_INDIA, local.value)
        assertTrue(store.languageAsked("u1"))
        assertEquals(false, r.needsLanguageChoice.value)
    }

    @Test fun restoreDoesNotOverrideLocalWhenFlagAlreadySet() = runTest(StandardTestDispatcher()) {
        local.value = ConversationLanguage.ENGLISH_US
        val store = MemoryStore().also { it.asked += "u1" }
        repo(FakeAuth(), FakeBackend(ArrayDeque(listOf(ApiResult.Ok(meWith("hindi"))))), store)
        runCurrent()
        assertEquals(ConversationLanguage.ENGLISH_US, local.value)
    }

    @Test fun settingsChangeIsSentOnlyWhenActiveAndChanged() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(meWith("hinglish")))))
        val store = MemoryStore().also { it.asked += "u1" }
        val r = repo(FakeAuth(), backend, store)
        runCurrent()
        local.value = ConversationLanguage.HINDI
        r.syncLanguageFromSettings(ConversationLanguage.HINDI) // hinglish already covers HINDI
        assertEquals(0, backend.patches.size)
        local.value = ConversationLanguage.ENGLISH_US
        backend.patchAnswer = ApiResult.Ok(meWith("english"))
        r.syncLanguageFromSettings(ConversationLanguage.ENGLISH_US)
        assertEquals(listOf(ProfilePatch(language = "english")), backend.patches)
        assertEquals(ConversationLanguage.ENGLISH_US, local.value) // not rewritten to ENGLISH_INDIA
    }

    @Test fun settingsChangeIgnoredWhenNotActive() = runTest(StandardTestDispatcher()) {
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Unavailable("io"))))
        val r = repo(FakeAuth(), backend, MemoryStore())
        runCurrent()
        r.syncLanguageFromSettings(ConversationLanguage.ENGLISH_INDIA)
        assertEquals(0, backend.patches.size)
    }

    @Test fun verifiedPurchaseUpdatesStateAndCache() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(FakeAuth(), backend, store)
        runCurrent()
        val pro = me().copy(plan = "PRO")
        backend.verifyAnswer = ApiResult.Ok(pro)
        r.verifyPurchase("u1", "tok")
        assertEquals(AccountState.Active(pro, offline = false), r.state.value)
        assertEquals(pro, store.cached?.me)
    }

    @Test fun verifyAnswerIsDroppedWhenTheAccountChangedMidCall() = runTest(StandardTestDispatcher()) {
        val store = MemoryStore()
        val auth = FakeAuth()
        val backend = FakeBackend(ArrayDeque(listOf(ApiResult.Ok(me()))))
        val r = repo(auth, backend, store)
        runCurrent()
        backend.verifyAnswer = ApiResult.Ok(me().copy(plan = "PRO"))
        backend.onVerify = { auth.uid.value = "u2" }
        r.verifyPurchase("u1", "tok")
        assertEquals(me(), store.cached?.me)
        assertTrue(r.state.value !is AccountState.Active || (r.state.value as AccountState.Active).me.plan != "PRO")
    }
}
