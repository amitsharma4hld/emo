package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface TrackHistoryDao {

    @Query("SELECT * FROM track_history WHERE title = :title AND (artist = :artist OR (:artist IS NULL AND artist IS NULL))")
    suspend fun find(title: String, artist: String?): TrackHistoryEntity?

    /** Pass the existing row's `id` to update it in place, or `0` for a new row — see
     *  [com.amit.emopal.data.repository.TrackPreferencesImpl.recordPlayed]'s find-then-decide-id
     *  pattern, same shape as [MemoryDao.findPerson]/[MemoryDao.insertPerson]. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackHistoryEntity): Long

    /** Excludes explicitly-disliked tracks; ranks by how often EMO's been asked to play it. No
     *  `liked = 1` tie-break — nothing sets that flag yet, so the simplest honest query is play
     *  frequency alone. */
    @Query("SELECT * FROM track_history WHERE liked IS NOT 0 ORDER BY playCount DESC, lastPlayedAt DESC LIMIT 1")
    suspend fun usual(): TrackHistoryEntity?
}
