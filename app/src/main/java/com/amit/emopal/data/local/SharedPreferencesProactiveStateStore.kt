package com.amit.emopal.data.local

import android.content.Context
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.ports.ProactiveStateStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SharedPreferencesProactiveStateStore @Inject constructor(
    @ApplicationContext context: Context,
    private val syncTrigger: SyncTrigger
) : ProactiveStateStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun mutedUntil(): Long = prefs.getLong(KEY_MUTED_UNTIL, 0L)

    override fun setMutedUntil(until: Long) {
        prefs.edit().putLong(KEY_MUTED_UNTIL, until).apply()
    }

    override fun notificationAccessAsked(): Boolean = prefs.getBoolean(KEY_NOTIFICATION_ACCESS_ASKED, false)

    override fun setNotificationAccessAsked() {
        prefs.edit().putBoolean(KEY_NOTIFICATION_ACCESS_ASKED, true).apply()
    }

    override fun autoLaunchEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_LAUNCH_ENABLED, true)

    override fun setAutoLaunchEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_LAUNCH_ENABLED, enabled).apply()
        syncTrigger.poke()
    }

    override fun autoLaunchDelaySeconds(): Int = prefs.getInt(KEY_AUTO_LAUNCH_DELAY_SECONDS, DEFAULT_AUTO_LAUNCH_DELAY_SECONDS)

    override fun setAutoLaunchDelaySeconds(seconds: Int) {
        prefs.edit().putInt(KEY_AUTO_LAUNCH_DELAY_SECONDS, seconds).apply()
        syncTrigger.poke()
    }

    override fun persona(): DrivePersona =
        prefs.getString(KEY_PERSONA, null)
            ?.let { name -> DrivePersona.entries.firstOrNull { it.name == name } }
            ?: DrivePersona.COMPANION

    override fun setPersona(persona: DrivePersona) {
        prefs.edit().putString(KEY_PERSONA, persona.name).apply()
        syncTrigger.poke()
    }

    override fun conversationLanguage(): ConversationLanguage =
        prefs.getString(KEY_CONVERSATION_LANGUAGE, null)
            ?.let { name -> ConversationLanguage.entries.firstOrNull { it.name == name } }
            ?: ConversationLanguage.DEFAULT

    override fun setConversationLanguage(language: ConversationLanguage) {
        prefs.edit().putString(KEY_CONVERSATION_LANGUAGE, language.name).apply()
        syncTrigger.poke()
    }

    override fun screenCardsEnabled(): Boolean = prefs.getBoolean(KEY_SCREEN_CARDS_ENABLED, true)

    override fun setScreenCardsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCREEN_CARDS_ENABLED, enabled).apply()
        syncTrigger.poke()
    }

    private companion object {
        const val KEY_PERSONA = "drive_persona"
        const val KEY_CONVERSATION_LANGUAGE = "conversation_language"
        const val KEY_SCREEN_CARDS_ENABLED = "screen_cards_enabled"
        const val PREFS_NAME = "proactive_state"
        const val KEY_MUTED_UNTIL = "muted_until"
        const val KEY_NOTIFICATION_ACCESS_ASKED = "notification_access_asked"
        const val KEY_AUTO_LAUNCH_ENABLED = "auto_launch_enabled"
        const val KEY_AUTO_LAUNCH_DELAY_SECONDS = "auto_launch_delay_seconds"
        const val DEFAULT_AUTO_LAUNCH_DELAY_SECONDS = 10
    }
}
