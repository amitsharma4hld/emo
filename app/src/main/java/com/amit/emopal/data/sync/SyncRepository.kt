package com.amit.emopal.data.sync

import android.content.SharedPreferences
import android.util.Log
import com.amit.emopal.data.account.PullResult
import com.amit.emopal.data.account.PushResult
import com.amit.emopal.data.local.SyncStateDao
import com.amit.emopal.data.local.SyncStateEntity
import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.account.SyncRecord
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.sync.Apply
import com.amit.emopal.domain.sync.SyncEngine
import com.amit.emopal.domain.sync.SyncTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** The backend calls sync needs; [com.amit.emopal.data.account.EmoApi] implements it, tests fake it. */
interface SyncBackend {
    suspend fun syncPush(records: List<SyncRecord>): ApiResult<PushResult>
    suspend fun syncPull(since: String?): ApiResult<PullResult>
    suspend fun deleteAccount(): ApiResult<Unit>
}

/** Per-phone sync bookkeeping (prefs file [PrefsSyncStore.NAME]); wiped on sign-out. */
interface SyncStore : FaceFlags {
    /** Whether this uid has completed a first pull on this phone (the restore question is behind it). */
    fun hasSynced(uid: String): Boolean
    fun lastSince(uid: String): String?
    /** Also marks [uid] as synced. */
    fun setLastSince(uid: String, since: String?)
    /** The uid whose data the local tables hold, or null if none has synced yet. */
    fun owner(): String?
    fun setOwner(uid: String)
    /** Pulled records that couldn't be applied yet (a fact before its person). */
    fun pending(): List<SyncRecord>
    fun setPending(records: List<SyncRecord>)
    /** The restore answer for [uid] (true = restore), kept until the first sync completes; null = not asked. */
    fun restoreChoice(uid: String): Boolean?
    fun setRestoreChoice(uid: String, restore: Boolean)
    /** A sign-out / delete started but its wipe may not have finished. Written synchronously. */
    fun wipePending(): Boolean
    /** When this phone last compared its uploads with the server's full copy (0 = never). */
    fun serverCheckedAt(uid: String): Long
    fun setServerCheckedAt(uid: String, at: Long)
    fun setWipePending(pending: Boolean)
}

class PrefsSyncStore(private val prefs: SharedPreferences) : SyncStore {
    override fun hasSynced(uid: String) = prefs.getBoolean("synced:$uid", false)
    override fun lastSince(uid: String): String? = prefs.getString("lastSince:$uid", null)
    override fun setLastSince(uid: String, since: String?) {
        prefs.edit().putBoolean("synced:$uid", true)
            .apply { if (since == null) remove("lastSince:$uid") else putString("lastSince:$uid", since) }
            .apply()
    }
    override fun owner(): String? = prefs.getString(KEY_OWNER, null)
    override fun setOwner(uid: String) { prefs.edit().putString(KEY_OWNER, uid).commit() }
    override fun pending(): List<SyncRecord> = prefs.getString(KEY_PENDING, null)
        ?.let { runCatching { json.decodeFromString(LIST, it) }.getOrNull() }
        .orEmpty()
    override fun setPending(records: List<SyncRecord>) {
        prefs.edit().apply { if (records.isEmpty()) remove(KEY_PENDING) else putString(KEY_PENDING, json.encodeToString(LIST, records)) }.apply()
    }
    override fun restoreChoice(uid: String): Boolean? =
        if (prefs.contains("restore:$uid")) prefs.getBoolean("restore:$uid", false) else null
    override fun setRestoreChoice(uid: String, restore: Boolean) { prefs.edit().putBoolean("restore:$uid", restore).commit() }
    override fun wipePending() = prefs.getBoolean(KEY_WIPE_PENDING, false)
    override fun serverCheckedAt(uid: String) = prefs.getLong("serverChecked:$uid", 0L)
    override fun setServerCheckedAt(uid: String, at: Long) { prefs.edit().putLong("serverChecked:$uid", at).apply() }
    override fun setWipePending(pending: Boolean) { prefs.edit().putBoolean(KEY_WIPE_PENDING, pending).commit() }
    override fun pulledFaceRegistered(uuid: String) = prefs.getBoolean("face:$uuid", false)
    override fun setPulledFaceRegistered(uuid: String, value: Boolean?) {
        prefs.edit().apply { if (value == null) remove("face:$uuid") else putBoolean("face:$uuid", value) }.apply()
    }

