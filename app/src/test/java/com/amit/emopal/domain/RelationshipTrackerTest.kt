package com.amit.emopal.domain

import app.cash.turbine.test
import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.Achievement
import com.amit.emopal.domain.model.CompanionStats
import com.amit.emopal.domain.model.GameKind
import com.amit.emopal.domain.model.RelationshipLevel
import com.amit.emopal.domain.ports.CompanionJournal
import com.amit.emopal.domain.ports.UnlockedAchievement
import com.amit.emopal.domain.service.RelationshipTracker
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelationshipTrackerTest {

    private val zone = TimeZone.getTimeZone("Asia/Kolkata")
    private val clock = MutableClock(at(2026, Calendar.SEPTEMBER, 7, hour = 9))
    private val journal = InMemoryJournal()
    private val tracker = RelationshipTracker(journal, clock, zone)

    @Test
    fun `the first conversation unlocks First hello exactly once`() = runBlocking {
        tracker.unlocks.test {
            tracker.record(RelationshipTracker.Milestone.Conversation)
            assertEquals(Achievement.FIRST_HELLO, awaitItem())
            tracker.record(RelationshipTracker.Milestone.Conversation)
            expectNoEvents()
        }
        assertEquals(2, journal.stats().conversations)
    }

    @Test
    fun `a drive starting after ten at night is a night drive`() = runBlocking {
        clock.now = at(2026, Calendar.SEPTEMBER, 7, hour = 23)
        tracker.record(RelationshipTracker.Milestone.DriveStarted)
        assertEquals(1, journal.stats().nightDrives)
        assertTrue(Achievement.NIGHT_DRIVE in journal.unlocked())
    }

    @Test
    fun `a morning drive is not a night drive`() = runBlocking {
        tracker.record(RelationshipTracker.Milestone.DriveStarted)
        assertEquals(0, journal.stats().nightDrives)
    }

    @Test
    fun `a day is counted once however busy it is`() = runBlocking {
        repeat(5) { tracker.record(RelationshipTracker.Milestone.Pet) }
        assertEquals(1, journal.stats().daysTogether)
        clock.now = at(2026, Calendar.SEPTEMBER, 8, hour = 9)
        tracker.record(RelationshipTracker.Milestone.Pet)
        assertEquals(2, journal.stats().daysTogether)
    }

    @Test
    fun `only trivia rounds count toward the quiz-night badge`() = runBlocking {
        repeat(10) { tracker.record(RelationshipTracker.Milestone.RoundPlayed(GameKind.STORY)) }
        assertTrue(Achievement.TRIVIA_TEN !in journal.unlocked())
        repeat(10) { tracker.record(RelationshipTracker.Milestone.RoundPlayed(GameKind.TRIVIA)) }
        assertTrue(Achievement.TRIVIA_TEN in journal.unlocked())
    }

    @Test
    fun `the longest drive only ever grows`() = runBlocking {
        tracker.record(RelationshipTracker.Milestone.DriveEnded(130))
        tracker.record(RelationshipTracker.Milestone.DriveEnded(20))
        assertEquals(130, journal.stats().longestDriveMinutes)
        assertTrue(Achievement.LONG_HAUL in journal.unlocked())
    }

    @Test
    fun `relationship level climbs with shared history`() = runBlocking {
        assertEquals(RelationshipLevel.NEW_COMPANION, tracker.level())
        repeat(8) { tracker.record(RelationshipTracker.Milestone.DriveStarted) }
        assertEquals(RelationshipLevel.GETTING_TO_KNOW_YOU, tracker.level())
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(year, month, day, hour, 0, 0)
        }.timeInMillis
}

private class MutableClock(var now: Long) : Clock {
    override fun now(): Long = now
}

private class InMemoryJournal : CompanionJournal {
    private var stats = CompanionStats()
    private val unlocked = linkedMapOf<Achievement, Long>()
    override fun observeStats(): Flow<CompanionStats> = flowOf(stats)
    override suspend fun stats(): CompanionStats = stats
    override suspend fun update(mutate: (CompanionStats) -> CompanionStats): CompanionStats {
        stats = mutate(stats)
        return stats
    }
    override fun observeUnlocked(): Flow<List<UnlockedAchievement>> =
        flowOf(unlocked.map { (a, at) -> UnlockedAchievement(a, at) })
    override suspend fun unlocked(): Set<Achievement> = unlocked.keys.toSet()
    override suspend fun unlock(achievement: Achievement, at: Long): Boolean =
        if (achievement in unlocked) false else { unlocked[achievement] = at; true }
}
