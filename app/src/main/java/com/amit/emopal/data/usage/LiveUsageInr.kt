package com.amit.emopal.data.usage

import com.amit.emopal.data.ai.LiveUsage
import com.amit.emopal.domain.metrics.TurnPricing

/**
 * Rupee cost of one Live usage report. Billed text out is the response minus its audio, with
 * thinking not billed: the same rule as [UsageLog]'s sessions.
 */
fun LiveUsage.inr(): Double = TurnPricing.liveInr(
    promptAudioTokens = promptAudioTokens,
    promptTextTokens = promptTextTokens,
    responseAudioTokens = responseAudioTokens,
    responseTextTokens = (responseTokens - responseAudioTokens).coerceAtLeast(0)
)
