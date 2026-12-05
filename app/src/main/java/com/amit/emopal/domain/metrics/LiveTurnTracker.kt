package com.amit.emopal.domain.metrics

/**
 * Energy-based voice detection on the mic, with a noise floor that follows steady road and AC
 * noise. Only used to *time* things (when did the driver stop talking, when did they start
 * talking over EMO); the server's own voice-activity detection decides what counts as a turn.
 */
class EnergyVad(
    /** Speech must be this many times the noise floor. */
    private val ratio: Float = 2.5f,
    /** ...and at least this loud, so a silent cabin doesn't make breathing "speech". */
    private val minRms: Float = 350f,
    /** Consecutive voiced frames before an onset counts (3 × 40 ms), so clicks and bumps don't. */
    private val onsetFrames: Int = 3
) {
    var noiseFloor: Float = 200f
        private set
    private var voicedRun = 0

    /** Whether this frame is voiced and, if so, whether it completes an onset. */
    data class Result(val voiced: Boolean, val onset: Boolean)

    fun process(rms: Float): Result {
        val voiced = rms > maxOf(noiseFloor * ratio, minRms)
        voicedRun = if (voiced) voicedRun + 1 else 0
        // Floor falls fast toward quieter frames and rises slowly through speech, so it settles
        // on the noise between words rather than on the words. "Speech" that never pauses for
        // [SUSTAINED_FRAMES] is a new noise level (window down, AC up): rise fast to meet it.
        val rise = if (voicedRun > SUSTAINED_FRAMES) 0.02f else 0.005f
        noiseFloor = if (rms < noiseFloor) noiseFloor * 0.9f + rms * 0.1f
        else noiseFloor * (1 - rise) + rms * rise
        return Result(voiced, onset = voicedRun == onsetFrames)
    }

    private companion object {
        /** 5 s of 40 ms frames: longer than anyone talks without a breath. */
        const val SUSTAINED_FRAMES = 125
    }
}

/** How a tool call ended. */
enum class ToolOutcome { OK, FAILED, CANCELLED }

/** One exchange, as the proof harness reports it. Times in ms since the epoch, durations in ms. */
data class LiveTurn(
    val index: Int,
    val startedAt: Long,
    /** Driver's speech end (local VAD) → first EMO audio played. Null if nobody spoke first. */
    val latencyMs: Long?,
    /** Last input-transcript fragment → first EMO audio: a second estimate, VAD-independent. */
    val transcriptLatencyMs: Long?,
    val interrupted: Boolean,
    /** Driver starts talking over EMO (local VAD onset) → EMO's playback stopped. */
    val interruptToSilenceMs: Long?,
    /** Interrupted, but no speech was transcribed around it: noise or echo, not the driver. */
    val falseInterruption: Boolean,
    val toolCalls: Int,
    val toolFailures: Int,
    val toolCancellations: Int,
    val userText: String,
    val emoText: String
)

/**
 * Turns the Live engine's events into [LiveTurn]s. Pure and clock-injected: the engine passes
 * `now` into every call, so tests can drive it with exact timestamps.
 *
 * A turn opens on the first sign of a new exchange (driver speech, a transcript, model audio)
 * and closes on the server's `turnComplete` or `interrupted`. An interrupted turn is held until
 * it's clear whether the driver actually said something: a transcript before EMO's next audio
 * makes it real (transcripts only arrive once the driver finishes, often seconds after the cut);
 * EMO speaking again with nothing transcribed, or [falseWindowMs] passing, makes it false.
 *
 * [trustSpeechDuringPlayback]: with an echo canceller (or the car's hands-free link) engaged,
 * voice on the mic while EMO plays is the driver, so it counts toward "when did they stop
 * talking". Without one it may be EMO's own echo, so it only counts as a barge-in onset.
 */
