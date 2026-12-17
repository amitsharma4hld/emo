package com.amit.emopal.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.amit.emopal.domain.sync.SyncState

/** What the sync engine last saw per synced row; see domain/sync/SyncEngine. */
@Entity(tableName = "sync_state", primaryKeys = ["kind", "uuid"])
data class SyncStateEntity(
    val kind: String,
    val uuid: String,
    val localKey: String,
    val hash: String,
    val updatedAt: Long,
    val deleted: Boolean,
    val pushed: Boolean,
) {
    fun toDomain() = SyncState(kind, uuid, localKey, hash, updatedAt, deleted, pushed)

    companion object {
        fun from(s: SyncState) = SyncStateEntity(s.kind, s.uuid, s.localKey, s.hash, s.updatedAt, s.deleted, s.pushed)
    }
}

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM sync_state")
    suspend fun all(): List<SyncStateEntity>

    @Query("SELECT * FROM sync_state WHERE kind = :kind AND uuid = :uuid")
    suspend fun find(kind: String, uuid: String): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<SyncStateEntity>)

    @Query("DELETE FROM sync_state")
    suspend fun clear()

    /** Only if the row still holds the version that was pushed (a newer local edit stays unpushed). */
    @Query("UPDATE sync_state SET pushed = 1 WHERE kind = :kind AND uuid = :uuid AND updatedAt = :updatedAt AND deleted = :deleted")
    suspend fun markPushed(kind: String, uuid: String, updatedAt: Long, deleted: Boolean)

    /** The server no longer has this version (restored from a backup): the next sync sends it again. */
    @Query("UPDATE sync_state SET pushed = 0 WHERE kind = :kind AND uuid = :uuid")
    suspend fun markUnpushed(kind: String, uuid: String)
}
