package com.amit.emopal.data.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.domain.ports.ConversationEngine
import com.amit.emopal.domain.ports.ConversationSession
import com.amit.emopal.domain.ports.SessionContext
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Picks the engine for a session; held for the whole session.
 *
 * Order (2026-12-09, subscription plans):
 * 1. [HybridConversationEngine]: per-turn flash-lite / Gemini Live behind one voice, paced by
 *    the plan's budget. Needs network; works without Live too (phone's voice, flash-lite only).
 * 2. [OnDeviceConversationEngine]: no usable network. In a tunnel or with no data left, a slower
 *    pet is much better than a dead one.
 *
 * `EMO_ENGINE=live` in local.properties puts the mic-driven [GeminiLiveConversationEngine] first
 * again, for debugging; the hybrid engine is its fallback.
 */
@Singleton
class ConversationEngineRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val live: GeminiLiveConversationEngine,
    private val hybrid: HybridConversationEngine,
    private val onDevice: OnDeviceConversationEngine
) : ConversationEngine {

    /** Which engine the last [open] actually used. */
    @Volatile private var lastUsed: ConversationEngine? = null

    override val id: String get() = lastUsed?.id ?: if (liveFirst()) live.id else pickCloudOrOffline().id

    override suspend fun open(context: SessionContext): ConversationSession {
        Log.i(TAG, "open: EMO_ENGINE=${BuildConfig.EMO_ENGINE} network=${hasUsableNetwork()} liveAvailable=${live.isAvailable()}")
        if (liveFirst()) {
            try {
                return live.open(context).also { lastUsed = live }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Gemini Live unavailable, falling back to the hybrid engine", e)
            }
        }
        val engine = pickCloudOrOffline()
        return engine.open(context).also { lastUsed = engine }
    }

    private fun liveFirst(): Boolean = BuildConfig.EMO_ENGINE == "live" && hasUsableNetwork() && live.isAvailable()

    private fun pickCloudOrOffline(): ConversationEngine = when {
        hasUsableNetwork() -> hybrid
        onDevice.isReady() -> onDevice
        else -> hybrid // will fail loudly rather than silently doing nothing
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
