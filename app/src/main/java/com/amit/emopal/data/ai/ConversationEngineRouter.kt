package com.amit.emopal.data.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.SessionContext
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hybrid inference, decided per session rather than per turn — switching voices mid-conversation
 * is jarring, so the choice is made once when the session opens and held.
 *
 * Cloud wins when there's a usable connection because the voice quality and latency are in a
 * different league. On-device is the fallback, not the punishment: in a tunnel or with no data
 * left, a slower pet is much better than a dead one.
 *
 * `cloud` is [GeminiTextConversationEngine]. The Gemini Live engine it replaced had an
 * unresolved SDK bug that stranded tool calls; it was removed along with Firebase (2026-10-09),
 * since Live ran on the Firebase SDK's WebSocket. A copy is in `_to_delete/` if Live is ever
 * rebuilt on [GeminiClient].
 */
@Singleton
class ConversationEngineRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cloud: GeminiTextConversationEngine,
    private val onDevice: OnDeviceConversationEngine
) : ConversationEngine {

    override val id: String get() = pick().id

    override suspend fun open(context: SessionContext): ConversationSession = pick().open(context)

    private fun pick(): ConversationEngine = when {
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
}
