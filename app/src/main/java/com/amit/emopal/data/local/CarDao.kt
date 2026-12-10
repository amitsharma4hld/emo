package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface CarDao {

    @Query("SELECT * FROM car WHERE address = :address")
    suspend fun findByAddress(address: String): CarEntity?

    @Insert
    suspend fun insert(car: CarEntity): Long

    // Sync (data/sync/SyncSources.kt).
    @Query("SELECT * FROM car")
    suspend fun all(): List<CarEntity>

    @Query("UPDATE car SET name = :name WHERE address = :address")
    suspend fun rename(address: String, name: String)

    @Query("DELETE FROM car WHERE address = :address")
    suspend fun deleteByAddress(address: String)

    @Query("DELETE FROM car")
    suspend fun deleteAll()
}
