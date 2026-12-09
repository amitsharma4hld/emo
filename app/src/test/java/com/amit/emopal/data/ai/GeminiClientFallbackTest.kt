package com.amit.emopal.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GeminiClientFallbackTest {

    private val chain = listOf("primary", "secondary", "tertiary")
    private val policy = GeminiCallPolicy(
        callTimeoutMs = 10_000L,
        totalTimeoutMs = 60_000L,
        busyRetryRounds = 2,
        busyBackoffMs = 1_000L
    )

    private suspend fun <T> TestScope.run(
        policy: GeminiCallPolicy = this@GeminiClientFallbackTest.policy,
        attempt: suspend (String, Long) -> T
    ): T = GeminiClient.runWithFallback(chain, policy, nowMs = { currentTime }, jitter = { 1.0 }, attempt = attempt)

    @Test
    fun `primary success never touches the fallbacks`() = runTest {
        val tried = mutableListOf<String>()
        val result = run { model, _ -> tried += model; "ok:$model" }
        assertEquals("ok:primary", result)
        assertEquals(listOf("primary"), tried)
    }

    @Test
    fun `a capacity error falls through to the next model`() = runTest {
        val tried = mutableListOf<String>()
        val result = run { model, _ ->
            tried += model
            if (model == "primary") throw RuntimeException("503 UNAVAILABLE: high demand")
            "ok:$model"
        }
        assertEquals("ok:secondary", result)
        assertEquals(listOf("primary", "secondary"), tried)
    }

    @Test
    fun `a missing model falls through to the next one`() = runTest {
        val result = run { model, _ ->
            if (model == "primary") throw RuntimeException("Publisher Model primary was not found")
            "ok:$model"
        }
        assertEquals("ok:secondary", result)
    }

    @Test
    fun `a non-retriable error is rethrown without trying another model`() = runTest {
        val tried = mutableListOf<String>()
        try {
            run<String> { model, _ -> tried += model; throw IllegalArgumentException("400 invalid argument") }
            fail("expected the error to propagate")
        } catch (e: IllegalArgumentException) {
            assertEquals(listOf("primary"), tried)
        }
    }

    @Test
    fun `all models busy backs off and walks the chain again`() = runTest {
        var calls = 0
        val result = run { model, _ ->
            calls++
            if (calls <= chain.size) throw RuntimeException("429 RESOURCE_EXHAUSTED")
            "ok:$model"
        }
        assertEquals("ok:primary", result)
        assertEquals(chain.size + 1, calls)
        assertEquals(1_000L, currentTime) // one backoff of busyBackoffMs, jitter pinned to 1.0
    }

    @Test
    fun `still busy after every backoff round surfaces as busy`() = runTest {
        var calls = 0
        try {
            run<String> { _, _ -> calls++; throw RuntimeException("quota exceeded") }
            fail("expected GeminiBusyException")
        } catch (e: GeminiBusyException) {
            assertEquals(chain.size * (policy.busyRetryRounds + 1), calls)
            assertEquals(1_000L + 2_000L, currentTime) // exponential: 1s then 2s
        }
    }

    @Test
    fun `a mixed pass is not retried`() = runTest {
        var calls = 0
        try {
            run<String> { model, _ ->
                calls++
                throw RuntimeException(if (model == "primary") "429" else "model not found")
            }
            fail("expected GeminiExhaustedException")
        } catch (e: GeminiExhaustedException) {
            assertEquals(chain.size, calls)
        }
    }

    @Test
    fun `a hung model times out and the next one is tried`() = runTest {
        val result = run { model, _ ->
            if (model == "primary") awaitCancellation()
            "ok:$model"
        }
        assertEquals("ok:secondary", result)
    }

    @Test
    fun `the total budget caps the whole walk`() = runTest {
        val tight = policy.copy(callTimeoutMs = 10_000L, totalTimeoutMs = 12_000L)
        try {
            run<String>(tight) { _, _ -> awaitCancellation() }
            fail("expected GeminiTimeoutException")
        } catch (e: GeminiTimeoutException) {
            // Never a full callTimeout per model: the second attempt only gets what's left.
            assertTrue("took ${currentTime}ms", currentTime < 3 * tight.callTimeoutMs)
        }
    }

    @Test
    fun `each attempt's transport timeout never exceeds what's left of the budget`() = runTest {
        val timeouts = mutableListOf<Long>()
        val tight = policy.copy(callTimeoutMs = 10_000L, totalTimeoutMs = 14_000L)
        runCatching {
            run<String>(tight) { _, timeoutMs ->
                timeouts += timeoutMs
                kotlinx.coroutines.delay(6_000L)
                throw RuntimeException("503")
            }
        }
        assertEquals(listOf(10_000L, 8_000L, 2_000L), timeouts)
    }

    @Test
    fun `caller cancellation is not treated as a fallback`() = runTest {
        val tried = mutableListOf<String>()
        try {
            run<String> { model, _ -> tried += model; throw CancellationException("caller left") }
            fail("expected cancellation to propagate")
        } catch (e: CancellationException) {
            assertEquals(listOf("primary"), tried)
        }
    }

    @Test
    fun `thinking is switched off per model generation`() {
        assertNull(GeminiClient.thinkingConfigFor("gemini-2.0-flash-lite"))
        assertTrue(GeminiClient.thinkingConfigFor("gemini-2.5-flash") != null)
        assertTrue(GeminiClient.thinkingConfigFor("gemini-3.8-flash") != null)
        assertTrue(GeminiClient.shouldFallback(RuntimeException("Thinking level is unsupported: THINKING_LEVEL_MINIMAL")))
        assertTrue(GeminiClient.shouldFallback(RuntimeException("Function call is missing a thought_signature")))
    }

    private fun chatFallingThroughOnce(sticky: Boolean, chains: MutableList<List<String>>): GeminiChat {
        var calls = 0
        return GeminiChat(
            generate = { _, chainNow ->
                chains += chainNow
                // The first turn: the head was busy (429) and the next model answered.
                val model = if (calls++ == 0) chainNow[1] else chainNow[0]
                model to GenerateContentResponse(Content("model", listOf(TextPart("ok"))), "STOP", null, null)
            },
            chain = GeminiClient.PRIORITY_CHAIN,
            stickyChain = sticky
        )
    }

    @Test
    fun `a non-sticky chat starts every turn at the head of its chain after a fall-through`() = runTest {
        val chains = mutableListOf<List<String>>()
        val chat = chatFallingThroughOnce(sticky = false, chains)
        chat.send("one")
        assertEquals(GeminiClient.PRIORITY_CHAIN[1], chat.lastModel)
        chat.send("two")
        assertEquals(listOf(GeminiClient.PRIORITY_CHAIN, GeminiClient.PRIORITY_CHAIN), chains)
        assertEquals(GeminiClient.PRIORITY_CHAIN[0], chat.lastModel)
    }

    @Test
    fun `a sticky chat stays on the model that last answered`() = runTest {
        val chains = mutableListOf<List<String>>()
        val chat = chatFallingThroughOnce(sticky = true, chains)
        chat.send("one")
        chat.send("two")
        assertEquals(listOf(GeminiClient.PRIORITY_CHAIN.drop(1)), chains.drop(1))
    }
}
