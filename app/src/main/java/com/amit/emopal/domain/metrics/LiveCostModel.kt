package com.amit.emopal.domain.metrics

/**
 * What a Live conversation costs, from the token counts the server reports (`usageMetadata`),
 * not from talk time: every turn rereads the whole context, so history size dominates.
 *
 *   cost = Σ turns (prompt audio × p_audio_in + prompt text × p_text_in)
 *        + response audio × p_audio_out + response text × p_text_out
 *
 * Response text is what `responseTokenCount` holds beyond the audio: the model's thinking
 * (`thoughtsTokenCount`) isn't billed. Checked against the Vertex bill for 5–6 Dec 2026 (SKU
 * export): billed text out matched reply text alone, at the same share of usage as audio out.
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
         * `gemini-3.8-live`, USD per 1M tokens. Confirmed against the project's Vertex AI bill
         * on 2026-12-06: every "Gemini 3.8 Live … Online Predictions" SKU works out to these
         * prices at the bill's ₹92.4 per dollar.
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
