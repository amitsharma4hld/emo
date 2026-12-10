package com.amit.emopal.domain.sync

import com.amit.emopal.domain.account.SyncRecord
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEngineTest {
    private val t0 = 1_786_356_000_123L // 2026-08-10T10:00:00.123Z

    private fun pet(name: String) = LocalRow("pet", "u1", "1", buildJsonObject { put("name", name); put("affection", 3) })
    private fun state(row: LocalRow, at: Long = 1000, deleted: Boolean = false) =
        SyncState(row.kind, row.uuid, row.localKey, SyncEngine.payloadHash(row.payload), at, deleted, true)

    @Test fun newRowIsUpsertedWithNow() {
        val d = SyncEngine.diff(listOf(pet("Bruno")), emptyList(), t0)
        assertEquals(1, d.upserts.size)
        val r = d.upserts[0]
        assertEquals("pet", r.kind); assertEquals("u1", r.id); assertEquals(false, r.deleted)
        assertEquals(SyncTime.format(t0), r.updatedAt)
        assertEquals(1, d.newState.size)
        assertEquals(false, d.newState[0].pushed)
        assertEquals(t0, d.newState[0].updatedAt)
        assertTrue(d.tombstones.isEmpty())
    }

    @Test fun editedRowIsUpsertedWithNewHash() {
        val old = state(pet("Bruno"))
        val d = SyncEngine.diff(listOf(pet("Rex")), listOf(old), t0)
        assertEquals(1, d.upserts.size)
        assertEquals(SyncEngine.payloadHash(pet("Rex").payload), d.newState[0].hash)
    }

    @Test fun removedRowIsTombstoneWithEmptyPayload() {
        val d = SyncEngine.diff(emptyList(), listOf(state(pet("Bruno"))), t0)
        assertEquals(1, d.tombstones.size)
        val r = d.tombstones[0]
        assertEquals(JsonObject(emptyMap()), r.payload)
        assertEquals(true, r.deleted)
        assertEquals(SyncTime.format(t0), r.updatedAt)
        assertEquals(true, d.newState[0].deleted)
        assertEquals(false, d.newState[0].pushed)
        assertTrue(d.upserts.isEmpty())
    }

    @Test fun alreadyDeletedAndGoneProducesNothing() {
        val d = SyncEngine.diff(emptyList(), listOf(state(pet("Bruno"), deleted = true)), t0)
        assertTrue(d.upserts.isEmpty() && d.tombstones.isEmpty() && d.newState.isEmpty())
    }

    @Test fun unchangedRowProducesNothing() {
        val row = pet("Bruno")
        val d = SyncEngine.diff(listOf(row), listOf(state(row)), t0)
        assertTrue(d.upserts.isEmpty() && d.tombstones.isEmpty() && d.newState.isEmpty())
    }

    @Test fun recreatedRowAfterTombstoneIsUpserted() {
        val row = pet("Bruno")
        val d = SyncEngine.diff(listOf(row), listOf(state(row, deleted = true)), t0)
        assertEquals(1, d.upserts.size)
        assertEquals(false, d.newState[0].deleted)
    }

    @Test fun reorderedKeysHashEqual() {
        val a = buildJsonObject { put("a", 1); putJsonObject("n") { put("x", 1); put("y", "q") }; put("b", "z") }
        val b = buildJsonObject { put("b", "z"); putJsonObject("n") { put("y", "q"); put("x", 1) }; put("a", 1) }
        assertEquals(SyncEngine.payloadHash(a), SyncEngine.payloadHash(b))
        assertEquals(64, SyncEngine.payloadHash(a).length)
        val c = buildJsonObject { put("a", 2); put("b", "z") }
        assertTrue(SyncEngine.payloadHash(a) != SyncEngine.payloadHash(c))
    }

    @Test fun hashKnownAnswer() {
        // python3: hashlib.sha256(b'{"a":1,"b":"z"}').hexdigest()
        val p = buildJsonObject { put("b", "z"); put("a", 1) }
        assertEquals("318f7a44ff8db13f2c2db1baf25ed42beedf19954918c0cb03c66826f9b8b0e4", SyncEngine.payloadHash(p))
    }

    private fun remote(at: String, deleted: Boolean = false) =
        SyncRecord("pet", "u1", if (deleted) JsonObject(emptyMap()) else buildJsonObject { put("name", "R") }, at, deleted)

    @Test fun newerRemoteUpserts() {
        val st = SyncState("pet", "u1", "1", "h", SyncTime.parse("2026-12-10T10:00:00.000Z")!!, false, true)
        assertTrue(SyncEngine.applyPulled(remote("2026-12-10T10:00:00.001Z"), st) is Apply.Upsert)
    }

    @Test fun olderOrEqualRemoteIgnored() {
        val st = SyncState("pet", "u1", "1", "h", SyncTime.parse("2026-12-10T10:00:00.000Z")!!, false, true)
        assertEquals(Apply.Ignore, SyncEngine.applyPulled(remote("2026-12-10T09:59:59.999Z"), st))
        assertEquals(Apply.Ignore, SyncEngine.applyPulled(remote("2026-12-10T10:00:00.000Z"), st))
    }

    @Test fun newerRemoteTombstoneDeletes() {
        val st = SyncState("pet", "u1", "1", "h", 1000, false, true)
        assertTrue(SyncEngine.applyPulled(remote("2026-12-10T10:00:00Z", deleted = true), st) is Apply.Delete)
    }

    @Test fun unknownLocallyAppliesRemote() {
        assertTrue(SyncEngine.applyPulled(remote("2026-12-10T10:00:00Z"), null) is Apply.Upsert)
        assertTrue(SyncEngine.applyPulled(remote("2026-12-10T10:00:00Z", deleted = true), null) is Apply.Delete)
    }

    @Test fun offsetInputComparedAsInstant() {
        // 10:00+05:30 == 04:30Z, which is OLDER than local 05:00Z although the string sorts later.
        val st = SyncState("pet", "u1", "1", "h", SyncTime.parse("2026-12-10T05:00:00.000Z")!!, false, true)
        assertEquals(Apply.Ignore, SyncEngine.applyPulled(remote("2026-12-10T10:00:00.000+05:30"), st))
        // 11:00+05:30 == 05:30Z, newer.
        assertTrue(SyncEngine.applyPulled(remote("2026-12-10T11:00:00+05:30"), st) is Apply.Upsert)
    }

    @Test fun parseHandlesMicrosAndFormatsMillisZ() {
        assertEquals(SyncTime.parse("2026-12-10T10:00:00.123Z"), SyncTime.parse("2026-12-10T10:00:00.123456Z"))
        assertEquals("2026-12-10T10:00:00.123Z", SyncTime.format(SyncTime.parse("2026-12-10T15:30:00.123+05:30")!!))
        assertEquals("1970-01-01T00:00:00.000Z", SyncTime.format(0))
        assertEquals(null, SyncTime.parse("garbage"))
    }

    @Test fun formatIsIsoZMillis() {
        assertTrue(Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$").matches(SyncTime.format(t0)))
        assertEquals("2026-08-10T10:00:00.123Z", SyncTime.format(t0))
    }

    // ---- fix round 1 ----
    @Test fun formatIsAsciiUnderNonLatinLocale() {
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("mr"))
            val s = SyncTime.format(t0)
            assertTrue(s.all { it.code < 128 })
            assertEquals("2026-08-10T10:00:00.123Z", s)
            assertEquals(t0, SyncTime.parse(s))
            assertTrue(SyncEngine.payloadHash(pet("a").payload).all { it.code < 128 })
        } finally { java.util.Locale.setDefault(old) }
    }

    @Test fun unpushedUnchangedRowIsReemittedWithStoredTime() {
        val row = pet("Bruno")
        val st = state(row, at = 5000).copy(pushed = false)
        val d = SyncEngine.diff(listOf(row), listOf(st), t0)
        assertEquals(1, d.upserts.size)
        assertEquals(SyncTime.format(5000), d.upserts[0].updatedAt)
        assertTrue(d.newState.isEmpty())
    }

    @Test fun unpushedTombstoneIsReemittedWithStoredTime() {
        val st = state(pet("Bruno"), at = 5000, deleted = true).copy(pushed = false)
        val d = SyncEngine.diff(emptyList(), listOf(st), t0)
        assertEquals(1, d.tombstones.size)
        assertEquals(SyncTime.format(5000), d.tombstones[0].updatedAt)
        assertEquals(JsonObject(emptyMap()), d.tombstones[0].payload)
        assertTrue(d.newState.isEmpty())
    }

    @Test fun staleLocalKeyIsRefreshedWithoutUpsert() {
        val row = pet("Bruno")
        val st = state(row).copy(localKey = "old")
        val d = SyncEngine.diff(listOf(row), listOf(st), t0)
        assertTrue(d.upserts.isEmpty())
        assertEquals(listOf(st.copy(localKey = "1")), d.newState)
    }

    @Test fun duplicateUuidKeepsFirst() {
        val a = pet("A"); val b = pet("B")
        val d = SyncEngine.diff(listOf(a, b), emptyList(), t0)
        assertEquals(1, d.upserts.size)
        assertEquals(a.payload, d.upserts[0].payload)
    }

    @Test fun unparseableRemoteIsInvalid() {
        assertEquals(Apply.Invalid, SyncEngine.applyPulled(remote("nope"), null))
    }

    @Test fun parserAcceptsLowercaseAndHourOnlyOffset() {
        assertEquals(SyncTime.parse("2026-12-10T10:00:00Z"), SyncTime.parse("2026-12-10t10:00:00z"))
        assertEquals(SyncTime.parse("2026-12-10T04:30:00Z"), SyncTime.parse("2026-12-10T10:00:00+05:30"))
        assertEquals(SyncTime.parse("2026-12-10T05:00:00Z"), SyncTime.parse("2026-12-10T10:00:00+05"))
    }

    @Test fun stateAfterApply() {
        val r = remote("2026-12-10T10:00:00.000+05:30")
        val st = SyncEngine.stateAfterApply(r, "7")
        assertEquals(SyncState("pet", "u1", "7", SyncEngine.payloadHash(r.payload), SyncTime.parse(r.updatedAt)!!, false, true), st)
        val t = SyncEngine.stateAfterApply(remote("2026-12-10T10:00:00Z", deleted = true), "7")
        assertTrue(t.deleted && t.pushed)
    }
}
