package com.amit.emopal.data.sync

import android.app.Activity
import com.amit.emopal.data.account.PullResult
import com.amit.emopal.data.account.PushResult
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import com.amit.emopal.domain.account.SyncRecord
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.SignInResult
import com.amit.emopal.domain.sync.LocalRow
import com.amit.emopal.domain.sync.SyncTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncRepositoryTest {
    private val now = SyncTime.parse("2026-12-10T10:00:00.000Z")!!
    private fun at(iso: String) = SyncTime.parse(iso)!!
    private fun payload(name: String) = JsonObject(mapOf("name" to JsonPrimitive(name)))
    private fun rec(id: String, name: String?, updatedAt: String, kind: String = "pet") =
        SyncRecord(kind, id, if (name == null) JsonObject(emptyMap()) else payload(name), updatedAt, name == null)

    private class FakeAuth(uid: String? = "u1") : AuthSession {
        override val uid = MutableStateFlow(uid)
        override val configured = true
        var signedOut = 0
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled
        override suspend fun idToken(forceRefresh: Boolean): String? = "t"
        override suspend fun signOut() { signedOut++; uid.value = null }
    }

    /** One kind ("pet" here, any name works) backed by a map uuid → name. */
    class FakeSource(override val kind: String = "pet") : SyncSource {
        val rows = linkedMapOf<String, String>()
        val deferUntilPresent = mutableSetOf<String>()
        var userData = false
        override suspend fun rows() = rows.map { (uuid, name) -> LocalRow(kind, uuid, "k-$uuid", JsonObject(mapOf("name" to JsonPrimitive(name)))) }
        override suspend fun upsert(record: SyncRecord): SourceApply {
            if (record.id in deferUntilPresent) return SourceApply.Deferred
            rows[record.id] = (record.payload["name"] as JsonPrimitive).content
            return SourceApply.Applied("k-${record.id}")
        }
        override suspend fun delete(localKey: String) { rows.remove(localKey.removePrefix("k-")) }
        override suspend fun hasUserData() = userData || rows.isNotEmpty()
        override suspend fun clear(keep: Set<String>) { rows.keys.retainAll(keep) }
    }

    private class FakeBackend : SyncBackend {
        val calls = mutableListOf<String>()
        val pages = ArrayDeque<ApiResult<PullResult>>()
        val pushed = mutableListOf<SyncRecord>()
        var pushAnswer: ((List<SyncRecord>) -> ApiResult<PushResult>)? = null
        var deleteAnswer: ApiResult<Unit> = ApiResult.Ok(Unit)
        var onPull: () -> Unit = {}
        override suspend fun syncPull(since: String?): ApiResult<PullResult> {
            calls += "pull:$since"
            onPull()
            return pages.removeFirstOrNull() ?: ApiResult.Ok(PullResult(emptyList(), "now", more = false, nextSince = since))
        }
        override suspend fun syncPush(records: List<SyncRecord>): ApiResult<PushResult> {
            calls += "push:${records.size}"
            pushed += records
            return pushAnswer?.invoke(records) ?: ApiResult.Ok(PushResult(records.map { it.id }))
        }
        override suspend fun deleteAccount(): ApiResult<Unit> { calls += "delete"; return deleteAnswer }
    }

    class MemStore : SyncStore {
        val synced = mutableSetOf<String>()
        val since = mutableMapOf<String, String?>()
        var ownerUid: String? = null
        var pendingRecords: List<SyncRecord> = emptyList()
        val flags = mutableMapOf<String, Boolean>()
        override fun hasSynced(uid: String) = uid in synced
        override fun lastSince(uid: String) = since[uid]
        override fun setLastSince(uid: String, since: String?) { synced += uid; this.since[uid] = since }
        override fun owner() = ownerUid
        override fun setOwner(uid: String) { ownerUid = uid }
        override fun pending() = pendingRecords
        override fun setPending(records: List<SyncRecord>) { pendingRecords = records }
        override fun pulledFaceRegistered(uuid: String) = flags[uuid] ?: false
        override fun setPulledFaceRegistered(uuid: String, value: Boolean?) { if (value == null) flags.remove(uuid) else flags[uuid] = value }
        fun clear() { synced.clear(); since.clear(); ownerUid = null; pendingRecords = emptyList(); flags.clear() }
    }

    private class FakeWipe(val store: MemStore, val stateDao: FakeSyncStateDao, val source: FakeSource) : LocalWipe {
        val wipes = mutableListOf<Boolean>()
        override suspend fun wipeAll(keepAccount: Boolean) {
            wipes += keepAccount; store.clear(); stateDao.rows.clear(); source.rows.clear()
        }
    }

    private val me = Me(user = MeUser(uid = "u1", email = "a@b.c"), plan = "free", planSource = "none")
    private val auth = FakeAuth()
    private val accountState = MutableStateFlow<AccountState>(AccountState.Active(me, offline = false))
    private val backend = FakeBackend()
    private val stateDao = FakeSyncStateDao()
    private val source = FakeSource()
    private val store = MemStore()
    private val wipe = FakeWipe(store, stateDao, source)
    private val logs = mutableListOf<String>()

    private fun repo() = SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = { logs += it })

    private fun page(vararg records: SyncRecord, more: Boolean = false, next: String? = "c1") =
        ApiResult.Ok(PullResult(records.toList(), "now", more, next))

    private fun alreadySynced() { store.synced += "u1"; store.since["u1"] = "c0"; store.ownerUid = "u1" }

    @Test fun pulls_every_page_before_pushing_and_keeps_the_cursor() = runTest {
        alreadySynced()
        source.rows["a"] = "local"
        backend.pages += page(rec("b", "one", "2026-12-01T00:00:00Z"), more = true, next = "c1")
        backend.pages += page(rec("c", "two", "2026-12-01T00:00:00Z"), more = false, next = "c2")
        assertEquals(SyncResult.Ok, repo().sync())
        assertEquals(listOf("pull:c0", "pull:c1", "push:1"), backend.calls)
        assertEquals("c2", store.since["u1"])
        assertEquals(setOf("a", "b", "c"), source.rows.keys)
        assertEquals(listOf("a"), backend.pushed.map { it.id })
        assertTrue(stateDao.rows["pet" to "a"]!!.pushed)
    }

    @Test fun never_syncs_unless_active() = runTest {
        accountState.value = AccountState.DebugBypass
        assertEquals(SyncResult.NotActive, repo().sync())
        accountState.value = AccountState.Checking
        assertEquals(SyncResult.NotActive, repo().sync())
        assertTrue(backend.calls.isEmpty())
    }

    @Test fun a_local_edit_newer_than_the_pulled_record_wins() = runTest {
        alreadySynced()
        source.rows["a"] = "old"
        val r = repo()
        r.sync() // state for a: updatedAt = now, pushed
        source.rows["a"] = "edited"
        backend.calls.clear(); backend.pushed.clear()
        // Another phone's edit, older than this phone's pending edit (which diff stamps now).
        backend.pages += page(rec("a", "theirs", "2026-12-10T09:59:59Z"))
        assertEquals(SyncResult.Ok, r.sync())
        assertEquals("edited", source.rows["a"])
        assertEquals(listOf("edited"), backend.pushed.map { (it.payload["name"] as JsonPrimitive).content })
    }

    @Test fun a_newer_pulled_record_wins_and_its_stale_local_upsert_is_not_pushed() = runTest {
        alreadySynced()
        source.rows["a"] = "mine"
        backend.pages += page(rec("a", "theirs", "2026-12-10T11:00:00Z"))
        assertEquals(SyncResult.Ok, repo().sync())
        assertEquals("theirs", source.rows["a"])
        assertTrue(backend.pushed.isEmpty())
    }

    @Test fun a_pulled_tombstone_deletes_the_local_row_and_a_local_delete_pushes_one() = runTest {
        alreadySynced()
        source.rows["a"] = "x"; source.rows["b"] = "y"
        val r = repo()
        r.sync()
        backend.pushed.clear()
        source.rows.remove("b")
        backend.pages += page(rec("a", null, "2026-12-10T11:00:00Z"))
        r.sync()
        assertFalse("a" in source.rows)
        assertEquals(listOf("b" to true), backend.pushed.map { it.id to it.deleted })
    }

    @Test fun a_rejected_push_takes_the_servers_copy() = runTest {
        alreadySynced()
        source.rows["a"] = "mine"
        backend.pushAnswer = { ApiResult.Ok(PushResult(emptyList(), listOf(rec("a", "server", "2026-12-10T10:00:00Z")))) }
        assertEquals(SyncResult.Ok, repo().sync())
        assertEquals("server", source.rows["a"])
        assertTrue(stateDao.rows["pet" to "a"]!!.pushed)
    }

    @Test fun pushes_in_batches_of_at_most_500_and_skips_oversized_payloads() = runTest {
        alreadySynced()
        repeat(1001) { source.rows["id$it"] = "n$it" }
        source.rows["big"] = "x".repeat(9000)
        assertEquals(SyncResult.Ok, repo().sync())
        assertEquals(listOf("pull:c0", "push:500", "push:500", "push:1"), backend.calls)
        assertFalse(backend.pushed.any { it.id == "big" })
        assertTrue(logs.any { it.contains("pet") && it.contains("big") })
        assertFalse(logs.any { it.contains("xxxx") })
    }

    @Test fun account_change_during_pull_drops_the_answer() = runTest {
        alreadySynced()
        backend.pages += page(rec("b", "theirs", "2026-12-01T00:00:00Z"))
        backend.onPull = { auth.uid.value = "u2" }
        assertEquals(SyncResult.Aborted, repo().sync())
        assertFalse("b" in source.rows)
        assertEquals("c0", store.since["u1"])
        assertFalse(backend.calls.any { it.startsWith("push") })
    }

    @Test fun deferred_records_are_kept_and_retried_on_a_later_sync() = runTest {
        alreadySynced()
        source.deferUntilPresent += "f"
        backend.pages += page(rec("f", "fact", "2026-12-01T00:00:00Z"))
        val r = repo()
        r.sync()
        assertFalse("f" in source.rows)
        assertNull(stateDao.rows["pet" to "f"])
        assertEquals(listOf("f"), store.pendingRecords.map { it.id })
        source.deferUntilPresent.clear()
        r.sync()
        assertEquals("fact", source.rows["f"])
        assertTrue(store.pendingRecords.isEmpty())
    }

    // Restore decision table (first sync for this uid on this phone).

    private suspend fun TestScope.firstSync(answer: Boolean?): Pair<SyncResult, Boolean> {
        val r = repo()
        val job = async { r.sync() }
        runCurrent()
        val prompted = r.restorePrompt.value
        if (prompted) r.answerRestore(answer!!)
        return job.await() to prompted
    }

    @Test fun local_and_server_data_asks_and_yes_replaces_local() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        val (result, prompted) = firstSync(answer = true)
        assertTrue(prompted)
        assertEquals(SyncResult.Ok, result)
        assertEquals(mapOf("srv" to "server"), source.rows.toMap())
        assertTrue(backend.pushed.isEmpty())
        assertTrue(store.hasSynced("u1"))
        assertEquals("u1", store.ownerUid)
    }

    @Test fun local_and_server_data_asks_and_no_keeps_local_and_pushes_it() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        val (result, prompted) = firstSync(answer = false)
        assertTrue(prompted)
        assertEquals(SyncResult.Ok, result)
        assertEquals(mapOf("local" to "mine", "srv" to "server"), source.rows.toMap())
        assertEquals(listOf("local"), backend.pushed.map { it.id })
    }

    @Test fun server_data_only_restores_without_asking() = runTest {
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        val (result, prompted) = firstSync(answer = null)
        assertFalse(prompted)
        assertEquals(SyncResult.Ok, result)
        assertEquals(mapOf("srv" to "server"), source.rows.toMap())
        assertTrue(backend.pushed.isEmpty())
    }

    @Test fun local_data_only_uploads_without_asking() = runTest {
        source.rows["local"] = "mine"
        val (result, prompted) = firstSync(answer = null)
        assertFalse(prompted)
        assertEquals(SyncResult.Ok, result)
        assertEquals(listOf("local"), backend.pushed.map { it.id })
    }

    @Test fun neither_side_has_data_no_question() = runTest {
        val (result, prompted) = firstSync(answer = null)
        assertFalse(prompted)
        assertEquals(SyncResult.Ok, result)
        assertTrue(store.hasSynced("u1"))
    }

    @Test fun server_tombstones_only_do_not_count_as_server_data() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("gone", null, "2026-12-01T00:00:00Z"))
        val (_, prompted) = firstSync(answer = null)
        assertFalse(prompted)
    }

    @Test fun a_background_sync_never_decides_a_restore() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        assertEquals(SyncResult.NeedsRestoreDecision, repo().sync(allowPrompt = false))
        assertEquals(mapOf("local" to "mine"), source.rows.toMap())
        assertFalse(store.hasSynced("u1"))
        assertTrue(backend.pushed.isEmpty())
    }

    @Test fun data_left_by_another_account_is_wiped_before_syncing() = runTest {
        store.ownerUid = "someone-else"
        source.rows["theirs"] = "secret"
        repo().sync()
        assertEquals(listOf(true), wipe.wipes)
        assertFalse(backend.pushed.any { it.id == "theirs" })
    }

    // Sign out and delete.

    @Test fun sign_out_with_a_failing_push_needs_confirmation_and_keeps_everything() = runTest {
        alreadySynced()
        source.rows["a"] = "unsaved"
        backend.pushAnswer = { ApiResult.Unavailable("io") }
        val r = repo()
        assertEquals(SignOutResult.NeedsConfirmation, r.signOut())
        assertTrue(wipe.wipes.isEmpty())
        assertEquals(0, auth.signedOut)
        assertEquals("unsaved", source.rows["a"])

        r.signOutAnyway()
        assertEquals(listOf(false), wipe.wipes)
        assertEquals(1, auth.signedOut)
    }

    @Test fun sign_out_after_a_good_sync_wipes_and_signs_out() = runTest {
        alreadySynced()
        source.rows["a"] = "saved"
        assertEquals(SignOutResult.Done, repo().signOut())
        assertEquals(listOf("a"), backend.pushed.map { it.id })
        assertEquals(listOf(false), wipe.wipes)
        assertEquals(1, auth.signedOut)
        assertTrue(source.rows.isEmpty())
    }

    @Test fun sign_out_times_out_after_20_seconds_when_the_network_hangs() = runTest {
        alreadySynced()
        backend.pages += ApiResult.Ok(PullResult(emptyList(), "now", false, "c0"))
        val hanging = object : SyncBackend by backend {
            override suspend fun syncPull(since: String?): ApiResult<PullResult> {
                kotlinx.coroutines.delay(60_000); return backend.syncPull(since)
            }
        }
        val r = SyncRepository(auth, accountState, hanging, stateDao, listOf(source), store, wipe, clock = { now }, log = {})
        assertEquals(SignOutResult.NeedsConfirmation, r.signOut())
        assertEquals(20_000L, testScheduler.currentTime)
        assertTrue(wipe.wipes.isEmpty())
    }

    @Test fun delete_account_ok_wipes_without_a_final_sync() = runTest {
        alreadySynced()
        source.rows["a"] = "x"
        assertTrue(repo().deleteAccount())
        assertEquals(listOf("delete"), backend.calls)
        assertEquals(listOf(false), wipe.wipes)
        assertEquals(1, auth.signedOut)
    }

    @Test fun delete_account_failure_keeps_everything() = runTest {
        alreadySynced()
        source.rows["a"] = "x"
        backend.deleteAnswer = ApiResult.Unavailable("io")
        assertFalse(repo().deleteAccount())
        assertTrue(wipe.wipes.isEmpty())
        assertEquals(0, auth.signedOut)
        assertEquals("x", source.rows["a"])
    }
}
