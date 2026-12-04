package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Keyed by the lower-cased name so "Home" and "home" are the same place. */
@Entity(tableName = "place")
data class PlaceEntity(
    @PrimaryKey val key: String,
    val name: String,
    val address: String,
    val savedAt: Long
)

@Dao
interface PlaceDao {

    @Query("SELECT * FROM place WHERE `key` = :key")
    suspend fun find(key: String): PlaceEntity?

    @Query("SELECT * FROM place ORDER BY savedAt ASC")
    suspend fun all(): List<PlaceEntity>

    @Query("SELECT * FROM place ORDER BY savedAt ASC")
    fun observeAll(): Flow<List<PlaceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(place: PlaceEntity)

    @Query("DELETE FROM place WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM place")
    suspend fun deleteAll()
}
