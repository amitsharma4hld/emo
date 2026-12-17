package com.amit.emopal.data.sync

import com.amit.emopal.data.local.AchievementEntity
import com.amit.emopal.data.local.CabinMemberDao
import com.amit.emopal.data.local.CabinMemberEmbeddingEntity
import com.amit.emopal.data.local.CabinMemberEntity
import com.amit.emopal.data.local.CabinMemberWithSampleCount
import com.amit.emopal.data.local.CarDao
import com.amit.emopal.data.local.CarEntity
import com.amit.emopal.data.local.CompanionStatsEntity
import com.amit.emopal.data.local.JournalDao
import com.amit.emopal.data.local.MemoryDao
import com.amit.emopal.data.local.MemoryFactEntity
import com.amit.emopal.data.local.MemoryFactWithPerson
import com.amit.emopal.data.local.PersonEntity
import com.amit.emopal.data.local.PetDao
import com.amit.emopal.data.local.PetEntity
import com.amit.emopal.data.local.PlaceDao
import com.amit.emopal.data.local.PlaceEntity
import com.amit.emopal.data.local.SyncStateDao
import com.amit.emopal.data.local.SyncStateEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** In-memory stand-ins for the Room DAOs the sync sources use. Only what sync touches works. */
class FakePetDao : PetDao {
    val pets = linkedMapOf<Long, PetEntity>()
    override fun observe(id: Long): Flow<PetEntity?> = flowOf(pets[id])
    override suspend fun get(id: Long) = pets[id]
    override suspend fun rename(id: Long, name: String) { pets[id]?.let { pets[id] = it.copy(name = name) } }
    override suspend fun insertIfAbsent(pet: PetEntity) { if (pet.id !in pets) pets[pet.id] = pet }
    override suspend fun upsert(pet: PetEntity) { pets[pet.id] = pet }
}

class FakeMemoryDao : MemoryDao {
    val people = mutableListOf<PersonEntity>()
    val facts = mutableListOf<MemoryFactEntity>()
    private var nextId = 1L
    override suspend fun findPerson(name: String) = people.firstOrNull { it.name.equals(name, ignoreCase = true) }
    override suspend fun insertPerson(person: PersonEntity): Long {
        val id = nextId++; people += person.copy(id = id); return id
    }
    override suspend fun insertFact(fact: MemoryFactEntity): Long {
        val id = nextId++; facts += fact.copy(id = id); return id
    }
    override suspend fun factsFor(personId: Long, limit: Int) = facts.filter { it.personId == personId }.map { it.fact }
    override suspend fun preferences(limit: Int) = facts.filter { it.personId == null }
    override fun observeAll(): Flow<List<MemoryFactWithPerson>> = flowOf(emptyList())
    override suspend fun deleteFact(id: Long) { facts.removeAll { it.id == id } }
    override suspend fun deleteFactsMatching(topic: String): Int = 0
    override suspend fun deleteAllFacts() { facts.clear() }
    override suspend fun deleteAllPeople() { people.clear(); facts.removeAll { it.personId != null } }
    override suspend fun allPeople() = people.toList()
    override suspend fun allFacts() = facts.map { f ->
        MemoryFactWithPerson(f.id, f.personId, people.firstOrNull { it.id == f.personId }?.name, f.category, f.fact, f.createdAt)
    }
    override suspend fun findFact(personId: Long?, category: String, fact: String, createdAt: Long) =
        facts.firstOrNull { it.personId == personId && it.category == category && it.fact == fact && it.createdAt == createdAt }
    override suspend fun deletePerson(id: Long) { people.removeAll { it.id == id }; facts.removeAll { it.personId == id } }
}

class FakePlaceDao : PlaceDao {
    val places = linkedMapOf<String, PlaceEntity>()
    override suspend fun find(key: String) = places[key]
    override suspend fun all() = places.values.toList()
    override fun observeAll(): Flow<List<PlaceEntity>> = flowOf(places.values.toList())
    override suspend fun upsert(place: PlaceEntity) { places[place.key] = place }
    override suspend fun delete(key: String) { places.remove(key) }
    override suspend fun deleteAll() { places.clear() }
}

class FakeCarDao : CarDao {
    val cars = mutableListOf<CarEntity>()
    private var nextId = 1L
    override suspend fun findByAddress(address: String) = cars.firstOrNull { it.address == address }
    override suspend fun insert(car: CarEntity): Long { val id = nextId++; cars += car.copy(id = id); return id }
    override suspend fun all() = cars.toList()
    override suspend fun rename(address: String, name: String) {
        cars.replaceAll { if (it.address == address) it.copy(name = name) else it }
    }
    override suspend fun deleteByAddress(address: String) { cars.removeAll { it.address == address } }
    override suspend fun deleteAll() { cars.clear() }
}

