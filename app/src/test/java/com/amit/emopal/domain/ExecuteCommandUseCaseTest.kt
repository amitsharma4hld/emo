package com.amit.emopal.domain

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.command.CommandResult
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.model.Achievement
import com.amit.emopal.domain.model.Car
import com.amit.emopal.domain.model.ContactMatch
import com.amit.emopal.domain.model.IncomingMessage
import com.amit.emopal.domain.model.LocalStart
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.CompanionStats
import com.amit.emopal.domain.model.GameKind
import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.model.MemoryFact
import com.amit.emopal.domain.model.NearbyPlace
import com.amit.emopal.domain.model.NearbyPlaceResult
import com.amit.emopal.domain.model.NowPlayingTrack
import com.amit.emopal.domain.model.Person
import com.amit.emopal.domain.model.Place
import com.amit.emopal.domain.model.PlaceCategory
import com.amit.emopal.domain.model.RoundWinner
import com.amit.emopal.domain.model.ScreenCard
import com.amit.emopal.domain.model.WebAnswer
import com.amit.emopal.domain.model.WebSource
import com.amit.emopal.domain.model.SystemSettingsRequest
import com.amit.emopal.domain.model.TripEstimate
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.CalendarWriter
import com.amit.emopal.domain.ports.CarMemory
import com.amit.emopal.domain.ports.ClockActions
import com.amit.emopal.domain.ports.ContactDirectory
import com.amit.emopal.domain.ports.MessageInbox
import com.amit.emopal.domain.ports.PhoneDialer
import com.amit.emopal.domain.ports.CompanionJournal
import com.amit.emopal.domain.ports.CaptureController
import com.amit.emopal.domain.ports.DestinationTracker
import com.amit.emopal.domain.ports.MediaControls
import com.amit.emopal.domain.ports.MemoryStore
import com.amit.emopal.domain.ports.NavigationLauncher
import com.amit.emopal.domain.ports.NearbyPlaceFinder
import com.amit.emopal.domain.ports.PlaceMemory
import com.amit.emopal.domain.ports.ReminderScheduler
import com.amit.emopal.domain.ports.TripEstimator
import com.amit.emopal.domain.ports.WebSearcher
import com.amit.emopal.domain.ports.UnlockedAchievement
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.ports.TrackPreference
import com.amit.emopal.domain.ports.TrackPreferences
import com.amit.emopal.domain.service.DriveModePolicy
import com.amit.emopal.domain.service.EmoBrain
import com.amit.emopal.domain.service.GameController
import com.amit.emopal.domain.service.MuteController
import com.amit.emopal.domain.service.PassengerPlayController
import com.amit.emopal.domain.service.PendingCarIdentification
import com.amit.emopal.domain.service.PendingMusicRequest
import com.amit.emopal.domain.service.PendingPhoneAction
import com.amit.emopal.domain.service.PersonaController
import com.amit.emopal.domain.service.RelationshipTracker
import com.amit.emopal.domain.service.WatchController
import com.amit.emopal.domain.usecase.ExecuteCommandUseCase
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExecuteCommandUseCaseTest {

    private lateinit var media: FakeMediaControls
    private lateinit var nowPlaying: FakeNowPlayingObserver
    private lateinit var trackPreferences: FakeTrackPreferences
    private lateinit var proactiveState: FakeProactiveStateStore
    private lateinit var carMemory: FakeCarMemory
    private lateinit var pendingCarIdentification: PendingCarIdentification
    private lateinit var gameController: GameController
    private lateinit var personaController: PersonaController
    private lateinit var journal: FakeCompanionJournal
    private lateinit var navigation: FakeNavigationLauncher
    private lateinit var destinationTracker: FakeDestinationTracker
    private lateinit var nearbyPlaceFinder: FakeNearbyPlaceFinder
    private lateinit var tripEstimator: FakeTripEstimator
    private lateinit var places: FakePlaceMemory
    private lateinit var reminders: FakeReminderScheduler
    private lateinit var memory: FakeMemoryStore
    private lateinit var capture: FakeCaptureController
    private lateinit var contacts: FakeContactDirectory
    private lateinit var dialer: FakePhoneDialer
    private lateinit var inbox: FakeMessageInbox
    private lateinit var calendar: FakeCalendarWriter
    private lateinit var webSearcher: FakeWebSearcher
    private lateinit var execute: ExecuteCommandUseCase
    private var now = 0L

    private val driving = DrivingState.Parked
    private val cabin = CabinSnapshot.empty(0L)

    @Before
    fun setUp() {
        media = FakeMediaControls()
        nowPlaying = FakeNowPlayingObserver()
        trackPreferences = FakeTrackPreferences()
        proactiveState = FakeProactiveStateStore()
        carMemory = FakeCarMemory()
        now = 0L
        val clock = object : Clock { override fun now() = this@ExecuteCommandUseCaseTest.now }
        contacts = FakeContactDirectory()
        dialer = FakePhoneDialer()
        inbox = FakeMessageInbox()
        calendar = FakeCalendarWriter()
        pendingCarIdentification = PendingCarIdentification(clock)
        gameController = GameController(clock)
        personaController = PersonaController(proactiveState)
        journal = FakeCompanionJournal()
        navigation = FakeNavigationLauncher()
        destinationTracker = FakeDestinationTracker()
        nearbyPlaceFinder = FakeNearbyPlaceFinder()
        tripEstimator = FakeTripEstimator()
        places = FakePlaceMemory()
        reminders = FakeReminderScheduler()
        memory = FakeMemoryStore()
        capture = FakeCaptureController()
        webSearcher = FakeWebSearcher()
        execute = ExecuteCommandUseCase(
            media = media,
            capture = capture,
            policy = DriveModePolicy(),
            muteController = MuteController(clock, proactiveState),
            watchController = WatchController(clock),
            passengerPlay = PassengerPlayController(clock),
            memory = memory,
            emoBrain = EmoBrain(clock),
            nowPlaying = nowPlaying,
            trackPreferences = trackPreferences,
            proactiveState = proactiveState,
            pendingMusicRequest = PendingMusicRequest(clock),
            gameController = gameController,
            personaController = personaController,
            navigation = navigation,
            destinationTracker = destinationTracker,
            nearbyPlaceFinder = nearbyPlaceFinder,
            tripEstimator = tripEstimator,
            places = places,
            reminders = reminders,
            relationship = RelationshipTracker(journal, clock, TimeZone.getTimeZone("Asia/Kolkata")),
            carMemory = carMemory,
            pendingCarIdentification = pendingCarIdentification,
            contacts = contacts,
            dialer = dialer,
            inbox = inbox,
            clockActions = FakeClockActions(),
            calendar = calendar,
            pendingPhoneAction = PendingPhoneAction(clock),
            identity = object : com.amit.emopal.domain.ports.CabinIdentityPerception {
                override fun observe() = kotlinx.coroutines.flow.flowOf(com.amit.emopal.domain.identity.CabinIdentitySnapshot.empty(0L))
                override suspend fun start() {}
                override suspend fun stop() {}
                override suspend fun identifyNow() = com.amit.emopal.domain.identity.CabinIdentitySnapshot.empty(0L)
            },
            webSearcher = webSearcher,
            clock = clock
        )
    }

    @Test
    fun `callContact never dials on its own — only after confirmPhoneAction`() = runBlocking {
        contacts.matches = listOf(ContactMatch("Rahul Sharma", "+919800000000", "Mobile"))

        val found = execute(PetCommand.CallContact("Rahul"), driving, cabin)
        assertTrue(found is CommandResult.Done)
        assertNull(dialer.called)

        val confirmed = execute(PetCommand.ConfirmPhoneAction, driving, cabin)
        assertTrue(confirmed is CommandResult.Done)
        assertEquals("+919800000000", dialer.called)
    }

    @Test
    fun `confirmPhoneAction with nothing pending does nothing`() = runBlocking {
        val result = execute(PetCommand.ConfirmPhoneAction, driving, cabin)
        assertTrue(result is CommandResult.Failed)
        assertNull(dialer.called)
    }

    @Test
    fun `a stale confirmation doesn't place the call`() = runBlocking {
        contacts.matches = listOf(ContactMatch("Rahul Sharma", "+919800000000", null))
        execute(PetCommand.CallContact("Rahul"), driving, cabin)
        now += 5 * 60_000L

        val result = execute(PetCommand.ConfirmPhoneAction, driving, cabin)
        assertTrue(result is CommandResult.Failed)
        assertNull(dialer.called)
    }

    @Test
    fun `ambiguous contact asks which one and queues nothing`() = runBlocking {
        contacts.matches = listOf(
            ContactMatch("Rahul Sharma", "1", null),
            ContactMatch("Rahul Verma", "2", null)
        )
        val result = execute(PetCommand.CallContact("Rahul"), driving, cabin)
        assertTrue((result as CommandResult.Done).speakBack.contains("Rahul Verma"))

        execute(PetCommand.ConfirmPhoneAction, driving, cabin)
        assertNull(dialer.called)
    }

    @Test
    fun `an exact full-name match wins over partial ones`() = runBlocking {
        contacts.matches = listOf(
            ContactMatch("Rahul", "1", null),
            ContactMatch("Rahul Verma", "2", null)
        )
        execute(PetCommand.CallContact("rahul"), driving, cabin)
        execute(PetCommand.ConfirmPhoneAction, driving, cabin)
        assertEquals("1", dialer.called)
    }

    @Test
    fun `callContact without permissions asks for them`() = runBlocking {
        contacts.access = false
        val result = execute(PetCommand.CallContact("Rahul"), driving, cabin)
        assertEquals(SystemSettingsRequest.PHONE_PERMISSIONS, (result as CommandResult.Done).systemSettingsRequest)
    }

    @Test
    fun `replyToMessage sends only after confirmation, to the latest message`() = runBlocking {
        inbox.messages = listOf(
            IncomingMessage("k2", "Rahul", "where are you", "WhatsApp", 2L),
            IncomingMessage("k1", "Rahul", "hi", "WhatsApp", 1L)
        )
        execute(PetCommand.ReplyToMessage("rahul", "10 min"), driving, cabin)
        assertTrue(inbox.sent.isEmpty())

        execute(PetCommand.ConfirmPhoneAction, driving, cabin)
        assertEquals(listOf("k2" to "10 min"), inbox.sent)
    }

    @Test
    fun `replyToMessage with no message from them fails`() = runBlocking {
        val result = execute(PetCommand.ReplyToMessage("Rahul", "ok"), driving, cabin)
        assertTrue(result is CommandResult.Failed)
    }

    @Test
    fun `addCalendarEvent without permission asks, with it writes`() = runBlocking {
        val start = LocalStart(2026, 10, 10, 15, 0)
        calendar.access = false
        val asked = execute(PetCommand.AddCalendarEvent("Dentist", start, 60), driving, cabin)
        assertEquals(SystemSettingsRequest.CALENDAR_PERMISSIONS, (asked as CommandResult.Done).systemSettingsRequest)
        assertTrue(calendar.added.isEmpty())

        calendar.access = true
        execute(PetCommand.AddCalendarEvent("Dentist", start, 60), driving, cabin)
        assertEquals(listOf("Dentist" to start), calendar.added)
    }

    @Test
    fun `pauseMedia without notification access explains once, then falls through`() = runBlocking {
        nowPlaying.hasAccessValue = false

        val first = execute(PetCommand.PauseMedia, driving, cabin)
        assertTrue(first is CommandResult.Done)
        assertEquals(SystemSettingsRequest.NOTIFICATION_ACCESS, (first as CommandResult.Done).systemSettingsRequest)
        assertTrue(!media.pauseCalled)

        val second = execute(PetCommand.PauseMedia, driving, cabin)
        assertTrue(second is CommandResult.Done)
        assertNull((second as CommandResult.Done).systemSettingsRequest)
        assertTrue(media.pauseCalled)
    }

    @Test
    fun `pauseMedia with access already granted never asks`() = runBlocking {
        nowPlaying.hasAccessValue = true

        val result = execute(PetCommand.PauseMedia, driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertNull((result as CommandResult.Done).systemSettingsRequest)
        assertTrue(media.pauseCalled)
    }

    @Test
    fun `playMyUsual with no history asks what they'd like instead`() = runBlocking {
        nowPlaying.hasAccessValue = true

        val result = execute(PetCommand.PlayMyUsual, driving, cabin)
        assertTrue(result is CommandResult.Failed)
    }

    @Test
    fun `playMyUsual with a remembered preference replays its query`() = runBlocking {
        nowPlaying.hasAccessValue = true
        trackPreferences.usualValue = TrackPreference("Kesariya", "Arijit Singh", "Kesariya Arijit Singh")

        val result = execute(PetCommand.PlayMyUsual, driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertEquals("Kesariya Arijit Singh", media.lastPlayMusicQuery)
    }

    @Test
    fun `dislikeCurrentSong remembers the currently playing track and skips`() = runBlocking {
        nowPlaying.hasAccessValue = true
        nowPlaying.currentValue = NowPlayingTrack("Bad Song", "Someone", isPlaying = true, packageName = "x", timestamp = 0L)

        val result = execute(PetCommand.DislikeCurrentSong, driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertEquals("Bad Song" to "Someone", trackPreferences.dislikedCalls.single())
        assertTrue(media.nextCalled)
    }

    @Test
    fun `dislikeCurrentSong with nothing resolvable still skips, remembers nothing`() = runBlocking {
        nowPlaying.hasAccessValue = true
        nowPlaying.currentValue = null

        val result = execute(PetCommand.DislikeCurrentSong, driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertTrue(trackPreferences.dislikedCalls.isEmpty())
        assertTrue(media.nextCalled)
    }

    @Test
    fun `nameThisCar with a pending address persists it`() = runBlocking {
        pendingCarIdentification.set("AA:BB:CC:DD:EE:FF")

        val result = execute(PetCommand.NameThisCar("my Swift"), driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertEquals("AA:BB:CC:DD:EE:FF" to "my Swift", carMemory.rememberedCalls.single())
    }

    @Test
    fun `nameThisCar with no pending address is a harmless no-op`() = runBlocking {
        val result = execute(PetCommand.NameThisCar("my Swift"), driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertTrue(carMemory.rememberedCalls.isEmpty())
    }

    @Test
    fun `startGame opens a session, returns hosting rules and counts as a game`() = runBlocking {
        val result = execute(PetCommand.StartGame(GameKind.TRIVIA, "Bollywood"), driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertTrue((result as CommandResult.Done).speakBack.contains("Bollywood"))
        assertTrue(result.speakBack.contains(GameKind.TRIVIA.hostRules))
        assertEquals(GameKind.TRIVIA, gameController.current.value?.kind)
        assertEquals(1, journal.statsValue.games)
    }

    @Test
    fun `recordRound keeps the tally and endGame reports it`() = runBlocking {
        execute(PetCommand.StartGame(GameKind.TRIVIA, null), driving, cabin)
        execute(PetCommand.RecordRound(RoundWinner.HUMAN), driving, cabin)
        execute(PetCommand.RecordRound(RoundWinner.EMO), driving, cabin)
        execute(PetCommand.RecordRound(RoundWinner.HUMAN), driving, cabin)
        assertEquals(3, journal.statsValue.triviaRounds)

        val end = execute(PetCommand.EndGame, driving, cabin)
        assertTrue((end as CommandResult.Done).speakBack.contains("you 2, me 1, over 3 rounds"))
        assertNull(gameController.current.value)
    }

    @Test
    fun `recordRound with no game running is refused, not crashed`() = runBlocking {
        val result = execute(PetCommand.RecordRound(RoundWinner.HUMAN), driving, cabin)
        assertTrue(result is CommandResult.Failed)
    }

    @Test
    fun `setPersona persists and road trip counts as a milestone`() = runBlocking {
        execute(PetCommand.SetPersona(DrivePersona.ROAD_TRIP), driving, cabin)
        assertEquals(DrivePersona.ROAD_TRIP, proactiveState.persona())
        assertEquals(1, journal.statsValue.roadTrips)
        execute(PetCommand.SetPersona(DrivePersona.FOCUS), driving, cabin)
        assertEquals(DrivePersona.FOCUS, personaController.current())
    }

    @Test
    fun `navigateTo home without a saved place asks for the address instead of searching`() = runBlocking {
        val result = execute(PetCommand.NavigateTo("home"), driving, cabin)
        assertTrue(result is CommandResult.Failed)
        assertNull(navigation.lastDestination)
    }

    @Test
    fun `navigateTo resolves a saved place to its address`() = runBlocking {
        execute(PetCommand.SavePlace("Home", "12 Sector 45, Gurgaon"), driving, cabin)
        val result = execute(PetCommand.NavigateTo("home"), driving, cabin)
        assertTrue(result is CommandResult.Done)
        assertEquals("12 Sector 45, Gurgaon", navigation.lastDestination)
    }

    @Test
    fun `navigateTo passes an unknown town straight through`() = runBlocking {
        execute(PetCommand.NavigateTo("Haldwani"), driving, cabin)
        assertEquals("Haldwani", navigation.lastDestination)
    }

    @Test
    fun `setReminder schedules with the note`() = runBlocking {
        execute(PetCommand.SetReminder(20, "call Rahul"), driving, cabin)
        assertEquals(20 to "call Rahul", reminders.scheduled.single())
    }

    @Test
    fun `forget reports how many memories went`() = runBlocking {
        execute(PetCommand.RememberPreference(MemoryCategory.GENERAL, "working on a resume project"), driving, cabin)
        execute(PetCommand.RememberPreference(MemoryCategory.MUSIC, "likes Arijit Singh"), driving, cabin)
        val result = execute(PetCommand.Forget("project"), driving, cabin)
        assertTrue((result as CommandResult.Done).speakBack.contains("1 thing"))
        assertEquals(listOf("likes Arijit Singh"), memory.preferences.map { it.fact })
    }

    @Test
    fun `showPhoto with nothing taken yet is refused, not crashed`() = runBlocking {
        val result = execute(PetCommand.ShowLastPhoto, driving, cabin)
        assertTrue(result is CommandResult.Failed)
    }

    @Test
    fun `showPhoto after takePhoto returns the saved uri`() = runBlocking {
        execute(PetCommand.TakePhoto(note = null), driving, cabin)
        val result = execute(PetCommand.ShowLastPhoto, driving, cabin)
        assertEquals(ScreenCard.Photo("photo"), (result as CommandResult.Done).card)
    }

    @Test
    fun `estimateTrip parked puts the route on screen`() = runBlocking {
        tripEstimator.estimateValue = TripEstimate(273.0, 225)
        val result = execute(PetCommand.EstimateTrip("Jaipur"), driving, cabin) as CommandResult.Done
        assertEquals(ScreenCard.Route("Jaipur", TripEstimate(273.0, 225)), result.card)
        assertTrue(result.speakBack.contains("273.0 kilometers"))
    }

    @Test
    fun `no card while moving — the spoken answer is unchanged`() = runBlocking {
        tripEstimator.estimateValue = TripEstimate(273.0, 225)
        val result = execute(PetCommand.EstimateTrip("Jaipur"), DrivingState.Moving(50f), cabin) as CommandResult.Done
        assertNull(result.card)
        assertTrue(result.speakBack.contains("273.0 kilometers"))
        assertTrue(!result.speakBack.contains("on screen"))
    }

    @Test
    fun `takePhoto while moving still saves, but shows nothing`() = runBlocking {
        val result = execute(PetCommand.TakePhoto(note = null), DrivingState.Moving(5f), cabin) as CommandResult.Done
        assertNull(result.card)
        assertEquals("photo", capture.lastPhoto)
    }

    @Test
    fun `no card when cards are turned off in Settings`() = runBlocking {
        proactiveState.setScreenCardsEnabled(false)
        tripEstimator.estimateValue = TripEstimate(10.0, 20)
        val result = execute(PetCommand.ShowMap("airport"), driving, cabin) as CommandResult.Done
        assertNull(result.card)
        assertTrue(result.speakBack.contains("turned off in Settings"))
    }

    @Test
    fun `webSearch returns the grounded answer and a results card`() = runBlocking {
        webSearcher.answer = WebAnswer("India won by 5 wickets.", listOf(WebSource("ESPN", "https://espn.example")))
        val result = execute(PetCommand.WebSearch("india score"), driving, cabin) as CommandResult.Done
        assertTrue(result.speakBack.contains("India won by 5 wickets."))
        assertEquals(
            ScreenCard.WebResults("india score", "India won by 5 wickets.", listOf(WebSource("ESPN", "https://espn.example"))),
            result.card
        )
    }

    @Test
    fun `webSearch with nothing back fails instead of guessing`() = runBlocking {
        val result = execute(PetCommand.WebSearch("india score"), driving, cabin)
        assertTrue(result is CommandResult.Failed)
    }

    @Test
    fun `playVideo parked plays inline when a video is found`() = runBlocking {
        media.videoId = "dQw4w9WgXcQ"
        val result = execute(PetCommand.PlayVideo("rick astley"), driving, cabin) as CommandResult.Done
        assertEquals(ScreenCard.Video("dQw4w9WgXcQ", "rick astley"), result.card)
    }

    @Test
    fun `playVideo with no video id falls back to the YouTube app`() = runBlocking {
        val result = execute(PetCommand.PlayVideo("rick astley"), driving, cabin) as CommandResult.Done
        assertNull(result.card)
        assertEquals("Here's rick astley.", result.speakBack)
    }

    @Test
    fun `closeScreen asks the screen to take the card down`() = runBlocking {
        val result = execute(PetCommand.CloseScreen, driving, cabin) as CommandResult.Done
        assertTrue(result.closeCard)
    }

    private class FakeWebSearcher : WebSearcher {
        var answer: WebAnswer? = null
        override suspend fun search(query: String): WebAnswer? = answer
    }

    private class FakeMediaControls : MediaControls {
        var pauseCalled = false
        var nextCalled = false
        var lastPlayMusicQuery: String? = null

        override suspend fun playMusic(query: String): Boolean {
            lastPlayMusicQuery = query
            return true
        }
        override suspend fun playVideo(query: String, audioOnly: Boolean): Boolean = true
        var videoId: String? = null
        override suspend fun findVideoId(query: String): String? = videoId
        override suspend fun pause(): Boolean { pauseCalled = true; return true }
        override suspend fun next(): Boolean { nextCalled = true; return true }
    }

    private class FakeCaptureController : CaptureController {
        var lastPhoto: String? = null
        override suspend fun takePhoto(): Result<String> = Result.success("photo").also { lastPhoto = "photo" }
        override suspend fun recordClip(seconds: Int): Result<String> = Result.success("clip")
        override fun countdown(): Flow<Int?> = flowOf(null)
        override fun lastPhotoUri(): String? = lastPhoto
    }

    private class FakeCarMemory : CarMemory {
        val rememberedCalls = mutableListOf<Pair<String, String>>()
        override suspend fun findByAddress(address: String): Car? = null
        override suspend fun remember(address: String, name: String): Car {
            rememberedCalls += address to name
            return Car(0, address, name)
        }
    }

    private class FakeMemoryStore : MemoryStore {
        val preferences = mutableListOf<MemoryFact>()
        override suspend fun getOrCreatePerson(name: String): Person = Person(0, name)
        override suspend fun remember(personId: Long, fact: String) = Unit
        override suspend fun recall(personId: Long): List<String> = emptyList()
        override suspend fun rememberPreference(category: MemoryCategory, fact: String) {
            preferences += MemoryFact(preferences.size.toLong(), null, category, fact, 0L)
        }
        override suspend fun recallPreferences(limit: Int): List<MemoryFact> = preferences.takeLast(limit)
        override fun observeAll(): Flow<List<MemoryFact>> = flowOf(preferences.toList())
        override suspend fun forget(id: Long) { preferences.removeAll { it.id == id } }
        override suspend fun forgetMatching(topic: String): Int {
            val before = preferences.size
            preferences.removeAll { it.fact.contains(topic, ignoreCase = true) }
            return before - preferences.size
        }
        override suspend fun forgetEverything() = preferences.clear()
    }

    private class FakeCompanionJournal : CompanionJournal {
        var statsValue = CompanionStats()
        private val unlockedSet = mutableSetOf<Achievement>()
        override fun observeStats(): Flow<CompanionStats> = flowOf(statsValue)
        override suspend fun stats(): CompanionStats = statsValue
        override suspend fun update(mutate: (CompanionStats) -> CompanionStats): CompanionStats {
            statsValue = mutate(statsValue)
            return statsValue
        }
        override fun observeUnlocked(): Flow<List<UnlockedAchievement>> = flowOf(emptyList())
        override suspend fun unlocked(): Set<Achievement> = unlockedSet
        override suspend fun unlock(achievement: Achievement, at: Long): Boolean = unlockedSet.add(achievement)
    }

    private class FakeNavigationLauncher : NavigationLauncher {
        var lastDestination: String? = null
        override suspend fun navigateTo(destination: String): Boolean { lastDestination = destination; return true }
        override suspend fun findNearby(query: String): Boolean = true
    }

    private class FakeDestinationTracker : DestinationTracker {
        var lastDestination: String? = null
        override suspend fun setDestination(destination: String) { lastDestination = destination }
        override fun clear() { lastDestination = null }
        override fun observeApproaching(): Flow<Unit> = flowOf()
        override fun distanceToDestinationMeters(): Int? = null
    }

    private class FakeNearbyPlaceFinder : NearbyPlaceFinder {
        override suspend fun findNearest(categories: List<PlaceCategory>, radiusMeters: Int): NearbyPlace? = null
        override suspend fun search(query: String, radiusMeters: Int, maxResults: Int): List<NearbyPlaceResult> = emptyList()
        override fun isConfigured(): Boolean = false
    }

    private class FakeTripEstimator : TripEstimator {
        var estimateValue: TripEstimate? = null
        override suspend fun estimate(destination: String): TripEstimate? = estimateValue
    }

    private class FakePlaceMemory : PlaceMemory {
        private val saved = mutableMapOf<String, Place>()
        override suspend fun find(name: String): Place? = saved[name.trim().lowercase()]
        override suspend fun all(): List<Place> = saved.values.toList()
        override fun observeAll(): Flow<List<Place>> = flowOf(saved.values.toList())
        override suspend fun save(name: String, address: String): Place =
            Place(name, address).also { saved[name.trim().lowercase()] = it }
        override suspend fun forget(name: String) { saved.remove(name.trim().lowercase()) }
        override suspend fun forgetAll() = saved.clear()
    }

    private class FakeContactDirectory : ContactDirectory {
        var access = true
        var matches = emptyList<ContactMatch>()
        override fun hasAccess() = access
        override suspend fun find(name: String) = matches
    }

    private class FakePhoneDialer : PhoneDialer {
        var called: String? = null
        override fun canCallDirectly() = true
        override fun call(number: String): Boolean { called = number; return true }
    }

    private class FakeMessageInbox : MessageInbox {
        var messages = emptyList<IncomingMessage>()
        val sent = mutableListOf<Pair<String, String>>()
        override fun recent(from: String?) =
            messages.filter { from == null || it.sender.contains(from, ignoreCase = true) }
        override suspend fun reply(messageKey: String, text: String): Boolean { sent += messageKey to text; return true }
    }

    private class FakeClockActions : ClockActions {
        override fun setAlarm(hour: Int, minute: Int, label: String?) = true
        override fun setTimer(seconds: Int, label: String?) = true
    }

    private class FakeCalendarWriter : CalendarWriter {
        var access = true
        val added = mutableListOf<Pair<String, LocalStart>>()
        override fun hasAccess() = access
        override suspend fun addEvent(title: String, start: LocalStart, durationMinutes: Int): Boolean {
            added += title to start; return true
        }
    }

    private class FakeReminderScheduler : ReminderScheduler {
        val scheduled = mutableListOf<Pair<Int, String>>()
        override fun schedule(minutes: Int, note: String) { scheduled += minutes to note }
    }

    private class FakeNowPlayingObserver : NowPlayingObserver {
        var hasAccessValue = true
        var currentValue: NowPlayingTrack? = null
        override fun observe() = throw NotImplementedError("not exercised by ExecuteCommandUseCase")
        override suspend fun current(): NowPlayingTrack? = currentValue
        override fun hasAccess(): Boolean = hasAccessValue
    }

    private class FakeTrackPreferences : TrackPreferences {
        var usualValue: TrackPreference? = null
        val dislikedCalls = mutableListOf<Pair<String, String?>>()
        override suspend fun recordPlayed(track: NowPlayingTrack, query: String) = Unit
        override suspend fun markDisliked(title: String, artist: String?) {
            dislikedCalls += title to artist
        }
        override suspend fun usual(): TrackPreference? = usualValue
    }

    private class FakeProactiveStateStore : ProactiveStateStore {
        private var mutedUntil = 0L
        private var asked = false
        override fun mutedUntil(): Long = mutedUntil
        override fun setMutedUntil(until: Long) { mutedUntil = until }
        override fun notificationAccessAsked(): Boolean = asked
        override fun setNotificationAccessAsked() { asked = true }
        private var autoLaunchEnabled = true
        private var autoLaunchDelaySeconds = 10
        override fun autoLaunchEnabled(): Boolean = autoLaunchEnabled
        override fun setAutoLaunchEnabled(enabled: Boolean) { autoLaunchEnabled = enabled }
        override fun autoLaunchDelaySeconds(): Int = autoLaunchDelaySeconds
        override fun setAutoLaunchDelaySeconds(seconds: Int) { autoLaunchDelaySeconds = seconds }
    private var persona = DrivePersona.COMPANION
    override fun persona(): DrivePersona = persona
    override fun setPersona(persona: DrivePersona) { this.persona = persona }
    private var language = ConversationLanguage.DEFAULT
    override fun conversationLanguage(): ConversationLanguage = language
    override fun setConversationLanguage(language: ConversationLanguage) { this.language = language }
    private var screenCards = true
    override fun screenCardsEnabled(): Boolean = screenCards
    override fun setScreenCardsEnabled(enabled: Boolean) { screenCards = enabled }
    }
}
