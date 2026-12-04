package com.amit.emopal.data.places

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.NearbyPlaceResult
import com.amit.emopal.domain.model.PlaceCategory
import com.amit.emopal.domain.ports.NearbyPlaceFinder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Google Places API (New) over plain HTTP — no SDK, just a POST and hand-parsed JSON, matching
 * how the rest of this app touches Firebase's own function-call JSON (see
 * [com.amit.emopal.data.ai.PetTools]). The one third-party data call in this codebase; see
 * [NearbyPlaceFinder]'s doc for why it's worth the exception. Two endpoints, two methods:
 * "Nearby Search" for [findNearest]'s curated ambient categories, "Text Search" for
 * [search]'s arbitrary driver-spoken query ("dhaba" isn't a Places API type).
 *
 * A blank [BuildConfig.PLACES_API_KEY] — nothing set for `PLACES_API_KEY` in local.properties —
 * degrades to "nothing found" before a network call is even attempted, the same shape every other
 * optional grant in this app degrades to.
 */
@Singleton
class GooglePlacesNearbyFinder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider
) : NearbyPlaceFinder {

    // Unbounded by default (OkHttp's own defaults run ~10s per phase, ~30s worst case stacked),
    // which left GeminiLiveConversationEngine.handleFunctionCall's runBlocking bridge with nothing
    // to bound it on a slow network — see CALL_TIMEOUT_MS there.
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    override fun isConfigured(): Boolean = BuildConfig.PLACES_API_KEY.isNotBlank()

    @SuppressLint("MissingPermission")
    override suspend fun findNearest(categories: List<PlaceCategory>, radiusMeters: Int): NearbyPlace? =
        withContext(dispatchers.io) {
            if (!isConfigured() || categories.isEmpty()) return@withContext null
            val here = context.lastKnownLocation()
            if (here == null) {
                Log.w(TAG, "findNearest($categories): no last-known location fix")
                return@withContext null
            }
            runCatching { queryNearby(here, categories, radiusMeters) }
                .onFailure { Log.w(TAG, "findNearest($categories) failed", it) }
                .getOrNull()
                .also { Log.d(TAG, "findNearest($categories) -> $it") }
        }

    @SuppressLint("MissingPermission")
    override suspend fun search(query: String, radiusMeters: Int, maxResults: Int): List<NearbyPlaceResult> =
        withContext(dispatchers.io) {
            if (!isConfigured() || query.isBlank()) return@withContext emptyList()
            // Someone's waiting on this answer — worth a fresh fix if the cache is stale, unlike
            // the ambient findNearest above, which runs unasked and settles for the cache.
            val here = context.currentLocation()
            if (here == null) {
                Log.w(TAG, "search(\"$query\"): no location fix")
                return@withContext emptyList()
            }
            runCatching { queryText(here, query, radiusMeters, maxResults) }
                .onFailure { Log.w(TAG, "search(\"$query\") failed", it) }
                .getOrDefault(emptyList())
                // Text Search ranks by relevance, not distance — "nearest first" is what a driver
                // asking "is there a petrol pump nearby" means.
                .sortedBy { it.distanceMeters }
                // Names only — photoUrl carries the API key, which has no business in Logcat.
                .also { Log.d(TAG, "search(\"$query\") -> ${it.size} result(s): ${it.map { r -> r.name }}") }
        }

    private fun queryNearby(here: Location, categories: List<PlaceCategory>, radiusMeters: Int): NearbyPlace? {
        val requestBody = buildJsonObject {
            putJsonArray("includedTypes") { categories.forEach { add(it.searchType) } }
            put("maxResultCount", 5)
            putLocationRestriction(here, radiusMeters)
        }.toString()

        val places = execute(
            url = "https://places.googleapis.com/v1/places:searchNearby",
            fieldMask = "places.displayName,places.location,places.primaryType",
            body = requestBody
        )
        val place = places.firstOrNull() ?: return null
        val name = place.name() ?: return null
        val there = place.location() ?: return null
        val type = place["primaryType"]?.jsonPrimitive?.contentOrNull
        val category = categories.firstOrNull { it.searchType == type } ?: categories.first()
        return NearbyPlace(name, category, here.distanceTo(there).toInt())
    }

    private fun queryText(here: Location, query: String, radiusMeters: Int, maxResults: Int): List<NearbyPlaceResult> {
        val requestBody = buildJsonObject {
            put("textQuery", query)
            put("maxResultCount", maxResults)
            putJsonObject("locationBias") {
                putJsonObject("circle") {
                    putJsonObject("center") {
                        put("latitude", here.latitude)
                        put("longitude", here.longitude)
                    }
                    put("radius", radiusMeters.toDouble())
                }
            }
        }.toString()

        // Everything past location is for the on-screen list (ScreenCard.Places). Rating and
        // opening hours move this request to Text Search's Enterprise SKU — the price of a list
        // worth looking at; the photo itself is billed separately, and only when it's drawn.
        val places = execute(
            url = "https://places.googleapis.com/v1/places:searchText",
            fieldMask = "places.displayName,places.location,places.rating,places.userRatingCount," +
                "places.shortFormattedAddress,places.currentOpeningHours.openNow,places.photos," +
                "places.googleMapsUri",
            body = requestBody
        )
        return places.mapNotNull { place ->
            val name = place.name() ?: return@mapNotNull null
            val there = place.location() ?: return@mapNotNull null
            NearbyPlaceResult(
                name = name,
                distanceMeters = here.distanceTo(there).toInt(),
                rating = place["rating"]?.jsonPrimitive?.doubleOrNull,
                ratingCount = place["userRatingCount"]?.jsonPrimitive?.intOrNull,
                address = place["shortFormattedAddress"]?.jsonPrimitive?.contentOrNull,
                openNow = place["currentOpeningHours"]?.jsonObject?.get("openNow")?.jsonPrimitive?.booleanOrNull,
                photoUrl = place["photos"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("name")?.jsonPrimitive?.contentOrNull
                    ?.let { photoName -> photoMediaUrl(photoName) },
                mapsUrl = place["googleMapsUri"]?.jsonPrimitive?.contentOrNull
            )
        }
    }

    /** Places (New) photo media endpoint: redirects to the image itself, so the URL can be
     *  fetched as-is. [PHOTO_WIDTH_PX] is sized for a list thumbnail, not a full-screen photo. */
    private fun photoMediaUrl(photoName: String): String =
        "https://places.googleapis.com/v1/$photoName/media?maxWidthPx=$PHOTO_WIDTH_PX&key=${BuildConfig.PLACES_API_KEY}"

    private fun execute(url: String, fieldMask: String, body: String): List<JsonObject> {
        val request = Request.Builder()
            .url(url)
            .addHeader("X-Goog-Api-Key", BuildConfig.PLACES_API_KEY)
            .addHeader("X-Goog-FieldMask", fieldMask)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(request).execute().use { response ->
            val responseBody = response.body?.string()
            if (!response.isSuccessful) {
                Log.w(TAG, "$url -> HTTP ${response.code}: ${responseBody?.take(500)}")
                return emptyList()
            }
            return Json.parseToJsonElement(responseBody ?: return emptyList()).jsonObject["places"]
                ?.jsonArray?.mapNotNull { it as? JsonObject } ?: emptyList()
        }
    }

    private fun JsonObject.name(): String? =
        this["displayName"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull

    private fun JsonObject.location(): Location? {
        val location = this["location"]?.jsonObject ?: return null
        val lat = location["latitude"]?.jsonPrimitive?.doubleOrNull ?: return null
        val lng = location["longitude"]?.jsonPrimitive?.doubleOrNull ?: return null
        return Location("places").apply { latitude = lat; longitude = lng }
    }

    private companion object {
        const val TAG = "GooglePlacesFinder"
        const val PHOTO_WIDTH_PX = 320
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

private fun JsonObjectBuilder.putLocationRestriction(here: Location, radiusMeters: Int) {
    putJsonObject("locationRestriction") {
        putJsonObject("circle") {
            putJsonObject("center") {
                put("latitude", here.latitude)
                put("longitude", here.longitude)
            }
            put("radius", radiusMeters.toDouble())
        }
    }
}
