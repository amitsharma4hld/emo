package com.amit.emopal.domain.ports

import kotlinx.coroutines.flow.Flow

/**
 * "Is the phone connected to Android Auto right now" — wraps Google's own
 * `androidx.car.app.connection.CarConnection`, the official signal for exactly this, so nothing
 * above this layer needs to know it exists. Deliberately not Bluetooth-based: no permission, no
 * device-class guessing, no broadcast receiver — see [ConnectedCarDetector] for the one place
 * this app still touches Bluetooth, and only once this already says true.
 */
interface CarConnectionState {
    /** A point-in-time read, not a stream — for "are we in the car right now" checks. */
    fun isConnectedToCar(): Boolean

    /** Emits on every transition, including the current state on first collection. */
    fun observe(): Flow<Boolean>
}
