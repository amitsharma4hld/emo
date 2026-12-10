package com.amit.emopal.data.repository

import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.AchievementEntity
import com.amit.emopal.data.local.CompanionStatsEntity
import com.amit.emopal.data.local.JournalDao
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.model.Achievement
import com.amit.emopal.domain.model.CompanionStats
import com.amit.emopal.domain.ports.CompanionJournal
import com.amit.emopal.domain.ports.UnlockedAchievement
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CompanionJournalImpl @Inject constructor(
    private val dao: JournalDao,
    private val dispatchers: DispatcherProvider,
    private val syncTrigger: SyncTrigger
) : CompanionJournal {

    override fun observeStats(): Flow<CompanionStats> =
        dao.observeStats().map { (it ?: CompanionStatsEntity()).toDomain() }

    override suspend fun stats(): CompanionStats = withContext(dispatchers.io) {
        (dao.stats() ?: CompanionStatsEntity()).toDomain()
    }

    override suspend fun update(mutate: (CompanionStats) -> CompanionStats): CompanionStats =
        withContext(dispatchers.io) {
            dao.updateStats { entity -> mutate(entity.toDomain()).toEntity() }.toDomain().also { syncTrigger.poke() }
        }

    override fun observeUnlocked(): Flow<List<UnlockedAchievement>> =
        dao.observeAchievements().map { rows ->
            rows.mapNotNull { row ->
                // An enum value renamed or removed in a later build shouldn't crash the screen —
                // an unknown name just drops out of the list.
                Achievement.entries.firstOrNull { it.name == row.name }
                    ?.let { UnlockedAchievement(it, row.unlockedAt) }
            }
        }

    override suspend fun unlocked(): Set<Achievement> = withContext(dispatchers.io) {
        dao.achievements().mapNotNull { row -> Achievement.entries.firstOrNull { it.name == row.name } }.toSet()
    }

    override suspend fun unlock(achievement: Achievement, at: Long): Boolean = withContext(dispatchers.io) {
        (dao.insertAchievement(AchievementEntity(achievement.name, at)) != -1L).also { if (it) syncTrigger.poke() }
    }

    private fun CompanionStatsEntity.toDomain() = CompanionStats(
        conversations = conversations,
        pets = pets,
        songsTogether = songsTogether,
        games = games,
        triviaRounds = triviaRounds,
        drives = drives,
        nightDrives = nightDrives,
        longestDriveMinutes = longestDriveMinutes,
        factsRemembered = factsRemembered,
        roadTrips = roadTrips,
        daysTogether = daysTogether,
        lastDayCounted = lastDayCounted,
        firstMetAt = firstMetAt
    )

    private fun CompanionStats.toEntity() = CompanionStatsEntity(
        conversations = conversations,
        pets = pets,
        songsTogether = songsTogether,
        games = games,
        triviaRounds = triviaRounds,
        drives = drives,
        nightDrives = nightDrives,
        longestDriveMinutes = longestDriveMinutes,
        factsRemembered = factsRemembered,
        roadTrips = roadTrips,
        daysTogether = daysTogether,
        lastDayCounted = lastDayCounted,
        firstMetAt = firstMetAt
    )
}
