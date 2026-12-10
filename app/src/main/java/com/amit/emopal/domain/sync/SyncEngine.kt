package com.amit.emopal.domain.sync

import com.amit.emopal.domain.account.SyncRecord
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A live local row projected to its wire payload. */
data class LocalRow(val kind: String, val uuid: String, val localKey: String, val payload: JsonObject)

/** What we last synced for one row. `updatedAt` is epoch millis. */
data class SyncState(
    val kind: String,
    val uuid: String,
    val localKey: String,
    val hash: String,
    val updatedAt: Long,
    val deleted: Boolean,
    val pushed: Boolean,
)

/** `newState` holds only the rows whose state changed (new, edited, resurrected, tombstoned). */
data class Diff(val upserts: List<SyncRecord>, val tombstones: List<SyncRecord>, val newState: List<SyncState>)

sealed interface Apply {
    data class Upsert(val record: SyncRecord) : Apply
    data class Delete(val record: SyncRecord) : Apply
    data object Ignore : Apply
}

object SyncEngine {
    private val EMPTY = JsonObject(emptyMap())

    fun diff(local: List<LocalRow>, state: List<SyncState>, now: Long): Diff {
        val byKey = state.associateBy { it.kind to it.uuid }
        val stamp = SyncTime.format(now)
        val upserts = ArrayList<SyncRecord>()
        val tombstones = ArrayList<SyncRecord>()
        val newState = ArrayList<SyncState>()
        val seen = HashSet<Pair<String, String>>()
        for (row in local) {
            val key = row.kind to row.uuid
            seen += key
            val hash = payloadHash(row.payload)
            val old = byKey[key]
            if (old != null && !old.deleted && old.hash == hash) continue
            upserts += SyncRecord(row.kind, row.uuid, row.payload, stamp, false)
            newState += SyncState(row.kind, row.uuid, row.localKey, hash, now, deleted = false, pushed = false)
        }
        for (old in state) {
            if (old.deleted || (old.kind to old.uuid) in seen) continue
            tombstones += SyncRecord(old.kind, old.uuid, EMPTY, stamp, true)
            newState += old.copy(updatedAt = now, deleted = true, pushed = false)
        }
        return Diff(upserts, tombstones, newState)
    }

    /** Strictly newer remote wins (instants, so offsets and micros are fine); otherwise ignore. */
    fun applyPulled(remote: SyncRecord, state: SyncState?): Apply {
        val remoteAt = SyncTime.parse(remote.updatedAt) ?: return Apply.Ignore
        if (state != null && remoteAt <= state.updatedAt) return Apply.Ignore
        return if (remote.deleted) Apply.Delete(remote) else Apply.Upsert(remote)
    }

    /** SHA-256 hex of the canonical JSON (keys sorted recursively), so key order never matters. */
    fun payloadHash(payload: JsonObject): String {
        val sb = StringBuilder()
        canonical(payload, sb)
        return MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun canonical(e: JsonElement, sb: StringBuilder) {
        when (e) {
            is JsonObject -> {
                sb.append('{')
                e.entries.sortedBy { it.key }.forEachIndexed { i, (k, v) ->
                    if (i > 0) sb.append(',')
                    sb.append(JsonPrimitive(k).toString()).append(':')
                    canonical(v, sb)
                }
                sb.append('}')
            }
            is JsonArray -> {
                sb.append('[')
                e.forEachIndexed { i, v -> if (i > 0) sb.append(','); canonical(v, sb) }
                sb.append(']')
            }
            else -> sb.append(e.toString())
        }
    }
}
