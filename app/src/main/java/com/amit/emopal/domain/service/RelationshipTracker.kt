package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.Achievement
import com.amit.emopal.domain.model.CompanionStats
import com.amit.emopal.domain.model.GameKind
import com.amit.emopal.domain.model.RelationshipLevel
import com.amit.emopal.domain.ports.CompanionJournal
import java.util.Calendar
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Turns things that happened into shared history. One entry point, [record], so "what counts as
 * a drive" or "when is a drive a night drive" is decided in exactly one place — the ViewModel
 * and the use cases just report what they saw.
 *
 * Achievements are checked after every update as a pure function of the new stats
 * ([Achievement.check]) and diffed against the journal, so an event can never double-unlock
 * and a missed event is caught by the next one. New unlocks go out on [unlocks] for the app to
 * turn into a line in EMO's voice — it's the *only* place they're announced.
 */
@Singleton
class RelationshipTracker(
    private val journal: CompanionJournal,
    private val clock: Clock,
    private val timeZone: TimeZone
) {
    /** Dagger can't see Kotlin default arguments, hence the explicit two-arg constructor; tests
     *  use the primary one to pin a time zone for the night-drive rule. */
    @Inject
    constructor(journal: CompanionJournal, clock: Clock) : this(journal, clock, TimeZone.getDefault())

    private val _unlocks = MutableSharedFlow<Achievement>(extraBufferCapacity = 8)
    val unlocks: Flow<Achievement> = _unlocks.asSharedFlow()

    sealed interface Milestone {
        data object Conversation : Milestone
        data object Pet : Milestone
        data object SongTogether : Milestone
        data class GameStarted(val kind: GameKind) : Milestone
        data class RoundPlayed(val kind: GameKind) : Milestone
        data object DriveStarted : Milestone
        data class DriveEnded(val minutes: Int) : Milestone
        data object FactRemembered : Milestone
        data object RoadTripMode : Milestone
    }

    suspend fun level(): RelationshipLevel = RelationshipLevel.from(journal.stats())

    suspend fun record(milestone: Milestone) {
        val now = clock.now()
        val stats = journal.update { s ->
            val touched = s.touchToday(now)
            when (milestone) {
                Milestone.Conversation -> touched.copy(conversations = touched.conversations + 1)
                Milestone.Pet -> touched.copy(pets = touched.pets + 1)
                Milestone.SongTogether -> touched.copy(songsTogether = touched.songsTogether + 1)
                is Milestone.GameStarted -> touched.copy(games = touched.games + 1)
                is Milestone.RoundPlayed ->
                    if (milestone.kind == GameKind.TRIVIA) touched.copy(triviaRounds = touched.triviaRounds + 1)
                    else touched
                Milestone.DriveStarted -> touched.copy(
                    drives = touched.drives + 1,
                    nightDrives = touched.nightDrives + if (isNight(now)) 1 else 0
                )
                is Milestone.DriveEnded ->
                    touched.copy(longestDriveMinutes = maxOf(touched.longestDriveMinutes, milestone.minutes))
                Milestone.FactRemembered -> touched.copy(factsRemembered = touched.factsRemembered + 1)
                Milestone.RoadTripMode -> touched.copy(roadTrips = touched.roadTrips + 1)
            }
        }
        val fresh = Achievement.check(stats) - journal.unlocked()
        for (achievement in fresh) {
            if (journal.unlock(achievement, now)) _unlocks.tryEmit(achievement)
        }
    }

    /** Counts a calendar day once, however many things happen in it. */
    private fun CompanionStats.touchToday(now: Long): CompanionStats {
        val today = dayIndex(now)
        return if (today == lastDayCounted) this
        else copy(
            daysTogether = daysTogether + 1,
            lastDayCounted = today,
            firstMetAt = if (firstMetAt == 0L) now else firstMetAt
        )
    }

    private fun dayIndex(at: Long): Long = (at + timeZone.getOffset(at)) / DAY_MS

    private fun isNight(at: Long): Boolean {
        val hour = Calendar.getInstance(timeZone).apply { timeInMillis = at }.get(Calendar.HOUR_OF_DAY)
        return hour >= 22 || hour < 5
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
