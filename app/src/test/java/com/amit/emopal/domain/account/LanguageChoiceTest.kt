package com.amit.emopal.domain.account

import com.amit.emopal.domain.model.ConversationLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageChoiceTest {
    @Test fun choiceMapsToServerValueAndConversationLanguage() {
        assertEquals("hindi", LanguageChoice.HINDI.serverValue)
        assertEquals(ConversationLanguage.HINDI, LanguageChoice.HINDI.conversation)
        assertEquals("hinglish", LanguageChoice.HINGLISH.serverValue)
        assertEquals(ConversationLanguage.HINDI, LanguageChoice.HINGLISH.conversation)
        assertEquals("english", LanguageChoice.ENGLISH.serverValue)
        assertEquals(ConversationLanguage.ENGLISH_INDIA, LanguageChoice.ENGLISH.conversation)
    }

    @Test fun fromServerParsesKnownValuesOnly() {
        assertEquals(LanguageChoice.HINDI, LanguageChoice.fromServer("hindi"))
        assertEquals(LanguageChoice.HINGLISH, LanguageChoice.fromServer("hinglish"))
        assertEquals(LanguageChoice.ENGLISH, LanguageChoice.fromServer("english"))
        assertNull(LanguageChoice.fromServer("female"))
        assertNull(LanguageChoice.fromServer(null))
    }

    @Test fun settingsChangeMapsBack() {
        assertEquals(LanguageChoice.HINGLISH, LanguageChoice.fromConversation(ConversationLanguage.HINDI, "hinglish"))
        assertEquals(LanguageChoice.HINDI, LanguageChoice.fromConversation(ConversationLanguage.HINDI, "hindi"))
        assertEquals(LanguageChoice.HINDI, LanguageChoice.fromConversation(ConversationLanguage.HINDI, "english"))
        assertEquals(LanguageChoice.HINDI, LanguageChoice.fromConversation(ConversationLanguage.HINDI, null))
        assertEquals(LanguageChoice.ENGLISH, LanguageChoice.fromConversation(ConversationLanguage.ENGLISH_INDIA, "hindi"))
        assertEquals(LanguageChoice.ENGLISH, LanguageChoice.fromConversation(ConversationLanguage.ENGLISH_US, "hindi"))
    }
}
