package com.amit.emopal.data.sync

import com.amit.emopal.data.local.AchievementEntity
import com.amit.emopal.data.local.CabinMemberEmbeddingEntity
import com.amit.emopal.data.local.CabinMemberEntity
import com.amit.emopal.data.local.CarEntity
import com.amit.emopal.data.local.CompanionStatsEntity
import com.amit.emopal.data.local.MemoryFactEntity
import com.amit.emopal.data.local.PersonEntity
import com.amit.emopal.data.local.PetEntity
import com.amit.emopal.data.local.PlaceEntity
import com.amit.emopal.domain.account.SyncRecord
import com.amit.emopal.domain.sync.LocalRow
import com.amit.emopal.domain.sync.StableIds
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSourcesTest {
    private fun LocalRow.toRecord() = SyncRecord(kind, uuid, payload, "2026-12-01T00:00:00.000Z", false)

    /** rows → payload → (cleared store) → upsert → rows again gives the same payloads and uuids. */
    private suspend fun roundTrip(source: SyncSource, wipe: suspend () -> Unit) {
        val before = source.rows()
        assertTrue("source has rows", before.isNotEmpty())
        wipe()
        assertTrue(source.rows().isEmpty() || source.kind == SyncKinds.PET)
        for (row in before) assertTrue(source.upsert(row.toRecord()) is SourceApply.Applied)
        val after = source.rows()
        assertEquals(before.map { it.uuid to it.payload }.toSet(), after.map { it.uuid to it.payload }.toSet())
    }

    @Test fun pet_round_trips() = runTest {
        val dao = FakePetDao().apply { pets[1] = PetEntity(1, "Chotu") }
        val source = PetSyncSource(dao)
        assertEquals(setOf("name"), source.rows().single().payload.keys)
        assertEquals(StableIds.uuidFor("pet", "1"), source.rows().single().uuid)
        roundTrip(source) { dao.pets.clear() }
        assertEquals("Chotu", dao.pets[1]!!.name)
    }

    @Test fun person_and_fact_round_trip_with_fact_pointing_at_person_uuid() = runTest {
        val dao = FakeMemoryDao()
        val ravi = dao.insertPerson(PersonEntity(name = "Ravi"))
        dao.insertFact(MemoryFactEntity(personId = ravi, category = "PEOPLE", fact = "likes chai", createdAt = 5L))
        dao.insertFact(MemoryFactEntity(personId = null, category = "FOOD", fact = "no onions", createdAt = 6L))
        val people = PersonSyncSource(dao)
        val facts = MemoryFactSyncSource(dao)
        val raviUuid = StableIds.uuidFor("person", "ravi")
        assertEquals(raviUuid, people.rows().single().uuid)
        val factRows = facts.rows()
        val raviFact = factRows.single { it.payload["fact"]!!.jsonPrimitive.content == "likes chai" }
        assertEquals(JsonPrimitive(raviUuid), raviFact.payload["personId"])
        assertEquals(setOf("personId", "category", "fact", "createdAt"), raviFact.payload.keys)
        assertEquals(JsonNull, factRows.single { it.payload["fact"]!!.jsonPrimitive.content == "no onions" }.payload["personId"])
        assertEquals(StableIds.uuidFor("memory_fact", StableIds.memoryFactKey("Ravi", "PEOPLE", "likes chai", 5L)), raviFact.uuid)

        val personRows = people.rows()
        dao.facts.clear(); dao.people.clear()
        for (r in personRows) people.upsert(r.toRecord())
        for (r in factRows) assertTrue(facts.upsert(r.toRecord()) is SourceApply.Applied)
        assertEquals(factRows.map { it.uuid to it.payload }.toSet(), facts.rows().map { it.uuid to it.payload }.toSet())
        // Applying the same fact again does not duplicate it.
        facts.upsert(factRows.first().toRecord())
        assertEquals(2, dao.facts.size)
    }

    @Test fun pulled_fact_whose_person_is_missing_is_deferred_until_the_person_arrives() = runTest {
        val source = FakeMemoryDao()
        val id = source.insertPerson(PersonEntity(name = "Asha"))
        source.insertFact(MemoryFactEntity(personId = id, category = "PEOPLE", fact = "sister", createdAt = 9L))
        val personRow = PersonSyncSource(source).rows().single()
        val factRow = MemoryFactSyncSource(source).rows().single()

        val dao = FakeMemoryDao()
        val facts = MemoryFactSyncSource(dao)
        assertEquals(SourceApply.Deferred, facts.upsert(factRow.toRecord()))
        assertTrue(dao.facts.isEmpty())
        PersonSyncSource(dao).upsert(personRow.toRecord())
        assertTrue(facts.upsert(factRow.toRecord()) is SourceApply.Applied)
        assertEquals("sister", dao.facts.single().fact)
    }

    @Test fun place_round_trips() = runTest {
        val dao = FakePlaceDao().apply { places["home"] = PlaceEntity("home", "Home", "12 MG Road", 7L) }
        val source = PlaceSyncSource(dao)
        assertEquals(setOf("key", "name", "address", "savedAt"), source.rows().single().payload.keys)
        roundTrip(source) { dao.places.clear() }
    }

    @Test fun car_round_trips_and_a_pulled_rename_updates_in_place() = runTest {
        val dao = FakeCarDao()
        dao.insert(CarEntity(address = "AA:BB", name = "Swift", createdAt = 3L))
        val source = CarSyncSource(dao)
        assertEquals(setOf("address", "name", "createdAt"), source.rows().single().payload.keys)
        roundTrip(source) { dao.cars.clear() }
        val row = source.rows().single()
        source.upsert(row.toRecord().copy(payload = kotlinx.serialization.json.JsonObject(row.payload + ("name" to JsonPrimitive("Dzire")))))
        assertEquals("Dzire", dao.cars.single().name)
        assertEquals(1, dao.cars.size)
    }

    @Test fun relationship_stats_and_achievements_round_trip() = runTest {
        val dao = FakeJournalDao().apply {
            statsRow = CompanionStatsEntity(conversations = 4, drives = 2, firstMetAt = 11L)
            achievementRows["FIRST_DRIVE"] = AchievementEntity("FIRST_DRIVE", 12L)
        }
        val source = RelationshipSyncSource(dao)
        val rows = source.rows()
        assertEquals(setOf(StableIds.uuidFor("relationship", "stats"), StableIds.uuidFor("relationship", "achievement:FIRST_DRIVE")), rows.map { it.uuid }.toSet())
        assertEquals(setOf("name", "unlockedAt"), rows.single { it.localKey != "stats" }.payload.keys)
        roundTrip(source) { dao.statsRow = null; dao.achievementRows.clear() }
        assertEquals(4, dao.statsRow!!.conversations)
    }

    @Test fun settings_round_trip_as_json_primitives() = runTest {
        val settings = FakeSettings()
        val source = SettingSyncSource(settings)
        val rows = source.rows()
        assertEquals(SettingSyncSource.KEYS.toSet(), rows.map { it.localKey }.toSet())
        assertEquals(setOf("key", "value"), rows.first().payload.keys)
        val delay = rows.single { it.localKey == "autoLaunchDelaySeconds" }
        source.upsert(delay.toRecord().copy(payload = kotlinx.serialization.json.JsonObject(mapOf("key" to JsonPrimitive("autoLaunchDelaySeconds"), "value" to JsonPrimitive(25)))))
        assertEquals(JsonPrimitive(25), settings.values["autoLaunchDelaySeconds"])
        // Unknown keys are never written.
        val bad = SyncRecord("setting", "x", kotlinx.serialization.json.JsonObject(mapOf("key" to JsonPrimitive("mutedUntil"), "value" to JsonPrimitive(1))), "2026-12-01T00:00:00Z", false)
        assertEquals(SourceApply.Skipped, source.upsert(bad))
        assertFalse(source.hasUserData())
    }

    @Test fun cabin_member_payload_is_exactly_name_relationship_faceRegistered() = runTest {
        val dao = FakeCabinMemberDao()
        val id = "3f2b8c1e-1111-4a4a-9b9b-123456789abc"
        dao.insertMember(CabinMemberEntity(id, "Meera", null, "/data/thumb.jpg", 1L, 1L))
        dao.insertEmbedding(CabinMemberEmbeddingEntity("e1", id, ByteArray(8), 1L))
        val source = CabinMemberSyncSource(dao, FakeFaceFlags(), clock = { 100L }, deleteFile = {})
        val row = source.rows().single()
        assertEquals(setOf("name", "relationship", "faceRegistered"), row.payload.keys)
        assertEquals(JsonNull, row.payload["relationship"])
        assertTrue(row.payload["faceRegistered"]!!.jsonPrimitive.boolean)
        assertEquals(id, row.uuid)
        val text = row.payload.toString()
        assertFalse(text.contains("thumb") || text.contains("embedding") || text.contains("/data"))
    }

    @Test fun pulled_cabin_member_has_no_thumbnail_or_embeddings_and_keeps_the_pulled_face_flag() = runTest {
        val dao = FakeCabinMemberDao()
        val flags = FakeFaceFlags()
        val source = CabinMemberSyncSource(dao, flags, clock = { 100L }, deleteFile = {})
        val uuid = "3f2b8c1e-2222-4a4a-9b9b-123456789abc"
        val payload = kotlinx.serialization.json.JsonObject(
            mapOf("name" to JsonPrimitive("Kabir"), "relationship" to JsonPrimitive("son"), "faceRegistered" to JsonPrimitive(true))
        )
        assertTrue(source.upsert(SyncRecord("cabin_member", uuid, payload, "2026-12-01T00:00:00Z", false)) is SourceApply.Applied)
        val member = dao.members[uuid]!!
        assertNull(member.thumbnailPath)
        assertEquals("son", member.relationship)
        assertTrue(dao.embeddings.isEmpty())
        // No local embeddings: the pulled flag is what this phone reports back (same hash, no churn).
        assertEquals(payload, source.rows().single().payload)
    }

    @Test fun deleting_a_cabin_member_removes_embeddings_and_the_thumbnail_file() = runTest {
        val dao = FakeCabinMemberDao()
        val deleted = mutableListOf<String>()
        val id = "3f2b8c1e-3333-4a4a-9b9b-123456789abc"
        dao.insertMember(CabinMemberEntity(id, "Meera", "wife", "/files/cabin_members/$id.jpg", 1L, 1L))
        dao.insertEmbedding(CabinMemberEmbeddingEntity("e1", id, ByteArray(8), 1L))
        val source = CabinMemberSyncSource(dao, FakeFaceFlags(), clock = { 1L }, deleteFile = { deleted += it })
        source.delete(id)
        assertTrue(dao.members.isEmpty())
        assertTrue(dao.embeddings.isEmpty())
        assertEquals(listOf("/files/cabin_members/$id.jpg"), deleted)
    }

    @Test fun restore_clear_keeps_cabin_members_the_server_also_has() = runTest {
        val dao = FakeCabinMemberDao()
        val keep = "3f2b8c1e-4444-4a4a-9b9b-123456789abc"
        val drop = "3f2b8c1e-5555-4a4a-9b9b-123456789abc"
        dao.insertMember(CabinMemberEntity(keep, "A", null, null, 1L, 1L))
        dao.insertMember(CabinMemberEntity(drop, "B", null, null, 1L, 1L))
        CabinMemberSyncSource(dao, FakeFaceFlags(), clock = { 1L }, deleteFile = {}).clear(setOf(keep))
        assertEquals(setOf(keep), dao.members.keys)
    }

    @Test fun rows_still_at_their_defaults_are_reported() = runTest {
        val petDao = FakePetDao().apply { pets[1] = PetEntity(1, "Emo") }
        assertEquals(setOf(StableIds.uuidFor("pet", "1")), PetSyncSource(petDao).defaultRowUuids())
        petDao.pets[1] = PetEntity(1, "Chotu")
        assertTrue(PetSyncSource(petDao).defaultRowUuids().isEmpty())

        val settings = FakeSettings()
        assertEquals(setOf(StableIds.uuidFor("setting", "persona")), SettingSyncSource(settings).defaultRowUuids())

        val journal = FakeJournalDao().apply { statsRow = CompanionStatsEntity(daysTogether = 3, firstMetAt = 1L) }
        assertEquals(setOf(StableIds.uuidFor("relationship", "stats")), RelationshipSyncSource(journal).defaultRowUuids())
        journal.statsRow = CompanionStatsEntity(conversations = 1)
        assertTrue(RelationshipSyncSource(journal).defaultRowUuids().isEmpty())
    }
}

class FakeSettings : SettingsAccess {
    val values = linkedMapOf<String, JsonPrimitive>(
        "conversationLanguage" to JsonPrimitive("HINDI"),
        "persona" to JsonPrimitive("COMPANION"),
        "autoLaunchEnabled" to JsonPrimitive(true),
        "autoLaunchDelaySeconds" to JsonPrimitive(10),
        "screenCardsEnabled" to JsonPrimitive(true),
    )
    override fun read(): Map<String, JsonPrimitive> = LinkedHashMap(values)
    override fun write(key: String, value: JsonPrimitive): Boolean {
        if (key !in values) return false
        values[key] = value; return true
    }
    override fun reset(key: String) = Unit
    override fun defaults(): Map<String, JsonPrimitive> = mapOf("persona" to JsonPrimitive("COMPANION"))
}

class FakeFaceFlags : FaceFlags {
    val flags = mutableMapOf<String, Boolean>()
    override fun pulledFaceRegistered(uuid: String) = flags[uuid] ?: false
    override fun setPulledFaceRegistered(uuid: String, value: Boolean?) {
        if (value == null) flags.remove(uuid) else flags[uuid] = value
    }
}
