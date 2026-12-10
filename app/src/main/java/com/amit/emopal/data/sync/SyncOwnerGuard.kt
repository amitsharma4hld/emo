package com.amit.emopal.data.sync

import android.util.Log
import com.amit.emopal.data.account.LocalOwnerGuard
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the `sync` owner marker honest: whose data the local tables hold.
 * - A uid other than the owner (or the [WIPED] sentinel) wipes before it adopts the data.
 * - Every full wipe leaves [WIPED], so a companion write that lands after the wipe is never
 *   adopted by the next account. Only a phone that never had accounts (no owner at all) adopts
 *   its pre-accounts data.
 * - Firebase signing out on its own (token refresh found the user disabled / deleted) marks the
 *   wipe pending (committed) and wipes at once; our own sign-out / delete flow already does that.
 * One lock for all of it, so a wipe and an adoption never interleave.
 */
class SyncOwnerGuard(
    private val store: SyncStore,
    private val wiper: LocalWipe,
    private val currentUid: () -> String?,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) : LocalOwnerGuard {
    private val mutex = Mutex()

    override fun owns(uid: String): Boolean = store.owner().let { it == null || it == uid }

    override suspend fun ensureOwner(uid: String) = mutex.withLock {
        val owner = store.owner()
        if (owner != null && owner != uid) {
            log(if (owner == WIPED) "local data written after a wipe; wiping it" else "local data belongs to another account; wiping it")
            wiper.wipeAll(keepAccount = true)
        }
        if (store.owner() != uid) store.setOwner(uid)
    }

    override suspend fun onSignedOut() = mutex.withLock {
        if (currentUid() != null) return@withLock // signed in again before we got here
        val owner = store.owner() ?: return@withLock
        if (owner == WIPED || store.wipePending()) return@withLock // already wiped / our flow is wiping
        log("signed out outside the app's sign-out; wiping this phone")
        store.setWipePending(true)
        wipeLocked()
    }

    /** Full wipe (sign-out, delete, a finished pending wipe); leaves the [WIPED] sentinel. */
    suspend fun wipe() = mutex.withLock { wipeLocked() }

    private suspend fun wipeLocked() {
        wiper.wipeAll()
        store.setOwner(WIPED)
        store.setWipePending(false)
    }

    companion object {
        private const val TAG = "EmoSync"
        /** Owner after a wipe: no account's data, and nothing here may be adopted. */
        const val WIPED = "__wiped__"
    }
}
