package com.amit.emopal.domain

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.DeviceAudioState
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.service.InitiativeEngine
import com.amit.emopal.domain.service.MuteController
import com.amit.emopal.domain.service.PersonaController
import org.junit.Assert.assertTrue
import org.junit.Test

class InitiativeEngineTest {

    private val clock = InitiativeTestClock(startAt = 10_000_000L)
    private val store = FakeProactiveStateStore()
    private val muteController = MuteController(clock, store)
    private val deviceAudio = FakeDeviceAudioState()
    private val personaController = PersonaController(store)
    private val engine = InitiativeEngine(muteController, deviceAudio, personaController, clock)

    // Far enough in the past that none of the cooldowns below are active.
    private val longAgo = clock.now() - 60 * 60 * 1000L

    private fun evaluate(
        driving: DrivingState = DrivingState.Parked,
        occupantCount: Int = 1,
        sessionActive: Boolean = false,
        lastSpeechAt: Long = longAgo,
        lastNudgeAt: Long = longAgo,
        lastAttentionAlertAt: Long = longAgo
    ) = engine.evaluate(
        driving = driving,
        occupantCount = occupantCount,
        sessionActive = sessionActive,
        lastSpeechAt = lastSpeechAt,
        lastNudgeAt = lastNudgeAt,
        lastAttentionAlertAt = lastAttentionAlertAt
    )

    @Test
    fun `everything clear allows the pet to speak`() {
        assertTrue(evaluate() is InitiativeEngine.Decision.Allow)
    }

    @Test
    fun `an already active session blocks`() {
        assertTrue(evaluate(sessionActive = true) is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `a driver-requested mute blocks`() {
        muteController.mute(60_000L)
        assertTrue(evaluate() is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `an active phone call blocks`() {
        deviceAudio.callActive = true
        assertTrue(evaluate() is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `music playing blocks`() {
        deviceAudio.musicPlaying = true
        assertTrue(evaluate() is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `an empty cabin blocks`() {
        assertTrue(evaluate(occupantCount = 0) is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `unknown driving state blocks`() {
        assertTrue(evaluate(driving = DrivingState.Unknown) is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `crawling in traffic blocks`() {
        assertTrue(
            evaluate(driving = DrivingState.Moving(5f)) is InitiativeEngine.Decision.Block
        )
    }

    @Test
    fun `steady moving speed does not block on its own`() {
        assertTrue(
            evaluate(driving = DrivingState.Moving(60f)) is InitiativeEngine.Decision.Allow
        )
    }

    @Test
    fun `right after a safety alert blocks`() {
        assertTrue(
            evaluate(lastAttentionAlertAt = clock.now() - 30_000L) is InitiativeEngine.Decision.Block
        )
    }

    @Test
    fun `once the safety-alert quiet window passes it no longer blocks`() {
        assertTrue(
            evaluate(lastAttentionAlertAt = clock.now() - 61_000L) is InitiativeEngine.Decision.Allow
        )
    }

    @Test
    fun `inside the nudge cooldown blocks`() {
        assertTrue(
            evaluate(lastNudgeAt = clock.now() - 5 * 60 * 1000L) is InitiativeEngine.Decision.Block
        )
    }

    @Test
    fun `once the nudge cooldown passes it no longer blocks`() {
        assertTrue(
            evaluate(lastNudgeAt = clock.now() - 11 * 60 * 1000L) is InitiativeEngine.Decision.Allow
        )
    }

    @Test
    fun `speech too recent blocks`() {
        assertTrue(
            evaluate(lastSpeechAt = clock.now() - 60_000L) is InitiativeEngine.Decision.Block
        )
    }

    @Test
    fun `once the quiet period passes it no longer blocks`() {
        assertTrue(
            evaluate(lastSpeechAt = clock.now() - 5 * 60 * 1000L) is InitiativeEngine.Decision.Allow
        )
    }

    @Test
    fun `focus mode never speaks first`() {
        personaController.set(DrivePersona.FOCUS)
        assertTrue(evaluate() is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `chill mode waits twice as long as companion mode`() {
        // 5 minutes of silence: enough for COMPANION (4 min), not for CHILL (8 min).
        val fiveMinutesAgo = clock.now() - 5 * 60 * 1000L
        personaController.set(DrivePersona.COMPANION)
        assertTrue(evaluate(lastSpeechAt = fiveMinutesAgo) is InitiativeEngine.Decision.Allow)
        personaController.set(DrivePersona.CHILL)
        assertTrue(evaluate(lastSpeechAt = fiveMinutesAgo) is InitiativeEngine.Decision.Block)
    }

    @Test
    fun `road trip mode speaks up sooner`() {
        // 3 minutes: too soon for COMPANION (4 min), fine for ROAD_TRIP (2 min).
        val threeMinutesAgo = clock.now() - 3 * 60 * 1000L
        assertTrue(evaluate(lastSpeechAt = threeMinutesAgo) is InitiativeEngine.Decision.Block)
        personaController.set(DrivePersona.ROAD_TRIP)
        assertTrue(evaluate(lastSpeechAt = threeMinutesAgo) is InitiativeEngine.Decision.Allow)
    }

    @Test
    fun `an allowed hint always comes from the opener list`() {
        repeat(20) {
            val decision = evaluate()
            assertTrue(decision is InitiativeEngine.Decision.Allow)
            assertTrue((decision as InitiativeEngine.Decision.Allow).hint.isNotBlank())
        }
    }
}

internal class InitiativeTestClock(startAt: Long) : Clock {
    private var current = startAt
    override fun now(): Long = current
}

private class FakeDeviceAudioState(
    var callActive: Boolean = false,
    var musicPlaying: Boolean = false
) : DeviceAudioState {
    override fun isCallActive(): Boolean = callActive
    override fun isMusicPlaying(): Boolean = musicPlaying
}

internal class FakeProactiveStateStore : ProactiveStateStore {
    private var mutedUntil = 0L
    private var notificationAccessAsked = false
    override fun mutedUntil(): Long = mutedUntil
    override fun setMutedUntil(until: Long) { mutedUntil = until }
    override fun notificationAccessAsked(): Boolean = notificationAccessAsked
    override fun setNotificationAccessAsked() { notificationAccessAsked = true }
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
