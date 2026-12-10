package com.amit.emopal.data.account

import android.content.SharedPreferences
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tells the backend this phone's FCM token once per (uid, token): when the account is Active and
 * online, and when Firebase rotates the token. [fetchToken] returns null when messaging isn't set
 * up in this build, in which case nothing happens. Prefs `device_registration` is wiped on sign-out.
 */
class DeviceRegistrar(
    private val accountState: StateFlow<AccountState>,
    private val currentUid: () -> String?,
    private val prefs: SharedPreferences,
    private val appVersion: String,
    private val fetchToken: suspend () -> String?,
    private val put: suspend (token: String, appVersion: String) -> ApiResult<Unit>,
) {
    private val mutex = Mutex()

    fun start(scope: CoroutineScope) {
        scope.launch {
            accountState
                .map { (it as? AccountState.Active)?.takeIf { a -> !a.offline }?.me?.user?.uid }
                .distinctUntilChanged()
                .collect { if (it != null) registerCurrent() }
        }
    }

    suspend fun registerCurrent() {
        if (onlineUid() == null) return
        val token = runCatching { fetchToken() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        register(token)
    }

    suspend fun onNewToken(token: String) {
        if (token.isBlank()) return
        register(token)
    }

    private suspend fun register(token: String) = mutex.withLock {
        val uid = onlineUid() ?: return
        if (prefs.getString("uid", null) == uid && prefs.getString("token", null) == token) return
        val result = put(token, appVersion)
        if (currentUid() != uid) return // account changed during the call
        if (result is ApiResult.Ok) prefs.edit().putString("uid", uid).putString("token", token).apply()
    }

    private fun onlineUid(): String? = (accountState.value as? AccountState.Active)?.takeIf { !it.offline }?.me?.user?.uid

    companion object {
        const val NAME = "device_registration"
    }
}
