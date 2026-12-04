package com.amit.emopal.domain.model

/**
 * EMO's sense of shared history. Not an XP bar — nothing in the app is gated on it, and it's
 * never shown as a number. It exists so that EMO can be a little more familiar with someone it
 * has done fifty drives with than with someone it met this morning, and so the small milestones
 * ([Achievement]) have somewhere to live.
 *
 * Everything here is derived from [CompanionStats]; nothing is stored as a "level".
 */
enum class RelationshipLevel(val label: String, val toneHint: String) {
    NEW_COMPANION(
        "New companion",
        "you've only just met — friendly but not over-familiar, and curious about them"
    ),
    GETTING_TO_KNOW_YOU(
        "Getting to know you",
        "you've done a few drives together — comfortable, starting to have in-jokes"
    ),
    GOOD_FRIENDS(
        "Good friends",
        "you know each other well — relaxed, teasing is fine, you can reference shared history"
    ),
    CLOSE_COMPANION(
        "Close companion",
        "old friends by now — easy silences are fine, and you notice when something's off"
    );

    companion object {
        fun from(stats: CompanionStats): RelationshipLevel {
            val score = stats.conversations +
                stats.games * 2 +
                stats.drives * 2 +
                stats.factsRemembered * 2 +
                stats.pets / 5 +
                stats.daysTogether * 3
            return when {
                score >= 200 -> CLOSE_COMPANION
                score >= 60 -> GOOD_FRIENDS
                score >= 15 -> GETTING_TO_KNOW_YOU
                else -> NEW_COMPANION
            }
        }
    }
}

/** Plain counters. Everything the relationship and the achievements are computed from. */
data class CompanionStats(
    val conversations: Int = 0,
    val pets: Int = 0,
    val songsTogether: Int = 0,
    val games: Int = 0,
    val triviaRounds: Int = 0,
    val drives: Int = 0,
    val nightDrives: Int = 0,
    val longestDriveMinutes: Int = 0,
    val factsRemembered: Int = 0,
    val roadTrips: Int = 0,
    /** Distinct calendar days with at least one interaction. */
    val daysTogether: Int = 0,
    /** Day index (epoch days) of the last counted day — so a day is counted once. */
    val lastDayCounted: Long = -1L,
    val firstMetAt: Long = 0L
)

/**
 * Subtle, not gamified: no badges on the home screen, no confetti. EMO mentions one in passing
 * the moment it happens ("that's our first night drive, by the way"), and they're listed on the
 * memory screen as a small shared history. The [check] is a pure function of the stats after an
 * update, so unlocking is idempotent and the store just records first-seen times.
 */
enum class Achievement(val title: String, val blurb: String) {
    FIRST_HELLO("First hello", "The first time you two talked."),
    FIRST_PET("First pet", "You tapped the face and it liked it."),
    FIRST_SONG_TOGETHER("First song together", "The first song EMO put on for you."),
    FIRST_GAME("First game", "Your first voice game on a drive."),
    TRIVIA_TEN("Quiz night", "Ten trivia questions answered."),
    FIRST_ROAD_TRIP("First road trip", "Road-trip mode, engaged."),
    NIGHT_DRIVE("Night drive", "A drive that started after ten at night."),
    LONG_HAUL("Long haul", "A single drive of two hours or more."),
    TEN_DRIVES("Regulars", "Ten drives together."),
    FIRST_MEMORY("Remembered", "The first thing EMO decided to remember about you."),
    WEEK_TOGETHER("A week together", "Seven different days you've spent with EMO.");

    companion object {
        /** Every achievement the stats now satisfy — callers diff against what's already unlocked. */
        fun check(stats: CompanionStats): Set<Achievement> = buildSet {
            if (stats.conversations >= 1) add(FIRST_HELLO)
            if (stats.pets >= 1) add(FIRST_PET)
            if (stats.songsTogether >= 1) add(FIRST_SONG_TOGETHER)
            if (stats.games >= 1) add(FIRST_GAME)
            if (stats.triviaRounds >= 10) add(TRIVIA_TEN)
            if (stats.roadTrips >= 1) add(FIRST_ROAD_TRIP)
            if (stats.nightDrives >= 1) add(NIGHT_DRIVE)
            if (stats.longestDriveMinutes >= 120) add(LONG_HAUL)
            if (stats.drives >= 10) add(TEN_DRIVES)
            if (stats.factsRemembered >= 1) add(FIRST_MEMORY)
            if (stats.daysTogether >= 7) add(WEEK_TOGETHER)
        }
    }
}
