package com.amit.emopal.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnSequencerTest {

    @Test
    fun `an urgent warning cuts off the running turn and is said at once`() = runTest {
        val log = mutableListOf<String>()
        val turns = TurnSequencer(
            scope = backgroundScope,
            turn = { text, urgent ->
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

        assertEquals(
            listOf(
                "start:tell me a long story",
                "stop",
                "cut:tell me a long story",
                "idle",
                "urgent:[The driver looks drowsy. Warn them now.]"
            ),
            log
        )
    }

    @Test
    fun `an app hint during a turn is folded into context, not queued`() = runTest {
        val log = mutableListOf<String>()
        val turns = TurnSequencer(
            scope = backgroundScope,
            turn = { text, _ -> log += "turn:$text"; if (text == "first") awaitCancellation() },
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
}
