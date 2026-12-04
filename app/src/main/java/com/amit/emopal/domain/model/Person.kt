package com.amit.emopal.domain.model

/** Exists only once someone has said their own name — see [com.amit.emopal.domain.ports.MemoryStore]. */
data class Person(val id: Long, val name: String)
