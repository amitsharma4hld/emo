package com.amit.emopal.data.vehicle

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.util.Log
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.VehicleStateProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Speed from GPS, hysteresis on top.
 *
 * The hysteresis matters more than the reading. A raw threshold flaps between Parked and Moving at
 * every traffic light, and each flip would re-enable video, change the face intensity, and confuse
 * the model's context. So: moving needs [MOVING_ENTER] once, and parked needs to hold below
 * [MOVING_EXIT] for [SETTLE_MS] before it counts.
 *
 * Three guards against the phone claiming a drive while it sits on a desk (reported 2026-10-09:
 * the app showed "driving" indoors, and the model refused things "because the car is moving"):
 * - **Untrustworthy readings are dropped**: no speed, a speed accuracy worse than
 *   [MAX_SPEED_ACCURACY_MS], or a position accuracy worse than [MAX_POSITION_ACCURACY_M]. Indoor
 *   GPS (4 weak satellites, as on that device) wanders, and the wander shows up as speed.
 * - **Moving needs [ENTER_READINGS] good readings in a row** at or above [MOVING_ENTER], so one
 *   jumpy fix can't start a "drive".
 * - **Moving expires to Unknown after [STALE_MS] without a usable fix.** Before, the last state
 *   held forever once fixes stopped (indoors, or Android throttling a backgrounded app's GPS to
 *   one fix per 10 minutes) — so a single bad reading could mean "driving" indefinitely. Unknown is
 *   handled everywhere already: it's "don't know", not "parked".
 *
 * `location.speed` is unreliable in tunnels and urban canyons. If you later have the phone plugged
 * into the car, the Car App Library's `CarSensors` gives real vehicle speed — swap the
 * implementation behind this port and nothing else changes.
 *
 * [shareIn] is load-bearing, not decoration: [HomeViewModel][com.amit.emopal.presentation.home.HomeViewModel]
 * collects this flow from half a dozen places (`uiState`, attention monitoring, silence detection,
 * the parked-mode face game...). Without sharing, each one of those is its own `collect` on a raw
 * `callbackFlow`, and each `collect` opens its own independent `requestLocationUpdates` — the same
 * GPS fix processed by N redundant listeners, each re-running the hysteresis state machine, N times
 * over, for as long as the companion is listening. One shared, replayed flow means exactly one GPS
 * registration no matter how many consumers attach.
 */
@Singleton
class FusedVehicleStateProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : VehicleStateProvider {

    // Main, not Default — requestLocationUpdates(provider, interval, distance, listener) below
    // needs a thread with a Looper, same reason MediaPipeCabinPerception's camera-state observer
    // stays on Main.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val shared: Flow<DrivingState> by lazy {
        rawObserve().shareIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), replay = 1)
    }

    /** GPS, unless a debug build has [DebugDriveOverride] set. */
    override fun observe(): Flow<DrivingState> =
        kotlinx.coroutines.flow.combine(shared, DebugDriveOverride.state) { real, forced -> forced ?: real }

    @SuppressLint("MissingPermission")
    private fun rawObserve(): Flow<DrivingState> = callbackFlow {
        // GPS_PROVIDER needs an actual satellite fix, which can take a while outdoors and may
        // never come at all indoors — callers doing `.first()` on this flow (opening a
        // conversation, building the initial UI state) would hang forever waiting for a fix that
        // isn't coming. Unknown is a real, already-handled value everywhere this feeds into, so
        // it's the correct thing to have on hand immediately, not a placeholder to work around.
        trySend(DrivingState.Unknown)

        val manager = context.getSystemService(LocationManager::class.java)
        var slowSince: Long? = null
        var moving = false
        var fastReadings = 0
        var lastUsableFixAt = 0L
        var last: DrivingState = DrivingState.Unknown

        fun emit(state: DrivingState, why: String) {
            if (state::class != last::class) Log.d(TAG, "$last -> $state ($why)")
            last = state
            trySend(state)
        }

        val listener = android.location.LocationListener { location: Location ->
            val reject = rejectReason(location)
            if (reject != null) {
                Log.v(TAG, "ignoring fix: $reject")
                return@LocationListener
            }
            val kmh = location.speed * 3.6f
            val now = System.currentTimeMillis()
            lastUsableFixAt = now

            when {
                kmh >= MOVING_ENTER -> {
                    slowSince = null
                    if (++fastReadings >= ENTER_READINGS) moving = true
                }
                kmh < MOVING_EXIT -> {
                    fastReadings = 0
                    val since = slowSince ?: now.also { slowSince = it }
                    if (now - since > SETTLE_MS) moving = false
                }
                else -> fastReadings = 0
            }
            emit(
                if (moving) DrivingState.Moving(kmh) else DrivingState.Parked,
                "%.1f km/h, ±%.0fm".format(kmh, location.accuracy)
            )
        }

        // No fixes at all is also information: past STALE_MS, "still moving" is a guess.
        val staleWatch = launch {
            while (true) {
                delay(STALE_CHECK_MS)
                val quietFor = System.currentTimeMillis() - lastUsableFixAt
                if (moving && quietFor > STALE_MS) {
                    moving = false
                    fastReadings = 0
                    slowSince = null
                    emit(DrivingState.Unknown, "no usable GPS fix for ${quietFor / 1000}s")
                }
            }
        }

        runCatching {
            manager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, UPDATE_INTERVAL_MS, 0f, listener
            )
        }.onFailure { trySend(DrivingState.Unknown) }

        awaitClose {
            staleWatch.cancel()
            manager?.removeUpdates(listener)
        }
    }.distinctUntilChanged()

    /** Why [location] can't be trusted for speed, or null if it can. */
    private fun rejectReason(location: Location): String? = when {
        !location.hasSpeed() -> "no speed"
        location.hasAccuracy() && location.accuracy > MAX_POSITION_ACCURACY_M ->
            "position ±%.0fm".format(location.accuracy)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy() &&
            location.speedAccuracyMetersPerSecond > MAX_SPEED_ACCURACY_MS ->
            "speed ±%.1fm/s".format(location.speedAccuracyMetersPerSecond)
        else -> null
    }

    private companion object {
        const val TAG = "VehicleState"
        const val ENTER_READINGS = 2
        const val MAX_POSITION_ACCURACY_M = 30f
        const val MAX_SPEED_ACCURACY_MS = 2f
        const val STALE_MS = 45_000L
        const val STALE_CHECK_MS = 5_000L
        const val MOVING_ENTER = 10f
        const val MOVING_EXIT = 3f
        const val SETTLE_MS = 8_000L
        const val UPDATE_INTERVAL_MS = 2_000L
        /** Same window [HomeViewModel][com.amit.emopal.presentation.home.HomeViewModel]'s own
         *  `uiState` uses for its `WhileSubscribed` — a rotation or a brief gap between one
         *  collector dropping and the next attaching shouldn't tear down and immediately
         *  re-acquire the GPS fix. */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
