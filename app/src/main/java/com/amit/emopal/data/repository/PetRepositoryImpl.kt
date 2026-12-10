package com.amit.emopal.data.repository

import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.PetDao
import com.amit.emopal.data.mapper.toDomain
import com.amit.emopal.data.mapper.toEntity
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.model.Pet
import com.amit.emopal.domain.repository.PetRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Room is the single source of truth. Writes go to the database and the UI updates because it
 * observes the same table — no manual cache invalidation, no "update the screen and also save".
 */
@Singleton
class PetRepositoryImpl @Inject constructor(
    private val petDao: PetDao,
    private val dispatchers: DispatcherProvider,
    private val syncTrigger: SyncTrigger
) : PetRepository {

    override fun observePet(): Flow<Pet> =
        petDao.observe(Pet.SINGLETON_ID)
            .onStart { ensureSeeded() }
            .filterNotNull()
            .map { it.toDomain() }
            .flowOn(dispatchers.io)

    override suspend fun getPet(): Pet = withContext(dispatchers.io) {
        ensureSeeded()
        checkNotNull(petDao.get(Pet.SINGLETON_ID)).toDomain()
    }

    override suspend fun rename(name: String) = withContext(dispatchers.io) {
        petDao.rename(Pet.SINGLETON_ID, name)
        syncTrigger.poke()
    }

    /** IGNORE-on-conflict means a race between two callers can't clone the pet. */
    private suspend fun ensureSeeded() {
        petDao.insertIfAbsent(Pet.newborn(DEFAULT_NAME).toEntity())
    }

    private companion object {
        const val DEFAULT_NAME = "Emo"
    }
}
