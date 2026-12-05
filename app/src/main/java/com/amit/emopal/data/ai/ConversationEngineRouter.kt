package com.amit.emopal.data.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.SessionContext
import dagger.hilt.android.qualifiers.ApplicationContext
import android.util.Log
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import javax.inject.Singleton

/**
 * Hybrid inference, decided per session rather than per turn — switching voices mid-conversation
 * is jarring, so the choice is made once when the session opens and held.
 *
 * Order (2026-12-05, after the prototype-round feedback asked for Gemini Live native audio):
 * 1. [GeminiLiveConversationEngine]: one WebSocket, Gemini's own voice, barge-in.
 * 2. [GeminiTextConversationEngine]: STT → Gemini text → ElevenLabs/platform voice. Used when
 *    Live is switched off (`GEMINI_LIVE=false`), not offered by the backend, or fails to open.
 * 3. [OnDeviceConversationEngine]: no usable network. In a tunnel or with no data left, a slower
 *    pet is much better than a dead one.
 */
@Singleton
class ConversationEngineRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val live: GeminiLiveConversationEngine,
    private val cloud: GeminiTextConversationEngine,
    private val onDevice: OnDeviceConversationEngine
) : ConversationEngine {

    /** Which engine the last [open] actually used. */
    @Volatile private var lastUsed: ConversationEngine? = null

    override val id: String get() = lastUsed?.id ?: if (hasUsableNetwork() && live.isAvailable()) live.id else pickFallback().id

    override suspend fun open(context: SessionContext): ConversationSession {
        if (hasUsableNetwork() && live.isAvailable()) {
            try {
                return live.open(context).also { lastUsed = live }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini Live unavailable, falling back to the text engine", e)
            }
        }
        val engine = pickFallback()
        return engine.open(context).also { lastUsed = engine }
    }

    private fun pickFallback(): ConversationEngine = when {
        hasUsableNetwork() -> cloud
        onDevice.isReady() -> onDevice
        else -> cloud // will fail loudly rather than silently doing nothing
    }

    private fun hasUsableNetwork(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private companion object {
        const val TAG = "EngineRouter"
    }
}
