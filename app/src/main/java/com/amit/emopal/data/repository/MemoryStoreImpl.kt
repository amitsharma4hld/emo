package com.amit.emopal.data.repository

import com.amit.emopal.core.Clock
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.MemoryDao
import com.amit.emopal.data.local.MemoryFactEntity
import com.amit.emopal.data.local.PersonEntity
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.model.MemoryFact
import com.amit.emopal.domain.model.Person
import com.amit.emopal.domain.ports.MemoryStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemoryStoreImpl @Inject constructor(
    private val memoryDao: MemoryDao,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    private val syncTrigger: SyncTrigger
) : MemoryStore {

    override suspend fun getOrCreatePerson(name: String): Person = withContext(dispatchers.io) {
        memoryDao.findPerson(name)?.let { return@withContext Person(it.id, it.name) }
        val id = memoryDao.insertPerson(PersonEntity(name = name))
        syncTrigger.poke()
        Person(id, name)
    }

    override suspend fun remember(personId: Long, fact: String) = withContext(dispatchers.io) {
        memoryDao.insertFact(
            MemoryFactEntity(
                personId = personId,
                category = MemoryCategory.PEOPLE.name,
                fact = fact,
                createdAt = clock.now()
            )
        )
        syncTrigger.poke()
    }

    override suspend fun recall(personId: Long): List<String> = withContext(dispatchers.io) {
        memoryDao.factsFor(personId)
    }

    override suspend fun rememberPreference(category: MemoryCategory, fact: String) =
        withContext(dispatchers.io) {
            memoryDao.insertFact(
                MemoryFactEntity(personId = null, category = category.name, fact = fact, createdAt = clock.now())
            )
            syncTrigger.poke()
        }

    override suspend fun recallPreferences(limit: Int): List<MemoryFact> = withContext(dispatchers.io) {
        memoryDao.preferences(limit).map {
            MemoryFact(it.id, null, categoryOf(it.category), it.fact, it.createdAt)
        }
    }

    override fun observeAll(): Flow<List<MemoryFact>> = memoryDao.observeAll().map { rows ->
        rows.map { MemoryFact(it.id, it.personName, categoryOf(it.category), it.fact, it.createdAt) }
    }

    override suspend fun forget(id: Long) = withContext(dispatchers.io) {
        memoryDao.deleteFact(id)
        syncTrigger.poke()
    }

    override suspend fun forgetMatching(topic: String): Int = withContext(dispatchers.io) {
        val trimmed = topic.trim()
        if (trimmed.length < 2) 0 else memoryDao.deleteFactsMatching(trimmed).also { if (it > 0) syncTrigger.poke() }
    }

    override suspend fun forgetEverything() = withContext(dispatchers.io) {
        memoryDao.deleteAllFacts()
        memoryDao.deleteAllPeople()
        syncTrigger.poke()
    }

    private fun categoryOf(name: String): MemoryCategory =
        MemoryCategory.entries.firstOrNull { it.name == name } ?: MemoryCategory.GENERAL
}
