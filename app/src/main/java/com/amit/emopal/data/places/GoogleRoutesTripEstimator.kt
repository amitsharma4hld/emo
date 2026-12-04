package com.amit.emopal.data.places

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.net.Uri
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.domain.model.TripEstimate
import com.amit.emopal.domain.ports.TripEstimator
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * "How far is Jaipur", "how long till we reach the airport" — Google Routes API `computeRoutes`
 * in driving mode: real road distance and a live-traffic-aware duration, not a straight line.
 * Same API key, same one-key-does-everything Google Cloud project as [GooglePlacesNearbyFinder],
 * and needs "Routes API" enabled there separately from Places.
 */
@Singleton
class GoogleRoutesTripEstimator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider
) : TripEstimator {

    // Unbounded by default (OkHttp's own defaults run ~10s per phase, ~30s worst case stacked),
    // which left GeminiLiveConversationEngine.handleFunctionCall's runBlocking bridge with nothing
    // to bound it on a slow network — see CALL_TIMEOUT_MS there.
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    @SuppressLint("MissingPermission")
    override suspend fun estimate(destination: String): TripEstimate? = withContext(dispatchers.io) {
        if (BuildConfig.PLACES_API_KEY.isBlank() || destination.isBlank()) return@withContext null
        val here = context.currentLocation()
        if (here == null) {
            Log.w(TAG, "estimate(\"$destination\"): no location fix")
            return@withContext null
        }
        runCatching { query(here, destination) }
            .onFailure { Log.w(TAG, "estimate(\"$destination\") failed", it) }
            .getOrNull()
            // Not the whole estimate — mapImageUrl carries the API key.
            .also { Log.d(TAG, "estimate(\"$destination\") -> ${it?.distanceKm} km, ${it?.durationMinutes} min, map=${it?.mapImageUrl != null}") }
    }

    private fun query(here: Location, destination: String): TripEstimate? {
        val requestBody = buildJsonObject {
            putJsonObject("origin") {
                putJsonObject("location") {
                    putJsonObject("latLng") {
                        put("latitude", here.latitude)
                        put("longitude", here.longitude)
                    }
                }
            }
            putJsonObject("destination") { put("address", destination) }
            put("travelMode", "DRIVE")
            put("routingPreference", "TRAFFIC_AWARE")
        }.toString()

        val request = Request.Builder()
            .url("https://routes.googleapis.com/directions/v2:computeRoutes")
            .addHeader("X-Goog-Api-Key", BuildConfig.PLACES_API_KEY)
            .addHeader(
                "X-Goog-FieldMask",
                "routes.duration,routes.distanceMeters,routes.polyline.encodedPolyline,routes.legs.endLocation"
            )
            .post(requestBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string()
            if (!response.isSuccessful) {
                Log.w(TAG, "computeRoutes -> HTTP ${response.code}: ${body?.take(500)}")
                return null
            }
            val route = Json.parseToJsonElement(body ?: return null).jsonObject["routes"]
                ?.jsonArray?.firstOrNull()?.jsonObject ?: return null
            val meters = route["distanceMeters"]?.jsonPrimitive?.intOrNull ?: return null
            // Routes API returns duration as a string like "1234s", not a bare number.
            val seconds = route["duration"]?.jsonPrimitive?.contentOrNull
                ?.removeSuffix("s")?.toDoubleOrNull() ?: return null
            // Only for drawing the route on a ScreenCard.Route — missing it is no reason to lose
            // the distance and time, which are the actual answer.
            val polyline = route["polyline"]?.jsonObject?.get("encodedPolyline")?.jsonPrimitive?.contentOrNull
            val end = route["legs"]?.jsonArray?.lastOrNull()?.jsonObject
                ?.get("endLocation")?.jsonObject?.get("latLng")?.jsonObject
                ?.let { latLng ->
                    val lat = latLng["latitude"]?.jsonPrimitive?.doubleOrNull
                    val lng = latLng["longitude"]?.jsonPrimitive?.doubleOrNull
                    if (lat != null && lng != null) "$lat,$lng" else null
                }
            return TripEstimate(
                distanceKm = meters / 1000.0,
                durationMinutes = (seconds / 60).toInt(),
                mapImageUrl = polyline?.let { staticMapUrl("${here.latitude},${here.longitude}", end, it) }
            )
        }
    }

    /**
     * Maps Static API picture of the route — the same key, and Routes' overview polyline passed
     * through as-is (`enc:`), so nothing is decoded on the phone. A very long route can push the
     * URL past Static Maps' 16 KB limit; then it's just the two pins, which Static Maps frames
     * on its own.
     */
    private fun staticMapUrl(start: String, end: String?, polyline: String): String {
        fun build(withPath: Boolean) = Uri.parse("https://maps.googleapis.com/maps/api/staticmap").buildUpon()
            .appendQueryParameter("size", "640x360")
            .appendQueryParameter("scale", "2")
            .apply { if (withPath) appendQueryParameter("path", "weight:6|color:0x1A73E8FF|enc:$polyline") }
            .appendQueryParameter("markers", "color:0x34A853|$start")
            .apply { if (end != null) appendQueryParameter("markers", "color:red|$end") }
            .appendQueryParameter("key", BuildConfig.PLACES_API_KEY)
            .build().toString()
        return build(withPath = true).takeIf { it.length <= STATIC_MAP_MAX_URL } ?: build(withPath = false)
    }

    private companion object {
        const val TAG = "GoogleRoutesEstimator"
        const val STATIC_MAP_MAX_URL = 16_000
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
