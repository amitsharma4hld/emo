package com.amit.emopal.data.repository

import com.amit.emopal.core.Clock
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.TrackHistoryDao
import com.amit.emopal.data.local.TrackHistoryEntity
import com.amit.emopal.domain.model.NowPlayingTrack
import com.amit.emopal.domain.ports.TrackPreference
import com.amit.emopal.domain.ports.TrackPreferences
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrackPreferencesImpl @Inject constructor(
    private val dao: TrackHistoryDao,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock
) : TrackPreferences {

    override suspend fun recordPlayed(track: NowPlayingTrack, query: String) = withContext(dispatchers.io) {
        val title = track.title ?: return@withContext
        val existing = dao.find(title, track.artist)
        dao.upsert(
            TrackHistoryEntity(
                id = existing?.id ?: 0,
                title = title,
                artist = track.artist,
                query = query,
                liked = existing?.liked,
                playCount = (existing?.playCount ?: 0) + 1,
                lastPlayedAt = clock.now()
            )
        )
        Unit
    }

    /** Persists the dislike even for a track EMO was never asked to play — the dislike itself is
     *  the explicit signal here, not the play. */
    override suspend fun markDisliked(title: String, artist: String?) = withContext(dispatchers.io) {
        val existing = dao.find(title, artist)
        dao.upsert(
            existing?.copy(liked = false) ?: TrackHistoryEntity(
                title = title,
                artist = artist,
                query = title,
                liked = false,
                playCount = 0,
                lastPlayedAt = clock.now()
            )
        )
        Unit
    }

    override suspend fun usual(): TrackPreference? = withContext(dispatchers.io) {
        dao.usual()?.let { TrackPreference(it.title, it.artist, it.query) }
    }
}
