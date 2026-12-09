package com.amit.emopal.domain.metrics

/** Which engine answered a turn. Never shown to the user. */
enum class TurnEngine { SHORTCUT, LITE, LIVE, READER }

/** One billed model call inside a turn: token counts as the server reported them, and the rupee cost. */
data class TurnCost(
    val engine: TurnEngine,
    val promptTokens: Int,
    val cachedTokens: Int,
    val outputTokens: Int,
    val audioInTokens: Int,
    val audioOutTokens: Int,
    val inr: Double
)

object TurnPricing {
    const val USD_INR = 92.0

    // Flash-lite, USD per 1M tokens.
    private const val LITE_IN = 0.30
    private const val LITE_CACHED = 0.03
    private const val LITE_OUT = 2.50

    /** [prompt] includes the [cached] part, which is billed at the cached rate instead of the input rate. */
    fun liteInr(prompt: Int, cached: Int, output: Int): Double =
        ((prompt - cached) * LITE_IN + cached * LITE_CACHED + output * LITE_OUT) / 1_000_000.0 * USD_INR

    /** Live cost for one usage report. Thinking isn't billed, so it isn't a parameter. */
    fun liveInr(
        promptAudioTokens: Int,
        promptTextTokens: Int,
        responseAudioTokens: Int,
        responseTextTokens: Int
    ): Double = LiveCostModel.costUsd(
        LivePrices.GEMINI_3_8_LIVE,
        promptAudioTokens.toLong(), promptTextTokens.toLong(),
        responseAudioTokens.toLong(), responseTextTokens.toLong()
    ) * USD_INR
}
