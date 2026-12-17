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
        val choices = mutableMapOf<String, Boolean>()
        var wipePendingFlag = false
        val checked = mutableMapOf<String, Long>()
        override fun serverCheckedAt(uid: String) = checked[uid] ?: 0L
        override fun setServerCheckedAt(uid: String, at: Long) { checked[uid] = at }
        override fun restoreChoice(uid: String) = choices[uid]
        override fun setRestoreChoice(uid: String, restore: Boolean) { choices[uid] = restore }
        override fun wipePending() = wipePendingFlag
        override fun setWipePending(pending: Boolean) { wipePendingFlag = pending }
        override fun hasSynced(uid: String) = uid in synced
        override fun lastSince(uid: String) = since[uid]
        override fun setLastSince(uid: String, since: String?) { synced += uid; this.since[uid] = since }
        override fun owner() = ownerUid
        override fun setOwner(uid: String) { ownerUid = uid }
        override fun pending() = pendingRecords
        override fun setPending(records: List<SyncRecord>) { pendingRecords = records }
        override fun pulledFaceRegistered(uuid: String) = flags[uuid] ?: false
        override fun setPulledFaceRegistered(uuid: String, value: Boolean?) { if (value == null) flags.remove(uuid) else flags[uuid] = value }
        fun clear() { synced.clear(); since.clear(); ownerUid = null; pendingRecords = emptyList(); flags.clear(); choices.clear(); wipePendingFlag = false; checked.clear() }
    }

    private class FakeWipe(val store: MemStore, val stateDao: FakeSyncStateDao, val source: FakeSource) : LocalWipe {
        val wipes = mutableListOf<Boolean>()
        var onWipe: () -> Unit = {}
        override suspend fun wipeAll(keepAccount: Boolean) {
            onWipe(); wipes += keepAccount; store.clear(); stateDao.rows.clear(); source.rows.clear()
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

    private fun alreadySynced() { store.synced += "u1"; store.since["u1"] = "c0"; store.ownerUid = "u1"; store.checked["u1"] = now }

    // --- Sign-out tells the server to forget this phone's notification token, while still signed in. ---

    @Test fun sign_out_forgets_the_device_while_still_signed_in_but_delete_account_does_not() = runTest {
        alreadySynced()
        val order = mutableListOf<String>()
        fun repoWithHook() = SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now },
            log = { logs += it }, beforeSignOut = { order += "forget:signedIn=${auth.uid.value != null}" })
        repoWithHook().signOutAnyway()
        assertEquals(listOf("forget:signedIn=true"), order)
        assertEquals(1, auth.signedOut)
        order.clear(); auth.uid.value = "u1"
        assertTrue(repoWithHook().deleteAccount())
        assertTrue("the server already removed the account and its devices", order.isEmpty())
    }

    @Test fun a_hanging_or_failing_forget_never_blocks_sign_out() = runTest {
        alreadySynced()
        SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = { logs += it },
            beforeSignOut = { kotlinx.coroutines.awaitCancellation() }).signOutAnyway()
        assertEquals(1, auth.signedOut)
        auth.uid.value = "u1"
        SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = { logs += it },
            beforeSignOut = { error("offline") }).signOutAnyway()
        assertEquals(2, auth.signedOut)
    }

    // --- Daily check of the server's copy: a server restored from a backup gets this phone's data again. ---

    private var clockMs = now
    private fun clockedRepo() = SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { clockMs }, log = { logs += it })

    /** Syncs "a" and "b" so both are pushed, then moves the clock past the daily check. */
    private suspend fun twoPushedThenADayLater(r: SyncRepository) {
        alreadySynced()
        source.rows["a"] = "one"
        source.rows["b"] = "two"
        assertEquals(SyncResult.Ok, r.sync())
        assertTrue(stateDao.rows.values.all { it.pushed })
        backend.calls.clear(); backend.pushed.clear()
        clockMs = now + SyncRepository.SERVER_CHECK_INTERVAL_MS
    }

    @Test fun records_the_server_lost_are_pushed_again_at_the_daily_check() = runTest {
        val r = clockedRepo()
        twoPushedThenADayLater(r)
        // The full read (since = null) finds only "b": the server forgot "a".
        backend.pages += page(rec("b", "two", SyncTime.format(now)), next = "c9")
        assertEquals(SyncResult.Ok, r.sync())
        assertEquals("pull:null", backend.calls.first())
        assertEquals(listOf("a"), backend.pushed.map { it.id })
        assertEquals(now + SyncRepository.SERVER_CHECK_INTERVAL_MS, store.checked["u1"])
    }

    @Test fun a_server_copy_older_than_what_this_phone_pushed_is_pushed_again() = runTest {
        val r = clockedRepo()
        twoPushedThenADayLater(r)
        backend.pages += page(rec("a", "one", "2026-12-01T00:00:00Z"), rec("b", "two", SyncTime.format(now)))
        assertEquals(SyncResult.Ok, r.sync())
        assertEquals(listOf("a"), backend.pushed.map { it.id })
    }

    @Test fun a_complete_server_pushes_nothing_and_the_check_waits_a_day() = runTest {
        val r = clockedRepo()
        twoPushedThenADayLater(r)
        backend.pages += page(rec("a", "one", SyncTime.format(now)), rec("b", "two", SyncTime.format(now)))
        assertEquals(SyncResult.Ok, r.sync())
        assertTrue(backend.pushed.isEmpty())
        backend.calls.clear()
        clockMs += SyncRepository.SERVER_CHECK_INTERVAL_MS - 1
        assertEquals(SyncResult.Ok, r.sync())
        assertTrue("no second full read within a day", "pull:null" !in backend.calls)
    }

    @Test fun a_local_deletion_the_server_never_had_is_not_pushed_again() = runTest {
        val r = clockedRepo()
        twoPushedThenADayLater(r)
        source.rows.remove("a")
        clockMs = now // delete "a" and push its tombstone before the check is due
        assertEquals(SyncResult.Ok, r.sync())
        backend.calls.clear(); backend.pushed.clear()
        clockMs = now + SyncRepository.SERVER_CHECK_INTERVAL_MS
        backend.pages += page(rec("b", "two", SyncTime.format(now)))
        assertEquals(SyncResult.Ok, r.sync())
        assertTrue(backend.pushed.isEmpty())
    }

    @Test fun a_failed_check_is_retried_on_the_next_sync() = runTest {
        val r = clockedRepo()
        twoPushedThenADayLater(r)
        backend.pages += ApiResult.Unavailable("HTTP 503")
        assertTrue(r.sync() is SyncResult.Failed)
        assertEquals(now, store.checked["u1"])
    }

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

    // Fix round 1.

    @Test fun keep_local_lets_the_account_win_for_rows_still_at_their_defaults() = runTest {
        val petDao = FakePetDao().apply { pets[1] = com.amit.emopal.data.local.PetEntity(1, PetSyncSource.DEFAULT_NAME) }
        val prefs = MemProactiveState()
        val memoryDao = FakeMemoryDao()
        memoryDao.insertFact(com.amit.emopal.data.local.MemoryFactEntity(personId = null, category = "FOOD", fact = "no onions", createdAt = 5L))
        val sources = listOf(
            PetSyncSource(petDao),
            PersonSyncSource(memoryDao),
            MemoryFactSyncSource(memoryDao),
            SettingSyncSource(ProactiveSettingsAccess(prefs, com.amit.emopal.domain.service.PersonaController(prefs))),
        )
        val old = "2026-12-01T00:00:00Z"
        val petId = com.amit.emopal.domain.sync.StableIds.uuidFor("pet", "1")
        val personaId = com.amit.emopal.domain.sync.StableIds.uuidFor("setting", "persona")
        val serverPage = page(
            SyncRecord("pet", petId, payload("Rocky"), old, false),
            SyncRecord("setting", personaId, JsonObject(mapOf("key" to JsonPrimitive("persona"), "value" to JsonPrimitive("ROAD_TRIP"))), old, false),
        )
        backend.pages += serverPage
        backend.pages += serverPage
        val r = SyncRepository(auth, accountState, backend, stateDao, sources, store, wipe, clock = { now }, log = {})
        val job = async { r.sync() }
        runCurrent()
        assertTrue(r.restorePrompt.value)
        r.answerRestore(false)
        assertEquals(SyncResult.Ok, job.await())
        assertEquals("Rocky", petDao.pets[1]!!.name)
        assertEquals(com.amit.emopal.domain.model.DrivePersona.ROAD_TRIP, prefs.persona())
        assertEquals("no onions", memoryDao.facts.single().fact)
        val pushedKinds = backend.pushed.map { it.kind }
        assertTrue("fact pushed", "memory_fact" in pushedKinds)
        assertFalse("default pet not pushed", petId in backend.pushed.map { it.id })
        assertFalse("server persona not overwritten", personaId in backend.pushed.map { it.id })
    }

    @Test fun owner_is_recorded_even_when_the_first_sync_stops_early() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        assertEquals(SyncResult.NeedsRestoreDecision, repo().sync(allowPrompt = false))
        assertEquals("u1", store.ownerUid)

        store.ownerUid = null
        backend.pages += ApiResult.Unavailable("io")
        assertTrue(repo().sync() is SyncResult.Failed)
        assertEquals("u1", store.ownerUid)
    }

    @Test fun a_second_account_wipes_the_first_accounts_data_before_any_pull_or_push() = runTest {
        source.rows["first"] = "secret"
        backend.pages += ApiResult.Unavailable("io")
        assertTrue(repo().sync() is SyncResult.Failed) // first account: owner recorded, nothing synced
        backend.calls.clear()
        var callsAtWipe = -1
        wipe.onWipe = { callsAtWipe = backend.calls.size }
        auth.uid.value = "u2"
        accountState.value = AccountState.Active(me.copy(user = MeUser(uid = "u2")), offline = false)
        repo().sync()
        assertEquals(listOf(true), wipe.wipes)
        assertEquals(0, callsAtWipe)
        assertFalse(backend.pushed.any { it.id == "first" })
        assertEquals("u2", store.ownerUid)
    }

    @Test fun sign_out_marks_the_wipe_pending_before_signing_out() = runTest {
        alreadySynced()
        var pendingAtSignOut = false
        val r = SyncRepository(
            object : AuthSession by auth {
                override suspend fun signOut() { pendingAtSignOut = store.wipePendingFlag; auth.signOut() }
            },
            accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = {},
        )
        r.signOutAnyway()
        assertTrue(pendingAtSignOut)
        assertFalse(store.wipePendingFlag) // cleared by the wipe itself
    }

    @Test fun an_unfinished_wipe_is_finished_at_startup_and_before_any_sync() = runTest {
        alreadySynced()
        source.rows["a"] = "left behind"
        store.wipePendingFlag = true
        repo().finishPendingWipe()
        assertEquals(listOf(false), wipe.wipes)
        assertEquals(1, auth.signedOut)
        assertTrue(source.rows.isEmpty())

        source.rows["b"] = "left behind"
        store.wipePendingFlag = true
        assertEquals(SyncResult.Aborted, repo().sync())
        assertEquals(listOf(false, false), wipe.wipes)
        assertTrue(backend.calls.isEmpty())
    }

    @Test fun the_restore_answer_is_remembered_when_the_rest_of_the_pull_fails() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"), more = true, next = "c1")
        backend.pages += ApiResult.Unavailable("io")
        val r = repo()
        val job = async { r.sync() }
        runCurrent()
        r.answerRestore(true)
        assertTrue(job.await() is SyncResult.Failed)
        assertEquals(true, store.choices["u1"])

        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"))
        val again = async { r.sync() }
        runCurrent()
        assertFalse("not asked twice", r.restorePrompt.value)
        assertEquals(SyncResult.Ok, again.await())
        assertEquals(mapOf("srv" to "server"), source.rows.toMap())
    }

    @Test fun server_data_is_looked_for_past_a_first_page_of_tombstones() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("gone", null, "2026-12-01T00:00:00Z"), more = true, next = "c1")
        backend.pages += page(rec("srv", "server", "2026-12-01T00:00:00Z"), more = false, next = "c2")
        val r = repo()
        val job = async { r.sync() }
        runCurrent()
        assertTrue(r.restorePrompt.value)
        r.answerRestore(true)
        assertEquals(SyncResult.Ok, job.await())
        assertEquals(mapOf("srv" to "server"), source.rows.toMap())
        assertEquals(listOf("pull:null", "pull:c1", "pull:c2"), backend.calls)
    }

    @Test fun a_page_that_says_more_without_a_new_cursor_fails_instead_of_looping() = runTest {
        alreadySynced()
        backend.pages += page(rec("b", "one", "2026-12-01T00:00:00Z"), more = true, next = null)
        assertTrue(repo().sync() is SyncResult.Failed)
        backend.calls.clear()
        backend.pages += page(rec("b", "one", "2026-12-01T00:00:00Z"), more = true, next = "c0")
        assertTrue(repo().sync() is SyncResult.Failed)
        assertEquals(listOf("pull:c0"), backend.calls)
    }

    @Test fun the_restore_check_stops_paging_on_a_stuck_cursor() = runTest {
        source.rows["local"] = "mine"
        backend.pages += page(rec("gone", null, "2026-12-01T00:00:00Z"), more = true, next = null)
        assertTrue(repo().sync() is SyncResult.Failed)
        assertEquals(listOf("pull:null"), backend.calls)
    }

    private fun timed(serverTime: String, vararg records: SyncRecord) =
        ApiResult.Ok(PullResult(records.toList(), serverTime, more = false, nextSince = "c1"))
    private fun skew() = ApiResult.Unavailable("CLOCK_SKEW", ApiResult.BadRequest(id = "a"))
    private fun invalid(vararg paths: String) = ApiResult.Unavailable("VALIDATION_FAILED", ApiResult.BadRequest(issuePaths = paths.toList()))

    @Test fun local_edits_are_stamped_on_the_server_clock_learned_from_the_last_pull() = runTest {
        alreadySynced()
        val r = repo()
        backend.pages += timed("2026-12-10T09:50:00.000Z") // phone clock 10 min ahead of the server
        r.sync()
        source.rows["a"] = "edited"
        backend.pushed.clear()
        r.sync()
        assertEquals(listOf("2026-12-10T09:50:00.000Z"), backend.pushed.map { it.updatedAt })
        assertEquals(at("2026-12-10T09:50:00Z"), stateDao.rows["pet" to "a"]!!.updatedAt)
    }

    @Test fun clock_skew_restamps_the_batch_on_server_time_and_retries_once() = runTest {
        alreadySynced()
        source.rows["a"] = "mine"; source.rows["b"] = "too"
        backend.pages += timed("2026-12-10T09:50:00.000Z")
        var answers = 0
        backend.pushAnswer = { batch -> if (answers++ == 0) skew() else ApiResult.Ok(PushResult(batch.map { it.id })) }
        assertEquals(SyncResult.Ok, repo().sync())
        assertEquals(listOf("pull:c0", "push:2", "push:2"), backend.calls)
        assertEquals(List(2) { "2026-12-10T09:50:00.000Z" }, backend.pushed.drop(2).map { it.updatedAt })
        for (id in listOf("a", "b")) {
            val st = stateDao.rows["pet" to id]!!
            assertEquals(at("2026-12-10T09:50:00Z"), st.updatedAt)
            assertTrue(st.pushed)
        }
    }

    @Test fun clock_skew_twice_fails_without_looping() = runTest {
        alreadySynced()
        source.rows["a"] = "mine"
        backend.pushAnswer = { skew() }
        assertTrue(repo().sync() is SyncResult.Failed)
        assertEquals(listOf("pull:c0", "push:1", "push:1"), backend.calls)
    }

    @Test fun a_record_the_server_names_as_invalid_is_dropped_and_the_rest_retried() = runTest {
        alreadySynced()
        source.rows["a"] = "1"; source.rows["b"] = "2"; source.rows["c"] = "3"
        var answers = 0
        backend.pushAnswer = { batch -> if (answers++ == 0) invalid("records.1.payload.name") else ApiResult.Ok(PushResult(batch.map { it.id })) }
        assertEquals(SyncResult.Ok, repo().sync())
        assertEquals(listOf("pull:c0", "push:3", "push:2"), backend.calls)
        assertEquals(listOf("a", "c"), backend.pushed.drop(3).map { it.id })
        assertTrue(stateDao.rows["pet" to "b"]!!.pushed) // dropped: not sent again until it changes
        assertTrue(logs.any { it.contains("pet b") && it.contains("VALIDATION_FAILED") })
    }

    @Test fun an_unnamed_invalid_record_is_found_by_bisecting() = runTest {
        alreadySynced()
        listOf("a", "b", "c", "d", "e").forEach { source.rows[it] = it }
        backend.pushAnswer = { batch -> if (batch.any { it.id == "c" }) invalid() else ApiResult.Ok(PushResult(batch.map { it.id })) }
        assertEquals(SyncResult.Ok, repo().sync())
        val accepted = stateDao.rows.values.filter { it.pushed }.map { it.uuid }.toSet()
        assertEquals(setOf("a", "b", "c", "d", "e"), accepted) // c marked pushed as dropped
        assertFalse(backend.pushed.groupBy { it.id }.any { (id, sent) -> id != "c" && sent.size > 3 })
        assertTrue(logs.any { it.contains("pet c") && it.contains("VALIDATION_FAILED") })
        assertFalse(logs.any { it.contains("pet a") && it.contains("VALIDATION_FAILED") })
    }

    @Test fun bisecting_is_capped() = runTest {
        alreadySynced()
        repeat(200) { source.rows["id$it"] = "n$it" }
        backend.pushAnswer = { invalid() }
        assertTrue(repo().sync() is SyncResult.Failed)
        assertTrue(backend.calls.count { it.startsWith("push") } <= SyncRepository.MAX_SPLIT_PUSHES + 1)
    }

    @Test fun sign_out_and_delete_run_the_messaging_clean_up_after_the_wipe() = runTest {
        val order = mutableListOf<String>()
        wipe.onWipe = { order += "wipe" }
        val r = SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = {},
            afterSignOut = { order += "fcm" })
        alreadySynced()
        r.signOutAnyway()
        assertEquals(listOf("wipe", "fcm"), order)
        auth.uid.value = "u1"; alreadySynced()
        assertTrue(r.deleteAccount())
        assertEquals(listOf("wipe", "fcm", "wipe", "fcm"), order)
    }

    @Test fun a_hanging_or_failing_messaging_clean_up_never_blocks_sign_out() = runTest {
        val hang = SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = {},
            afterSignOut = { kotlinx.coroutines.awaitCancellation() })
        hang.signOutAnyway() // returns after the 5 s cap (virtual time)
        assertEquals(1, auth.signedOut)
        auth.uid.value = "u1"
        val failing = SyncRepository(auth, accountState, backend, stateDao, listOf(source), store, wipe, clock = { now }, log = {},
            afterSignOut = { throw IllegalStateException("no messaging") })
        failing.signOutAnyway()
        assertEquals(2, auth.signedOut)
    }

    @Test fun sign_out_leaves_the_wiped_sentinel_and_late_writes_are_not_adopted() = runTest {
        alreadySynced()
        source.rows["a"] = "mine"
        repo().signOutAnyway()
        assertEquals(SyncOwnerGuard.WIPED, store.ownerUid)
        // The companion wrote a row after the wipe; the next account wipes it before syncing.
        source.rows["late"] = "late write"
        auth.uid.value = "u2"
        accountState.value = AccountState.Active(me.copy(user = me.user.copy(uid = "u2")), offline = false)
        var rowsAtWipe: Set<String>? = null
        wipe.onWipe = { rowsAtWipe = source.rows.keys.toSet() }
        repo().sync()
        assertEquals(setOf("late"), rowsAtWipe)
        assertEquals(listOf(false, true), wipe.wipes)
        assertFalse("late" in source.rows)
        assertEquals("u2", store.ownerUid)
    }
}


