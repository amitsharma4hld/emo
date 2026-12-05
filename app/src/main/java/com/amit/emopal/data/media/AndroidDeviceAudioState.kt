package com.amit.emopal.data.media

import android.content.Context
import android.media.AudioManager
import com.amit.emopal.domain.ports.DeviceAudioState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidDeviceAudioState @Inject constructor(
    @ApplicationContext private val context: Context,
    private val communicationRoute: CommunicationAudioRoute
) : DeviceAudioState {

    private val audioManager: AudioManager
        get() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /**
     * A cellular call, or a VoIP call (WhatsApp, Meet) in communication mode. Not EmoPal's own
     * Gemini Live session, which holds communication mode for echo cancelling: counting that made
     * every Live session look like an incoming call and end itself ~3 s in (on-device 2026-12-05).
     * The cost: a VoIP call that starts *during* a Live session isn't noticed until it ends.
     */
    override fun isCallActive(): Boolean = when (audioManager.mode) {
        AudioManager.MODE_IN_CALL -> true
        AudioManager.MODE_IN_COMMUNICATION -> !communicationRoute.isHeldByUs
        else -> false
    }

    override fun isMusicPlaying(): Boolean = audioManager.isMusicActive
}
