package com.amit.emopal.di

import android.content.Context
import androidx.room.Room
import com.amit.emopal.data.local.CabinMemberDao
import com.amit.emopal.data.local.CarDao
import com.amit.emopal.data.local.EmoDatabase
import com.amit.emopal.data.local.JournalDao
import com.amit.emopal.data.local.Migrations
import com.amit.emopal.data.local.PlaceDao
import com.amit.emopal.data.local.SyncStateDao
import com.amit.emopal.data.local.MemoryDao
import com.amit.emopal.data.local.PetDao
import com.amit.emopal.data.local.TrackHistoryDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): EmoDatabase =
        Room.databaseBuilder(context, EmoDatabase::class.java, EmoDatabase.NAME)
            // Real migrations only: a schema bump must never wipe a driver's memory. Every new
            // version needs a Migration here plus a MigrationTestHelper test.
            .addMigrations(Migrations.MIGRATION_8_9)
            .build()

    @Provides
    fun providePetDao(db: EmoDatabase): PetDao = db.petDao()

    @Provides
    fun provideMemoryDao(db: EmoDatabase): MemoryDao = db.memoryDao()

    @Provides
    fun provideTrackHistoryDao(db: EmoDatabase): TrackHistoryDao = db.trackHistoryDao()

    @Provides
    fun provideJournalDao(db: EmoDatabase): JournalDao = db.journalDao()

    @Provides
    fun providePlaceDao(db: EmoDatabase): PlaceDao = db.placeDao()

    @Provides
    fun provideCarDao(db: EmoDatabase): CarDao = db.carDao()

    @Provides
    fun provideCabinMemberDao(db: EmoDatabase): CabinMemberDao = db.cabinMemberDao()

    @Provides
    fun provideSyncStateDao(db: EmoDatabase): SyncStateDao = db.syncStateDao()
}
