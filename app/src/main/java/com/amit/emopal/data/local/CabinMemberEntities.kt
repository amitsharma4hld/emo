package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * One enrolled cabin member. `id` is a UUID string, not an autoincrement row id — nothing syncs
 * this anywhere today, but a future cross-device sync layer should never have to renumber a member
 * a user already has on one phone. `syncState` is the same kind of forward-looking field: nothing
 * reads or writes anything but [SYNC_STATE_LOCAL_ONLY] into it yet.
 */
@Entity(tableName = "cabin_member")
data class CabinMemberEntity(
    @PrimaryKey val id: String,
    val name: String,
    val relationship: String?,
    val thumbnailPath: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val syncState: String = SYNC_STATE_LOCAL_ONLY
) {
    companion object { const val SYNC_STATE_LOCAL_ONLY = "LOCAL_ONLY" }
}

/** One accepted enrollment sample's embedding. Multiple rows per member on purpose — matching
 *  against several angles/lighting conditions is far more robust than a single sample. */
@Entity(
    tableName = "cabin_member_embedding",
    indices = [Index(value = ["memberId"])]
)
data class CabinMemberEmbeddingEntity(
    @PrimaryKey val id: String,
    val memberId: String,
    val vector: ByteArray,
    val createdAt: Long,
    val syncState: String = CabinMemberEntity.SYNC_STATE_LOCAL_ONLY
) {
    // Room needs this entity to be a data class (equals/hashCode for diffing), but the default
    // generated ones would compare `vector` by reference like any ByteArray — override properly.
    override fun equals(other: Any?): Boolean =
        this === other || (other is CabinMemberEmbeddingEntity &&
            id == other.id && memberId == other.memberId && vector.contentEquals(other.vector) &&
            createdAt == other.createdAt && syncState == other.syncState)

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + memberId.hashCode()
        result = 31 * result + vector.contentHashCode()
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + syncState.hashCode()
        return result
    }
}

data class CabinMemberWithSampleCount(
    val id: String,
    val name: String,
    val relationship: String?,
    val thumbnailPath: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val sampleCount: Int
)

@Dao
interface CabinMemberDao {

    @Query(
        "SELECT m.id, m.name, m.relationship, m.thumbnailPath, m.createdAt, m.updatedAt, " +
            "COUNT(e.id) AS sampleCount FROM cabin_member m " +
            "LEFT JOIN cabin_member_embedding e ON e.memberId = m.id " +
            "GROUP BY m.id ORDER BY m.createdAt ASC"
    )
    fun observeAll(): Flow<List<CabinMemberWithSampleCount>>

    @Insert
    suspend fun insertMember(member: CabinMemberEntity)

    @Query(
        "UPDATE cabin_member SET name = :name, relationship = :relationship, updatedAt = :updatedAt " +
            "WHERE id = :id"
    )
    suspend fun renameMember(id: String, name: String, relationship: String?, updatedAt: Long)

    @Query("UPDATE cabin_member SET thumbnailPath = :thumbnailPath, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setThumbnail(id: String, thumbnailPath: String, updatedAt: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbedding(embedding: CabinMemberEmbeddingEntity)

    @Query("SELECT COUNT(*) FROM cabin_member_embedding WHERE memberId = :memberId")
    suspend fun embeddingCount(memberId: String): Int

    @Query("SELECT * FROM cabin_member_embedding")
    suspend fun allEmbeddings(): List<CabinMemberEmbeddingEntity>

    @Query("SELECT id FROM cabin_member_embedding WHERE memberId = :memberId ORDER BY createdAt ASC, id ASC")
    suspend fun embeddingIds(memberId: String): List<String>

    @Query("UPDATE cabin_member_embedding SET vector = :vector WHERE id = :id AND memberId = :memberId")
    suspend fun updateEmbeddingVector(memberId: String, id: String, vector: ByteArray): Int

    @Query("DELETE FROM cabin_member_embedding WHERE id = :id AND memberId = :memberId")
    suspend fun deleteEmbedding(memberId: String, id: String)

    @Query("UPDATE cabin_member SET thumbnailPath = NULL, updatedAt = :updatedAt WHERE id = :id")
    suspend fun clearThumbnail(id: String, updatedAt: Long)

    @Query("SELECT thumbnailPath FROM cabin_member WHERE id = :id")
    suspend fun thumbnailPath(id: String): String?

    @Transaction
    suspend fun deleteMemberCascading(id: String) {
        deleteEmbeddingsFor(id)
        deleteMember(id)
    }

    @Query("DELETE FROM cabin_member_embedding WHERE memberId = :memberId")
    suspend fun deleteEmbeddingsFor(memberId: String)

    @Query("DELETE FROM cabin_member WHERE id = :id")
    suspend fun deleteMember(id: String)

    // Sync (data/sync/SyncSources.kt).
    @Query("SELECT * FROM cabin_member")
    suspend fun allMembers(): List<CabinMemberEntity>
}
