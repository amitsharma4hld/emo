package com.amit.emopal.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        PetEntity::class, PersonEntity::class, MemoryFactEntity::class, TrackHistoryEntity::class,
        CarEntity::class, CompanionStatsEntity::class, AchievementEntity::class, PlaceEntity::class,
        CabinMemberEntity::class, CabinMemberEmbeddingEntity::class, SyncStateEntity::class
    ],
    // v8: cabin_member + cabin_member_embedding, for opt-in face recognition — see
    // CabinMemberRepository. v9: sync_state (MIGRATION_8_9). No destructive fallback any more.
    version = 9,
    exportSchema = true
)
abstract class EmoDatabase : RoomDatabase() {
    abstract fun petDao(): PetDao
    abstract fun memoryDao(): MemoryDao
    abstract fun trackHistoryDao(): TrackHistoryDao
    abstract fun carDao(): CarDao
    abstract fun journalDao(): JournalDao
    abstract fun placeDao(): PlaceDao
    abstract fun cabinMemberDao(): CabinMemberDao
    abstract fun syncStateDao(): SyncStateDao

    companion object { const val NAME = "emopal.db" }
}
