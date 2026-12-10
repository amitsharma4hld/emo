package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** A single row (id = 1) of counters — see [com.amit.emopal.domain.model.CompanionStats]. */
@Entity(tableName = "companion_stats")
data class CompanionStatsEntity(
    @PrimaryKey val id: Long = SINGLETON_ID,
    val conversations: Int = 0,
    val pets: Int = 0,
    val songsTogether: Int = 0,
    val games: Int = 0,
    val triviaRounds: Int = 0,
    val drives: Int = 0,
    val nightDrives: Int = 0,
    val longestDriveMinutes: Int = 0,
    val factsRemembered: Int = 0,
    val roadTrips: Int = 0,
    val daysTogether: Int = 0,
    val lastDayCounted: Long = -1L,
    val firstMetAt: Long = 0L
) {
    companion object { const val SINGLETON_ID = 1L }
}

/** Keyed by the enum's name so an achievement can only ever be unlocked once. */
@Entity(tableName = "achievement")
data class AchievementEntity(
    @PrimaryKey val name: String,
    val unlockedAt: Long
)

@Dao
interface JournalDao {

    @Query("SELECT * FROM companion_stats WHERE id = ${CompanionStatsEntity.SINGLETON_ID}")
    fun observeStats(): Flow<CompanionStatsEntity?>

    @Query("SELECT * FROM companion_stats WHERE id = ${CompanionStatsEntity.SINGLETON_ID}")
    suspend fun stats(): CompanionStatsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStats(stats: CompanionStatsEntity)

    /** Read-modify-write inside one transaction — see [com.amit.emopal.domain.ports.CompanionJournal.update]. */
    @Transaction
    suspend fun updateStats(mutate: (CompanionStatsEntity) -> CompanionStatsEntity): CompanionStatsEntity {
        val next = mutate(stats() ?: CompanionStatsEntity())
        upsertStats(next)
        return next
    }

    @Query("SELECT * FROM achievement ORDER BY unlockedAt ASC")
    fun observeAchievements(): Flow<List<AchievementEntity>>

    @Query("SELECT * FROM achievement")
    suspend fun achievements(): List<AchievementEntity>

    /** IGNORE, not REPLACE: the first unlock time is the one worth keeping. Returns -1 on conflict. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAchievement(achievement: AchievementEntity): Long

    // Sync (data/sync/SyncSources.kt).
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAchievement(achievement: AchievementEntity)

    @Query("DELETE FROM companion_stats")
    suspend fun deleteStats()

    @Query("DELETE FROM achievement WHERE name = :name")
    suspend fun deleteAchievement(name: String)

    @Query("DELETE FROM achievement")
    suspend fun deleteAllAchievements()
}
