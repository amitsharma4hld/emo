package com.amit.emopal.data.vehicle

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.account.RegionStore
import com.amit.emopal.domain.ports.Region
import com.amit.emopal.domain.ports.RegionObserver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * City-level callouts from the platform [Geocoder] — no API key, no third-party SDK, and no
 * finer than a locality name ever leaves this class. A reverse-geocode is a network call, so
 * it's rate-limited two ways: a location update only every few minutes, and only when the
 * phone has moved a couple of kilometres since the last lookup. Between updates the drive
 * costs nothing extra.
 *
 * Coarse on purpose. "We're entering Jaipur" is a nice moment; "you're on MG Road" is a
 * surveillance log.
 */
@Singleton
class GeocoderRegionObserver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val store: RegionStore,
) : RegionObserver {

    @SuppressLint("MissingPermission")
    override fun observe(): Flow<String> = callbackFlow<Location> {
        val manager = context.getSystemService(LocationManager::class.java)
        var lastLookup: Location? = null

        val listener = android.location.LocationListener { location: Location ->
            val moved = lastLookup?.distanceTo(location)?.let { it > MIN_DISTANCE_M } ?: true
            if (moved) {
                lastLookup = location
                trySend(location)
            }
        }

        runCatching {
            manager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, UPDATE_INTERVAL_MS, MIN_DISTANCE_M, listener
            )
        }
        awaitClose { manager?.removeUpdates(listener) }
    }
        .map { location -> localityOf(location) }
        .filterNotNull()
        .distinctUntilChanged()
        .flowOn(dispatchers.io)

    override fun lastRegion(): Region? = store.seen()

    private suspend fun localityOf(location: Location): String? = withContext(dispatchers.io) {
        if (!Geocoder.isPresent()) return@withContext null
        runCatching {
            @Suppress("DEPRECATION")
            Geocoder(context, Locale.getDefault())
                .getFromLocation(location.latitude, location.longitude, 1)
                ?.firstOrNull()
                ?.let { address ->
                    val state = address.adminArea?.trim().orEmpty()
                    val city = (address.locality ?: address.subAdminArea)?.trim().orEmpty()
                    if (state.isNotEmpty() && city.isNotEmpty()) store.setSeen(Region(state, city))
                    address.locality ?: address.subAdminArea ?: address.adminArea
                }
        }.getOrNull()
    }

    private companion object {
        const val UPDATE_INTERVAL_MS = 3 * 60_000L
        const val MIN_DISTANCE_M = 2_000f
    }
}
