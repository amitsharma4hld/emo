package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {

    @Query("SELECT * FROM person WHERE name = :name COLLATE NOCASE")
    suspend fun findPerson(name: String): PersonEntity?

    @Insert
    suspend fun insertPerson(person: PersonEntity): Long

    @Insert
    suspend fun insertFact(fact: MemoryFactEntity): Long

    @Query("SELECT fact FROM memory_fact WHERE personId = :personId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun factsFor(personId: Long, limit: Int = 10): List<String>

    @Query("SELECT * FROM memory_fact WHERE personId IS NULL ORDER BY createdAt DESC LIMIT :limit")
    suspend fun preferences(limit: Int): List<MemoryFactEntity>

    @Query(
        "SELECT f.id, f.personId, p.name AS personName, f.category, f.fact, f.createdAt " +
            "FROM memory_fact f LEFT JOIN person p ON p.id = f.personId ORDER BY f.createdAt DESC"
    )
    fun observeAll(): Flow<List<MemoryFactWithPerson>>

    @Query("DELETE FROM memory_fact WHERE id = :id")
    suspend fun deleteFact(id: Long)

    /** SQLite LIKE is case-insensitive for ASCII, which is what a spoken "forget about X" needs. */
    @Query("DELETE FROM memory_fact WHERE fact LIKE '%' || :topic || '%'")
    suspend fun deleteFactsMatching(topic: String): Int

    @Query("DELETE FROM memory_fact")
    suspend fun deleteAllFacts()

    @Query("DELETE FROM person")
    suspend fun deleteAllPeople()

    // Sync (data/sync/SyncSources.kt).
    @Query("SELECT * FROM person")
    suspend fun allPeople(): List<PersonEntity>

    @Query(
        "SELECT f.id, f.personId, p.name AS personName, f.category, f.fact, f.createdAt " +
            "FROM memory_fact f LEFT JOIN person p ON p.id = f.personId"
    )
    suspend fun allFacts(): List<MemoryFactWithPerson>

    @Query(
        "SELECT * FROM memory_fact WHERE personId IS :personId AND category = :category " +
            "AND fact = :fact AND createdAt = :createdAt LIMIT 1"
    )
    suspend fun findFact(personId: Long?, category: String, fact: String, createdAt: Long): MemoryFactEntity?

    /** Facts attached to the person go too (ON DELETE CASCADE). */
    @Query("DELETE FROM person WHERE id = :id")
    suspend fun deletePerson(id: Long)
}