class FakeJournalDao : JournalDao {
    var statsRow: CompanionStatsEntity? = null
    val achievementRows = linkedMapOf<String, AchievementEntity>()
    override fun observeStats(): Flow<CompanionStatsEntity?> = flowOf(statsRow)
    override suspend fun stats() = statsRow
    override suspend fun upsertStats(stats: CompanionStatsEntity) { statsRow = stats }
    override fun observeAchievements(): Flow<List<AchievementEntity>> = flowOf(achievementRows.values.toList())
    override suspend fun achievements() = achievementRows.values.toList()
    override suspend fun insertAchievement(achievement: AchievementEntity): Long {
        if (achievement.name in achievementRows) return -1
        achievementRows[achievement.name] = achievement; return 1
    }
    override suspend fun upsertAchievement(achievement: AchievementEntity) { achievementRows[achievement.name] = achievement }
    override suspend fun deleteStats() { statsRow = null }
    override suspend fun deleteAchievement(name: String) { achievementRows.remove(name) }
    override suspend fun deleteAllAchievements() { achievementRows.clear() }
}

class FakeCabinMemberDao : CabinMemberDao {
    val members = linkedMapOf<String, CabinMemberEntity>()
    val embeddings = mutableListOf<CabinMemberEmbeddingEntity>()
    override fun observeAll(): Flow<List<CabinMemberWithSampleCount>> = flowOf(emptyList())
    override suspend fun insertMember(member: CabinMemberEntity) { members[member.id] = member }
    override suspend fun renameMember(id: String, name: String, relationship: String?, updatedAt: Long) {
        members[id]?.let { members[id] = it.copy(name = name, relationship = relationship, updatedAt = updatedAt) }
    }
    override suspend fun setThumbnail(id: String, thumbnailPath: String, updatedAt: Long) {
        members[id]?.let { members[id] = it.copy(thumbnailPath = thumbnailPath) }
    }
    override suspend fun insertEmbedding(embedding: CabinMemberEmbeddingEntity) { embeddings += embedding }
    override suspend fun embeddingCount(memberId: String) = embeddings.count { it.memberId == memberId }
    override suspend fun allEmbeddings() = embeddings.toList()
    override suspend fun thumbnailPath(id: String) = members[id]?.thumbnailPath
    override suspend fun deleteEmbeddingsFor(memberId: String) { embeddings.removeAll { it.memberId == memberId } }
    override suspend fun embeddingIds(memberId: String) =
        embeddings.filter { it.memberId == memberId }.sortedWith(compareBy({ it.createdAt }, { it.id })).map { it.id }
    override suspend fun updateEmbeddingVector(memberId: String, id: String, vector: ByteArray): Int {
        val i = embeddings.indexOfFirst { it.memberId == memberId && it.id == id }
        if (i < 0) return 0
        embeddings[i] = embeddings[i].copy(vector = vector)
        return 1
    }
    override suspend fun deleteEmbedding(memberId: String, id: String) { embeddings.removeAll { it.memberId == memberId && it.id == id } }
    override suspend fun clearThumbnail(id: String, updatedAt: Long) {
        members[id]?.let { members[id] = it.copy(thumbnailPath = null) }
    }
    override suspend fun deleteMember(id: String) { members.remove(id) }
    override suspend fun allMembers() = members.values.toList()
}

class FakeSyncStateDao : SyncStateDao {
    val rows = linkedMapOf<Pair<String, String>, SyncStateEntity>()
    override suspend fun all() = rows.values.toList()
    override suspend fun find(kind: String, uuid: String) = rows[kind to uuid]
    override suspend fun upsertAll(rows: List<SyncStateEntity>) { rows.forEach { this.rows[it.kind to it.uuid] = it } }
    override suspend fun clear() { rows.clear() }
    override suspend fun markPushed(kind: String, uuid: String, updatedAt: Long, deleted: Boolean) {
        val r = rows[kind to uuid] ?: return
        if (r.updatedAt == updatedAt && r.deleted == deleted) rows[kind to uuid] = r.copy(pushed = true)
    }
    override suspend fun markUnpushed(kind: String, uuid: String) {
        rows[kind to uuid]?.let { rows[kind to uuid] = it.copy(pushed = false) }
    }
}
