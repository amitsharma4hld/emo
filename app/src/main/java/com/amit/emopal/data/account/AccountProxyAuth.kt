package com.amit.emopal.data.account

import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.ProxyAuth

/** [ProxyAuth] over the Firebase session and the account gate. */
class AccountProxyAuth(
    private val auth: AuthSession,
    private val accounts: AccountRepository
) : ProxyAuth {
    override suspend fun bearer(forceRefresh: Boolean): String? = auth.idToken(forceRefresh)

    override fun onSuspended() = accounts.reportSuspended()

    override suspend fun confirmSuspended(): Boolean {
        accounts.refresh(force = true)
        return accounts.state.value === AccountState.Suspended
    }

    override val allowKeyOnly: Boolean get() = accounts.state.value === AccountState.DebugBypass
}
