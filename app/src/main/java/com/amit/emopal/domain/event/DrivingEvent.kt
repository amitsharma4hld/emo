package com.amit.emopal.domain.event

import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.NowPlayingTrack

/**
 * Everything about the drive worth reacting to, as a closed set — same reasoning as
 * [com.amit.emopal.domain.command.PetCommand]: a named vocabulary is something you can attach
 * behaviour to and audit, where scattered booleans across services are not.
 *
 * Not every event here has a detector wired up yet. [com.amit.emopal.domain.usecase.PublishDrivingEventsUseCase]
 * publishes the ones this app can actually see today — drive/passenger/attention/call/music/
 * location state, all derived from signals it already collects. [MusicChanged] needed one real
 * thing: the Notification Access grant [com.amit.emopal.domain.ports.NowPlayingObserver] uses for
 * real track metadata — the same grant pause/next already borrow a media session for, just
 * finally read instead of discarded. It emits nothing without that grant.
 *
 * [NavigationApproaching] and [Arrived] needed a destination to watch distance to — that's
 * [com.amit.emopal.domain.ports.DestinationTracker], set from whatever EMO itself was last asked
 * to navigate to, never read off another app's notification. [NearbyPlaceOfInterest] needed real
 * POI data with a real distance — [com.amit.emopal.domain.ports.NearbyPlaceFinder] — which a
 * phone doesn't have any way to get for free, unlike [EnteredRegion]'s reverse-geocoded city name.
 *
 * Wire a real source for any of these and this list doesn't change — only the publisher does.
 */
sealed interface DrivingEvent {
    data object DriveStarted : DrivingEvent
    data object DriveEnded : DrivingEvent

    data object PassengerEntered : DrivingEvent
    data object PassengerLeft : DrivingEvent

    data object MusicStarted : DrivingEvent
    data class MusicChanged(val track: NowPlayingTrack) : DrivingEvent
    data object MusicStopped : DrivingEvent

    /** Fires once EMO starts tracking a geocodable destination — see [com.amit.emopal.domain.ports.DestinationTracker]. */
    data object NavigationStarted : DrivingEvent
    /** Fires once, when GPS distance to the tracked destination drops under the "almost there" radius. */
    data object NavigationApproaching : DrivingEvent

    data object LongSilence : DrivingEvent

    data object DriverAttentionLow : DrivingEvent
    data object DriverAttentionRecovered : DrivingEvent

    data object PhoneCallStarted : DrivingEvent
    data object PhoneCallEnded : DrivingEvent

    /** Parked within arriving distance of the tracked destination — fires alongside [DriveEnded],
     *  not instead of it, so anything already reacting to every stop keeps working unchanged. */
    data object Arrived : DrivingEvent

    /** Coarse location: the city/town changed while moving — see [com.amit.emopal.domain.ports.RegionObserver]. */
    data class EnteredRegion(val name: String) : DrivingEvent
    /** Fired once at each of a few thresholds (60, 120, 180 minutes) of one continuous drive. */
    data class LongDrive(val minutes: Int) : DrivingEvent
    /** A notable place EMO noticed nearby while driving — see [com.amit.emopal.domain.ports.NearbyPlaceObserver]. */
    data class NearbyPlaceOfInterest(val place: NearbyPlace) : DrivingEvent
    /** It's roughly a meal hour and this drive has gone on a while — the opening for "want me to
     *  find somewhere to eat?", not the offer itself. Fires at most once per drive. */
    data object MealtimeReached : DrivingEvent
}
