package com.amit.emopal.domain

import com.amit.emopal.data.ai.LiveUsage
import com.amit.emopal.data.usage.inr
import com.amit.emopal.domain.metrics.LiveCostModel
import com.amit.emopal.domain.metrics.LivePrices
import com.amit.emopal.domain.metrics.TurnPricing
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnCostTest {

    @Test
    fun `lite cost bills cached tokens at the cached rate`() {
        val expected = ((361 * 0.30 + 7000 * 0.03 + 22 * 2.50) / 1e6) * 92
        assertEquals(expected, TurnPricing.liteInr(prompt = 7361, cached = 7000, output = 22), 1e-9)
    }

    @Test
    fun `live cost is the Live price card in rupees`() {
        val expected = LiveCostModel.costUsd(LivePrices.GEMINI_3_8_LIVE, 1200, 3000, 800, 40) * 92
        assertEquals(expected, TurnPricing.liveInr(1200, 3000, 800, 40), 1e-9)
    }

    @Test
    fun `a usage report is billed with reply text as response minus audio and no thinking`() {
        val usage = LiveUsage(
            promptTokens = 4200, responseTokens = 1000, promptAudioTokens = 1200, promptTextTokens = 3000,
            responseAudioTokens = 800, responseTextTokens = 40, thoughtsTokens = 160
        )
        assertEquals(TurnPricing.liveInr(1200, 3000, 800, 200), usage.inr(), 1e-9)
    }
}
