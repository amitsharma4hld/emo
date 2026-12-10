package com.amit.emopal.data.account

/**
 * Whose data the local tables hold. The account layer asks it before a uid becomes Active, so a
 * second account never starts on the first one's memory, faces or settings. Implemented by the
 * sync layer ([com.amit.emopal.data.sync.SyncOwnerGuard]), which owns the owner marker and the wipe.
 */
interface LocalOwnerGuard {
    /** True when the local data may be shown to [uid] without a wipe (its own, or a phone that never had accounts). */
    fun owns(uid: String): Boolean

    /** Wipes another account's leftovers (keeping the signed-in account's prefs), then records [uid] as the owner. */
    suspend fun ensureOwner(uid: String)

    /** Firebase is signed out. Unless our own sign-out / delete flow is wiping, wipe the phone now. */
    suspend fun onSignedOut()

    /** No owner tracking (tests, builds without sync). */
    object None : LocalOwnerGuard {
        override fun owns(uid: String) = true
        override suspend fun ensureOwner(uid: String) = Unit
        override suspend fun onSignedOut() = Unit
    }
}
