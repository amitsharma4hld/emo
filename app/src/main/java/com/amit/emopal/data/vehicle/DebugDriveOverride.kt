package com.amit.emopal.data.vehicle

import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.perception.DrivingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Debug builds only: pretend the car is moving or parked, for testing the DriveModePolicy gate
 * and for the demo's "while moving, play a video" moment without a real drive:
 *
 *   adb shell am start -n com.amit.emopal/.MainActivity --es drive moving   # or parked, real
 *
 * Release builds ignore it; [state] stays null and GPS decides.
 */
object DebugDriveOverride {
    private val _state = MutableStateFlow<DrivingState?>(null)
    val state: StateFlow<DrivingState?> = _state

    /** "moving" / "parked" / "real" (or anything else: back to GPS). */
    fun set(value: String?) {
        if (!BuildConfig.DEBUG || value == null) return
        _state.value = when (value.lowercase()) {
            "moving" -> DrivingState.Moving(speedKmh = 60f)
            "parked" -> DrivingState.Parked
            else -> null
        }
    }
}
