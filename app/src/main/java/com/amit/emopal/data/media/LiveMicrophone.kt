package com.amit.emopal.data.media

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlin.math.sqrt

/**
 * The Live engine's microphone: 16 kHz mono 16-bit PCM in [FRAME_MS] frames, on the
 * `VOICE_COMMUNICATION` source with the platform's echo canceller and noise suppressor attached.
 *
 * Echo cancelling is what makes barge-in possible at all. On a phone speaker the mic hears EMO's
 * own voice, and with interruptions on, the server takes that as the driver talking over EMO: the
 * suspected root cause of the old Live engine's cancelled tool calls. The canceller only works
 * when it has EMO's audio as its reference, which is why EMO's voice plays on the communication
 * path too (see [CommunicationAudioRoute] and the player's `USAGE_VOICE_COMMUNICATION`). Over the
 * car's Bluetooth hands-free link the car's own echo cancelling does the work.
 *
 * [echoCancelling] reports whether a canceller actually engaged, so the engine can fall back to
 * gating the mic while EMO talks when it didn't.
 */
class LiveMicrophone {

    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private val effects = mutableListOf<android.media.audiofx.AudioEffect>()

    @Volatile var echoCancelling: Boolean = false
        private set
    @Volatile var noiseSuppression: Boolean = false
        private set

    /**
     * Starts capturing; [onFrame] runs on the capture thread with a reused buffer (copy what you
     * keep), its valid length, and the frame's RMS level (0..32768) for local voice detection.
     */
    @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before any session opens.
    fun start(onFrame: (pcm: ByteArray, length: Int, rms: Float) -> Unit) {
        if (running) return
        val frameBytes = SAMPLE_RATE * FRAME_MS / 1000 * 2
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, frameBytes * 8)
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialize" }
        record = recorder
        attachEffects(recorder.audioSessionId)
        recorder.startRecording()
        running = true
        thread = Thread({
            val buffer = ByteArray(frameBytes)
            while (running) {
                var filled = 0
                while (filled < frameBytes && running) {
                    val n = recorder.read(buffer, filled, frameBytes - filled)
                    if (n <= 0) {
                        if (running) Log.w(TAG, "AudioRecord.read returned $n")
                        running = false
                        break
                    }
                    filled += n
                }
                if (filled == frameBytes) onFrame(buffer, filled, rms(buffer, filled))
            }
        }, "emo-live-mic").apply { priority = Thread.MAX_PRIORITY; start() }
        Log.i(TAG, "mic started: aec=$echoCancelling ns=$noiseSuppression frame=${FRAME_MS}ms")
    }

    fun stop() {
        running = false
        runCatching { record?.stop() }
        thread?.join(500)
        thread = null
        effects.forEach { runCatching { it.release() } }
        effects.clear()
        runCatching { record?.release() }
        record = null
    }

    private fun attachEffects(sessionId: Int) {
        echoCancelling = false
        noiseSuppression = false
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(sessionId)?.let {
                echoCancelling = it.setEnabled(true) == android.media.audiofx.AudioEffect.SUCCESS && it.enabled
                effects += it
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(sessionId)?.let {
                noiseSuppression = it.setEnabled(true) == android.media.audiofx.AudioEffect.SUCCESS && it.enabled
                effects += it
            }
        }
        // Left off on purpose: AGC pumps road noise up between words, which reads as speech to VAD.
        if (AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(sessionId)?.let { it.enabled = false; effects += it }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_MS = 40
        private const val TAG = "LiveMicrophone"

        fun rms(pcm: ByteArray, length: Int): Float {
            val samples = length / 2
            if (samples == 0) return 0f
            var sum = 0.0
            var i = 0
            while (i + 1 < length) {
                val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
                sum += s * s
                i += 2
            }
            return sqrt(sum / samples).toFloat()
        }
    }
}