/** In-memory ProactiveStateStore with the real defaults. */
class MemProactiveState : com.amit.emopal.domain.ports.ProactiveStateStore {
    private var muted = 0L
    private var asked = false
    private var autoLaunch = true
    private var delay = 10
    private var persona = com.amit.emopal.domain.model.DrivePersona.COMPANION
    private var language = com.amit.emopal.domain.model.ConversationLanguage.DEFAULT
    private var cards = true
    override fun mutedUntil() = muted
    override fun setMutedUntil(until: Long) { muted = until }
    override fun notificationAccessAsked() = asked
    override fun setNotificationAccessAsked() { asked = true }
    override fun autoLaunchEnabled() = autoLaunch
    override fun setAutoLaunchEnabled(enabled: Boolean) { autoLaunch = enabled }
    override fun autoLaunchDelaySeconds() = delay
    override fun setAutoLaunchDelaySeconds(seconds: Int) { delay = seconds }
    override fun persona() = persona
    override fun setPersona(persona: com.amit.emopal.domain.model.DrivePersona) { this.persona = persona }
    override fun conversationLanguage() = language
    override fun setConversationLanguage(language: com.amit.emopal.domain.model.ConversationLanguage) { this.language = language }
    override fun screenCardsEnabled() = cards
    override fun setScreenCardsEnabled(enabled: Boolean) { cards = enabled }
}
