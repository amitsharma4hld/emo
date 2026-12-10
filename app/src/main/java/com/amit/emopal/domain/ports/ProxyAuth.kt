package com.amit.emopal.domain.ports

/** What the Gemini proxy client needs from the signed-in account. Never log a token. */
interface ProxyAuth {
    /** A Firebase ID token for `Authorization: Bearer`; null when signed out or on failure. */
    suspend fun bearer(forceRefresh: Boolean): String?

    /** The proxy answered 403 ACCOUNT_SUSPENDED: the account gate shows Suspended. */
    fun onSuspended()

    /**
     * A Live upgrade was refused with a bare 403 (no body to confirm it): ask the backend who we
     * are (a forced refresh), which marks the account Suspended only if the backend says so.
     * True when the account is now Suspended.
     */
    suspend fun confirmSuspended(): Boolean

    /** Debug bypass only: requests may go out with just the app key when there is no token. */
    val allowKeyOnly: Boolean
}
