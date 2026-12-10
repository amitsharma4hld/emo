package com.amit.emopal.data.sync

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncOwnerGuardTest {
    private val store = SyncRepositoryTest.MemStore()
    private var uid: String? = null
    private val wipes = mutableListOf<Boolean>()
    private var pendingAtWipe: Boolean? = null
    private val wiper = object : LocalWipe {
        override suspend fun wipeAll(keepAccount: Boolean) {
            pendingAtWipe = store.wipePendingFlag
            wipes += keepAccount
            store.clear()
        }
    }
    private val guard = SyncOwnerGuard(store, wiper, currentUid = { uid }, log = {})

    @Test fun another_owner_is_wiped_keeping_the_account_then_the_uid_adopts() = runTest {
        store.ownerUid = "A"
        assertFalse(guard.owns("B"))
        guard.ensureOwner("B")
        assertEquals(listOf(true), wipes)
        assertEquals("B", store.ownerUid)
        assertTrue(guard.owns("B"))
    }

    @Test fun a_phone_that_never_had_accounts_adopts_without_a_wipe() = runTest {
        assertTrue(guard.owns("B"))
        guard.ensureOwner("B")
        assertTrue(wipes.isEmpty())
        assertEquals("B", store.ownerUid)
    }

    @Test fun after_a_wipe_the_sentinel_owner_makes_any_sign_in_wipe_late_writes_first() = runTest {
        store.ownerUid = "A"
        guard.wipe()
        assertEquals(SyncOwnerGuard.WIPED, store.ownerUid)
        // A late companion write landed after the wipe; B must not adopt it.
        assertFalse(guard.owns("B"))
        guard.ensureOwner("B")
        assertEquals(listOf(false, true), wipes)
        assertEquals("B", store.ownerUid)
    }

    @Test fun firebase_signing_out_on_its_own_marks_the_wipe_pending_and_wipes() = runTest {
        store.ownerUid = "A"
        guard.onSignedOut()
        assertEquals(listOf(false), wipes)
        assertEquals(true, pendingAtWipe) // committed before the wipe, so a crash mid-wipe finishes at startup
        assertFalse(store.wipePendingFlag)
        assertEquals(SyncOwnerGuard.WIPED, store.ownerUid)
    }

    @Test fun our_own_sign_out_flow_is_left_to_finish_its_wipe() = runTest {
        store.ownerUid = "A"
        store.wipePendingFlag = true
        guard.onSignedOut()
        assertTrue(wipes.isEmpty())
    }

    @Test fun nothing_to_wipe_when_already_wiped_or_never_owned() = runTest {
        guard.onSignedOut()
        store.ownerUid = SyncOwnerGuard.WIPED
        guard.onSignedOut()
        assertTrue(wipes.isEmpty())
    }

    @Test fun a_sign_in_that_came_back_before_the_check_is_not_wiped() = runTest {
        store.ownerUid = "B"
        uid = "B"
        guard.onSignedOut()
        assertTrue(wipes.isEmpty())
    }
}
