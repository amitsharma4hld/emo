package com.amit.emopal.domain.model

/** The single aggregate root. Just a name — there's no state left to simulate. */
data class Pet(
    val id: Long = SINGLETON_ID,
    val name: String
) {
    companion object {
        const val SINGLETON_ID = 1L

        fun newborn(name: String) = Pet(name = name)
    }
}
