package com.amit.emopal.domain.metrics

/**
 * What a Live conversation costs, from the token counts the server reports (`usageMetadata`),
 * not from talk time: every turn rereads the whole context, so history size dominates.
 *
 *   cost = Σ turns (prompt audio × p_audio_in + prompt text × p_text_in)
 *        + response audio × p_audio_out + response text × p_text_out
 *
 * Maps and Cloud Run are billed separately and aren't in here.
 */
data class LivePrices(
    val audioInPerM: Double,
    val textInPerM: Double,
    val audioOutPerM: Double,
    val textOutPerM: Double
) {
    companion object {
        /**
         * `gemini-3.8-live`, USD per 1M tokens, paid tier, as listed on the Gemini API pricing
         * page (aistudio.google.com/docs/pricing) on 2026-12-05. Vertex list prices weren't
         * readable that day; check the Vertex AI pricing page before quoting these to a fleet.
         */
        val GEMINI_3_8_LIVE = LivePrices(audioInPerM = 3.00, textInPerM = 0.75, audioOutPerM = 12.00, textOutPerM = 4.50)

        /** `gemini-2.5-flash-native-audio` (same page, same date, same caveat). */
        val GEMINI_2_5_NATIVE_AUDIO = LivePrices(audioInPerM = 3.00, textInPerM = 0.50, audioOutPerM = 12.00, textOutPerM = 2.00)

        fun forModel(model: String): LivePrices =
            if ("2.5" in model) GEMINI_2_5_NATIVE_AUDIO else GEMINI_3_8_LIVE
    }
}

object LiveCostModel {
    fun costUsd(
        prices: LivePrices,
        promptAudioTokens: Long,
        promptTextTokens: Long,
        responseAudioTokens: Long,
        responseTextTokens: Long
    ): Double = (
        promptAudioTokens * prices.audioInPerM +
            promptTextTokens * prices.textInPerM +
            responseAudioTokens * prices.audioOutPerM +
            responseTextTokens * prices.textOutPerM
        ) / 1_000_000.0

    /** Scales one measured session up to a shift: cost per minute of session × minutes of talk. */
    fun perShiftUsd(sessionCostUsd: Double, sessionMinutes: Double, talkMinutesPerShift: Double): Double =
        if (sessionMinutes <= 0.0) 0.0 else sessionCostUsd / sessionMinutes * talkMinutesPerShift
}
