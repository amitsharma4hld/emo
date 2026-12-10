package com.amit.emopal.domain.account

import com.amit.emopal.domain.model.ConversationLanguage

/**
 * What the driver picks in the first-run popup. Hinglish speakers are recognised best by the
 * hi-IN recogniser, so HINGLISH drives [ConversationLanguage.HINDI] and only the server value
 * tells them apart.
 */
enum class LanguageChoice(val serverValue: String, val conversation: ConversationLanguage) {
    HINDI("hindi", ConversationLanguage.HINDI),
    HINGLISH("hinglish", ConversationLanguage.HINDI),
    ENGLISH("english", ConversationLanguage.ENGLISH_INDIA);

    companion object {
        fun fromServer(value: String?): LanguageChoice? = entries.firstOrNull { it.serverValue == value }

        /**
         * Settings changed [language]; the server value to store. Hindi keeps an existing
         * hindi/hinglish value (both mean the hi-IN recogniser), English variants are `english`.
         */
        fun fromConversation(language: ConversationLanguage, currentServer: String?): LanguageChoice =
            when (language) {
                ConversationLanguage.HINDI -> fromServer(currentServer)?.takeIf { it != ENGLISH } ?: HINDI
                ConversationLanguage.ENGLISH_INDIA, ConversationLanguage.ENGLISH_US -> ENGLISH
            }
    }
}
