package com.amit.emopal.domain.model

/**
 * What [com.amit.emopal.domain.service.EmoBrain] reads off the conversation — how the *human*
 * seems to feel, or how they just treated EMO — before deciding what it means for EMO's own
 * [Mood]. Reported by the model itself via `reportMood` (see `PetTools`), so it's whatever the
 * model can hear in any language, not a keyword match.
 *
 * The last two aren't feelings the human has so much as things they did *to* EMO: a compliment
 * or an insult. They're here because they produce the two most character-defining reactions
 * ([Mood.SHY] and [Mood.ANNOYED]) and the model is the only thing that can tell them apart from
 * ordinary chat.
 */
enum class Emotion {
    NEUTRAL,
    HAPPY,
    EXCITED,
    PROUD,
    STRESSED,
    TIRED,
    SAD,
    BORED,
    CONFUSED,
    ANGRY,
    /** They said something sweet to EMO — a compliment, a thank-you, "I like you". */
    AFFECTIONATE,
    /** They were rude to EMO — an insult, "shut up, you're useless". */
    RUDE;

    companion object {
        /** The exact vocabulary the model is told to use — kept here so the tool description and
         *  the parser can't drift apart. */
        fun fromWord(word: String?): Emotion? = word?.lowercase()?.let { w ->
            entries.firstOrNull { it.name.lowercase() == w }
        }
    }
}
