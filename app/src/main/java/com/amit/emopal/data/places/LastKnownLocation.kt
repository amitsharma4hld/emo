package com.amit.emopal.data.places

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Whatever fix any registered provider last cached — a one-shot best-effort read, not a live
 * subscription. Shared by [GooglePlacesNearbyFinder] and [GoogleRoutesTripEstimator]: both need
 * "roughly where are we right now" for a single API call, not a running GPS listener of their own.
 */
internal fun Context.lastKnownLocation(): Location? {
    val manager = getSystemService(LocationManager::class.java) ?: return null
    return runCatching { manager.allProviders }.getOrNull()
        ?.mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
        ?.maxByOrNull { it.time }
}

/**
 * [lastKnownLocation] when it's recent, otherwise a fresh one-shot fix. The cache alone can be
 * empty or hours old — nothing else on the phone may have asked for a location lately — and
 * "how far is Agra" then failed with no fix at all. Network first (seconds, works indoors), GPS
 * as the fallback; any cached fix, however old, beats nothing if both time out.
 */
@SuppressLint("MissingPermission")
internal suspend fun Context.currentLocation(timeoutMs: Long = FRESH_FIX_TIMEOUT_MS): Location? {
    val cached = lastKnownLocation()
    if (cached != null && System.currentTimeMillis() - cached.time <= MAX_CACHED_AGE_MS) return cached
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return cached
    val manager = getSystemService(LocationManager::class.java) ?: return cached
    val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    for (provider in providers) {
        val fresh = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                runCatching {
                    manager.getCurrentLocation(provider, signal, mainExecutor) { cont.resume(it) }
                }.onFailure { cont.resume(null) }
            }
        }
        Log.d("CurrentLocation", "fresh fix from $provider: ${fresh != null}")
        if (fresh != null) return fresh
    }
    return cached
}

private const val MAX_CACHED_AGE_MS = 10 * 60_000L
private const val FRESH_FIX_TIMEOUT_MS = 3_000L
