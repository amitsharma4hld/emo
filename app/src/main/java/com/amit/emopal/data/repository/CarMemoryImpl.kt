package com.amit.emopal.data.repository

import com.amit.emopal.core.Clock
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.CarDao
import com.amit.emopal.data.local.CarEntity
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.model.Car
import com.amit.emopal.domain.ports.CarMemory
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CarMemoryImpl @Inject constructor(
    private val carDao: CarDao,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    private val syncTrigger: SyncTrigger
) : CarMemory {

    override suspend fun findByAddress(address: String): Car? = withContext(dispatchers.io) {
        carDao.findByAddress(address)?.let { Car(it.id, it.address, it.name) }
    }

    override suspend fun remember(address: String, name: String): Car = withContext(dispatchers.io) {
        val id = carDao.insert(CarEntity(address = address, name = name, createdAt = clock.now()))
        syncTrigger.poke()
        Car(id, address, name)
    }
}
