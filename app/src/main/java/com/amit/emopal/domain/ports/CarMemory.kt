package com.amit.emopal.domain.ports

import com.amit.emopal.domain.model.Car

/**
 * Cross-drive memory of *cars*, not people — deliberately separate from [MemoryStore], which is
 * strictly person-scoped and opt-in via self-identification. A car can't identify itself; EMO
 * asks once per new Bluetooth address and remembers the answer, the same "opt-in, self-declared"
 * spirit but keyed by hardware instead of a spoken name.
 */
interface CarMemory {
    suspend fun findByAddress(address: String): Car?
    suspend fun remember(address: String, name: String): Car
}
