package com.amit.emopal.domain.model

/**
 * Something EMO puts up on screen next to what it says — the photo it just took, the restaurants
 * it found, the route it measured. Speech is still the answer; a card is the "here, look" that
 * goes with it, for whoever's parked or sitting in the passenger seat.
 *
 * Produced only by [com.amit.emopal.domain.usecase.ExecuteCommandUseCase] as part of a tool
 * result, never by the model directly: the model asks for a search, the app decides whether the
 * result is worth a card and whether the car is still enough to show one (see
 * [com.amit.emopal.domain.service.DriveModePolicy.screenCardsAllowed]).
 */
sealed interface ScreenCard {
    /** A `content://` URI from [com.amit.emopal.domain.ports.CaptureController]. */
    data class Photo(val uri: String) : ScreenCard

    data class Places(val query: String, val results: List<NearbyPlaceResult>) : ScreenCard

    /** [destination] is what was asked about, as the person said it — the map shows the route. */
    data class Route(val destination: String, val estimate: TripEstimate) : ScreenCard

    data class WebResults(val query: String, val answer: String, val sources: List<WebSource>) : ScreenCard

    /** An 11-character YouTube video id, played inline — not a search page. */
    data class Video(val videoId: String, val query: String) : ScreenCard
}

data class WebSource(val title: String, val url: String)

/** A grounded web answer — see [com.amit.emopal.domain.ports.WebSearcher]. */
data class WebAnswer(val answer: String, val sources: List<WebSource>)
