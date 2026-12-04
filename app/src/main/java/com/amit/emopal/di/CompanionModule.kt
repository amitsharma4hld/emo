package com.amit.emopal.di

import com.amit.emopal.data.ai.ConversationEngineRouter
import com.amit.emopal.data.ai.GeminiWebSearcher
import com.amit.emopal.data.capture.CameraXCaptureController
import com.amit.emopal.data.identity.FaceEmbedderImpl
import com.amit.emopal.data.identity.MediaPipeCabinIdentityPerception
import com.amit.emopal.data.local.SharedPreferencesProactiveStateStore
import com.amit.emopal.data.media.AndroidDeviceAudioState
import com.amit.emopal.data.media.AndroidSpeechOutput
import com.amit.emopal.data.media.SystemMediaControls
import com.amit.emopal.data.media.SystemNowPlayingObserver
import com.amit.emopal.data.perception.MediaPipeCabinPerception
import com.amit.emopal.data.device.AndroidCalendarWriter
import com.amit.emopal.data.device.AndroidClockActions
import com.amit.emopal.data.device.AndroidContactDirectory
import com.amit.emopal.data.device.AndroidPhoneDialer
import com.amit.emopal.data.device.NotificationMessageInbox
import com.amit.emopal.data.navigation.IntentNavigationLauncher
import com.amit.emopal.data.places.AmbientNearbyPlaceObserver
import com.amit.emopal.data.places.GooglePlacesNearbyFinder
import com.amit.emopal.data.places.GoogleRoutesTripEstimator
import com.amit.emopal.data.repository.CabinMemberRepositoryImpl
import com.amit.emopal.data.repository.CarMemoryImpl
import com.amit.emopal.data.repository.CompanionJournalImpl
import com.amit.emopal.data.repository.PlaceMemoryImpl
import com.amit.emopal.data.repository.MemoryStoreImpl
import com.amit.emopal.data.repository.TrackPreferencesImpl
import com.amit.emopal.data.vehicle.AndroidCarConnectionState
import com.amit.emopal.data.vehicle.AndroidConnectedCarDetector
import com.amit.emopal.data.vehicle.FusedVehicleStateProvider
import com.amit.emopal.data.vehicle.GeocoderRegionObserver
import com.amit.emopal.data.vehicle.GeocodingDestinationTracker
import com.amit.emopal.data.wakeword.SherpaWakeWordDetector
import com.amit.emopal.domain.ports.CabinIdentityPerception
import com.amit.emopal.domain.ports.CabinMemberRepository
import com.amit.emopal.domain.ports.CabinPerception
import com.amit.emopal.domain.ports.CarConnectionState
import com.amit.emopal.domain.ports.CarMemory
import com.amit.emopal.domain.ports.CompanionJournal
import com.amit.emopal.domain.ports.CaptureController
import com.amit.emopal.domain.ports.ConnectedCarDetector
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.DestinationTracker
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.FaceEmbedder
import com.amit.emopal.domain.ports.MediaControls
import com.amit.emopal.domain.ports.MemoryStore
import com.amit.emopal.domain.ports.CalendarWriter
import com.amit.emopal.domain.ports.ClockActions
import com.amit.emopal.domain.ports.ContactDirectory
import com.amit.emopal.domain.ports.MessageInbox
import com.amit.emopal.domain.ports.NavigationLauncher
import com.amit.emopal.domain.ports.PhoneDialer
import com.amit.emopal.domain.ports.NearbyPlaceFinder
import com.amit.emopal.domain.ports.NearbyPlaceObserver
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.ports.PlaceMemory
import com.amit.emopal.domain.ports.RegionObserver
import com.amit.emopal.domain.ports.ReminderScheduler
import com.amit.emopal.domain.ports.TrackPreferences
import com.amit.emopal.domain.ports.TripEstimator
import com.amit.emopal.domain.ports.WebSearcher
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.ports.SpeechOutput
import com.amit.emopal.domain.ports.VehicleStateProvider
import com.amit.emopal.domain.ports.WakeWordDetector
import com.amit.emopal.service.WorkManagerReminderScheduler
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * One module binds every port. Swapping Gemini for a different provider, or CameraX for a car's
 * own driver-monitoring camera, is a one-line change here — that's the return on declaring the
 * ports in the domain rather than letting the ViewModel import Firebase directly.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class CompanionModule {

    @Binds @Singleton
    abstract fun bindConversationEngine(impl: ConversationEngineRouter): ConversationEngine

    @Binds @Singleton
    abstract fun bindCabinPerception(impl: MediaPipeCabinPerception): CabinPerception

    @Binds @Singleton
    abstract fun bindVehicleState(impl: FusedVehicleStateProvider): VehicleStateProvider

    @Binds @Singleton
    abstract fun bindMediaControls(impl: SystemMediaControls): MediaControls

    @Binds @Singleton
    abstract fun bindCaptureController(impl: CameraXCaptureController): CaptureController

    @Binds @Singleton
    abstract fun bindSpeechOutput(impl: AndroidSpeechOutput): SpeechOutput

    @Binds @Singleton
    abstract fun bindWakeWordDetector(impl: SherpaWakeWordDetector): WakeWordDetector

    @Binds @Singleton
    abstract fun bindDeviceAudioState(impl: AndroidDeviceAudioState): DeviceAudioState

    @Binds @Singleton
    abstract fun bindProactiveStateStore(impl: SharedPreferencesProactiveStateStore): ProactiveStateStore

    @Binds @Singleton
    abstract fun bindMemoryStore(impl: MemoryStoreImpl): MemoryStore

    @Binds @Singleton
    abstract fun bindNowPlayingObserver(impl: SystemNowPlayingObserver): NowPlayingObserver

    @Binds @Singleton
    abstract fun bindTrackPreferences(impl: TrackPreferencesImpl): TrackPreferences

    @Binds @Singleton
    abstract fun bindCarMemory(impl: CarMemoryImpl): CarMemory

    @Binds @Singleton
    abstract fun bindCarConnectionState(impl: AndroidCarConnectionState): CarConnectionState

    @Binds @Singleton
    abstract fun bindConnectedCarDetector(impl: AndroidConnectedCarDetector): ConnectedCarDetector

    @Binds @Singleton
    abstract fun bindCompanionJournal(impl: CompanionJournalImpl): CompanionJournal

    @Binds @Singleton
    abstract fun bindPlaceMemory(impl: PlaceMemoryImpl): PlaceMemory

    @Binds @Singleton
    abstract fun bindNavigationLauncher(impl: IntentNavigationLauncher): NavigationLauncher

    @Binds @Singleton
    abstract fun bindRegionObserver(impl: GeocoderRegionObserver): RegionObserver

    @Binds @Singleton
    abstract fun bindReminderScheduler(impl: WorkManagerReminderScheduler): ReminderScheduler

    @Binds @Singleton
    abstract fun bindContactDirectory(impl: AndroidContactDirectory): ContactDirectory

    @Binds @Singleton
    abstract fun bindPhoneDialer(impl: AndroidPhoneDialer): PhoneDialer

    @Binds @Singleton
    abstract fun bindMessageInbox(impl: NotificationMessageInbox): MessageInbox

    @Binds @Singleton
    abstract fun bindClockActions(impl: AndroidClockActions): ClockActions

    @Binds @Singleton
    abstract fun bindCalendarWriter(impl: AndroidCalendarWriter): CalendarWriter

    @Binds @Singleton
    abstract fun bindNearbyPlaceFinder(impl: GooglePlacesNearbyFinder): NearbyPlaceFinder

    @Binds @Singleton
    abstract fun bindNearbyPlaceObserver(impl: AmbientNearbyPlaceObserver): NearbyPlaceObserver

    @Binds @Singleton
    abstract fun bindDestinationTracker(impl: GeocodingDestinationTracker): DestinationTracker

    @Binds @Singleton
    abstract fun bindTripEstimator(impl: GoogleRoutesTripEstimator): TripEstimator

    @Binds @Singleton
    abstract fun bindWebSearcher(impl: GeminiWebSearcher): WebSearcher

    @Binds @Singleton
    abstract fun bindCabinMemberRepository(impl: CabinMemberRepositoryImpl): CabinMemberRepository

    @Binds @Singleton
    abstract fun bindFaceEmbedder(impl: FaceEmbedderImpl): FaceEmbedder

    @Binds @Singleton
    abstract fun bindCabinIdentityPerception(impl: MediaPipeCabinIdentityPerception): CabinIdentityPerception
}
