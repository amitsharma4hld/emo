package com.amit.emopal.data.media

import android.content.Context
import android.media.AudioManager
import com.amit.emopal.domain.ports.DeviceAudioState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidDeviceAudioState @Inject constructor(
    @ApplicationContext private val context: Context
) : DeviceAudioState {

    private val audioManager: AudioManager
        get() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun isCallActive(): Boolean =
        audioManager.mode == AudioManager.MODE_IN_CALL ||
            audioManager.mode == AudioManager.MODE_IN_COMMUNICATION

    override fun isMusicPlaying(): Boolean = audioManager.isMusicActive
}
