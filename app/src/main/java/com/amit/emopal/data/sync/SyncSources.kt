package com.amit.emopal.data.sync

import com.amit.emopal.data.local.AchievementEntity
import com.amit.emopal.data.local.CabinMemberDao
import com.amit.emopal.data.local.CabinMemberEntity
import com.amit.emopal.data.local.CarDao
import com.amit.emopal.data.local.CarEntity
import com.amit.emopal.data.local.CompanionStatsEntity
import com.amit.emopal.data.local.JournalDao
import com.amit.emopal.data.local.MemoryDao
import com.amit.emopal.data.local.MemoryFactEntity
import com.amit.emopal.data.local.PersonEntity
import com.amit.emopal.data.local.PetDao
import com.amit.emopal.data.local.PetEntity
import com.amit.emopal.data.local.PlaceDao
import com.amit.emopal.data.local.PlaceEntity
import com.amit.emopal.domain.account.SyncRecord
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.model.Pet
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.service.PersonaController
import com.amit.emopal.domain.sync.LocalRow
import com.amit.emopal.domain.sync.StableIds
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

object SyncKinds {
    const val PET = "pet"
    const val PERSON = "person"
    const val MEMORY_FACT = "memory_fact"
    const val PLACE = "place"
    const val CAR = "car"
    const val RELATIONSHIP = "relationship"
    const val SETTING = "setting"
    const val CABIN_MEMBER = "cabin_member"
}

/** What applying one pulled record did locally. */
sealed interface SourceApply {
    /** Written; remember [localKey] in sync_state. */
    data class Applied(val localKey: String) : SourceApply
    /** Can't apply yet (a memory fact whose person isn't here): save no state, retry on a later sync. */
    data object Deferred : SourceApply
    /** Malformed or not allowed: dropped. */
    data object Skipped : SourceApply
}

/**
 * One synced kind: its live rows as wire payloads, and how pulled records are written back.
 * Room writes go straight to the DAOs (not the repositories), so applying those never pokes a new sync.
 * Settings are the exception: they're written through ProactiveStateStore / PersonaController (so live
 * mirrors update), which pokes one more sync 30 s later; its diff finds nothing new to push.
 */
