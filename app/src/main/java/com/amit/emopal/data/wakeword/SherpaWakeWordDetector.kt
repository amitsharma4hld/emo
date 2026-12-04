package com.amit.emopal.data.wakeword

import android.Manifest
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import com.amit.emopal.domain.ports.WakeWordDetector
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Hey EMO" via sherpa-onnx's zipformer keyword spotter — a 3.3M-parameter open-vocabulary
 * model that runs the wake word as tokenized text against a small always-resident graph, not a
 * per-phrase trained model. That's what makes continuous listening cheap enough to leave running:
 * this is not the conversation model, just the doorbell for it.
 *
 * The [KeywordSpotter] itself is loaded once and kept — reloading a model on every start/stop
 * cycle would make the pause-for-conversation, resume-after gap noticeably slower. Only the
 * [AudioRecord] and its read loop actually stop between cycles.
 */
@Singleton
class SherpaWakeWordDetector @Inject constructor(
    @ApplicationContext private val context: Context
) : WakeWordDetector {

    private val _detections = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override fun detections(): Flow<Unit> = _detections.asSharedFlow()

    private var spotter: KeywordSpotter? = null
    private var audioRecord: AudioRecord? = null
    private var listenJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [start] and [stop] one at a time. Unguarded, two starts landing inside the first one's
     * model load both passed the "already running?" check and each opened an [AudioRecord]; the
     * second overwrote the first's handle, so [stop] could never release the first — an orphaned
     * recording that kept the mic, while Google's recognizer got silence and EMO heard nothing
     * at all (on-device 2026-10-19, `dumpsys audio`: two capture clients, the recognizer
     * silenced). A stop landing mid-start likewise found nothing to stop and was lost.
     */
    private val lifecycle = Mutex()

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun start() = lifecycle.withLock {
        if (listenJob?.isActive == true) return@withLock
        withContext(Dispatchers.IO) {
            val kws = spotter ?: buildSpotter().also { spotter = it }
            val record = buildAudioRecord().also { audioRecord = it }
            record.startRecording()
            listenJob = scope.launch { listen(kws, record) }
        }
    }

    override suspend fun stop() = lifecycle.withLock {
        listenJob?.cancelAndJoin()
        listenJob = null
        audioRecord?.let { runCatching { it.stop(); it.release() } }
        audioRecord = null
    }

    private suspend fun listen(kws: KeywordSpotter, record: AudioRecord) {
        val stream = kws.createStream()
        val buffer = ShortArray(BUFFER_SAMPLES)
        try {
            while (currentCoroutineContext().isActive) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                val samples = FloatArray(read) { buffer[it] / 32768f }
                stream.acceptWaveform(samples, SAMPLE_RATE)
                while (kws.isReady(stream)) {
                    kws.decode(stream)
                    val keyword = kws.getResult(stream).keyword
                    if (keyword.isNotBlank()) {
                        // Reset right after a hit, same as the reference implementation —
                        // otherwise the spotter's internal state stays latched on this
                        // detection and won't fire again.
                        kws.reset(stream)
                        _detections.tryEmit(Unit)
                    }
                }
            }
        } finally {
            stream.release()
        }
    }

    private fun buildSpotter(): KeywordSpotter {
        val modelDir = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$modelDir/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = "$modelDir/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    joiner = "$modelDir/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                ),
                tokens = "$modelDir/tokens.txt",
                modelType = "zipformer2"
            ),
            keywordsFile = "$modelDir/keywords.txt",
            // A bit more headroom than the library defaults (score 1.5, threshold 0.25) — this
            // is a car cabin, and road/HVAC noise eats into the spotter's confidence in a way a
            // quiet test environment doesn't. Verified against the actual bundled bpe.model that
            // "▁HE Y ▁E MO" is the exact tokenization the model was trained on for "HEY EMO", and
            // that it detects fine at the library defaults on clean audio — this margin is purely
            // for road-noise robustness, not compensating for a wrong token sequence.
            keywordsScore = 2.0f,
            keywordsThreshold = 0.15f
        )
        return KeywordSpotter(assetManager = context.assets, config = config)
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun buildAudioRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, FORMAT)
        // VOICE_RECOGNITION, not the plain MIC source — MIC leaves the device's automatic gain
        // control and noise/echo suppression enabled, which are tuned for recording intelligible
        // audio, not for feeding a model trained on raw waveforms. VOICE_RECOGNITION disables
        // that processing so the spotter sees audio closer to what it was trained on.
        return AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, CHANNEL, FORMAT, minBuf * 2
        )
    }

    private companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val BUFFER_SAMPLES = 1600 // 100ms @ 16kHz
    }
}
