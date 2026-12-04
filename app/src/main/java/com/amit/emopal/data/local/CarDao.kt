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
}
