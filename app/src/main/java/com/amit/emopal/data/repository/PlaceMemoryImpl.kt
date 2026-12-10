package com.amit.emopal.data.repository

import com.amit.emopal.core.Clock
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.PlaceDao
import com.amit.emopal.data.local.PlaceEntity
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.model.Place
import com.amit.emopal.domain.ports.PlaceMemory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PlaceMemoryImpl @Inject constructor(
    private val dao: PlaceDao,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    private val syncTrigger: SyncTrigger
) : PlaceMemory {

    override suspend fun find(name: String): Place? = withContext(dispatchers.io) {
        dao.find(keyOf(name))?.toDomain()
    }

    override suspend fun all(): List<Place> = withContext(dispatchers.io) { dao.all().map { it.toDomain() } }

    override fun observeAll(): Flow<List<Place>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun save(name: String, address: String): Place = withContext(dispatchers.io) {
        val trimmed = name.trim()
        dao.upsert(PlaceEntity(keyOf(trimmed), trimmed, address.trim(), clock.now()))
        syncTrigger.poke()
        Place(trimmed, address.trim())
    }

    override suspend fun forget(name: String) = withContext(dispatchers.io) {
        dao.delete(keyOf(name))
        syncTrigger.poke()
    }

    override suspend fun forgetAll() = withContext(dispatchers.io) {
        dao.deleteAll()
        syncTrigger.poke()
    }

    private fun keyOf(name: String) = name.trim().lowercase()

    private fun PlaceEntity.toDomain() = Place(name, address)
}
