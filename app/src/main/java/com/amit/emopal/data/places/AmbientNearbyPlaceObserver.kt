package com.amit.emopal.data.places

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.PlaceCategory
import com.amit.emopal.domain.ports.NearbyPlaceFinder
import com.amit.emopal.domain.ports.NearbyPlaceObserver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * The ambient half of [NearbyPlaceFinder] — same rate-limiting shape as
 * [com.amit.emopal.data.vehicle.GeocoderRegionObserver]: a reading only every few minutes, and
 * only once the phone has actually moved. It has to be stingier than the region observer, though
 * — a reverse-geocode is free, a Places lookup is a billed API call this app is paying for on
 * every tick, so the interval here is longer and the distance threshold larger.
 */
@Singleton
class AmbientNearbyPlaceObserver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val finder: NearbyPlaceFinder,
    private val dispatchers: DispatcherProvider
) : NearbyPlaceObserver {

    @SuppressLint("MissingPermission")
    override fun observe(): Flow<NearbyPlace> = callbackFlow<Location> {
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
        .map { finder.findNearest(CATEGORIES) }
        .filterNotNull()
        // Keyed on name alone: the same coffee shop shouldn't get called out twice just because
        // it's still the nearest one two ticks later.
        .distinctUntilChanged { old, new -> old.name == new.name }
        .flowOn(dispatchers.io)

    private companion object {
        const val UPDATE_INTERVAL_MS = 5 * 60_000L
        const val MIN_DISTANCE_M = 1_500f
        val CATEGORIES = listOf(PlaceCategory.CAFE, PlaceCategory.RESTAURANT, PlaceCategory.TOURIST_ATTRACTION)
    }
}
