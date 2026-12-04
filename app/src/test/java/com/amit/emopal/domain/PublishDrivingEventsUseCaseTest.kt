package com.amit.emopal.domain

import app.cash.turbine.test
import com.amit.emopal.core.Clock
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.perception.AttentionLevel
import com.amit.emopal.domain.perception.AttentionTrack
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.FaceSignal
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.NowPlayingTrack
import com.amit.emopal.domain.ports.DestinationTracker
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.NearbyPlaceObserver
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.service.AttentionMonitor
import com.amit.emopal.domain.usecase.PublishDrivingEventsUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PublishDrivingEventsUseCaseTest {

    private val bus = DrivingEventBus()
    private val audio = FakeDeviceAudioState()
    private val nowPlayingTrack = MutableStateFlow<NowPlayingTrack?>(null)
    private val nowPlaying = FakeNowPlayingObserver(nowPlayingTrack)
    private val destinationTracker = FakeDestinationTracker()
    private val nearbyPlaces = FakeNearbyPlaceObserver()
    private val clock = object : Clock { override fun now() = 0L }
    private val publish = PublishDrivingEventsUseCase(bus, audio, nowPlaying, destinationTracker, nearbyPlaces, clock)

    private val driving = MutableStateFlow<DrivingState>(DrivingState.Parked)
    private val cabin = MutableStateFlow(CabinSnapshot.empty(0L))
    private val attention = MutableStateFlow(AttentionMonitor.Result(AttentionTrack(), null))

    @Test
    fun `moving after parked fires DriveStarted, parking again fires DriveEnded`() = runTest {
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            driving.value = DrivingState.Moving(40f)
            assertEquals(DrivingEvent.DriveStarted, awaitItem())

            driving.value = DrivingState.Parked
            assertEquals(DrivingEvent.DriveEnded, awaitItem())
        }
    }

    @Test
    fun `an unresolved GPS fix on its own never counts as a drive starting`() = runTest {
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            driving.value = DrivingState.Unknown
            driving.value = DrivingState.Moving(40f)
            // Unknown never set wasMoving = true, so this is still the first real "moving" —
            // DriveStarted, not silence.
            assertEquals(DrivingEvent.DriveStarted, awaitItem())
        }
    }

    @Test
    fun `occupant count rising and falling fires passenger entered and left`() = runTest {
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            cabin.value = CabinSnapshot(0L, faces = emptyList())
            cabin.value = CabinSnapshot(1L, faces = listOf(driverFace(), driverFace()))
            assertEquals(DrivingEvent.PassengerEntered, awaitItem())

            cabin.value = CabinSnapshot(2L, faces = listOf(driverFace()))
            assertEquals(DrivingEvent.PassengerLeft, awaitItem())
        }
    }

    @Test
    fun `attention dropping to eyes-off-road fires low, recovering to focused fires recovered`() = runTest {
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            attention.value = AttentionMonitor.Result(AttentionTrack(level = AttentionLevel.EYES_OFF_ROAD), null)
            assertEquals(DrivingEvent.DriverAttentionLow, awaitItem())

            // Passing back through GLANCING_AWAY on the way down shouldn't fire Recovered early.
            attention.value = AttentionMonitor.Result(AttentionTrack(level = AttentionLevel.GLANCING_AWAY), null)
            attention.value = AttentionMonitor.Result(AttentionTrack(level = AttentionLevel.FOCUSED), null)
            assertEquals(DrivingEvent.DriverAttentionRecovered, awaitItem())
        }
    }

    @Test
    fun `a resolvable track title change fires MusicChanged`() = runTest {
        // Same coroutineScope, same runCurrent() pump as every other test here — it starts all
        // five launches, including watchNowPlaying, not just the ones a given test happens to
        // exercise; no second pump needed for the new watcher.
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            val track = NowPlayingTrack("Kesariya", "Arijit Singh", isPlaying = true, packageName = "x", timestamp = 0L)
            nowPlayingTrack.value = track
            assertEquals(DrivingEvent.MusicChanged(track), awaitItem())
        }
    }

    @Test
    fun `a paused track, and sessions reshuffling around it, never count as the song playing again`() = runTest {
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            val playing = NowPlayingTrack("Chaar Kadam", "Shaan", isPlaying = true, packageName = "yt", timestamp = 0L, positionMs = 1_000L)
            nowPlayingTrack.value = playing
            assertEquals(DrivingEvent.MusicChanged(playing), awaitItem())

            // Paused, then an untitled session on top, then the same song reported again —
            // the flip-flop seen on-device. None of it is the song starting over.
            nowPlayingTrack.value = playing.copy(isPlaying = false, timestamp = 60_000L, positionMs = 4_000L)
            nowPlayingTrack.value = NowPlayingTrack(null, null, isPlaying = false, packageName = "myntra", timestamp = 61_000L)
            nowPlayingTrack.value = playing.copy(isPlaying = false, timestamp = 62_000L, positionMs = 4_000L)
            // Playing again mid-song, as after a resume — still not a restart.
            nowPlayingTrack.value = playing.copy(timestamp = 63_000L, positionMs = 64_000L)
            expectNoEvents()
        }
    }

    @Test
    fun `the same song starting over after playing a while does count again`() = runTest {
        backgroundScope.launch { publish(cabin, driving, attention) }
        runCurrent()

        bus.events.test(timeout = 10.seconds) {
            val first = NowPlayingTrack("Chaar Kadam", "Shaan", isPlaying = true, packageName = "yt", timestamp = 0L, positionMs = 0L)
            nowPlayingTrack.value = first
            assertEquals(DrivingEvent.MusicChanged(first), awaitItem())

            val again = first.copy(timestamp = 200_000L, positionMs = 2_000L)
            nowPlayingTrack.value = again
            assertEquals(DrivingEvent.MusicChanged(again), awaitItem())
        }
    }

    private fun driverFace() = FaceSignal(
        zone = OccupantZone.DRIVER,
        trackingId = 0,
        eyesOpen = 1f,
        smile = 0f,
        tongueOut = 0f,
        headYawDegrees = 0f,
        headPitchDegrees = 0f,
        timestamp = 0L
    )

    private class FakeDestinationTracker : DestinationTracker {
        var lastDestination: String? = null
        override suspend fun setDestination(destination: String) { lastDestination = destination }
        override fun clear() { lastDestination = null }
        override fun observeApproaching(): Flow<Unit> = emptyFlow()
        override fun distanceToDestinationMeters(): Int? = null
    }

    private class FakeNearbyPlaceObserver : NearbyPlaceObserver {
        override fun observe(): Flow<NearbyPlace> = emptyFlow()
    }

    private class FakeDeviceAudioState : DeviceAudioState {
        override fun isCallActive(): Boolean = false
        override fun isMusicPlaying(): Boolean = false
    }

    private class FakeNowPlayingObserver(
        private val track: MutableStateFlow<NowPlayingTrack?>
    ) : NowPlayingObserver {
        override fun observe() = track
        override suspend fun current(): NowPlayingTrack? = track.value
        override fun hasAccess(): Boolean = true
    }
}