interface SyncSource {
    val kind: String
    suspend fun rows(): List<LocalRow>
    suspend fun upsert(record: SyncRecord): SourceApply
    /** Removes the local row [localKey] (a pulled tombstone). */
    suspend fun delete(localKey: String)
    /** Whether the driver made anything of this kind on this phone (defaults don't count). */
    suspend fun hasUserData(): Boolean
    /** Restore "Yes": drop every local row of this kind except those whose uuid is in [keep]. */
    suspend fun clear(keep: Set<String>)
    /** Uuids of local rows still at their built-in defaults; on restore "No" the account's copy of these wins. */
    suspend fun defaultRowUuids(): Set<String> = emptySet()
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(mapOf(*pairs))
private fun text(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

/** The single pet row (id 1). */
class PetSyncSource(private val dao: PetDao) : SyncSource {
    override val kind = SyncKinds.PET
    private val key = Pet.SINGLETON_ID.toString()

    override suspend fun rows(): List<LocalRow> {
        val pet = dao.get(Pet.SINGLETON_ID) ?: return emptyList()
        return listOf(LocalRow(kind, StableIds.uuidFor(kind, key), key, obj("name" to JsonPrimitive(pet.name))))
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val name = record.payload.str("name")?.takeIf { it.isNotBlank() } ?: return SourceApply.Skipped
        dao.upsert(PetEntity(Pet.SINGLETON_ID, name))
        return SourceApply.Applied(key)
    }

    /** The pet can't not exist: a deleted pet is a newborn one again. */
    override suspend fun delete(localKey: String) = dao.upsert(PetEntity(Pet.SINGLETON_ID, DEFAULT_NAME))

    override suspend fun hasUserData() = dao.get(Pet.SINGLETON_ID)?.let { it.name != DEFAULT_NAME } ?: false

    override suspend fun clear(keep: Set<String>) = delete(key)

    override suspend fun defaultRowUuids() =
        if (dao.get(Pet.SINGLETON_ID)?.name == DEFAULT_NAME) setOf(StableIds.uuidFor(kind, key)) else emptySet()

    companion object {
        /** Same as PetRepositoryImpl's seed name. */
        const val DEFAULT_NAME = "Emo"
    }
}

/** People the driver mentioned; natural key = trimmed lower-cased name. */
class PersonSyncSource(private val dao: MemoryDao) : SyncSource {
    override val kind = SyncKinds.PERSON

    override suspend fun rows() = dao.allPeople().map {
        val key = StableIds.personKey(it.name)
        LocalRow(kind, StableIds.uuidFor(kind, key), key, obj("name" to JsonPrimitive(it.name)))
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val name = record.payload.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return SourceApply.Skipped
        if (dao.findPerson(name) == null) dao.insertPerson(PersonEntity(name = name))
        return SourceApply.Applied(StableIds.personKey(name))
    }

    override suspend fun delete(localKey: String) {
        dao.allPeople().filter { StableIds.personKey(it.name) == localKey }.forEach { dao.deletePerson(it.id) }
    }

    override suspend fun hasUserData() = dao.allPeople().isNotEmpty()

    override suspend fun clear(keep: Set<String>) = dao.deleteAllPeople()
}

/** Memory facts; the person is referenced by its sync UUID, never by the local row id. */
class MemoryFactSyncSource(private val dao: MemoryDao) : SyncSource {
    override val kind = SyncKinds.MEMORY_FACT

    override suspend fun rows() = dao.allFacts().map { f ->
        val personUuid = f.personName?.let { StableIds.uuidFor(SyncKinds.PERSON, StableIds.personKey(it)) }
        LocalRow(
            kind,
            StableIds.uuidFor(kind, StableIds.memoryFactKey(f.personName ?: "", f.category, f.fact, f.createdAt)),
            f.id.toString(),
            obj(
                "personId" to text(personUuid),
                "category" to JsonPrimitive(f.category),
                "fact" to JsonPrimitive(f.fact),
                "createdAt" to JsonPrimitive(f.createdAt),
            ),
        )
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val p = record.payload
        val category = p.str("category") ?: return SourceApply.Skipped
        val fact = p.str("fact")?.takeIf { it.isNotBlank() } ?: return SourceApply.Skipped
        val createdAt = p.long("createdAt") ?: return SourceApply.Skipped
        val personId: Long? = when (val ref = p["personId"]) {
            null, JsonNull -> null
            else -> {
                val uuid = (ref as? JsonPrimitive)?.contentOrNull ?: return SourceApply.Skipped
                dao.allPeople().firstOrNull {
                    StableIds.uuidFor(SyncKinds.PERSON, StableIds.personKey(it.name)) == uuid
                }?.id ?: return SourceApply.Deferred
            }
        }
        val existing = dao.findFact(personId, category, fact, createdAt)
        val id = existing?.id ?: dao.insertFact(MemoryFactEntity(personId = personId, category = category, fact = fact, createdAt = createdAt))
        return SourceApply.Applied(id.toString())
    }

    override suspend fun delete(localKey: String) {
        localKey.toLongOrNull()?.let { dao.deleteFact(it) }
    }

    override suspend fun hasUserData() = dao.allFacts().isNotEmpty()

    override suspend fun clear(keep: Set<String>) = dao.deleteAllFacts()
}

class PlaceSyncSource(private val dao: PlaceDao) : SyncSource {
    override val kind = SyncKinds.PLACE

    override suspend fun rows() = dao.all().map {
        LocalRow(
            kind, StableIds.uuidFor(kind, it.key), it.key,
            obj(
                "key" to JsonPrimitive(it.key), "name" to JsonPrimitive(it.name),
                "address" to JsonPrimitive(it.address), "savedAt" to JsonPrimitive(it.savedAt),
            ),
        )
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val p = record.payload
        val key = p.str("key")?.takeIf { it.isNotEmpty() } ?: return SourceApply.Skipped
        val name = p.str("name") ?: return SourceApply.Skipped
        val address = p.str("address") ?: return SourceApply.Skipped
        dao.upsert(PlaceEntity(key, name, address, p.long("savedAt") ?: 0L))
        return SourceApply.Applied(key)
    }

    override suspend fun delete(localKey: String) = dao.delete(localKey)
    override suspend fun hasUserData() = dao.all().isNotEmpty()
    override suspend fun clear(keep: Set<String>) = dao.deleteAll()
}

/** Cars by Bluetooth address. */
class CarSyncSource(private val dao: CarDao) : SyncSource {
    override val kind = SyncKinds.CAR

    override suspend fun rows() = dao.all().map {
        LocalRow(
            kind, StableIds.uuidFor(kind, it.address), it.address,
            obj("address" to JsonPrimitive(it.address), "name" to JsonPrimitive(it.name), "createdAt" to JsonPrimitive(it.createdAt)),
        )
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val p = record.payload
        val address = p.str("address")?.takeIf { it.isNotEmpty() } ?: return SourceApply.Skipped
        val name = p.str("name") ?: return SourceApply.Skipped
        val existing = dao.findByAddress(address)
        if (existing == null) dao.insert(CarEntity(address = address, name = name, createdAt = p.long("createdAt") ?: 0L))
        else if (existing.name != name) dao.rename(address, name)
        return SourceApply.Applied(address)
    }

    override suspend fun delete(localKey: String) = dao.deleteByAddress(localKey)
    override suspend fun hasUserData() = dao.all().isNotEmpty()
    override suspend fun clear(keep: Set<String>) = dao.deleteAll()
}

/** The companion stats singleton plus one row per unlocked achievement. */
class RelationshipSyncSource(private val dao: JournalDao) : SyncSource {
    override val kind = SyncKinds.RELATIONSHIP
    private val statsUuid = StableIds.uuidFor(kind, StableIds.RELATIONSHIP_STATS_KEY)

    override suspend fun rows(): List<LocalRow> {
        val out = ArrayList<LocalRow>()
        dao.stats()?.let { out += LocalRow(kind, statsUuid, StableIds.RELATIONSHIP_STATS_KEY, statsPayload(it)) }
        for (a in dao.achievements()) {
            val key = StableIds.achievementKey(a.name)
            out += LocalRow(kind, StableIds.uuidFor(kind, key), key, obj("name" to JsonPrimitive(a.name), "unlockedAt" to JsonPrimitive(a.unlockedAt)))
        }
        return out
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val p = record.payload
        if (record.id == statsUuid) {
            val d = CompanionStatsEntity()
            dao.upsertStats(
                CompanionStatsEntity(
                    conversations = p.int("conversations") ?: d.conversations,
                    pets = p.int("pets") ?: d.pets,
                    songsTogether = p.int("songsTogether") ?: d.songsTogether,
                    games = p.int("games") ?: d.games,
                    triviaRounds = p.int("triviaRounds") ?: d.triviaRounds,
                    drives = p.int("drives") ?: d.drives,
                    nightDrives = p.int("nightDrives") ?: d.nightDrives,
                    longestDriveMinutes = p.int("longestDriveMinutes") ?: d.longestDriveMinutes,
                    factsRemembered = p.int("factsRemembered") ?: d.factsRemembered,
                    roadTrips = p.int("roadTrips") ?: d.roadTrips,
                    daysTogether = p.int("daysTogether") ?: d.daysTogether,
                    lastDayCounted = p.long("lastDayCounted") ?: d.lastDayCounted,
                    firstMetAt = p.long("firstMetAt") ?: d.firstMetAt,
                ),
            )
            return SourceApply.Applied(StableIds.RELATIONSHIP_STATS_KEY)
        }
        val name = p.str("name")?.takeIf { it.isNotEmpty() } ?: return SourceApply.Skipped
        dao.upsertAchievement(AchievementEntity(name, p.long("unlockedAt") ?: 0L))
        return SourceApply.Applied(StableIds.achievementKey(name))
    }

    override suspend fun delete(localKey: String) {
        if (localKey == StableIds.RELATIONSHIP_STATS_KEY) dao.deleteStats()
        else dao.deleteAchievement(localKey.removePrefix(StableIds.achievementKey("")))
    }

    /** daysTogether / firstMetAt tick on their own; only shared activity counts as the driver's data. */
    override suspend fun hasUserData(): Boolean =
        dao.achievements().isNotEmpty() || dao.stats()?.let(::sharedActivity) == true

    override suspend fun defaultRowUuids() =
        if (dao.stats()?.let(::sharedActivity) == false) setOf(statsUuid) else emptySet()

    private fun sharedActivity(s: CompanionStatsEntity) =
        s.conversations + s.pets + s.songsTogether + s.games + s.triviaRounds + s.drives + s.factsRemembered > 0

    override suspend fun clear(keep: Set<String>) {
        dao.deleteStats()
        dao.deleteAllAchievements()
    }

    private fun statsPayload(s: CompanionStatsEntity) = obj(
        "conversations" to JsonPrimitive(s.conversations),
        "pets" to JsonPrimitive(s.pets),
        "songsTogether" to JsonPrimitive(s.songsTogether),
        "games" to JsonPrimitive(s.games),
        "triviaRounds" to JsonPrimitive(s.triviaRounds),
        "drives" to JsonPrimitive(s.drives),
        "nightDrives" to JsonPrimitive(s.nightDrives),
        "longestDriveMinutes" to JsonPrimitive(s.longestDriveMinutes),
        "factsRemembered" to JsonPrimitive(s.factsRemembered),
        "roadTrips" to JsonPrimitive(s.roadTrips),
        "daysTogether" to JsonPrimitive(s.daysTogether),
        "lastDayCounted" to JsonPrimitive(s.lastDayCounted),
        "firstMetAt" to JsonPrimitive(s.firstMetAt),
    )
}

/** The whitelisted settings, read and written as JSON primitives. */
interface SettingsAccess {
    fun read(): Map<String, JsonPrimitive>
    /** False when the key isn't whitelisted or the value doesn't fit it. */
    fun write(key: String, value: JsonPrimitive): Boolean
    /** Back to the built-in default. */
    fun reset(key: String)
    /** The built-in default of each key. */
    fun defaults(): Map<String, JsonPrimitive>
}

class SettingSyncSource(private val settings: SettingsAccess) : SyncSource {
    override val kind = SyncKinds.SETTING

    override suspend fun rows() = settings.read().filterKeys { it in KEYS }.map { (key, value) ->
        LocalRow(kind, StableIds.uuidFor(kind, key), key, obj("key" to JsonPrimitive(key), "value" to value))
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val key = record.payload.str("key")?.takeIf { it in KEYS } ?: return SourceApply.Skipped
        val value = record.payload["value"] as? JsonPrimitive ?: return SourceApply.Skipped
        return if (settings.write(key, value)) SourceApply.Applied(key) else SourceApply.Skipped
    }

    override suspend fun delete(localKey: String) { if (localKey in KEYS) settings.reset(localKey) }

    /** Settings always have a value; they never decide whether to ask about restoring. */
    override suspend fun hasUserData() = false

    override suspend fun clear(keep: Set<String>) = KEYS.forEach { settings.reset(it) }

    override suspend fun defaultRowUuids(): Set<String> {
        val defaults = settings.defaults()
        return settings.read().filter { (k, v) -> k in KEYS && defaults[k] == v }.keys.map { StableIds.uuidFor(kind, it) }.toSet()
    }

    companion object {
        val KEYS = listOf("conversationLanguage", "persona", "autoLaunchEnabled", "autoLaunchDelaySeconds", "screenCardsEnabled")
    }
}

/** The five synced settings over [ProactiveStateStore]; persona goes through [PersonaController] so its flow updates. */
class ProactiveSettingsAccess(
    private val store: ProactiveStateStore,
    private val persona: PersonaController,
) : SettingsAccess {
    override fun read(): Map<String, JsonPrimitive> = linkedMapOf(
        "conversationLanguage" to JsonPrimitive(store.conversationLanguage().name),
        "persona" to JsonPrimitive(store.persona().name),
        "autoLaunchEnabled" to JsonPrimitive(store.autoLaunchEnabled()),
        "autoLaunchDelaySeconds" to JsonPrimitive(store.autoLaunchDelaySeconds()),
        "screenCardsEnabled" to JsonPrimitive(store.screenCardsEnabled()),
    )

    override fun write(key: String, value: JsonPrimitive): Boolean {
        when (key) {
            "conversationLanguage" -> {
                val lang = ConversationLanguage.entries.firstOrNull { it.name == value.contentOrNull } ?: return false
                if (store.conversationLanguage() != lang) store.setConversationLanguage(lang)
            }
            "persona" -> {
                val p = DrivePersona.entries.firstOrNull { it.name == value.contentOrNull } ?: return false
                if (persona.current() != p) persona.set(p)
            }
            "autoLaunchEnabled" -> {
                val b = value.booleanOrNull ?: return false
                if (store.autoLaunchEnabled() != b) store.setAutoLaunchEnabled(b)
            }
            "autoLaunchDelaySeconds" -> {
                val s = value.intOrNull?.takeIf { it in 0..600 } ?: return false
                if (store.autoLaunchDelaySeconds() != s) store.setAutoLaunchDelaySeconds(s)
            }
            "screenCardsEnabled" -> {
                val b = value.booleanOrNull ?: return false
                if (store.screenCardsEnabled() != b) store.setScreenCardsEnabled(b)
            }
            else -> return false
        }
        return true
    }

    override fun reset(key: String) {
        defaults()[key]?.let { write(key, it) }
    }

    override fun defaults(): Map<String, JsonPrimitive> = mapOf(
        "conversationLanguage" to JsonPrimitive(ConversationLanguage.DEFAULT.name),
        "persona" to JsonPrimitive(DrivePersona.COMPANION.name),
        "autoLaunchEnabled" to JsonPrimitive(true),
        "autoLaunchDelaySeconds" to JsonPrimitive(DEFAULT_AUTO_LAUNCH_DELAY_SECONDS),
        "screenCardsEnabled" to JsonPrimitive(true),
    )

    private companion object {
        /** Same default as SharedPreferencesProactiveStateStore. */
        const val DEFAULT_AUTO_LAUNCH_DELAY_SECONDS = 10
    }
}

/** The `faceRegistered` flag last pulled for a member, used while this phone has no embeddings for them. */
interface FaceFlags {
    fun pulledFaceRegistered(uuid: String): Boolean
    /** null forgets it. */
    fun setPulledFaceRegistered(uuid: String, value: Boolean?)
}

/**
 * Cabin members. Faces never leave the phone: the payload is exactly {name, relationship, faceRegistered};
 * a pulled member arrives with no thumbnail and no embeddings (the driver re-registers the face here).
 */
class CabinMemberSyncSource(
    private val dao: CabinMemberDao,
    private val flags: FaceFlags,
    private val clock: () -> Long,
    private val deleteFile: (String) -> Unit,
) : SyncSource {
    override val kind = SyncKinds.CABIN_MEMBER

    override suspend fun rows() = dao.allMembers().map { m ->
        val uuid = StableIds.cabinMemberUuid(m.id)
        val face = dao.embeddingCount(m.id) > 0 || flags.pulledFaceRegistered(uuid)
        LocalRow(
            kind, uuid, m.id,
            obj("name" to JsonPrimitive(m.name), "relationship" to text(m.relationship), "faceRegistered" to JsonPrimitive(face)),
        )
    }

    override suspend fun upsert(record: SyncRecord): SourceApply {
        val p = record.payload
        val name = p.str("name")?.takeIf { it.isNotBlank() } ?: return SourceApply.Skipped
        val relationship = p.str("relationship")
        val face = (p["faceRegistered"] as? JsonPrimitive)?.booleanOrNull ?: false
        val now = clock()
        val existing = findByUuid(record.id)
        if (existing == null) {
            dao.insertMember(CabinMemberEntity(record.id, name, relationship, thumbnailPath = null, createdAt = now, updatedAt = now))
        } else if (existing.name != name || existing.relationship != relationship) {
            dao.renameMember(existing.id, name, relationship, now)
        }
        flags.setPulledFaceRegistered(record.id, face)
        return SourceApply.Applied(existing?.id ?: record.id)
    }

    override suspend fun delete(localKey: String) {
        dao.thumbnailPath(localKey)?.let(deleteFile)
        dao.deleteMemberCascading(localKey)
        flags.setPulledFaceRegistered(StableIds.cabinMemberUuid(localKey), null)
    }

    override suspend fun hasUserData() = dao.allMembers().isNotEmpty()

    /** Members the server also has keep their row, so this phone's face samples for them survive a restore. */
    override suspend fun clear(keep: Set<String>) {
        for (m in dao.allMembers()) if (StableIds.cabinMemberUuid(m.id) !in keep) delete(m.id)
    }

    private suspend fun findByUuid(uuid: String) = dao.allMembers().firstOrNull { StableIds.cabinMemberUuid(it.id) == uuid }

    companion object {
        /** The backend's cabin_member schema limits; a member outside them is not sent (it would fail the whole push). */
        const val MAX_NAME = 80
        const val MAX_RELATIONSHIP = 40
    }
}
