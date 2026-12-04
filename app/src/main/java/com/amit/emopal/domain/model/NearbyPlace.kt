package com.amit.emopal.domain.model

/**
 * A live point of interest EMO noticed on its own, with a real distance — not a [Place] the
 * person named and saved. See [com.amit.emopal.domain.ports.NearbyPlaceFinder]. Distance is
 * metres, straight-line from GPS, not a route length, so it's spoken as "about" a distance,
 * never an exact one.
 */
data class NearbyPlace(val name: String, val category: PlaceCategory, val distanceMeters: Int)

/**
 * One hit from a free-text nearby search — "dhaba", "ATM", "chemist" — see
 * [com.amit.emopal.domain.ports.NearbyPlaceFinder.search]. No [PlaceCategory] here: the driver's
 * own words already said what kind of place they want, there's nothing for EMO to add.
 *
 * Everything after [distanceMeters] is for the [ScreenCard.Places] list, and any of it can be
 * missing — a new shop with no reviews has no [rating], a kiosk has no [photoUrl].
 */
data class NearbyPlaceResult(
    val name: String,
    val distanceMeters: Int,
    val rating: Double? = null,
    val ratingCount: Int? = null,
    val address: String? = null,
    val openNow: Boolean? = null,
    /** Ready to fetch as-is — the key is already in it. */
    val photoUrl: String? = null,
    /** Opens this place in Google Maps. */
    val mapsUrl: String? = null
)

/**
 * What EMO looks out for while driving. [searchType] is the Places API (New) "included type"
 * sent in the request; [noun] is the plain word EMO actually says out loud.
 */
enum class PlaceCategory(val searchType: String, val noun: String) {
    CAFE("cafe", "coffee shop"),
    RESTAURANT("restaurant", "place to eat"),
    TOURIST_ATTRACTION("tourist_attraction", "spot worth seeing"),
    GAS_STATION("gas_station", "petrol pump")
}