class LiveTurnTracker(
    private val vad: EnergyVad = EnergyVad(),
    private val falseWindowMs: Long = 15_000,
    private val trustSpeechDuringPlayback: Boolean = true
) {
    private var index = 0
    private var open: Building? = null
    private val heldInterrupted = ArrayDeque<Pair<LiveTurn, Long>>()
    private val done = mutableListOf<LiveTurn>()

    private var lastVoicedAt: Long? = null
    /** Speech since EMO last finished: only then is "speech end → first audio" meaningful. */
    private var spokeSinceModelTurn = false
    private var lastInputTranscriptAt: Long? = null

    private class Building(val index: Int, val startedAt: Long) {
        var firstAudioAt: Long? = null
        var latencyMs: Long? = null
        var transcriptLatencyMs: Long? = null
        var bargeOnsetAt: Long? = null
        var tools = 0
        var toolFailures = 0
        var toolCancellations = 0
        val user = StringBuilder()
        val emo = StringBuilder()
    }

    private fun current(now: Long) = open ?: Building(++index, now).also { open = it }

    /** Every mic frame. [modelAudible]: EMO's voice is playing right now. */
    fun onMicFrame(rms: Float, now: Long, modelAudible: Boolean) {
        val r = vad.process(rms)
        if (!r.voiced) return
        if (modelAudible && r.onset) open?.let { if (it.bargeOnsetAt == null) it.bargeOnsetAt = now }
        if (!modelAudible || trustSpeechDuringPlayback) {
            lastVoicedAt = now
            spokeSinceModelTurn = true
        }
    }

    fun onInputTranscript(text: String, now: Long) {
        current(now).user.append(text)
        lastInputTranscriptAt = now
        spokeSinceModelTurn = true
        // Speech transcribed after an interruption, before EMO talks again, means it was real.
        while (heldInterrupted.isNotEmpty()) done += heldInterrupted.removeFirst().first.copy(falseInterruption = false)
    }

    fun onOutputTranscript(text: String, now: Long) {
        current(now).emo.append(text)
    }

    /** A model audio chunk is about to play. Returns the turn's latency on its first chunk. */
    fun onModelAudio(now: Long): Long? {
        // EMO talking again with nothing transcribed since the cut: nobody was really speaking.
        while (heldInterrupted.isNotEmpty()) done += heldInterrupted.removeFirst().first.copy(falseInterruption = true)
        val turn = current(now)
        if (turn.firstAudioAt != null) return null
        turn.firstAudioAt = now
        if (spokeSinceModelTurn) {
            turn.latencyMs = lastVoicedAt?.let { now - it }?.takeIf { it in 0..30_000 }
            turn.transcriptLatencyMs = lastInputTranscriptAt?.let { now - it }?.takeIf { it in 0..30_000 }
        }
        spokeSinceModelTurn = false
        return turn.latencyMs ?: turn.transcriptLatencyMs
    }

    fun onTool(outcome: ToolOutcome, now: Long) {
        val turn = current(now)
        turn.tools++
        when (outcome) {
            ToolOutcome.FAILED -> turn.toolFailures++
            ToolOutcome.CANCELLED -> turn.toolCancellations++
            ToolOutcome.OK -> Unit
        }
    }

    /** Server said `interrupted`; [silencedAt] is when playback was actually stopped. */
    fun onInterrupted(silencedAt: Long): LiveTurn? {
        val turn = open ?: return null
        open = null
        val result = turn.finish(interrupted = true, silencedAt = silencedAt)
        heldInterrupted.addLast(result to silencedAt)
        spokeSinceModelTurn = true
        return result
    }

    fun onTurnComplete(now: Long): LiveTurn? {
        val turn = open ?: return null
        open = null
        spokeSinceModelTurn = false
        return turn.finish(interrupted = false, silencedAt = now).also { done += it }
    }

    /** Turns ready to report: everything completed, plus interrupted ones past their window. */
    fun drain(now: Long, flushAll: Boolean = false): List<LiveTurn> {
        while (heldInterrupted.isNotEmpty() && (flushAll || now - heldInterrupted.first().second > falseWindowMs)) {
            done += heldInterrupted.removeFirst().first.copy(falseInterruption = true)
        }
        return done.sortedBy { it.index }.also { done.clear() }
    }

    private fun Building.finish(interrupted: Boolean, silencedAt: Long) = LiveTurn(
        index = index,
        startedAt = startedAt,
        latencyMs = latencyMs,
        transcriptLatencyMs = transcriptLatencyMs,
        interrupted = interrupted,
        interruptToSilenceMs = if (interrupted) bargeOnsetAt?.let { silencedAt - it }?.takeIf { it >= 0 } else null,
        falseInterruption = false,
        toolCalls = tools,
        toolFailures = toolFailures,
        toolCancellations = toolCancellations,
        userText = user.toString().trim(),
        emoText = emo.toString().trim()
    )
}

object Percentiles {
    /** Nearest-rank percentile; null for no data. */
    fun of(values: List<Long>, p: Double): Long? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val rank = kotlin.math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }
}