    companion object {
        const val NAME = "sync"
        private const val KEY_OWNER = "owner"
        private const val KEY_PENDING = "pending"
        private const val KEY_WIPE_PENDING = "wipePending"
        private val LIST = ListSerializer(SyncRecord.serializer())
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** Clears personal data on this phone; see [LocalDataWiper]. */
interface LocalWipe {
    /** [keepAccount]: keep the signed-in account's own prefs (used when another account's data is found). */
    suspend fun wipeAll(keepAccount: Boolean = false)
}

sealed interface SyncResult {
    data object Ok : SyncResult
    /** Not signed in and Active (DebugBypass, signed out, suspended, checking): nothing done. */
    data object NotActive : SyncResult
    /** First sync with data on both sides, but no one to ask (background); nothing changed. */
    data object NeedsRestoreDecision : SyncResult
    /** The account changed (or signed out) mid-sync; the rest was dropped. */
    data object Aborted : SyncResult
    data class Failed(val reason: String) : SyncResult
}

enum class SignOutResult { Done, NeedsConfirmation }

private enum class RestoreChoice { Restore, KeepLocal, Abort }

/**
 * Syncs the owner's data with the account (snapshot diff, see [SyncEngine]):
 * 1. diff live rows against sync_state and save it (local edits are stamped before anything is pulled),
 * 2. pull every page, applying records newer than what we have,
 * 3. push the diff in batches of ≤ 500; accepted rows are marked pushed, rejected ones take the server's copy.
 * One sync at a time. Every network answer is dropped if the signed-in uid changed during the call.
 */
class SyncRepository(
    private val auth: AuthSession,
    private val accountState: StateFlow<AccountState>,
    private val backend: SyncBackend,
    private val stateDao: SyncStateDao,
    sources: List<SyncSource>,
    private val store: SyncStore,
    private val wiper: LocalWipe,
    private val clock: () -> Long,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
    private val owner: SyncOwnerGuard = SyncOwnerGuard(store, wiper, { auth.uid.value }, log),
    /** Best-effort clean-up after a sign-out wipe (the FCM token); never blocks or fails sign-out. */
    private val afterSignOut: suspend () -> Unit = {},
    /** Best-effort, while still signed in: the server forgets this phone's push token. Bounded; never fails sign-out. */
    private val beforeSignOut: suspend () -> Unit = {},
) {
    /** Applied in this order, so a person lands before the facts that point at it. */
    private val sources = sources.sortedBy { if (it.kind == SyncKinds.MEMORY_FACT) 1 else 0 }
    private val byKind = sources.associateBy { it.kind }
    private val mutex = Mutex()
    /** Server clock minus this phone's, from the last pull's `serverTime` (R11): local edits are stamped on server time. */
    @Volatile private var serverOffsetMs = 0L

    private val _restorePrompt = MutableStateFlow(false)
    /** True while "Restore your EMO from your account?" waits for [answerRestore]. */
    val restorePrompt: StateFlow<Boolean> = _restorePrompt.asStateFlow()
    @Volatile private var restoreAnswer: CompletableDeferred<RestoreChoice>? = null

    fun answerRestore(restore: Boolean) {
        restoreAnswer?.complete(if (restore) RestoreChoice.Restore else RestoreChoice.KeepLocal)
    }

    /** The account left Active (or is signing out) while the question was open: drop that sync. */
    fun abortRestorePrompt() {
        restoreAnswer?.complete(RestoreChoice.Abort)
    }

    /** [allowPrompt] false (worker, sign-out): a first sync that needs the restore question does nothing. */
    suspend fun sync(allowPrompt: Boolean = true): SyncResult = mutex.withLock {
        if (store.wipePending()) {
            completeSignOut()
            return@withLock SyncResult.Aborted
        }
        if (accountState.value !is AccountState.Active) return@withLock SyncResult.NotActive
        val uid = auth.uid.value ?: return@withLock SyncResult.NotActive
        // Another account's data (or writes that landed after a wipe) is never mixed or uploaded.
        // From here on the local data is this account's (no owner at all = pre-accounts data, adopted by the first).
        owner.ensureOwner(uid)
        if (!store.hasSynced(uid)) {
            firstSync(uid, allowPrompt)?.let { return@withLock it }
            store.setServerCheckedAt(uid, clock()) // the first sync just compared everything
        }
        if (clock() - store.serverCheckedAt(uid) >= SERVER_CHECK_INTERVAL_MS) {
            checkServerCopy(uid)?.let { return@withLock it }
        }

        // 1. Record local edits first, so a pulled record only wins if it's newer than them.
        val diff = SyncEngine.diff(sources.flatMap { it.rows() }, stateDao.all().map { it.toDomain() }, serverNow())
        stateDao.upsertAll(diff.newState.map(SyncStateEntity::from))

        // 2. Pull everything new.
        var since = store.lastSince(uid)
        val deferred = store.pending().toMutableList()
        while (true) {
            val page = ok(backend.syncPull(since), uid) { return@withLock it }
            noteServerTime(page)
            if (stuck(page, since)) return@withLock SyncResult.Failed("server paging did not advance")
            applyAll(page.records, deferred)
            since = page.nextSince ?: since
            store.setPending(deferred)
            store.setLastSince(uid, since)
            if (!page.more) break
        }
        retryDeferred(deferred)

        // 3. Push what is still ours to push (a newer pulled copy replaced some diff rows).
        val outgoing = (diff.upserts + diff.tombstones).filter { stillCurrent(it) && sendable(it) }
        for (batch in outgoing.chunked(MAX_BATCH)) {
            pushBatch(batch, uid)?.let { return@withLock it }
        }
        SyncResult.Ok
    }

    /**
     * Once a day: reads the server's whole copy and marks for upload anything this phone pushed that the
     * server no longer has, or has only in an older version (a database restored from a backup). The diff
     * then sends those again. A local deletion the server never had is left alone. Null to carry on.
     */
    private suspend fun checkServerCopy(uid: String): SyncResult? {
        val server = HashMap<Pair<String, String>, Long>()
        var since: String? = null
        while (true) {
            val page = ok(backend.syncPull(since), uid) { return it }
            noteServerTime(page)
            if (stuck(page, since)) return SyncResult.Failed("server paging did not advance")
            for (r in page.records) server[r.kind to r.id] = SyncTime.parse(r.updatedAt) ?: 0L
            since = page.nextSince ?: since
            if (!page.more) break
        }
        var missing = 0
        for (st in stateDao.all()) {
            if (!st.pushed || st.kind !in byKind) continue
            val theirs = server[st.kind to st.uuid]
            val lost = if (theirs == null) !st.deleted else theirs < st.updatedAt
            if (lost) { stateDao.markUnpushed(st.kind, st.uuid); missing++ }
        }
        if (missing > 0) log("sync: the server was missing $missing record(s); sending them again")
        store.setServerCheckedAt(uid, clock())
        return null
    }

    private fun serverNow() = clock() + serverOffsetMs

    private fun noteServerTime(page: PullResult) {
        SyncTime.parse(page.serverTime)?.let { serverOffsetMs = it - clock() }
    }

    /**
     * Pushes one batch; null when done, else the sync's final result. The backend refuses a whole batch
     * for one bad record (ruling R11), so: CLOCK_SKEW → re-stamp the batch on server time and retry once;
     * VALIDATION_FAILED → drop the records it names (by index) and retry the rest, or, when it names none,
     * bisect to find them, spending at most [MAX_SPLIT_PUSHES] extra pushes.
     */
    private suspend fun pushBatch(batch: List<SyncRecord>, uid: String): SyncResult? {
        val parts = ArrayDeque(listOf(batch))
        var restamped = false
        var splits = 0
        while (parts.isNotEmpty()) {
            val part = parts.removeFirst()
            if (part.isEmpty()) continue
            val result = backend.syncPush(part)
            if (auth.uid.value != uid) return SyncResult.Aborted
            if (result is ApiResult.Ok) {
                val byId = part.associateBy { it.id }
                for (id in result.value.accepted) {
                    val r = byId[id] ?: continue
                    stateDao.markPushed(r.kind, r.id, SyncTime.parse(r.updatedAt) ?: continue, r.deleted)
                }
                // The server kept a copy at least as new as ours: it wins.
                for (r in result.value.rejected) applyRecord(r, force = true)
                continue
            }
            val bad = (result as? ApiResult.Unavailable)?.takeIf { it.badRequest != null }
            when (bad?.cause) {
                CLOCK_SKEW -> {
                    if (restamped) return SyncResult.Failed(result.toString())
                    restamped = true
                    parts.addFirst(restamp(part))
                }
                VALIDATION_FAILED -> {
                    if (++splits > MAX_SPLIT_PUSHES) return SyncResult.Failed("invalid records not found within the retry cap")
                    val named = bad.badRequest!!.issuePaths.mapNotNull { recordIndex(it) }.filter { it in part.indices }.toSet()
                    when {
                        named.isNotEmpty() -> {
                            named.forEach { drop(part[it]) }
                            parts.addFirst(part.filterIndexed { i, _ -> i !in named })
                        }
                        part.size == 1 -> drop(part[0])
                        else -> {
                            parts.addFirst(part.subList(part.size / 2, part.size))
                            parts.addFirst(part.subList(0, part.size / 2))
                        }
                    }
                }
                else -> return SyncResult.Failed(result.toString())
            }
        }
        return null
    }

    /** Re-dates [records] to server-clock now, in sync_state too, so the push and markPushed agree. */
    private suspend fun restamp(records: List<SyncRecord>): List<SyncRecord> {
        val now = serverNow()
        val stamp = SyncTime.format(now)
        log("sync: ${records.size} record(s) dated in the future; re-stamped on server time")
        return records.map { r ->
            stateDao.find(r.kind, r.id)?.let { st ->
                if (st.updatedAt == SyncTime.parse(r.updatedAt) && st.deleted == r.deleted) {
                    stateDao.upsertAll(listOf(st.copy(updatedAt = now, pushed = false)))
                }
            }
            r.copy(updatedAt = stamp)
        }
    }

    /** The server will never take [r] as it is: mark it pushed so it stops blocking sync until it changes. Logs kind + id only. */
    private suspend fun drop(r: SyncRecord) {
        log("sync: dropped ${r.kind} ${r.id}: the server refused it (VALIDATION_FAILED)")
        SyncTime.parse(r.updatedAt)?.let { stateDao.markPushed(r.kind, r.id, it, r.deleted) }
    }

    /** `records.3.payload.name` → 3. */
    private fun recordIndex(path: String): Int? = RECORD_PATH.find(path)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * First sync of this uid on this phone. Returns null to carry on with the normal sync, or a final result.
     * Server has a live record (looked for across pages): local driver data too → ask once, the answer is
     * persisted (Yes replaces local; No keeps it, but rows still at their defaults take the account's copy,
     * ruling R9); no local driver data → take the server's copy without asking (so default settings and the
     * newborn pet never overwrite the account's). Server empty → normal sync uploads local data.
     */
    private suspend fun firstSync(uid: String, allowPrompt: Boolean): SyncResult? {
        fun List<PullResult>.hasLive() = any { p -> p.records.any { !it.deleted } }
        val pages = mutableListOf(ok(backend.syncPull(null), uid) { return it })
        noteServerTime(pages[0])
        fun stuckAt(i: Int) = stuck(pages[i], if (i == 0) null else pages[i - 1].nextSince)
        if (stuckAt(0)) return SyncResult.Failed("server paging did not advance")
        while (!pages.hasLive() && pages.last().more) {
            pages += ok(backend.syncPull(pages.last().nextSince), uid) { return it }
            if (stuckAt(pages.lastIndex)) return SyncResult.Failed("server paging did not advance")
        }
        if (!pages.hasLive()) return null
        val restore: Boolean? = when {
            !sources.any { it.hasUserData() } -> null
            else -> store.restoreChoice(uid) ?: run {
                if (!allowPrompt) return SyncResult.NeedsRestoreDecision
                val choice = ask()
                if (auth.uid.value != uid || choice == RestoreChoice.Abort) return SyncResult.Aborted
                (choice == RestoreChoice.Restore).also { store.setRestoreChoice(uid, it) }
            }
        }
        if (auth.uid.value != uid) return SyncResult.Aborted
        while (pages.last().more) {
            pages += ok(backend.syncPull(pages.last().nextSince), uid) { return it }
            if (stuckAt(pages.lastIndex)) return SyncResult.Failed("server paging did not advance")
        }

        if (restore == false) {
            // Keep local, but this phone's defaults never overwrite the account's pet name, settings or stats.
            val defaults = sources.flatMap { s -> s.defaultRowUuids().map { s.kind to it } }.toSet()
            for (r in pages.flatMap { it.records }) {
                if (!r.deleted && (r.kind to r.id) in defaults) applyRecord(r, force = true)
            }
            return null // the normal sync diffs, pulls everything (from the start) and pushes local data
        }
        stateDao.clear()
        if (restore == true) {
            val keep = pages.flatMap { it.records }.filter { !it.deleted }.groupBy({ it.kind }, { it.id })
            for (s in sources.reversed()) s.clear(keep[s.kind].orEmpty().toSet()) // facts before people
        }
        var since: String? = null
        val deferred = store.pending().toMutableList()
        for (page in pages) {
            applyAll(page.records, deferred)
            since = page.nextSince ?: since
            store.setPending(deferred)
            store.setLastSince(uid, since)
        }
        retryDeferred(deferred)
        return null
    }

    /** "more" without a cursor that moves past [sentSince] would page forever. */
    private fun stuck(page: PullResult, sentSince: String?) =
        page.more && (page.nextSince == null || page.nextSince == sentSince)

    private suspend fun ask(): RestoreChoice {
        val answer = CompletableDeferred<RestoreChoice>()
        restoreAnswer = answer
        _restorePrompt.value = true
        try {
            return answer.await()
        } finally {
            _restorePrompt.value = false
            restoreAnswer = null
        }
    }

    /** The Ok value, or [onFail] with Aborted (uid changed during the call) / Failed. */
    private inline fun <T> ok(result: ApiResult<T>, uid: String, onFail: (SyncResult) -> Nothing): T {
        if (auth.uid.value != uid) onFail(SyncResult.Aborted)
        return (result as? ApiResult.Ok)?.value ?: onFail(SyncResult.Failed(result.toString()))
    }

    private suspend fun applyAll(records: List<SyncRecord>, deferred: MutableList<SyncRecord>) {
        for (r in records.sortedBy { if (it.kind == SyncKinds.MEMORY_FACT) 1 else 0 }) {
            deferred.removeAll { it.kind == r.kind && it.id == r.id }
            if (applyRecord(r, force = false)) deferred += r
        }
    }

    private suspend fun retryDeferred(deferred: MutableList<SyncRecord>) {
        if (deferred.isEmpty()) return
        val still = deferred.filter { applyRecord(it, force = false) }
        if (still.isNotEmpty()) log("sync: ${still.size} record(s) wait for their person")
        store.setPending(still)
    }

    /** Applies one server record; [force] skips the newer-than check (a rejected push). True if deferred. */
    private suspend fun applyRecord(r: SyncRecord, force: Boolean): Boolean {
        val source = byKind[r.kind] ?: return false // a kind this app doesn't own (profile, onboarding)
        val state = stateDao.find(r.kind, r.id)?.toDomain()
        when (val decision = SyncEngine.applyPulled(r, if (force) null else state)) {
            Apply.Invalid -> log("sync: skipped ${r.kind} ${r.id}: bad updatedAt")
            Apply.Ignore -> Unit
            is Apply.Upsert -> when (val applied = source.upsert(r)) {
                is SourceApply.Applied -> save(SyncEngine.stateAfterApply(r, applied.localKey))
                SourceApply.Deferred -> return true
                SourceApply.Skipped -> log("sync: skipped ${r.kind} ${r.id}: payload not applicable")
            }
            is Apply.Delete -> {
                val key = state?.localKey ?: source.rows().firstOrNull { it.uuid == r.id }?.localKey
                if (key != null) source.delete(key)
                save(SyncEngine.stateAfterApply(decision.record, key ?: ""))
            }
        }
        return false
    }

    private suspend fun save(state: com.amit.emopal.domain.sync.SyncState) = stateDao.upsertAll(listOf(SyncStateEntity.from(state)))

    /** Still the version sync_state holds (a pulled or rejected copy may have replaced it). */
    private suspend fun stillCurrent(r: SyncRecord): Boolean {
        val s = stateDao.find(r.kind, r.id) ?: return false
        return s.deleted == r.deleted && s.updatedAt == SyncTime.parse(r.updatedAt)
    }

    /** Backend limits: payload ≤ 8 KB, cabin member name/relationship lengths. Logs kind + id only. */
    private fun sendable(r: SyncRecord): Boolean {
        if (r.deleted) return true
        if (r.payload.toString().toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES) {
            log("sync: not sent ${r.kind} ${r.id}: payload over 8 KB")
            return false
        }
        if (r.kind == SyncKinds.CABIN_MEMBER) {
            val name = (r.payload["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            val rel = (r.payload["relationship"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            if (name.isEmpty() || name.length > CabinMemberSyncSource.MAX_NAME || (rel?.length ?: 0) > CabinMemberSyncSource.MAX_RELATIONSHIP) {
                log("sync: not sent ${r.kind} ${r.id}: name or relationship too long")
                return false
            }
        }
        return true
    }

    /**
     * Final sync (20 s at most), then sign out and wipe. Anything short of a clean sync returns
     * [SignOutResult.NeedsConfirmation] and changes nothing; the UI then offers [signOutAnyway].
     */
    suspend fun signOut(): SignOutResult {
        val result = withTimeoutOrNull(SIGN_OUT_SYNC_TIMEOUT_MS) { sync(allowPrompt = false) }
        if (result != SyncResult.Ok) return SignOutResult.NeedsConfirmation
        signOutAnyway()
        return SignOutResult.Done
    }

    /**
     * Signs out (the companion stops as the account leaves Active) and wipes this phone's personal data.
     * The wipe is marked pending first, so a crash in between is finished by [finishPendingWipe] / the next sync.
     */
    suspend fun signOutAnyway(forgetDevice: Boolean = true) {
        abortRestorePrompt()
        if (forgetDevice) {
            runCatching { withTimeoutOrNull(BEFORE_SIGN_OUT_TIMEOUT_MS) { beforeSignOut() } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
        mutex.withLock {
            store.setWipePending(true)
            auth.signOut()
            wipeNow()
        }
        runCatching { withTimeoutOrNull(AFTER_SIGN_OUT_TIMEOUT_MS) { afterSignOut() } }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    /** At startup: completes a sign-out / delete (sign-out and wipe) that was interrupted. */
    suspend fun finishPendingWipe() = mutex.withLock {
        if (store.wipePending()) completeSignOut()
    }

    /** The user asked to sign out (or delete): never leave them signed in on a wiped phone. */
    private suspend fun completeSignOut() {
        auth.signOut()
        wipeNow()
    }

    /** Clears everything and clears the pending flag; leaves the wiped-owner sentinel. */
    private suspend fun wipeNow() {
        owner.wipe()
    }

    /** Deletes the account on the server; only on success signs out and wipes (no final sync). */
    suspend fun deleteAccount(): Boolean {
        val uid = auth.uid.value ?: return false
        val result = backend.deleteAccount()
        if (auth.uid.value != uid || result !is ApiResult.Ok) return false
        signOutAnyway(forgetDevice = false) // the server removed the account's devices with it
        return true
    }

    companion object {
        private const val TAG = "EmoSync"
        const val MAX_BATCH = 500
        /** How often [checkServerCopy] reads the server's full copy. */
        const val SERVER_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val MAX_PAYLOAD_BYTES = 8 * 1024
        const val SIGN_OUT_SYNC_TIMEOUT_MS = 20_000L
        const val AFTER_SIGN_OUT_TIMEOUT_MS = 5_000L
        const val BEFORE_SIGN_OUT_TIMEOUT_MS = 5_000L
        /** Most extra pushes spent finding records the server refuses as invalid, per batch. */
        const val MAX_SPLIT_PUSHES = 32
        private const val CLOCK_SKEW = "CLOCK_SKEW"
        private const val VALIDATION_FAILED = "VALIDATION_FAILED"
        // Android ICU: only a literal ] or } needs escaping; none here.
        private val RECORD_PATH = Regex("^records\\.(\\d+)(?:\\.|$)")
    }
}
