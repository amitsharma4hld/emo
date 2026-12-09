package com.amit.emopal.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnSequencerTest {

    @Test
    fun `an urgent warning cuts off the running turn and is said next`() = runTest {
        val log = mutableListOf<String>()
        val turns = TurnSequencer(
            scope = backgroundScope,
            turn = { text, urgent, _ ->
                if (urgent) {
                    log += "urgent:$text"
                } else {
                    log += "start:$text"
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        log += "cut:$text"
                        throw e
                    }
                }
            },
            fold = { log += "folded:$it" },
            stopVoices = { log += "stop" },
            onInterrupted = { log += "idle" }
        )
        launch { turns.run("tell me a long story") }
        runCurrent()
        turns.sendUrgent("[The driver looks drowsy. Warn them now.]")
        runCurrent()

        assertEquals(
            listOf(
                "start:tell me a long story",
                "stop",
                "cut:tell me a long story",
                "urgent:[The driver looks drowsy. Warn them now.]"
            ),
            log
        )
    }

    @Test
    fun `sendUrgent returns before a slow warning has been said`() = runTest {
        val said = CompletableDeferred<Unit>()
        val log = mutableListOf<String>()
        val turns = TurnSequencer(
            scope = backgroundScope,
            turn = { text, _, _ -> log += "start:$text"; said.await(); log += "done:$text" },
            fold = {},
            stopVoices = {},
            onInterrupted = {}
        )
        // A blocking sendUrgent would wait for `said` and time out here (virtual time).
        withTimeout(1_000) { turns.sendUrgent("[warn]") }
        runCurrent()
        assertEquals(listOf("start:[warn]"), log)
        said.complete(Unit)
        runCurrent()
        assertEquals("done:[warn]", log.last())
    }

    @Test
    fun `speech heard as the cut-off turn ends waits behind the warning`() = runTest {
        val log = mutableListOf<String>()
        lateinit var turns: TurnSequencer
        // Unconfined: cancelling a turn runs its cleanup inside cancel(), the tightest the
        // "mic reopens, speech heard" gap can be.
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        turns = TurnSequencer(
            scope = scope,
            turn = { text, urgent, _ ->
                log += if (urgent) "urgent:$text" else "turn:$text"
                if (text == "first") {
                    try {
                        awaitCancellation()
                    } finally {
                        scope.launch { turns.run("heard") }
                    }
                }
            },
            fold = {},
            stopVoices = {},
            onInterrupted = {}
        )
        scope.launch { turns.run("first") }
        turns.sendUrgent("[warn]")
        runCurrent()
        assertEquals(listOf("turn:first", "urgent:[warn]", "turn:heard"), log)
    }

    @Test
    fun `an app hint during a turn is folded into context, not queued`() = runTest {
        val log = mutableListOf<String>()
        val turns = TurnSequencer(
            scope = backgroundScope,
            turn = { text, _, _ -> log += "turn:$text"; if (text == "first") awaitCancellation() },
            fold = { log += "folded:$it" },
            stopVoices = {},
            onInterrupted = {}
        )
        launch { turns.run("first") }
        runCurrent()
        turns.send("[entered Jaipur]")
        assertEquals(listOf("turn:first", "folded:[entered Jaipur]"), log)
        turns.interrupt()
        turns.send("[entered Jaipur]")
        assertEquals("turn:[entered Jaipur]", log.last())
    }

    @Test
    fun `a safety note during a turn is queued and said next, never folded`() = runTest {
        val log = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val turns = TurnSequencer(
            scope = backgroundScope,
            turn = { text, _, safetyLine ->
                log += "turn:$text|$safetyLine"
                if (text == "first") release.await()
            },
            fold = { log += "folded:$it" },
            stopVoices = {},
            onInterrupted = {}
        )
        launch { turns.run("first") }
        runCurrent()
        launch { turns.sendSafety("[sleepy]", "Gaadi rokiye.") }
        runCurrent()
        assertEquals(listOf("turn:first|null"), log)
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("turn:first|null", "turn:[sleepy]|Gaadi rokiye."), log)
    }
}
