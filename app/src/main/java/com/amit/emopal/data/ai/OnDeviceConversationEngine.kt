package com.amit.emopal.data.ai

import android.content.Context
import com.amit.emopal.domain.ports.CompanionEvent
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.SessionContext
import com.amit.emopal.domain.ports.SpeechOutput
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline path: Gemma 3n through MediaPipe's LLM Inference API, with platform STT and TTS around
 * it. Slower and dumber than Live, but it works in a tunnel, on the Mumbai–Pune expressway with no
 * signal, and costs nothing per turn.
 *
 * ### About the models you downloaded in AI Edge Gallery
 *
 * You can't reuse them from here. Edge Gallery stores its `.task` / `.litertlm` files in its own
 * app-private directory, and Android's sandbox means EmoPal cannot read another app's files. Your
 * options, in order of how much users will tolerate them:
 *
 * 1. Download the model yourself on first run into `filesDir` (Gemma 3n E2B is ~3 GB — ask on
 *    Wi-Fi, show progress, make it skippable).
 * 2. Let the user pick a file they already have via the Storage Access Framework and copy it in.
 * 3. Ship a small model in the APK — only realistic for Gemma 3 1B, and expansion files make the
 *    build painful.
 *
 * Gemma 3n also takes image input, so this same engine can eventually answer "what am I looking
 * at" without a network round trip.
 */
@Singleton
class OnDeviceConversationEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val speech: SpeechOutput
) : ConversationEngine {

    override val id: String = "gemma-on-device"

    private var inference: LlmInference? = null

    fun isReady(): Boolean = modelFile().exists()

    private fun modelFile() = File(context.filesDir, MODEL_FILE)

    override suspend fun open(context: SessionContext): ConversationSession {
        val engine = inference ?: LlmInference.createFromOptions(
            this.context,
            LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelFile().absolutePath)
                .setMaxTokens(1024)
                .setPreferredBackend(LlmInference.Backend.GPU)
                .build()
        ).also { inference = it }

        return OnDeviceSession(engine, PersonaPrompt.build(context))
    }

    private inner class OnDeviceSession(
        private val engine: LlmInference,
        private val persona: String
    ) : ConversationSession {

        private val _events = MutableSharedFlow<CompanionEvent>(extraBufferCapacity = 16)
        override val events: Flow<CompanionEvent> = _events.asSharedFlow()
        private var ambient: String = ""

        private val session = LlmInferenceSession.createFromOptions(
            engine,
            LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTemperature(0.8f)
                .setTopK(40)
                .build()
        )

        override suspend fun sendText(text: String) {
            session.addQueryChunk(buildString {
                appendLine(persona)
                if (ambient.isNotBlank()) appendLine(ambient)
                appendLine("User: $text")
                append("Pet: ")
            })
            val reply = session.generateResponse().trim()
            _events.emit(CompanionEvent.Said(reply))
            speech.say(reply)
            _events.emit(CompanionEvent.Idle)
        }

        override suspend fun updateContext(summary: String) { ambient = summary }

        override suspend fun interrupt() = speech.stop()

        override suspend fun close() = session.close()
    }

    private companion object { const val MODEL_FILE = "gemma-3n-E2B-it.litertlm" }
}
