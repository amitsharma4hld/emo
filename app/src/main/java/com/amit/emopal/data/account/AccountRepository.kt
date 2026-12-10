package com.amit.emopal.data.account

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.CachedMe
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.nextState
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** The one backend call the account state needs; [EmoApi] implements it, tests fake it. */
interface AccountBackend {
    suspend fun signIn(): ApiResult<Me>
}

/** Survives process restarts: the last `/v1/me` answer and which uid the backend suspended. */
interface AccountStore {
    fun loadCached(): CachedMe?
    fun saveCached(cached: CachedMe)
    fun isSuspended(uid: String): Boolean
    fun setSuspended(uid: String, suspended: Boolean)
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
) {
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<AccountState> = _state.asStateFlow()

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
            }
        }
    }

    private fun initialState(): AccountState = startFor(auth.uid.value)

    private fun startFor(uid: String?): AccountState = when {
        bypass -> AccountState.DebugBypass
        !auth.configured -> AccountState.NotConfigured
        uid == null -> AccountState.SignedOut
        store.isSuspended(uid) -> AccountState.Suspended
        else -> nextState(uid, store.loadCached(), null, clock())
    }

    /** Asks the backend who we are and updates [state]; safe to call any time. */
    suspend fun refresh(force: Boolean = false) = lock.withLock {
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
            }
            is ApiResult.Suspended -> store.setSuspended(uid, true)
            else -> Unit
        }
        // A persisted suspension holds until the backend says otherwise.
        val next = if (result !is ApiResult.Ok && store.isSuspended(uid)) AccountState.Suspended
        else nextState(uid, store.loadCached(), result, now)
        set(next)
    }

    /** A session saw 403 ACCOUNT_SUSPENDED mid-use. */
    fun reportSuspended() {
        val uid = auth.uid.value ?: return
        store.setSuspended(uid, true)
        set(AccountState.Suspended)
    }

    suspend fun signIn(activity: Activity): SignInResult = auth.signInWithGoogle(activity)

    suspend fun signOut() = auth.signOut()

    /** Debug builds only; release builds ignore it. */
    fun continueWithoutAccount() {
        if (!debugBuild) return
        bypass = true
        set(AccountState.DebugBypass)
    }

    private fun set(next: AccountState): Unit = synchronized(setLock) {
        _state.value = next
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
