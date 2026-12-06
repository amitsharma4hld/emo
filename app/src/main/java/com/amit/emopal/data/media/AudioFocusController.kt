package com.amit.emopal.data.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Neither voice path (platform TTS, Gemini Live's own audio track) ever asked the system for audio
 * focus — they just wrote to an output stream and hoped. That's inaudible on a lot of real
 * Android Auto setups: focus is what the OS uses to decide whose audio actually reaches the head
 * unit and whose gets ducked, and it's what the Bluetooth/AA bridge keys routing off. Without a
 * focus request, EMO's audio can render "successfully" on the phone side while never actually
 * getting bridged to the car speakers, while the music that *does* hold focus keeps playing
 * untouched — exactly the "music plays, EMO doesn't" symptom this exists to fix.
 *
 * `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` + navigation-guidance usage matches what turn-by-turn nav
 * apps do: the car lowers the music instead of pausing it, EMO talks over the top, then it's
 * released and the music comes back up.
 *
 * A Live conversation passes `pauseOthers`: the music pauses instead, like a phone call. Ducked
 * music still reaches the car's hands-free mic and its lyrics were transcribed and answered as
 * if the driver had said them (drive 2026-12-06). It resumes when focus is abandoned.
 */
@Singleton
class AudioFocusController @Inject constructor(
    @ApplicationContext context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var focusRequest: AudioFocusRequest? = null

    @Synchronized
    fun request(pauseOthers: Boolean = false) {
        if (focusRequest != null) return
        val newRequest = AudioFocusRequest.Builder(
            if (pauseOthers) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        )
            .setAudioAttributes(attributes)
            .build()
        audioManager.requestAudioFocus(newRequest)
        focusRequest = newRequest
    }

    @Synchronized
    fun abandon() {
        val current = focusRequest ?: return
        audioManager.abandonAudioFocusRequest(current)
        focusRequest = null
    }
}
