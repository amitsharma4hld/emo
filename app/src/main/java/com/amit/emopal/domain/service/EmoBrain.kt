package com.amit.emopal.domain.service

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.Emotion
import com.amit.emopal.domain.model.Mood
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.perception.FaceSignal
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * EMO's emotional state machine. Everything else the app already does (Face via
 * [FaceExpression], Voice via [com.amit.emopal.domain.ports.SpeechOutput] and the model's own
 * voice, Functions via [com.amit.emopal.domain.usecase.ExecuteCommandUseCase]) stays exactly
 * where it is; this is the one piece that decides *what mood those should be expressing*, so it
 * doesn't get scattered across the ViewModel.
 *
 * Three ways in:
 *
 * - [reportMood] — the model noticed how the human feels (see `PetTools.reportMood`). Driven by
 *   the model rather than transcript keywords on purpose: an earlier version matched word lists
 *   and kept failing in new ways — a mis-transcription, Hindi arriving in Devanagari, a word split
 *   across two streaming fragments. The model is already listening to the actual audio.
 * - [feel] — the *app* knows something the model doesn't: the drive just started, a game began,
 *   nobody's said anything in ten minutes, the driver's eyes are off the road.
 * - [onFaceSignal] — a strong, unambiguous smile from the cabin camera. Cheap, numeric, and free
 *   of the language problems above, so it stays as a local supplement.
 *
 * And one way *out*: time. Every reaction mood has a lifetime after which [tick] lets it fade
 * back to [Mood.CONTENT], so a moment of surprise doesn't become a permanent face. [tick] is
 * clock-driven rather than a coroutine timer so the whole thing is a pure function of
 * (inputs, elapsed time) and tests can fast-forward it — the same reasoning the original
 * needs-decay calculator used.
 *
 * The idle arc ([Mood.SLEEPY] → [Mood.ASLEEP]) is the one piece of personality that costs
 * nothing and reads as most alive: leave the phone on the desk, EMO dozes off; come back and
 * it startles awake. It never runs while the car is moving — a dashboard face closing its eyes
 * at 80 km/h is exactly the wrong signal — so the moving read is [Mood.FOCUSED] instead.
 *
 * A domain singleton, not scoped to the ViewModel, for the same reason as
 * [com.amit.emopal.data.wakeword.SherpaWakeWordDetector]: the timers have to keep running
 * independent of any one screen's lifecycle.
 */
@Singleton
class EmoBrain @Inject constructor(private val clock: Clock) {

    private val _mood = MutableStateFlow(Mood.CONTENT)
    val mood: StateFlow<Mood> = _mood.asStateFlow()

    private val _wakeUps = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Emits once each time an interaction snaps EMO out of [Mood.SLEEPY]/[Mood.ASLEEP] — the
     *  cue for a stretch-and-yawn animation and an "oh… you're back" line. */
    val wakeUps: Flow<Unit> = _wakeUps.asSharedFlow()

    private var moodSetAt = clock.now()
    private var lastInteractionAt = clock.now()

    /** A fresh conversation starts from a clean slate — an old mood shouldn't bleed into a new drive. */
    fun onSessionStarted() {
        lastInteractionAt = clock.now()
        set(Mood.CONTENT)
    }

    /** The model noticed a shift in how the human feels — see `PetTools.reportMood`. */
    fun reportMood(emotion: Emotion) {
        lastInteractionAt = clock.now()
        val next = moodFor(emotion)
        if (next == Mood.CONTENT) return
        feel(next)
    }

    /**
     * The app knows something worth reacting to. [Mood.SLEEPY]/[Mood.ASLEEP] can't be requested
     * here — the idle arc is only ever entered by [tick], from actual elapsed silence.
     */
    fun feel(mood: Mood) {
        if (mood.isDozing) return
        if (_mood.value.isDozing) wake()
        set(mood)
    }

    /**
     * Someone tapped the face, said the wake word, or spoke. Returns true when that woke EMO
     * from a doze — the caller can turn the moment into a line.
     */
    fun onInteraction(): Boolean {
        lastInteractionAt = clock.now()
        val wasDozing = _mood.value.isDozing
        if (wasDozing) wake()
        // Being talked to also ends boredom — it's the whole cure.
        else if (_mood.value == Mood.BORED) set(Mood.CONTENT)
        return wasDozing
    }

