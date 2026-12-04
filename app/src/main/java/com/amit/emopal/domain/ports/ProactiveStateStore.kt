package com.amit.emopal.domain.ports

import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.model.DrivePersona

/**
 * The one piece of companion state that has to outlive process death: a mute set before the app
 * was swiped away still has to hold once [com.amit.emopal.service.CompanionService] has stopped
 * and a background nudge check runs in a freshly cold-started process.
 */
interface ProactiveStateStore {
    fun mutedUntil(): Long
    fun setMutedUntil(until: Long)

    /** Whether the Notification Access explanation has already been spoken once — see
     *  [com.amit.emopal.domain.usecase.ExecuteCommandUseCase]'s music-permission gate. Asked at
     *  most once ever, not once per session. */
    fun notificationAccessAsked(): Boolean
    fun setNotificationAccessAsked()

    /** Whether connecting to the car should auto-open the app at all — see
     *  [com.amit.emopal.service.CarConnectionReceiver]. Defaults on. */
    fun autoLaunchEnabled(): Boolean
    fun setAutoLaunchEnabled(enabled: Boolean)

    /** How long to wait after connecting before auto-opening, so whatever else the phone is doing
     *  on connect (Android Auto itself, a music app resuming) gets a head start. Defaults to 10. */
    fun autoLaunchDelaySeconds(): Int
    fun setAutoLaunchDelaySeconds(seconds: Int)

    /** Which [DrivePersona] EMO is in — see [com.amit.emopal.domain.service.PersonaController].
     *  Defaults to [DrivePersona.COMPANION]. */
    fun persona(): DrivePersona
    fun setPersona(persona: DrivePersona)

    /** Which [ConversationLanguage] EMO listens for and speaks back in — see
     *  [com.amit.emopal.domain.usecase.OpenCompanionSessionUseCase]. Defaults to
     *  [ConversationLanguage.DEFAULT]. */
    fun conversationLanguage(): ConversationLanguage
    fun setConversationLanguage(language: ConversationLanguage)

    /** Whether EMO puts photos, maps, search results and videos up on screen next to what it
     *  says — see [com.amit.emopal.domain.model.ScreenCard]. On by default. */
    fun screenCardsEnabled(): Boolean
    fun setScreenCardsEnabled(enabled: Boolean)
}
