package com.amit.emopal.domain.ports

import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.model.MemoryFact
import com.amit.emopal.domain.model.Person
import kotlinx.coroutines.flow.Flow

/**
 * Cross-drive memory. Two kinds of fact live here:
 *
 * - **About a person** — but only people who have said who they are. There is no face or voice
 *   matching behind this: EMO does not recognize anyone it hasn't been told about, on purpose.
 *   See [com.amit.emopal.domain.command.PetCommand.IdentifySelf].
 * - **General preferences** — "likes Arijit Singh", "prefers the highway route" — with no name
 *   attached. This is what makes the single most common case work: a driver alone who has never
 *   introduced themselves and shouldn't have to for EMO to remember their taste in music.
 *
 * And, load-bearing for trust: everything here is visible and deletable, from a screen and by
 * voice ("forget what I said about my project"). A memory the user can't see is surveillance.
 */
interface MemoryStore {
    suspend fun getOrCreatePerson(name: String): Person
    suspend fun remember(personId: Long, fact: String)
    suspend fun recall(personId: Long): List<String>

    suspend fun rememberPreference(category: MemoryCategory, fact: String)
    /** Newest first, capped — this is what gets handed to the model at session start. */
    suspend fun recallPreferences(limit: Int = 12): List<MemoryFact>

    fun observeAll(): Flow<List<MemoryFact>>
    suspend fun forget(id: Long)
    /** Deletes every fact whose text mentions [topic] (case-insensitive); returns how many. */
    suspend fun forgetMatching(topic: String): Int
    suspend fun forgetEverything()
}
