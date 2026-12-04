package com.amit.emopal.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Car-scoped, not person-scoped — this is about what plays in the car, not who's in it. Every
 *  row originates from a track EMO was explicitly asked to play; see [TrackHistoryDao]. */
@Entity(tableName = "track_history")
data class TrackHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val artist: String?,
    /** What EMO was asked to play — replayed verbatim for "play my usual". */
    val query: String,
    /** Null = no opinion. False = "I don't like this song". True is reserved for a future
     *  explicit "remember I like this" tool — nothing sets it yet. */
    val liked: Boolean? = null,
    val playCount: Int = 1,
    val lastPlayedAt: Long
)
