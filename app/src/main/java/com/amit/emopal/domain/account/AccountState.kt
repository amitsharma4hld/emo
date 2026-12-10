package com.amit.emopal.domain.account

/** How long a cached answer (Play plan, backend account) keeps holding when the source can't be reached. */
const val OFFLINE_GRACE_MS = 72L * 60 * 60 * 1000

sealed interface AccountState {
    /** Accounts aren't configured in this build (no Firebase / web client id). */
    data object NotConfigured : AccountState
    data object SignedOut : AccountState
    data object Checking : AccountState
    data class Active(val me: Me, val offline: Boolean) : AccountState
    data object Suspended : AccountState
    /** Debug builds only: development continues unsigned. The gates treat it as allowed. */
    data object DebugBypass : AccountState
}

/** Whether the wake word, camera, mic, companion service and Gemini calls may run. */
val AccountState.allowsCompanion: Boolean
    get() = this is AccountState.Active || this === AccountState.DebugBypass

/** The last good `/v1/me` answer for [uid], stamped with when it arrived. */
data class CachedMe(val uid: String, val me: Me, val at: Long)

/**
 * The account state for [uid] given the last backend [result] (null = not asked yet this run).
 * Only an explicit suspension or a signed-out user leaves Active; an unreachable backend falls
 * back to a same-uid cache for [OFFLINE_GRACE_MS]. NotFound maps to Checking: the caller signs in
 * again (POST /v1/me creates the user).
 */
fun nextState(uid: String?, cached: CachedMe?, result: ApiResult<Me>?, now: Long): AccountState {
    if (uid == null) return AccountState.SignedOut
    if (result is ApiResult.Suspended) return AccountState.Suspended
    if (result is ApiResult.Ok) return AccountState.Active(result.value, offline = false)
    if (result is ApiResult.NotFound) return AccountState.Checking
    val usable = cached != null && cached.uid == uid && now - cached.at < OFFLINE_GRACE_MS
    return if (usable) AccountState.Active(cached!!.me, offline = true) else AccountState.Checking
}
