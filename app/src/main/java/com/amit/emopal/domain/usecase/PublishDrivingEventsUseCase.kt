package com.amit.emopal.domain.usecase

import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.perception.AttentionLevel
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.DestinationTracker
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.NearbyPlaceObserver
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.service.AttentionMonitor
import com.amit.emopal.core.Clock
import java.util.Calendar
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Turns raw streams the app already collects into [DrivingEvent]s on the [DrivingEventBus] — see
 * that file for exactly which of the fifteen fire today versus which need a data source (media
 * session metadata, navigation) this app doesn't have.
 *
 * [DrivingEvent.LongSilence] is deliberately not published here: it's a read on
 * [com.amit.emopal.domain.service.InitiativeEngine]'s own "quiet for" decision, which lives in
 * [com.amit.emopal.presentation.home.HomeViewModel]'s conversation loop, not in a raw sensor
 * stream. A second silence timer here would just be two clocks that can disagree; the ViewModel
 * emits it itself at the exact moment it already knows the answer.
 */
class PublishDrivingEventsUseCase @Inject constructor(
    private val bus: DrivingEventBus,
    private val deviceAudio: DeviceAudioState,
    private val nowPlaying: NowPlayingObserver,
    private val destinationTracker: DestinationTracker,
    private val nearbyPlaces: NearbyPlaceObserver,
    private val clock: Clock
) {
    suspend operator fun invoke(
        cabin: Flow<CabinSnapshot>,
        driving: Flow<DrivingState>,
        attention: Flow<AttentionMonitor.Result>,
        region: Flow<String> = emptyFlow()
    ): Unit = coroutineScope {
        launch { watchDrive(driving) }
        launch { watchRegion(driving, region) }
        launch { watchLongDrive(driving) }
        launch { watchPassengers(cabin) }
        launch { watchAttention(attention) }
        launch { watchDeviceAudio() }
        launch { watchNowPlaying() }
        launch { watchDestination() }
        launch { watchNearbyPlaces(driving) }
        launch { watchMealtime(driving) }
    }

    /**
     * [DrivingEvent.Arrived] is read at the exact instant a drive ends, off
     * [DestinationTracker.distanceToDestinationMeters]'s last GPS fix — not a separate stream, so
     * there's no window where the two disagree about where "parked" happened. The tracker is
     * cleared here every time, arrival or not: a destination from a drive that's over shouldn't
     * silently color the next one.
     */
    private suspend fun watchDrive(driving: Flow<DrivingState>) {
        var wasMoving: Boolean? = null
        driving.collect { state ->
            val moving = state is DrivingState.Moving
            if (wasMoving == false && moving) bus.emit(DrivingEvent.DriveStarted)
            if (wasMoving == true && state is DrivingState.Parked) {
                val distance = destinationTracker.distanceToDestinationMeters()
                if (distance != null && distance <= ARRIVE_RADIUS_M) bus.emit(DrivingEvent.Arrived)
                destinationTracker.clear()
                bus.emit(DrivingEvent.DriveEnded)
            }
            wasMoving = moving
        }
    }

    private suspend fun watchPassengers(cabin: Flow<CabinSnapshot>) {
        var lastCount: Int? = null
        cabin.map { it.occupantCount }.distinctUntilChanged().collect { count ->
            val previous = lastCount
            when {
                previous == null -> Unit
                count > previous -> bus.emit(DrivingEvent.PassengerEntered)
                count < previous -> bus.emit(DrivingEvent.PassengerLeft)
            }
            lastCount = count
        }
    }

    /** Low = the level that actually speaks up ([AttentionLevel.EYES_OFF_ROAD]/[AttentionLevel.DROWSY]),
     *  not the earlier, silent [AttentionLevel.GLANCING_AWAY] nudge — that one is cheap and constant
     *  enough on a dash mount that firing a named event for every glance would be noise. */
    private suspend fun watchAttention(attention: Flow<AttentionMonitor.Result>) {
        var wasLow = false
        attention.collect { result ->
            val low = result.track.level == AttentionLevel.EYES_OFF_ROAD ||
                result.track.level == AttentionLevel.DROWSY
            if (low && !wasLow) bus.emit(DrivingEvent.DriverAttentionLow)
            if (!low && wasLow && result.track.level == AttentionLevel.FOCUSED) {
                bus.emit(DrivingEvent.DriverAttentionRecovered)
            }
            wasLow = low
        }
    }

    /**
     * [DeviceAudioState] is a plain synchronous query, not a stream — there's no listener API for
     * either signal without a heavier permission (telephony state) or capability (media session
     * access) this app doesn't ask for. Polling is the honest tradeoff: cheap reads
     * ([android.media.AudioManager.mode]/`isMusicActive`), short enough interval to feel live for
     * something that isn't a safety alert.
     */
    private suspend fun watchDeviceAudio() {
        var wasCallActive = deviceAudio.isCallActive()
        var wasMusicPlaying = deviceAudio.isMusicPlaying()
        while (true) {
            delay(AUDIO_POLL_INTERVAL_MS)
            val callActive = deviceAudio.isCallActive()
            val musicPlaying = deviceAudio.isMusicPlaying()
            if (callActive && !wasCallActive) bus.emit(DrivingEvent.PhoneCallStarted)
            if (!callActive && wasCallActive) bus.emit(DrivingEvent.PhoneCallEnded)
            if (musicPlaying && !wasMusicPlaying) bus.emit(DrivingEvent.MusicStarted)
            if (!musicPlaying && wasMusicPlaying) bus.emit(DrivingEvent.MusicStopped)
            wasCallActive = callActive
            wasMusicPlaying = musicPlaying
        }
    }

    /**
     * A [DrivingEvent.MusicChanged] means a song actually started — a different one, or the same
     * one again from the top. Not every report: Android re-reports the media session whenever the
     * list of apps holding one reshuffles, and that used to read as a change. With YouTube Music
     * paused on "Chaar Kadam" and Myntra's untitled session trading places with it, each flip
     * back counted as the song playing again, and EMO teased "again? seriously?" unprompted
     * about a song nobody was playing (on-device 2026-10-19). So paused and untitled reports are
     * ignored outright — and don't make this forget what was playing — and the same song only
     * counts again once it has played a while and its position is back near the start.
     */
    private suspend fun watchNowPlaying() {
        var lastKey: Pair<String?, String?>? = null
        var lastStartedAt = 0L
        nowPlaying.observe().collect { track ->
            if (track == null || !track.isPlaying) return@collect
            val key = track.title?.let { it to track.artist } ?: return@collect
            val replayed = key == lastKey &&
                track.timestamp - lastStartedAt >= MIN_PLAY_BEFORE_REPLAY_MS &&
                track.positionMs < REPLAY_START_WINDOW_MS
            if (key != lastKey || replayed) {
                bus.emit(DrivingEvent.MusicChanged(track))
                lastKey = key
                lastStartedAt = track.timestamp
            }
        }
    }

    /**
     * Only subscribed while moving — the region observer is the one input here that costs
     * battery — and the first reading after a drive starts is skipped: that's *where we already
     * are*, not somewhere we've entered. Keyed on `isMoving` rather than the raw state so a
     * changing speed reading doesn't restart the subscription every two seconds.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun watchRegion(driving: Flow<DrivingState>, region: Flow<String>) {
        driving.map { it.isMoving }.distinctUntilChanged()
            .flatMapLatest { moving -> if (moving) region.drop(1) else emptyFlow() }
            .collect { name -> bus.emit(DrivingEvent.EnteredRegion(name)) }
    }

    /** One continuous drive (start to park) — a traffic-light stop doesn't reset the clock,
     *  only a real [DrivingState.Parked] does, same edge [watchDrive] uses. */
    private suspend fun watchLongDrive(driving: Flow<DrivingState>) {
        var startedAt: Long? = null
        var nextThreshold = 0
        driving.collect { state ->
            when {
                state is DrivingState.Moving && startedAt == null -> {
                    startedAt = clock.now()
                    nextThreshold = 0
                }
                state is DrivingState.Parked -> startedAt = null
            }
            val since = startedAt ?: return@collect
            val minutes = ((clock.now() - since) / 60_000L).toInt()
            if (nextThreshold < LONG_DRIVE_THRESHOLDS.size && minutes >= LONG_DRIVE_THRESHOLDS[nextThreshold]) {
                bus.emit(DrivingEvent.LongDrive(LONG_DRIVE_THRESHOLDS[nextThreshold]))
                nextThreshold++
            }
        }
    }

    /** Just forwards [DestinationTracker.observeApproaching] — the tracker owns the GPS listener
     *  and the "only once" logic, this is only the bridge onto the event bus. */
    private suspend fun watchDestination() {
        destinationTracker.observeApproaching().collect { bus.emit(DrivingEvent.NavigationApproaching) }
    }

    /** Same moving-only gate as [watchRegion], for the same reason: [NearbyPlaceObserver] pays for
     *  a real API call on every reading, so it isn't subscribed while parked. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun watchNearbyPlaces(driving: Flow<DrivingState>) {
        driving.map { it.isMoving }.distinctUntilChanged()
            .flatMapLatest { moving -> if (moving) nearbyPlaces.observe() else emptyFlow() }
            .collect { place -> bus.emit(DrivingEvent.NearbyPlaceOfInterest(place)) }
    }

    /** Fires at most once per continuous drive, the first moment it's both been a real drive
     *  (not just pulling out of a driveway) and a plausible lunch/dinner hour. Whether there's
     *  actually somewhere good to eat is for the handler to find out — this is only the opening. */
    private suspend fun watchMealtime(driving: Flow<DrivingState>) {
        var startedAt: Long? = null
        var fired = false
        driving.collect { state ->
            when {
                state is DrivingState.Moving && startedAt == null -> {
                    startedAt = clock.now()
                    fired = false
                }
                state is DrivingState.Parked -> startedAt = null
            }
            val since = startedAt ?: return@collect
            val minutes = (clock.now() - since) / 60_000L
            if (!fired && minutes >= MEALTIME_MIN_DRIVE_MINUTES && isMealHour(clock.now())) {
                fired = true
                bus.emit(DrivingEvent.MealtimeReached)
            }
        }
    }

    private fun isMealHour(nowMillis: Long): Boolean {
        val hour = Calendar.getInstance().apply { timeInMillis = nowMillis }.get(Calendar.HOUR_OF_DAY)
        return hour in 12..14 || hour in 19..21
    }

    private companion object {
        const val AUDIO_POLL_INTERVAL_MS = 5_000L
        /** A song has to have played this long before starting over counts as playing again. */
        const val MIN_PLAY_BEFORE_REPLAY_MS = 30_000L
        /** "Back near the start" — position under this after [MIN_PLAY_BEFORE_REPLAY_MS]. */
        const val REPLAY_START_WINDOW_MS = 10_000L
        const val ARRIVE_RADIUS_M = 200
        const val MEALTIME_MIN_DRIVE_MINUTES = 15
        val LONG_DRIVE_THRESHOLDS = listOf(60, 120, 180)
    }
}
