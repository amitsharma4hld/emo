package com.amit.emopal.domain.ports

import com.amit.emopal.domain.model.Achievement
import com.amit.emopal.domain.model.CompanionStats
import kotlinx.coroutines.flow.Flow

/**
 * The shared-history ledger behind [com.amit.emopal.domain.model.RelationshipLevel] and
 * [com.amit.emopal.domain.model.Achievement]. Deliberately dumb storage: counters in, counters
 * out, plus the first-seen time of each achievement. Every rule about what a counter *means*
 * lives in [com.amit.emopal.domain.service.RelationshipTracker], so this can be swapped for
 * DataStore or a cloud sync without touching a rule.
 */
interface CompanionJournal {
    fun observeStats(): Flow<CompanionStats>
    suspend fun stats(): CompanionStats
    /** Read-modify-write in one call so two events landing together can't clobber each other. */
    suspend fun update(mutate: (CompanionStats) -> CompanionStats): CompanionStats

    fun observeUnlocked(): Flow<List<UnlockedAchievement>>
    suspend fun unlocked(): Set<Achievement>
    /** Records the unlock; returns false if it was already there. */
    suspend fun unlock(achievement: Achievement, at: Long): Boolean
}

data class UnlockedAchievement(val achievement: Achievement, val unlockedAt: Long)
