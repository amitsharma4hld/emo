package com.amit.emopal.domain.model

/**
 * How much of a presence EMO is on this drive. The same character throughout — this isn't a
 * personality swap — but a two-hour highway run and a stressful commute want very different
 * amounts of it. Switchable by voice ("EMO, road trip mode") or from settings, and it persists
 * across drives because the person who wants Focus mode on Monday morning wants it on Tuesday too.
 *
 * [initiativeScale] multiplies the [com.amit.emopal.domain.service.InitiativeEngine]'s quiet
 * windows: below 1 means EMO speaks up sooner and more often, above 1 means rarer. [FOCUS] is
 * the special case where it never starts anything at all.
 */
enum class DrivePersona(
    val label: String,
    val description: String,
    val initiativeScale: Float,
    val promptHint: String
) {
    CHILL(
        "Chill",
        "Music first, the odd comment, otherwise quiet.",
        2.0f,
        "Chill mode: keep it low-key. Mostly stay out of the way, let the music carry the " +
            "drive, and limit yourself to the occasional short comment. Answer when asked, briefly."
    ),
    COMPANION(
        "Companion",
        "Normal conversation, questions, jokes, games when asked.",
        1.0f,
        "Companion mode: your normal self — conversational, a question now and then, a joke " +
            "when it fits, games when they want one."
    ),
    ROAD_TRIP(
        "Road trip",
        "Chattier: games, trivia, stories, facts about the road ahead.",
        0.5f,
        "Road trip mode: be a proper co-passenger. Offer games and trivia more readily, tell " +
            "short stories, react to the music, and be curious about where you're going. Still " +
            "short turns — it's a long drive, pace yourself."
    ),
    FOCUS(
        "Focus",
        "Minimal talk. Navigation, safety and important things only.",
        Float.POSITIVE_INFINITY,
        "Focus mode: they need to concentrate. Never start a conversation. Answer questions in " +
            "one short sentence, handle navigation and music requests without commentary, and " +
            "only speak unprompted for something that actually matters — a safety line, an " +
            "arrival, a reminder they set."
    );

    companion object {
        fun fromWord(word: String?): DrivePersona? {
            val w = word?.lowercase() ?: return null
            return when {
                "chill" in w || "relax" in w || "quiet" in w -> CHILL
                "road" in w || "trip" in w -> ROAD_TRIP
                "focus" in w || "concentrat" in w || "work" in w -> FOCUS
                "companion" in w || "normal" in w || "default" in w -> COMPANION
                else -> null
            }
        }
    }
}
