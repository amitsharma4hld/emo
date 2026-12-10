package com.amit.emopal.data.account

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.CachedMe
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.LanguageChoice
import com.amit.emopal.domain.account.nextState
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** The one backend call the account state needs; [EmoApi] implements it, tests fake it. */
interface AccountBackend {
    suspend fun signIn(): ApiResult<Me>
    suspend fun updateProfile(patch: ProfilePatch): ApiResult<Me>
    suspend fun verifyPurchase(token: String): ApiResult<Me>
}

/** What the plan layer needs from the account: its state, a refresh, and purchase verification. */
interface PurchaseAccount {
    val state: StateFlow<AccountState>
    suspend fun refresh(force: Boolean = false)
    /** Verifies [token] for [uid]; answers Unavailable("account changed") when the signed-in uid isn't [uid]. */
    suspend fun verifyPurchase(uid: String, token: String): ApiResult<Me>
}

/** The on-device conversation language (the existing ProactiveStateStore setting). */
interface LocalLanguage {
    fun get(): ConversationLanguage
    fun set(language: ConversationLanguage)
}

/** Survives process restarts: the last `/v1/me` answer and which uid the backend suspended. */
interface AccountStore {
    fun loadCached(): CachedMe?
    fun saveCached(cached: CachedMe)
    fun isSuspended(uid: String): Boolean
    fun setSuspended(uid: String, suspended: Boolean)
    /** Whether this uid has answered (or been restored from) the first-run language question. */
    fun languageAsked(uid: String): Boolean
    fun setLanguageAsked(uid: String)
    /** A language choice the server hasn't confirmed yet (offline); retried on the next refresh. */
    fun pendingLanguage(uid: String): String?
    fun setPendingLanguage(uid: String, value: String?)
}

class PrefsAccountStore(private val prefs: SharedPreferences) : AccountStore {
    constructor(context: Context) : this(context.getSharedPreferences("account", Context.MODE_PRIVATE))

    override fun loadCached(): CachedMe? {
        val uid = prefs.getString(KEY_UID, null) ?: return null
        val raw = prefs.getString(KEY_ME, null) ?: return null
        val at = prefs.getLong(KEY_AT, 0L)
        val me = runCatching { json.decodeFromString(Me.serializer(), raw) }.getOrNull() ?: return null
        return CachedMe(uid, me, at)
    }

    override fun saveCached(cached: CachedMe) {
        prefs.edit()
            .putString(KEY_UID, cached.uid)
            .putString(KEY_ME, json.encodeToString(Me.serializer(), cached.me))
            .putLong(KEY_AT, cached.at)
            .apply()
    }

    override fun isSuspended(uid: String): Boolean = prefs.getString(KEY_SUSPENDED_UID, null) == uid

    override fun setSuspended(uid: String, suspended: Boolean) {
        if (suspended) prefs.edit().putString(KEY_SUSPENDED_UID, uid).apply()
        else if (isSuspended(uid)) prefs.edit().remove(KEY_SUSPENDED_UID).apply()
    }

    override fun languageAsked(uid: String) = prefs.getBoolean("languageAsked:$uid", false)
    override fun setLanguageAsked(uid: String) { prefs.edit().putBoolean("languageAsked:$uid", true).apply() }
    override fun pendingLanguage(uid: String): String? = prefs.getString("pendingLanguage:$uid", null)
    override fun setPendingLanguage(uid: String, value: String?) {
        prefs.edit().apply { if (value == null) remove("pendingLanguage:$uid") else putString("pendingLanguage:$uid", value) }.apply()
    }

    private companion object {
        const val KEY_UID = "uid"
        const val KEY_ME = "me"
        const val KEY_AT = "at"
        const val KEY_SUSPENDED_UID = "suspendedUid"
        val json = Json { ignoreUnknownKeys = true }
    }
}

/**
 * Owns the signed-in / suspended / offline state that gates the whole UI and the companion
 * service. The starting state comes from the cache synchronously, so a driver who opens the app
 * offline is never put on a sign-in screen.
 */
