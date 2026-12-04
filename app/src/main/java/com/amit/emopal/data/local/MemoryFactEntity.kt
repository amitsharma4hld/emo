package com.amit.emopal.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * [personId] is nullable since memory v2: a null means a general preference of whoever drives
 * this phone, not tied to any self-identified person — see
 * [com.amit.emopal.domain.ports.MemoryStore]. [category] is the
 * [com.amit.emopal.domain.model.MemoryCategory] name; person facts default to PEOPLE.
 */
@Entity(
    tableName = "memory_fact",
    foreignKeys = [
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["personId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("personId")]
)
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val personId: Long?,
    val category: String,
    val fact: String,
    val createdAt: Long
)

/** Join row for the memory screen — a fact plus the name it's attached to, if any. */
data class MemoryFactWithPerson(
    val id: Long,
    val personId: Long?,
    val personName: String?,
    val category: String,
    val fact: String,
    val createdAt: Long
)
