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

    /**
     * gemini-3.8-flash, USD per 1M tokens: what the priority chain falls through to.
     * UNVERIFIED placeholders (no published price was in the repo on 2026-12-09); check against
     * the Vertex price list before relying on them.
     */
    private const val FLASH_IN = 0.50
    private const val FLASH_CACHED = 0.05
    private const val FLASH_OUT = 3.00

    /** [prompt] includes the [cached] part, which is billed at the cached rate instead of the input rate. */
    fun liteInr(prompt: Int, cached: Int, output: Int): Double =
        ((prompt - cached) * LITE_IN + cached * LITE_CACHED + output * LITE_OUT) / 1_000_000.0 * USD_INR

    /** A text turn priced at [model]'s rates: flash-lite unless the answer came from 3.8-flash. */
    fun textInr(model: String, prompt: Int, cached: Int, output: Int): Double =
        if (model.startsWith("gemini-3.8-flash")) {
            ((prompt - cached) * FLASH_IN + cached * FLASH_CACHED + output * FLASH_OUT) / 1_000_000.0 * USD_INR
        } else {
            liteInr(prompt, cached, output)
        }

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
