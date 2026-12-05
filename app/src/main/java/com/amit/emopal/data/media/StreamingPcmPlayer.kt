package com.amit.emopal.data.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay

/**
 * Plays 16-bit mono PCM as it arrives, for EMO's streamed voice. The track is created and started
 * on the first [write], so nothing is opened for a reply that never produces audio.
 *
 * [awaitDrained] is what keeps the mic closed while EMO talks: AudioTrack has no completion
 * callback, so it waits for the playback head to reach the last frame written — the caller only
 * re-arms speech recognition after it returns, so the mic never reopens onto EMO's own voice.
 */
class StreamingPcmPlayer(
    private val sampleRate: Int,
    /** Navigation-guidance by default (ducks music, like turn-by-turn). The Live engine uses
     *  `USAGE_VOICE_COMMUNICATION` so its voice is the echo canceller's reference signal. */
    private val usage: Int = AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
) {

    private var track: AudioTrack? = null
    /** A trailing odd byte from the last chunk; 16-bit samples can't be split across writes. */
    private var pendingByte: Byte? = null

    @Volatile var framesWritten = 0L
        private set

    /** Set by [stopNow] — every later [write] is dropped, so nothing reaches the speaker again. */
    @Volatile private var stopped = false

    /** Blocking — call from an IO thread. Blocks when the track's buffer is full, which paces it. */
    fun write(bytes: ByteArray, length: Int) {
        if (length <= 0 || stopped) return
        val data: ByteArray
        var size: Int
        val carried = pendingByte
        if (carried != null) {
            data = ByteArray(length + 1)
            data[0] = carried
            System.arraycopy(bytes, 0, data, 1, length)
            size = length + 1
        } else {
            data = bytes
            size = length
        }
        pendingByte = if (size % 2 != 0) data[size - 1].also { size-- } else null
        if (size == 0) return
        val t = track ?: createTrack().also { track = it; it.play() }
        var offset = 0
        while (offset < size && !stopped) {
            val n = t.write(data, offset, size - offset)
            if (n <= 0) error("AudioTrack.write failed: $n")
            offset += n
        }
        framesWritten += size / 2
    }

    /** True while written audio hasn't finished playing: EMO is audible right now. */
    fun isAudible(): Boolean {
        val t = track ?: return false
        if (stopped) return false
        return (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < framesWritten
    }

    /** Suspends until everything written has actually been played. */
    suspend fun awaitDrained() {
        val t = track ?: return
        val target = framesWritten
        // Bound the wait by the audio's own length plus slack, in case the head stalls.
        val deadline = System.nanoTime() + (target * 1_000_000_000L / sampleRate) + DRAIN_SLACK_NS
        while ((t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < target && System.nanoTime() < deadline) {
            delay(POLL_MS)
        }
        delay(TAIL_MS)
    }

    /**
     * Silence, now — for an interrupted reply. Safe from any thread, including while [write] is
     * blocked on the IO thread: flushing frees the buffer, so that write returns and sees [stopped].
     */
    fun stopNow() {
        stopped = true
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    /** Paused and flushed before stop(): on a streaming track stop() alone plays out everything
     *  still buffered — up to a second of EMO still talking after being told to stop. */
    fun release() {
        track?.let {
            runCatching { it.pause(); it.flush(); it.stop() }
            it.release()
        }
        track = null
    }

    private fun createTrack(): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            // ~1s of buffer: deep enough to ride out network jitter, small enough to start fast.
            .setBufferSizeInBytes(maxOf(minBuffer, sampleRate * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private companion object {
        const val POLL_MS = 20L
        const val DRAIN_SLACK_NS = 1_500_000_000L
        // Covers output latency past the playback head, so the mic doesn't reopen a beat early.
        const val TAIL_MS = 150L
    }
}
