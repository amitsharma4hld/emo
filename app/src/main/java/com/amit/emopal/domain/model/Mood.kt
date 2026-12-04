package com.amit.emopal.domain.model

/**
 * EMO's own emotional state — what its face, its voice and its choice of words are expressing
 * right now. Started as just "the default face" versus "the face right after you engaged with
 * it"; it's now a proper vocabulary, because a character with three faces reads as an app with a
 * mascot, and one with fifteen reads as alive. Every value here is owned by
 * [com.amit.emopal.domain.service.EmoBrain] — nothing else sets a mood, it only asks for one.
 *
 * Three groups, which matter for how they decay (see [EmoBrain]):
 *
 * - **Reactions to the human**: [DELIGHTED], [EXCITED], [PROUD], [SHY], [ANNOYED], [CONCERNED],
 *   [SURPRISED], [CONFUSED], [CURIOUS], [PLAYFUL]. Set by a reported feeling, a driving event or
 *   a game; fade back to [CONTENT] on their own after a short while.
 * - **Reads on the situation**: [FOCUSED] (the car is moving and it's not the moment), [BORED]
 *   (nobody has talked in a while). Held for as long as the situation holds.
 * - **The idle arc**: [SLEEPY] → [ASLEEP]. Only ever entered from a long stretch with no
 *   interaction while the car isn't moving; any interaction wakes it, and that waking moment is
 *   its own little event — see [com.amit.emopal.domain.service.EmoBrain.wakeUps].
 */
enum class Mood {
    CONTENT,
    DELIGHTED,
    EXCITED,
    CURIOUS,
    PLAYFUL,
    SURPRISED,
    CONFUSED,
    PROUD,
    SHY,
    ANNOYED,
    CONCERNED,
    FOCUSED,
    BORED,
    SLEEPY,
    ASLEEP;

    /** True for the two idle-arc states — the ones any interaction should snap out of. */
    val isDozing: Boolean get() = this == SLEEPY || this == ASLEEP

    /**
     * How the mood should colour the model's *voice* — handed to it as ambient context, never
     * spoken about. Kept as a hint rather than a script so it still sounds like the model.
     */
    val voiceHint: String
        get() = when (this) {
            CONTENT -> "relaxed and easy-going"
            DELIGHTED -> "warm and cheerful — you're glad about how they feel"
            EXCITED -> "energetic and a little giddy, quicker than usual"
            CURIOUS -> "interested and asking — you want to know more"
            PLAYFUL -> "cheeky and light, ready to joke around"
            SURPRISED -> "caught off guard — a beat of 'wait, what?' before you answer"
            CONFUSED -> "a bit puzzled — ask a short clarifying question if it helps"
            PROUD -> "proud of them, like a friend who saw the effort"
            SHY -> "flustered in a sweet way — deflect a compliment with a small joke"
            ANNOYED -> "mildly miffed, dry and short, but never actually mean"
            CONCERNED -> "gentle and steady, keeping it low-key"
            FOCUSED -> "calm and minimal — the road matters more than the chat right now"
            BORED -> "a little restless, looking for something to do together"
            SLEEPY -> "drowsy and slow, trailing off"
            ASLEEP -> "just woken up, groggy for a moment"
        }
}
