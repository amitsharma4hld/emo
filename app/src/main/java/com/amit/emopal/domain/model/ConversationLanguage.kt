package com.amit.emopal.domain.model

/**
 * Which language EMO listens for and speaks back in. Set once from Settings, not auto-detected
 * per turn — [com.amit.emopal.data.media.AndroidSpeechRecognition] needs a real locale hint to
 * transcribe correctly, and a wrong guess mid-drive would be worse than a fixed setting the
 * driver actually controls.
 *
 * [tag] is the IETF BCP-47 code passed both to the platform recognizer/TTS and to Gemini's own
 * `speechConfig.languageCode` for its native voice — one setting
 * drives every language-aware call in [com.amit.emopal.data.ai.GeminiTextConversationEngine].
 */
enum class ConversationLanguage(val tag: String, val label: String) {
    HINDI("hi-IN", "Hindi"),
    ENGLISH_INDIA("en-IN", "English (India)"),
    ENGLISH_US("en-US", "English (US)");

    companion object {
        val DEFAULT = HINDI
    }
}
