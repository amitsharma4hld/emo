package com.amit.emopal.data.ai

import android.util.Log
import com.amit.emopal.domain.metrics.TurnCost
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.service.FillerCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Pre-recorded clips in EMO's voice (raw 24 kHz PCM); null when not recorded yet. */
interface TurnClips {
    fun filler(category: FillerCategory, language: DriverLanguage): ByteArray?
    fun capReached(language: DriverLanguage): ByteArray?
}

/** One session's totals, for its telemetry row. */
class HybridStats {
    var liteTurns = 0; private set
    var liveTurns = 0; private set
    var readerTurns = 0; private set
    var shortcutTurns = 0; private set
    var cappedTurns = 0; private set
    var toolCalls = 0; private set
    var interruptions = 0; private set
    var promptTokens = 0L; private set
    var cachedTokens = 0L; private set
    var outputTokens = 0L; private set
    var audioInTokens = 0L; private set
    var audioOutTokens = 0L; private set
    var costInr = 0.0; private set

    @Synchronized fun lite() { liteTurns++ }
    @Synchronized fun live() { liveTurns++ }
    @Synchronized fun read() { readerTurns++ }
    @Synchronized fun shortcut() { shortcutTurns++ }
    @Synchronized fun capped() { cappedTurns++ }
    @Synchronized fun tool() { toolCalls++ }
    @Synchronized fun interrupted() { interruptions++ }

    @Synchronized fun add(costs: List<TurnCost>) = costs.forEach {
        promptTokens += it.promptTokens
        cachedTokens += it.cachedTokens
        outputTokens += it.outputTokens
        audioInTokens += it.audioInTokens
        audioOutTokens += it.audioOutTokens
        costInr += it.inr
    }
}

/**
 * One Live session, opened on first use (or early by [warmUp]) and reopened after it fails.
 * Never throws from [warmUp]; [get] throws whatever opening threw.
 */
internal class VoiceSlot(private val name: String, private val open: suspend () -> SpokenTurns) {
    private val mutex = Mutex()
    @Volatile private var session: SpokenTurns? = null
    @Volatile private var closed = false

    /** The open session, if any, without opening one. */
    val current: SpokenTurns? get() = session

    suspend fun get(): SpokenTurns = session ?: mutex.withLock {
        session ?: open().also {
            if (closed) {
                it.close()
                throw CancellationException("$name opened after the session closed")
            }
            session = it
        }
    }

    suspend fun warmUp() {
        try {
            get()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$name didn't open; will retry when needed", e)
        }
    }

    /** [failed] is unusable: close it, and open a fresh one on the next [get]. */
    fun drop(failed: SpokenTurns) {
        if (session === failed) session = null
        failed.close()
    }

    fun close() {
        closed = true
        session?.close()
        session = null
    }

    private companion object {
        const val TAG = "VoiceSlot"
    }
}
