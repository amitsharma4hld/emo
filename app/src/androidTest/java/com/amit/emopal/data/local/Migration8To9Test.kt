package com.amit.emopal.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration8To9Test {
    private val dbName = "migration-test"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        EmoDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun migrate8To9_keepsEveryRowAndAddsSyncState() {
        helper.createDatabase(dbName, 8).apply {
            execSQL("INSERT INTO pet (id, name) VALUES (1, 'Bruno')")
            execSQL("INSERT INTO person (id, name) VALUES (1, 'Asha')")
            execSQL("INSERT INTO memory_fact (id, personId, category, fact, createdAt) VALUES (1, 1, 'family', 'likes tea', 123)")
            execSQL("INSERT INTO place (`key`, name, address, savedAt) VALUES ('home', 'Home', '12 MG Road', 456)")
            execSQL("INSERT INTO car (id, address, name, createdAt) VALUES (1, 'KA01AB1234', 'Swift', 789)")
            execSQL(
                "INSERT INTO cabin_member (id, name, relationship, thumbnailPath, createdAt, updatedAt, syncState) " +
                    "VALUES ('m1', 'Ravi', 'brother', NULL, 1, 2, 'LOCAL')"
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 9, true, Migrations.MIGRATION_8_9)

        fun single(sql: String): String = db.query(sql).use { assertTrue(it.moveToFirst()); it.getString(0) }
        assertEquals("Bruno", single("SELECT name FROM pet WHERE id = 1"))
        assertEquals("Asha", single("SELECT name FROM person WHERE id = 1"))
        assertEquals("likes tea", single("SELECT fact FROM memory_fact WHERE id = 1"))
        assertEquals("1", single("SELECT personId FROM memory_fact WHERE id = 1"))
        assertEquals("12 MG Road", single("SELECT address FROM place WHERE `key` = 'home'"))
        assertEquals("Swift", single("SELECT name FROM car WHERE address = 'KA01AB1234'"))
        assertEquals("Ravi", single("SELECT name FROM cabin_member WHERE id = 'm1'"))

        assertEquals("0", single("SELECT COUNT(*) FROM sync_state"))
        db.execSQL("INSERT INTO sync_state (kind, uuid, localKey, hash, updatedAt, deleted, pushed) VALUES ('pet','u','1','h',1,0,0)")
        assertEquals("1", single("SELECT COUNT(*) FROM sync_state"))
    }
}
