package com.amit.emopal.data.ai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
    /** [safetyLine]: set for a safety note ([sendSafety]), the fixed sentence to say if no model can. */
    private val turn: suspend (text: String, urgent: Boolean, safetyLine: String?) -> Unit,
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
    suspend fun run(text: String, urgent: Boolean = false, safetyLine: String? = null) {
        val job = scope.launch { lock.withLock { turn(text, urgent, safetyLine) } }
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

    /**
     * A non-urgent safety note (a sleepiness check-in, eyes on the road): queued behind a running
     * turn rather than folded, since a folded note waits for the driver to speak again.
     */
    suspend fun sendSafety(text: String, line: String) = run(text, safetyLine = line)

    /**
     * A safety warning can't wait for the current reply: cut it off and say this next. Returns
     * as soon as the warning is queued, not when it has been said: the caller's own fallback
     * timer (the phone says it if EMO hasn't) starts when this returns.
     *
     * The warning claims the turn lock before the cut-off turn releases it (the lock is fair), so
     * speech heard as the mic reopens in that gap queues behind the warning instead of beating it.
     */
    fun sendUrgent(text: String) {
        val cutOff = synchronized(jobs) { jobs.filter { it.isActive } }
        // Silence first: the warning's own turn clears the barge-in flag when it starts.
        if (cutOff.isNotEmpty()) stopVoices()
        // Undispatched: it runs to its first suspension, i.e. takes its place on the lock, here and
        // before the cut-off turn's cleanup (which reopens the mic) can run.
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { lock.withLock { turn(text, true, null) } }
        synchronized(jobs) { jobs += job }
        job.invokeOnCompletion { synchronized(jobs) { jobs -= job } }
        cutOff.forEach { it.cancel() }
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
