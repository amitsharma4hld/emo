package com.amit.emopal.data.vehicle

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.domain.ports.DestinationTracker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * The forward-geocoding half of [GeocoderRegionObserver]'s trick: turn a destination string into
 * a point, then watch GPS distance to it. No route, no ETA, no ration API — just straight-line
 * distance, which is honest about what "almost there" means here: a rough sense, not a countdown.
 *
 * Single tracked destination at a time, matching the one-navigation-at-a-time reality of a phone
 * with one maps app open. A new [setDestination] silently replaces whatever was being watched.
 */
@Singleton
class GeocodingDestinationTracker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider
) : DestinationTracker {

    private val destination = MutableStateFlow<Location?>(null)
    @Volatile private var lastFix: Location? = null
    @Volatile private var hasFiredApproaching = false

    override suspend fun setDestination(destination: String) {
        val point = withContext(dispatchers.io) {
            if (!Geocoder.isPresent()) return@withContext null
            runCatching {
                @Suppress("DEPRECATION")
                Geocoder(context, Locale.getDefault())
                    .getFromLocationName(destination, 1)
                    ?.firstOrNull()
                    ?.let { address ->
                        Location(GEOCODER_PROVIDER).apply {
                            latitude = address.latitude
                            longitude = address.longitude
                        }
                    }
            }.getOrNull()
        }
        hasFiredApproaching = false
        this.destination.value = point
    }

    override fun clear() {
        destination.value = null
        hasFiredApproaching = false
    }

    override fun distanceToDestinationMeters(): Int? {
        val dest = destination.value ?: return null
        val fix = lastFix ?: return null
        return fix.distanceTo(dest).toInt()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @SuppressLint("MissingPermission")
    override fun observeApproaching(): Flow<Unit> = destination
        .flatMapLatest { dest -> if (dest == null) emptyFlow() else watch(dest) }
        .flowOn(dispatchers.io)

    private fun watch(dest: Location): Flow<Unit> = callbackFlow {
        val manager = context.getSystemService(LocationManager::class.java)
        val listener = android.location.LocationListener { location: Location ->
            lastFix = location
            if (!hasFiredApproaching && location.distanceTo(dest) <= APPROACH_RADIUS_M) {
                hasFiredApproaching = true
                trySend(Unit)
            }
        }
        runCatching {
            manager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, UPDATE_INTERVAL_MS, 0f, listener
            )
        }
        awaitClose { manager?.removeUpdates(listener) }
    }

    private companion object {
        const val GEOCODER_PROVIDER = "geocoder"
        const val APPROACH_RADIUS_M = 800f
        const val UPDATE_INTERVAL_MS = 10_000L
    }
}
