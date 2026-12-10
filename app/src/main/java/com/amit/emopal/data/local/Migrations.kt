package com.amit.emopal.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object Migrations {
    /** Adds sync_state only; every existing table is left untouched. */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `sync_state` (`kind` TEXT NOT NULL, `uuid` TEXT NOT NULL, " +
                    "`localKey` TEXT NOT NULL, `hash` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                    "`deleted` INTEGER NOT NULL, `pushed` INTEGER NOT NULL, PRIMARY KEY(`kind`, `uuid`))"
            )
        }
    }
}
