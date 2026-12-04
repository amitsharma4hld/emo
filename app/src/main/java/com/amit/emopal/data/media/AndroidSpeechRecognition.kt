package com.amit.emopal.data.media

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresPermission
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Platform `SpeechRecognizer`, restarted after every result/error — Android's API is single-shot
 * per `startListening()` call, not continuous, so "listening for as long as this session is open"
 * means re-arming it in a loop. Used only by [com.amit.emopal.data.ai.GeminiTextConversationEngine]:
 * the Live engine does its own speech recognition inside its duplex audio session and never
 * touches this class.
 *
 * `SpeechRecognizer` is a `Handler`-bound API — it must be created and driven from the same
 * thread throughout, which is why every call here goes through [scope] (`Dispatchers.Main`)
 * rather than trusting the caller's own thread.
 */
@Singleton
class AndroidSpeechRecognition @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val _utterances = MutableSharedFlow<String>(extraBufferCapacity = 4)
    fun utterances(): Flow<String> = _utterances.asSharedFlow()

    private var recognizer: SpeechRecognizer? = null
    @Volatile private var listening = false
    /** Between [pause] and [listenAgain]: the session is open but EMO is mid-turn. */
    @Volatile private var paused = false
    @Volatile private var languageTag: String = ""

    /**
     * BCP-47 language the recognizer detected for the latest utterance ("en-IN", "hi-IN"), or
     * null when it doesn't report one. Read right after [utterances] emits.
     */
    @Volatile var detectedLanguage: String? = null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restartJob: Job? = null

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun start(languageTag: String) {
        this.languageTag = languageTag
        // This recognizer outlives sessions. A session that ended mid-turn — a music or video
        // turn hands back to the wake word without [listenAgain], on purpose — left [paused] set,
        // and the next session listened once, then could never rearm: "Listening…" on screen with
        // the mic closed until the idle timeout (on-device 2026-10-19). A new session starts open.
        paused = false
        scope.launch {
            if (recognizer != null) return@launch
            listening = true
            Log.d(TAG, "start($languageTag) isRecognitionAvailable=${SpeechRecognizer.isRecognitionAvailable(context)}")
            val r = SpeechRecognizer.createSpeechRecognizer(context)
            r.setRecognitionListener(Listener())
            recognizer = r
            listen(r, languageTag)
        }
    }

    /** Call once the app is actually done with a heard utterance (replied, or decided not to) —
     *  NOT automatic after [onResults]. A recognized result doesn't rearm itself: without this,
     *  the recognizer keeps listening while [com.amit.emopal.data.ai.GeminiTextConversationEngine]
     *  is still generating/speaking a reply to the *previous* one, queuing up a backlog of
     *  utterances that then fire off a burst of back-to-back model calls once the first reply
     *  finally finishes — exactly what blew through a 5-request free-tier quota in one go the
     *  first time this ran. [onError] still rearms itself immediately: a no-match/timeout means
     *  there's nothing pending to finish first. */
    fun listenAgain() {
        paused = false
        rearm()
    }

    /**
     * Mic off for the length of one turn, without tearing the recognizer down. Every turn needs
     * this — not only ones a heard utterance started: an app hint ("entered Jaipur") makes EMO
     * speak too, and an armed recognizer then transcribes EMO's own voice and hands it back as
     * something the person said. `cancel()` can itself report an error, so [paused] is what keeps
     * [onError]'s rearm from undoing this.
     */
    fun pause() {
        paused = true
        scope.launch {
            restartJob?.cancel()
            runCatching { recognizer?.cancel() }
        }
    }

    fun stop() {
        scope.launch {
            listening = false
            restartJob?.cancel()
            recognizer?.setRecognitionListener(null)
            recognizer?.destroy()
            recognizer = null
        }
    }

    private fun listen(r: SpeechRecognizer, languageTag: String) {
        Log.d(TAG, "listen() calling startListening")
        detectedLanguage = null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            // Without these, the recognizer transcribes everything in the configured language:
            // spoken English came out as Devanagari ("कैन यू टेल मी…", seen 2026-10-09), and the
            // model then couldn't tell it was English. Detection + switching lets the recognizer
            // move to English mid-session, so English arrives as English. Android 14+, and only
            // honoured by recognizers that support it — older ones just ignore these extras.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val allowed = arrayListOf(languageTag).apply { DETECTABLE.forEach { if (it !in this) add(it) } }
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, allowed)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, allowed)
            }
        }
        runCatching { r.startListening(intent) }
            .onFailure { Log.w(TAG, "startListening threw", it) }
    }

    /** A same-frame restart sometimes throws/errors as "busy" on some OEM recognizer
     *  implementations — a short delay avoids a tight error/restart loop. */
    private fun rearm() {
        val r = recognizer ?: return
        if (!listening || paused) return
        val tag = languageTag
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(RESTART_DELAY_MS)
            if (listening && !paused) listen(r, tag)
        }
    }

    private inner class Listener : RecognitionListener {
        override fun onLanguageDetection(results: Bundle) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            val language = results.getString(SpeechRecognizer.DETECTED_LANGUAGE)
            Log.d(TAG, "onLanguageDetection: $language (confidence ${results.getInt(SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL)})")
            if (!language.isNullOrBlank()) detectedLanguage = language
        }

        override fun onResults(results: Bundle) {
            val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                results.getString(SpeechRecognizer.DETECTED_LANGUAGE)?.takeIf { it.isNotBlank() }?.let { detectedLanguage = it }
            }
            Log.d(TAG, "onResults: $text (detected=$detectedLanguage)")
            // Deliberately no rearm() here — see listenAgain()'s doc.
            text?.takeIf { it.isNotBlank() }?.let { _utterances.tryEmit(it) } ?: rearm()
        }

        // ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT fire constantly during ordinary silence — not
        // failures, just "nothing said yet" — so every error just means listen again, right away.
        override fun onError(error: Int) {
            Log.d(TAG, "onError: ${errorName(error)} ($error)")
            rearm()
        }

        override fun onReadyForSpeech(params: Bundle?) { Log.d(TAG, "onReadyForSpeech") }
        override fun onBeginningOfSpeech() { Log.d(TAG, "onBeginningOfSpeech") }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() { Log.d(TAG, "onEndOfSpeech") }
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun errorName(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        else -> "UNKNOWN"
    }

    private companion object {
        const val TAG = "SpeechRecognition"
        const val RESTART_DELAY_MS = 300L
        /** What EMO can be spoken to in, besides the configured language. */
        val DETECTABLE = listOf("hi-IN", "en-IN")
    }
}
