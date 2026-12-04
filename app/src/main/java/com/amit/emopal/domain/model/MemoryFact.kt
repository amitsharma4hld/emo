package com.amit.emopal.domain.model

/**
 * Buckets for what EMO remembers, so the memory screen can group them and the model can be
 * told to file a fact somewhere sensible. Coarse on purpose: five buckets a person can scan,
 * not a taxonomy.
 */
enum class MemoryCategory(val label: String) {
    LIKES("Likes"),
    MUSIC("Music"),
    DRIVING("Driving"),
    GAMES("Games"),
    PEOPLE("People"),
    GENERAL("Things you told me");

    companion object {
        fun fromWord(word: String?): MemoryCategory {
            val w = word?.lowercase() ?: return GENERAL
            return entries.firstOrNull { it.name.lowercase() == w }
                ?: when {
                    "like" in w || "favou" in w || "favor" in w || "food" in w -> LIKES
                    "music" in w || "song" in w || "artist" in w -> MUSIC
                    "driv" in w || "route" in w || "car" in w -> DRIVING
                    "game" in w || "trivia" in w -> GAMES
                    "people" in w || "friend" in w || "family" in w -> PEOPLE
                    else -> GENERAL
                }
        }
    }
}

/**
 * One remembered thing. [personName] is set when it's about a self-identified person (see
 * [com.amit.emopal.domain.command.PetCommand.IdentifySelf]); null means it's a general
 * preference of whoever drives this phone — "likes Arijit Singh", "usually drives at night".
 */
data class MemoryFact(
    val id: Long,
    val personName: String?,
    val category: MemoryCategory,
    val fact: String,
    val createdAt: Long
)
