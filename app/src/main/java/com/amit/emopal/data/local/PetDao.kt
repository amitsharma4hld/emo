package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PetDao {

    @Query("SELECT * FROM pet WHERE id = :id")
    fun observe(id: Long): Flow<PetEntity?>

    @Query("SELECT * FROM pet WHERE id = :id")
    suspend fun get(id: Long): PetEntity?

    @Query("UPDATE pet SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(pet: PetEntity)

    /** Sync: a pulled pet name. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pet: PetEntity)
}
