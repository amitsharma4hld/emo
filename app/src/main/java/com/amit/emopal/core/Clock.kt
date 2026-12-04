package com.amit.emopal.core

/**
 * Time is an *input* to the pet simulation, never something the domain reads from the platform.
 * Injecting it keeps the domain layer pure Kotlin and makes "12 hours passed" testable
 * without waiting 12 hours.
 */
interface Clock {
    fun now(): Long
}

class SystemClock : Clock {
    override fun now(): Long = System.currentTimeMillis()
}
