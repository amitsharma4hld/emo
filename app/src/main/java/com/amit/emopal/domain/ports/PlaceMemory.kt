package com.amit.emopal.domain.ports

import com.amit.emopal.domain.model.Place
import kotlinx.coroutines.flow.Flow

/**
 * Named places, opt-in and self-declared like everything else EMO remembers: a place exists
 * only because someone told EMO "home is …". Nothing is inferred from where the phone sleeps at
 * night, which would be both easy and creepy.
 */
interface PlaceMemory {
    suspend fun find(name: String): Place?
    suspend fun all(): List<Place>
    fun observeAll(): Flow<List<Place>>
    suspend fun save(name: String, address: String): Place
    suspend fun forget(name: String)
    suspend fun forgetAll()
}
