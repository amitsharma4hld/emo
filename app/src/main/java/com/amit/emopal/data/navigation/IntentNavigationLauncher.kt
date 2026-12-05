package com.amit.emopal.data.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.amit.emopal.domain.ports.NavigationLauncher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Google Maps' public intent surface — no API key, no SDK, no map drawn by this app. The
 * `google.navigation:` scheme starts turn-by-turn directly (so the driver doesn't have to tap
 * "Start"), and `geo:` with a query opens a nearby search. Both are handed to Maps explicitly
 * when it's installed, and fall back to whatever else claims the URI otherwise.
 *
 * The manifest `<queries>` block has to declare these intents or `resolveActivity` returns null
 * on Android 11+ even though `startActivity` would work — the same package-visibility trap
 * [com.amit.emopal.data.media.SystemMediaControls] already documents.
 */
@Singleton
class IntentNavigationLauncher @Inject constructor(
    @ApplicationContext private val context: Context
) : NavigationLauncher {

    override suspend fun navigateTo(destination: String): Boolean {
        val uri = Uri.parse("google.navigation:q=" + Uri.encode(destination) + "&mode=d")
        return launch(Intent(Intent.ACTION_VIEW, uri)).also {
            Log.d(TAG, "navigateTo(\"$destination\") -> $it")
            if (it) lastRouteAt = System.currentTimeMillis()
        }
    }

    @Volatile private var lastRouteAt = 0L

    override fun bringRouteToFront(withinMs: Long): Boolean {
        if (System.currentTimeMillis() - lastRouteAt > withinMs) return false
        // The launcher intent resumes Maps' existing task, route and all, rather than restarting it.
        val intent = context.packageManager.getLaunchIntentForPackage(MAPS_PACKAGE) ?: return false
        return runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Log.d(TAG, "route brought back in front of the music")
            true
        }.onFailure { Log.w(TAG, "couldn't bring Maps to front", it) }.getOrDefault(false)
    }

    override suspend fun findNearby(query: String): Boolean {
        val uri = Uri.parse("geo:0,0?q=" + Uri.encode(query))
        return launch(Intent(Intent.ACTION_VIEW, uri)).also {
            Log.d(TAG, "findNearby(\"$query\") -> $it")
        }
    }

    private fun launch(intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val mapsInstalled = runCatching {
            context.packageManager.getPackageInfo(MAPS_PACKAGE, 0)
        }.isSuccess
        if (mapsInstalled) intent.setPackage(MAPS_PACKAGE)
        return runCatching {
            if (intent.resolveActivity(context.packageManager) == null && mapsInstalled) {
                // Maps is there but didn't claim this exact URI shape — let the system pick.
                intent.setPackage(null)
            }
            context.startActivity(intent)
            true
        }.onFailure { Log.w(TAG, "startActivity failed for $intent", it) }.getOrDefault(false)
    }

    private companion object {
        const val TAG = "IntentNavigationLauncher"
        const val MAPS_PACKAGE = "com.google.android.apps.maps"
    }
}
