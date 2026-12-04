package com.amit.emopal.domain.model

/**
 * The voice games EMO can run on a drive. Every one of these is *ears-only*: nothing to read,
 * nothing to tap, so they're as safe at 80 km/h as ordinary conversation — which is the whole
 * reason they exist. A two-hour highway stretch is where "AI with a face" either becomes a
 * companion or gets muted.
 *
 * The model *runs* the game (asks the questions, judges the answers, keeps the banter going);
 * the app keeps the *state* — which game, how long, the score — because a model that has to
 * remember a score across twenty turns of streaming audio will lose it, and because the score
 * is what feeds [Achievement]s and the [RelationshipLevel].
 */
enum class GameKind(val displayName: String) {
    TWENTY_QUESTIONS("20 Questions"),
    TRIVIA("Trivia"),
    WOULD_YOU_RATHER("Would You Rather"),
    RAPID_FIRE("Rapid Fire"),
    STORY("Story Building"),
    GUESS_THE_SONG("Guess the Song");

    /**
     * How to run this game, handed to the model as the tool response when it starts one. Written
     * as rules for the *host*, not the player — the model already knows how the games work, what
     * it needs is the constraints that keep them car-safe and short.
     */
    val hostRules: String
        get() = when (this) {
            TWENTY_QUESTIONS ->
                "You think of a common object, animal or famous person; they ask yes/no questions " +
                    "and you answer honestly in one word plus at most a short tease. Count the " +
                    "questions out loud every five. If they guess it, call recordRound with " +
                    "winner=human; if they hit twenty, reveal it and call recordRound with " +
                    "winner=emo. Then offer another round or stop."
            TRIVIA ->
                "Ask one short question at a time from the chosen category (default: a mix of " +
                    "Bollywood, cricket, India, tech and music). Wait for the answer. Say if it's " +
                    "right in one line, add one fun fact at most, and call recordRound with " +
                    "winner=human for a correct answer or winner=emo for a wrong one. Keep " +
                    "questions answerable in a few words — nothing that needs spelling or numbers " +
                    "read out. Never ask a question that needs the driver to think hard for long."
            WOULD_YOU_RATHER ->
                "Offer two options, both a little absurd or a little revealing. React to their " +
                    "pick with one line, and call recordRound with winner=draw after each. If " +
                    "their answer reveals a genuine preference worth keeping, you may also call " +
                    "rememberFact or rememberPreference."
            RAPID_FIRE ->
                "This or that, as fast as they can: 'tea or coffee', 'mountains or beach', " +
                    "'Android or iPhone'. One pair per turn, no commentary until you've done " +
                    "about ten, then call recordRound with winner=draw and sum up what you " +
                    "learned about them in two sentences. Remember the revealing ones with " +
                    "rememberPreference."
            STORY ->
                "You take turns building one story, one or two sentences each. Start it " +
                    "yourself with 'Once upon a time…'. Keep your turns short so theirs matter " +
                    "more. Every five exchanges call recordRound with winner=draw. If it drifts " +
                    "somewhere dark or graphic, steer it back with a joke."
            GUESS_THE_SONG ->
                "Describe a well-known song without naming it: hum the rhythm in words " +
                    "('dum-dum, da-da-daaa'), the film it's from, a paraphrase of one line — never " +
                    "the actual lyrics. They guess. Call recordRound with winner=human when they " +
                    "get it, winner=emo when they give up."
        }

    companion object {
        /** Loose matching so "twenty questions", "20q", "trivia quiz" all land somewhere. */
        fun fromWord(word: String?): GameKind? {
            val w = word?.lowercase() ?: return null
            return when {
                "20" in w || "twenty" in w -> TWENTY_QUESTIONS
                "trivia" in w || "quiz" in w -> TRIVIA
                "rather" in w -> WOULD_YOU_RATHER
                "rapid" in w || "this or that" in w -> RAPID_FIRE
                "story" in w -> STORY
                "song" in w || "hum" in w -> GUESS_THE_SONG
                else -> null
            }
        }
    }
}

/** Who took a round. `DRAW` is the collaborative games' "we did a round" tick. */
enum class RoundWinner { HUMAN, EMO, DRAW }

data class GameSession(
    val kind: GameKind,
    val category: String?,
    val startedAt: Long,
    val humanScore: Int = 0,
    val emoScore: Int = 0,
    val rounds: Int = 0
) {
    fun scoreLine(): String = when (kind) {
        GameKind.WOULD_YOU_RATHER, GameKind.RAPID_FIRE, GameKind.STORY ->
            "$rounds rounds together"
        else -> "you $humanScore, me $emoScore, over $rounds rounds"
    }
}