class AccountRepository(
    private val auth: AuthSession,
    private val backend: AccountBackend,
    private val store: AccountStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val debugBuild: Boolean,
    private val localLanguage: LocalLanguage,
    private val ownerGuard: LocalOwnerGuard = LocalOwnerGuard.None,
    private val moving: () -> Boolean = { false },
    private val driveEnds: Flow<Unit> = emptyFlow(),
) : PurchaseAccount {
    private val _state = MutableStateFlow(initialState())
    override val state: StateFlow<AccountState> = _state.asStateFlow()

    private val _needsLanguageChoice = MutableStateFlow(computeNeedsLanguage(_state.value))
    /** True while the first-run language popup is due: Active, no server language, never asked. */
    val needsLanguageChoice: StateFlow<Boolean> = _needsLanguageChoice.asStateFlow()

    private val lock = Mutex()
    private var retryJob: Job? = null
    private var bypass = false
    private val setLock = Any()
    private var lastRefreshUid: String? = null
    private var lastRefreshAt = 0L

    init {
        scope.launch {
            var first = true
            auth.uid.collect { uid ->
                lastRefreshUid = null // sign-out / account switch: the next refresh must ask
                if (!first) set(startFor(uid))
                first = false
                // Separate job: a slow backend call must not stop later uid changes (sign-out) being seen.
                if (uid != null) scope.launch { refresh() }
                // Signed out by anyone (Firebase on its own included): never leave this account's data behind.
                else if (auth.configured && !bypass) scope.launch { ownerGuard.onSignedOut() }
            }
        }
        scope.launch {
            // A stale cache held only because the car was moving: the normal rule applies again.
            driveEnds.collect { if ((_state.value as? AccountState.Active)?.offline == true) refresh(force = true) }
        }
    }

    private fun initialState(): AccountState = startFor(auth.uid.value)

    private fun startFor(uid: String?): AccountState = when {
        bypass -> AccountState.DebugBypass
        !auth.configured -> AccountState.NotConfigured
        uid == null -> AccountState.SignedOut
        store.isSuspended(uid) -> AccountState.Suspended
        // Another account's data is still here: wait for refresh to wipe it before going Active.
        else -> nextState(uid, store.loadCached(), null, clock(), moving())
            .let { if (it is AccountState.Active && !ownerGuard.owns(uid)) AccountState.Checking else it }
    }

    /** Asks the backend who we are and updates [state]; safe to call any time. */
    override suspend fun refresh(force: Boolean) = lock.withLock {
        val uid = auth.uid.value ?: return@withLock set(startFor(null))
        if (!auth.configured || bypass) return@withLock
        // Cold start fires this from several places at once; one answer per 10 s is enough.
        if (!force && uid == lastRefreshUid && clock() - lastRefreshAt < DEDUPE_MS) return@withLock
        var result = backend.signIn()
        if (result is ApiResult.NotFound) result = backend.signIn() // POST creates the user
        // Signed out (or switched account) while the call was in flight: the answer is stale.
        if (auth.uid.value != uid) return@withLock
        val now = clock()
        if (result is ApiResult.Ok || result is ApiResult.Suspended) {
            lastRefreshUid = uid
            lastRefreshAt = now
        }
        when (result) {
            is ApiResult.Ok -> {
                store.saveCached(CachedMe(uid, result.value, now))
                store.setSuspended(uid, false)
                restoreLanguage(uid, result.value)
            }
            is ApiResult.Suspended -> store.setSuspended(uid, true)
            else -> Unit
        }
        // A persisted suspension holds until the backend says otherwise.
        val next = if (result !is ApiResult.Ok && store.isSuspended(uid)) AccountState.Suspended
        else nextState(uid, store.loadCached(), result, now, moving())
        if (next is AccountState.Active) {
            // Before this uid is Active anywhere: another account's leftovers are wiped first.
            ownerGuard.ensureOwner(uid)
            if (auth.uid.value != uid) return@withLock
        }
        set(next)
        if (result is ApiResult.Ok) flushPendingLanguage(uid)
    }

    /** Sends a Play purchase token for verification; an Ok answer (the new plan) becomes the account state. */
    override suspend fun verifyPurchase(uid: String, token: String): ApiResult<Me> = lock.withLock {
        if (auth.uid.value != uid) return@withLock ApiResult.Unavailable("account changed")
        if (!auth.configured || bypass) return@withLock ApiResult.Unavailable("no account")
        val result = backend.verifyPurchase(token)
        // Signed out (or switched account) while the call was in flight: the answer is stale.
        if (auth.uid.value != uid) return@withLock ApiResult.Unavailable("account changed")
        when (result) {
            is ApiResult.Ok -> {
                ownerGuard.ensureOwner(uid)
                if (auth.uid.value != uid) return@withLock ApiResult.Unavailable("account changed")
                applyMe(uid, result.value)
            }
            is ApiResult.Suspended -> reportSuspended()
            else -> Unit
        }
        result
    }

    /** A fresh `/v1/me` answer for [uid] from a call other than refresh: cache it and make it the state. */
    private fun applyMe(uid: String, me: Me) {
        store.saveCached(CachedMe(uid, me, clock()))
        store.setSuspended(uid, false)
        set(AccountState.Active(me, offline = false))
    }

    /** First-run popup answer: saved on the device now, sent to the account (queued if offline). */
    suspend fun setLanguage(choice: LanguageChoice) {
        val uid = auth.uid.value ?: return
        localLanguage.set(choice.conversation)
        queueServerLanguage(uid, choice)
    }

    /** Settings already saved [language] locally; mirror it to the account when signed in and Active. */
    suspend fun syncLanguageFromSettings(language: ConversationLanguage) {
        val uid = auth.uid.value ?: return
        val active = _state.value as? AccountState.Active ?: return
        val current = store.pendingLanguage(uid) ?: active.me.user.language
        val choice = LanguageChoice.fromConversation(language, current)
        if (choice.serverValue == current) return
        queueServerLanguage(uid, choice)
    }

    private suspend fun queueServerLanguage(uid: String, choice: LanguageChoice) = lock.withLock {
        store.setLanguageAsked(uid)
        store.setPendingLanguage(uid, choice.serverValue)
        recomputeNeedsLanguage()
        flushPendingLanguage(uid)
    }

    /** Sends the pending language, if any. Caller holds [lock]. */
    private suspend fun flushPendingLanguage(uid: String) {
        val pending = store.pendingLanguage(uid) ?: return
        val result = backend.updateProfile(ProfilePatch(language = pending))
        if (auth.uid.value != uid) return
        when (result) {
            is ApiResult.Ok -> {
                // A newer choice made while this call was in flight stays pending.
                if (store.pendingLanguage(uid) == pending) store.setPendingLanguage(uid, null)
                store.saveCached(CachedMe(uid, result.value, clock()))
                if (_state.value is AccountState.Active) set(AccountState.Active(result.value, offline = false))
            }
            is ApiResult.Suspended -> reportSuspended()
            // The server refuses this value as sent (400): retrying it on every refresh would never succeed.
            is ApiResult.Unavailable -> if (result.badRequest != null && store.pendingLanguage(uid) == pending) {
                store.setPendingLanguage(uid, null)
            }
            else -> Unit // offline / 401: stays pending for the next successful refresh
        }
    }

    /** A restored account already has a language: use it on this phone without asking. */
    private fun restoreLanguage(uid: String, me: Me) {
        if (store.languageAsked(uid) || store.pendingLanguage(uid) != null) return
        val choice = LanguageChoice.fromServer(me.user.language) ?: return
        localLanguage.set(choice.conversation)
        store.setLanguageAsked(uid)
    }

    private fun computeNeedsLanguage(state: AccountState): Boolean {
        val active = state as? AccountState.Active ?: return false
        return active.me.user.language == null && !store.languageAsked(active.me.user.uid)
    }

    private fun recomputeNeedsLanguage() { _needsLanguageChoice.value = computeNeedsLanguage(_state.value) }

    /** A session saw 403 ACCOUNT_SUSPENDED mid-use. */
    fun reportSuspended() {
        val uid = auth.uid.value ?: return
        store.setSuspended(uid, true)
        set(AccountState.Suspended)
    }

    suspend fun signIn(activity: Activity): SignInResult = auth.signInWithGoogle(activity)

    /** Debug builds only; release builds ignore it. */
    fun continueWithoutAccount() {
        if (!debugBuild) return
        bypass = true
        set(AccountState.DebugBypass)
    }

    private fun set(next: AccountState): Unit = synchronized(setLock) {
        _state.value = next
        recomputeNeedsLanguage()
        if (next !is AccountState.Checking) {
            retryJob?.cancel()
            retryJob = null
        } else if (retryJob?.isActive != true) {
            retryJob = scope.launch {
                var wait = RETRY_START_MS
                while (true) {
                    delay(wait)
                    refresh(force = true)
                    wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
                }
            }
        }
    }

    companion object {
        const val RETRY_START_MS = 5_000L
        const val RETRY_MAX_MS = 60_000L
        const val DEDUPE_MS = 10_000L
    }
}
