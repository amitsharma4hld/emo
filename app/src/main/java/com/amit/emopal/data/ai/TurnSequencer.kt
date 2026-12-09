package com.amit.emopal.data.ai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One turn at a time for a session whose turns come from several places: heard speech, app hints
 * ([send]) and safety warnings ([sendUrgent]). Unguarded, a town callout landing mid-answer meant
 * two replies talking over each other (drives, 2026-10-12).
 *
 * Each turn runs in its own job so [interrupt] can cancel turns without cancelling the caller.
 */
class TurnSequencer(
    private val scope: CoroutineScope,
    private val turn: suspend (text: String, urgent: Boolean) -> Unit,
    /** An app hint that arrived mid-turn: folded into the next turn's context. */
    private val fold: (String) -> Unit,
    /** Barge-in: silence every voice now, before the turn's cancellation lands. */
    private val stopVoices: () -> Unit,
    private val onInterrupted: () -> Unit
) {
    private val lock = Mutex()
    private val jobs = mutableSetOf<Job>()

    /** A turn is running (or waiting for the one before it). */
    val busy: Boolean get() = lock.isLocked

    /** Runs [text] as a turn once any running one has finished, and waits for it. */
    suspend fun run(text: String, urgent: Boolean = false) {
        val job = scope.launch { lock.withLock { turn(text, urgent) } }
        synchronized(jobs) { jobs += job }
        try {
            job.join()
        } finally {
            synchronized(jobs) { jobs -= job }
        }
    }

    /**
     * An app hint: folded into context instead of queued when a turn is running. By the time the
     * current reply ends it's stale, and an unprompted second reply is the double answer above.
     */
    suspend fun send(text: String) {
        if (busy) {
            fold(text)
            return
        }
        run(text)
    }

    /** A safety warning can't wait for the current reply: cut it off and say this now. */
    suspend fun sendUrgent(text: String) {
        interrupt()
        run(text, urgent = true)
    }

    /** Drops the running turn (and any queued behind it). A no-op between turns. */
    suspend fun interrupt() {
        val active = synchronized(jobs) { jobs.filter { it.isActive } }
        if (active.isEmpty()) return
        stopVoices()
        active.forEach { it.cancel() }
        active.forEach { it.join() }
        onInterrupted()
    }
}
