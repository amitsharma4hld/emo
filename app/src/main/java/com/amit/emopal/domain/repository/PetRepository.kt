package com.amit.emopal.domain.repository

import com.amit.emopal.domain.model.Pet
import kotlinx.coroutines.flow.Flow

/**
 * Declared in the domain, implemented in data. This is the dependency-inversion seam: the domain
 * says what it needs, the data layer decides whether that is Room, DataStore, or a fake in tests.
 */
interface PetRepository {
    fun observePet(): Flow<Pet>
    suspend fun getPet(): Pet
    suspend fun rename(name: String)
}
