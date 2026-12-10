package com.amit.emopal.data.media

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.amit.emopal.domain.ports.SpeechOutput
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/**
 * Platform TTS, used for two things: the on-device engine's replies, and safety lines that must be
 * heard even if the network session is down. An attention alert that depends on a WebSocket is not
 * an attention alert.
 *
 * `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` is deliberate — it ducks music instead of stopping it,
 * and rides the car's navigation audio channel over Bluetooth. But the attributes alone aren't
 * enough over Android Auto in practice — see [AudioFocusController] for why an explicit focus
 * request is what actually gets this heard over car media instead of silently losing to it.
 */
@Singleton
class AndroidSpeechOutput @Inject constructor(
    @ApplicationContext private val context: Context,
    private val audioFocus: AudioFocusController
) : SpeechOutput {

    private var tts: TextToSpeech? = null

    /** More than one utterance can be queued ([TextToSpeech.QUEUE_ADD]) — focus is only released
     *  once the last one in the queue actually finishes, not after each one. */
    private val pendingUtterances = AtomicInteger(0)

    /** Keyed by utteranceId so [say] — a suspend function, implying "wait until said" — actually
     *  does: resumed from [UtteranceProgressListener.onDone]/`onError` for that exact id, not just
     *  "some utterance finished," since [TextToSpeech.QUEUE_ADD] means more than one can be
     *  in flight. Before this, `say()` returned the instant `speak()` was *called*, not when
     *  speech actually finished — harmless for a fire-and-forget safety line, but it meant nothing
     *  in this app could reliably sequence "say X, then do Y once X is actually done," which is
     *  exactly what [com.amit.emopal.data.ai.HybridConversationEngine] needs: reopening the mic
     *  before EMO's own reply finishes speaking means the mic can hear EMO's own voice. */
    private val waiting = ConcurrentHashMap<String, Continuation<Unit>>()

    private suspend fun engine(): TextToSpeech = tts ?: suspendCancellableCoroutine { cont ->
        lateinit var instance: TextToSpeech
        instance = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                instance.language = Locale("en", "IN")
                instance.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                instance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        releaseIfIdle()
                        utteranceId?.let { waiting.remove(it) }?.resume(Unit)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        releaseIfIdle()
                        utteranceId?.let { waiting.remove(it) }?.resume(Unit)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        releaseIfIdle()
                        utteranceId?.let { waiting.remove(it) }?.resume(Unit)
                    }
                    // Fires for an utterance still in the QUEUE_ADD queue when an urgent
                    // QUEUE_FLUSH call cuts it off — onDone/onError never fire for it, so without
                    // this its waiting say() caller would suspend forever.
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        utteranceId?.let { waiting.remove(it) }?.resume(Unit)
                    }
                })
                tts = instance
                cont.resume(instance)
            }
        }
    }

    private fun releaseIfIdle() {
        if (pendingUtterances.decrementAndGet() <= 0) audioFocus.abandon()
    }

    override suspend fun say(text: String, urgent: Boolean) {
        val engine = engine()
        val mode = if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        if (urgent) pendingUtterances.set(0)
        pendingUtterances.incrementAndGet()
        audioFocus.request()
        // The en-IN voice spells Devanagari out or skips it; Hindi text needs the Hindi voice.
        val locale = if (text.any { it in '\u0900'..'\u097F' }) HINDI else ENGLISH_INDIA
        if (engine.voice?.locale?.language != locale.language || engine.voice?.isNetworkConnectionRequired == true) {
            engine.language = locale
            // Prefer a voice installed on the phone: a network voice offline stalls ~10 s before
            // the engine falls back (on-device 2026-12-10), and this voice is the safety fallback.
            offlineVoice(engine, locale)?.let { engine.voice = it }
        }
        val utteranceId = "emopal-${System.nanoTime()}"
        suspendCancellableCoroutine<Unit> { cont ->
            waiting[utteranceId] = cont
            cont.invokeOnCancellation { waiting.remove(utteranceId) }
            engine.speak(text, mode, null, utteranceId)
        }
    }

    private fun offlineVoice(engine: TextToSpeech, locale: Locale): android.speech.tts.Voice? =
        runCatching {
            engine.voices.orEmpty()
                .filter { v ->
                    v.locale.language == locale.language && !v.isNetworkConnectionRequired &&
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty()
                }
                .sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale.country == locale.country }.thenByDescending { it.quality })
                .firstOrNull()
        }.getOrNull()

    private companion object {
        val HINDI: Locale = Locale("hi", "IN")
        val ENGLISH_INDIA: Locale = Locale("en", "IN")
    }

    override fun stop() {
        tts?.stop()
        pendingUtterances.set(0)
        audioFocus.abandon()
    }
}