    /**
     * A strong, unambiguous smile from the cabin camera — cheap, numeric, and has none of the
     * language/script problems text-based detection did, so it stays as a local supplement to
     * whatever the model reports.
     */
    fun onFaceSignal(faceSignal: FaceSignal?) {
        if ((faceSignal?.smile ?: 0f) > SMILE_THRESHOLD) feel(Mood.DELIGHTED)
    }

    /**
     * Advance the clock-driven parts: reaction moods fading, boredom setting in, and the idle
     * arc. Called on a coarse timer (tens of seconds) — nothing here needs finer resolution.
     */
    fun tick(driving: DrivingState) {
        val now = clock.now()
        val current = _mood.value
        val idleFor = now - lastInteractionAt

        if (driving.isMoving) {
            // Never doze at the wheel. A moving car with nothing else going on reads as FOCUSED.
            if (current.isDozing || current == Mood.BORED) set(Mood.CONTENT)
            if (current == Mood.CONTENT && idleFor > FOCUS_AFTER_MS) set(Mood.FOCUSED)
            if (current.isReaction && now - moodSetAt > lifetimeOf(current)) set(Mood.CONTENT)
            return
        }

        when {
            idleFor > ASLEEP_AFTER_MS && current != Mood.ASLEEP -> set(Mood.ASLEEP)
            idleFor > SLEEPY_AFTER_MS && (current == Mood.CONTENT || current == Mood.BORED) -> set(Mood.SLEEPY)
            idleFor > BORED_AFTER_MS && current == Mood.CONTENT -> set(Mood.BORED)
            current == Mood.FOCUSED -> set(Mood.CONTENT)
            current.isReaction && now - moodSetAt > lifetimeOf(current) -> set(Mood.CONTENT)
        }
    }

    private fun wake() {
        set(Mood.SURPRISED)
        _wakeUps.tryEmit(Unit)
    }

    private fun set(mood: Mood) {
        _mood.value = mood
        moodSetAt = clock.now()
    }

    private val Mood.isReaction: Boolean
        get() = this != Mood.CONTENT && this != Mood.FOCUSED && this != Mood.BORED && !isDozing

    /** How long each reaction is allowed to sit on the face before fading. Short ones are
     *  startle-type moments; long ones are the "we're doing something together" states. */
    private fun lifetimeOf(mood: Mood): Long = when (mood) {
        Mood.SURPRISED -> 8_000L
        Mood.CONFUSED -> 15_000L
        Mood.SHY -> 20_000L
        Mood.DELIGHTED -> 25_000L
        Mood.ANNOYED -> 30_000L
        Mood.CURIOUS -> 30_000L
        Mood.EXCITED -> 45_000L
        Mood.PROUD -> 45_000L
        Mood.CONCERNED -> 60_000L
        Mood.PLAYFUL -> 5 * 60_000L
        else -> 0L
    }

    private fun moodFor(emotion: Emotion): Mood = when (emotion) {
        Emotion.NEUTRAL -> Mood.CONTENT
        Emotion.HAPPY -> Mood.DELIGHTED
        Emotion.EXCITED -> Mood.EXCITED
        Emotion.PROUD -> Mood.PROUD
        Emotion.STRESSED, Emotion.TIRED, Emotion.SAD, Emotion.ANGRY -> Mood.CONCERNED
        // Bored humans get a playmate, not a mirror.
        Emotion.BORED -> Mood.PLAYFUL
        Emotion.CONFUSED -> Mood.CURIOUS
        Emotion.AFFECTIONATE -> Mood.SHY
        Emotion.RUDE -> Mood.ANNOYED
    }

    companion object {
        const val SMILE_THRESHOLD = 0.6f
        /** Moving, nothing said for a couple of minutes: settle into a quiet, road-first face. */
        const val FOCUS_AFTER_MS = 2 * 60_000L
        const val BORED_AFTER_MS = 8 * 60_000L
        const val SLEEPY_AFTER_MS = 15 * 60_000L
        const val ASLEEP_AFTER_MS = 25 * 60_000L
    }
}
