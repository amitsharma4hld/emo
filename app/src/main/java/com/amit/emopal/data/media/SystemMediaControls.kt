package com.amit.emopal.data.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.service.media.MediaBrowserService
import android.util.Log
import android.view.KeyEvent
import com.amit.emopal.domain.ports.MediaControls
import com.amit.emopal.service.CompanionNotificationListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * ### The Android Auto correction
 *
 * EmoPal cannot appear on your car's screen. Android Auto only projects apps in the navigation,
 * media, messaging, POI and IOT categories — an animated pet is none of those, and Google will not
 * certify one. What actually happens is simpler and works today: the phone stays on the dash mount
 * running EmoPal, and when the pet starts music it plays through whatever audio route the car is
 * using. If the phone is also plugged into Android Auto, the track appears on the car's media
 * screen because it's coming from Spotify or YouTube Music, not from us.
 *
 * So "control the car" really means "control other media apps on this phone", which is
 * [MediaSessionManager] plus a Notification Listener grant. That grant is a scary settings screen;
 * explain it before sending the user there, and fall back to search intents if they decline.
 */
@Singleton
class SystemMediaControls @Inject constructor(
    @ApplicationContext private val context: Context
) : MediaControls {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = OkHttpClient.Builder()
        .callTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    /**
     * Three routes, quietest first. "Opened YouTube Music on the right song and left it paused"
     * (reported 2026-10-15) was route 3 alone with a blind timed PLAY press: on a warm app the
     * press landed before the search result loaded, on a cold one before its session existed.
     *
     * 1. The player already has a session that takes ACTION_PLAY_FROM_SEARCH → ask it directly,
     *    the way Assistant and Android Auto do. Nothing opens; it just plays.
     * 2. No session yet → bind its MediaBrowserService and ask the session that hands back. Some
     *    players only accept browser connections from allowlisted callers; a refusal falls through.
     * 3. The PLAY_FROM_SEARCH intent, then press play once the *new* track has actually loaded
     *    (see [pressPlayWhenLoaded]), not on a timer.
     *
     * Routes 1 and 3's load-watching need the Notification Access grant (to see sessions);
     * without it, route 2 and route 3's blind fallback still work.
     */
    override suspend fun playMusic(query: String): Boolean = runCatching {
        val target = musicPackage()
        Log.d(TAG, "playMusic(\"$query\") target=$target")
        if (target == YT_MUSIC && playViaYouTubeMusicLink(query)) return@runCatching true
        if (target != null) {
            val live = activeSessions().firstOrNull { it.packageName == target }
            if (live != null && live.supportsPlayFromSearch() && playFromSearchAccepted(live, query)) {
                Log.d(TAG, "route 1: playFromSearch on live session of $target")
                scope.launch { ensurePlaying(live) }
                return@runCatching true
            }
            if (playViaBrowser(target, query)) return@runCatching true
        }
        playViaIntent(query, target)
    }.onFailure { Log.e(TAG, "playMusic(\"$query\") threw", it) }.getOrDefault(false)

    /**
     * YouTube Music refuses playFromSearch and browser connections from non-Google callers
     * ("SearchMediaItems failed", error 1), and its PLAY_FROM_SEARCH intent only opens the search
     * screen. A watch link plays at once, warm or cold — so resolve the query to a video id via
     * YouTube's public results page (no API key) and open that. Verified on-device 2026-10-15.
     */
    private suspend fun playViaYouTubeMusicLink(query: String): Boolean {
        val id = withContext(Dispatchers.IO) { youtubeVideoId("$query song") }
        if (id == null) {
            Log.d(TAG, "YT Music: no video id for \"$query\" — falling back")
            return false
        }
        val before = activeSessions().firstOrNull { it.packageName == YT_MUSIC }
            ?.metadata?.description?.title?.toString()
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=$id"))
                .setPackage(YT_MUSIC)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        Log.d(TAG, "YT Music: opened watch?v=$id for \"$query\"")
        scope.launch { pressPlayWhenLoaded(YT_MUSIC, before) }
        return true
    }

    /** No " song" suffix here, unlike the music path — "how to change a tyre" is not a song. */
    override suspend fun findVideoId(query: String): String? =
        withContext(Dispatchers.IO) { youtubeVideoId(query) }

    private fun youtubeVideoId(query: String): String? = runCatching {
        val request = Request.Builder()
            .url("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
            .header("User-Agent", "Mozilla/5.0")
            .header("Accept-Language", "en")
            .build()
        http.newCall(request).execute().use { response ->
            VIDEO_ID.find(response.body?.string().orEmpty())?.groupValues?.get(1)
        }
    }.onFailure { Log.w(TAG, "YouTube lookup for \"$query\" failed", it) }.getOrNull()

    /** playFromSearch is fire-and-forget; a refusing player reports STATE_ERROR within ~200ms. */
    private suspend fun playFromSearchAccepted(controller: MediaController, query: String): Boolean {
        controller.transportControls.playFromSearch(query, Bundle())
        delay(SEARCH_VERDICT_MS)
        val refused = controller.playbackState?.state == PlaybackState.STATE_ERROR
        if (refused) Log.d(TAG, "route 1: ${controller.packageName} refused playFromSearch")
        return !refused
    }

    /** Route 2. Bound on Main — MediaBrowser delivers its callbacks on the constructing thread. */
    private suspend fun playViaBrowser(target: String, query: String): Boolean {
        val service = context.packageManager
            .queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(target), 0)
            .firstOrNull()?.serviceInfo ?: return false
        val component = ComponentName(service.packageName, service.name)
        val browser = withContext(Dispatchers.Main) {
            withTimeoutOrNull(BROWSER_CONNECT_TIMEOUT_MS) {
                suspendCancellableCoroutine<MediaBrowser?> { cont ->
                    var created: MediaBrowser? = null
                    val callback = object : MediaBrowser.ConnectionCallback() {
                        override fun onConnected() { if (cont.isActive) cont.resume(created) }
                        override fun onConnectionFailed() { if (cont.isActive) cont.resume(null) }
                        override fun onConnectionSuspended() { if (cont.isActive) cont.resume(null) }
                    }
                    created = MediaBrowser(context, component, callback, null).also { it.connect() }
                    cont.invokeOnCancellation { created?.disconnect() }
                }
            }
        }
        if (browser == null) {
            Log.d(TAG, "route 2: $component refused or timed out")
            return false
        }
        val controller = MediaController(context, browser.sessionToken)
        if (!controller.supportsPlayFromSearch()) {
            Log.d(TAG, "route 2: $target session doesn't take play-from-search")
            withContext(Dispatchers.Main) { browser.disconnect() }
            return false
        }
        controller.transportControls.playFromSearch(query, Bundle())
        Log.d(TAG, "route 2: playFromSearch via browser service of $target")
        scope.launch {
            ensurePlaying(controller)
            // Held a little past the play: dropping the only bound client the instant a cold
            // service starts can let it tear itself down before it promotes to foreground.
            delay(BROWSER_HOLD_MS)
            withContext(Dispatchers.Main) { browser.disconnect() }
        }
        return true
    }

    /** Route 3 — the original behaviour, aimed at [target] when we know it. */
    private fun playViaIntent(query: String, target: String?): Boolean {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
            putExtra(android.app.SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (target != null) setPackage(target)
        }
        // What was showing before the search, so "loaded" means "a different track", not "the
        // session exists" — a warm player's session exists long before the result does.
        val before = target?.let { pkg -> activeSessions().firstOrNull { it.packageName == pkg } }
            ?.metadata?.description?.title?.toString()
        context.startActivity(intent)
        Log.d(TAG, "route 3: PLAY_FROM_SEARCH intent to ${target ?: "(system pick)"}")
        scope.launch { pressPlayWhenLoaded(target, before) }
        return true
    }

    /**
     * Polls for the target's session to show a track other than [titleBefore], then presses play
     * once if it isn't already playing — YouTube Music, reliably, loads a PLAY_FROM_SEARCH result
     * paused despite the intent's contract. Bounded by [LOAD_WAIT_MS].
     */
    private suspend fun pressPlayWhenLoaded(target: String?, titleBefore: String?) {
        val deadline = System.currentTimeMillis() + LOAD_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            val controller = activeSessions().pick(target) ?: continue
            val title = controller.metadata?.description?.title?.toString()
            if (title == null || title == titleBefore) continue
            if (controller.isPlayingOrBuffering()) {
                Log.d(TAG, "route 3: \"$title\" started on its own")
                return
            }
            delay(SETTLE_MS)
            controller.transportControls.play()
            Log.d(TAG, "route 3: \"$title\" loaded paused — pressed play")
            return
        }
        // Never saw a new track (no Notification Access, or a very slow app) — the old blind
        // press is still better than nothing.
        Log.d(TAG, "route 3: no new track seen within ${LOAD_WAIT_MS}ms — blind play press")
        sendKey(KeyEvent.KEYCODE_MEDIA_PLAY, target)
    }

    /** After a playFromSearch: some players queue the result and wait. Press play if so. */
    private suspend fun ensurePlaying(controller: MediaController) {
        delay(ENSURE_PLAYING_AFTER_MS)
        val state = controller.playbackState?.state
        Log.d(TAG, "${controller.packageName} state ${state} after search")
        // Not on ERROR: play() would resume whatever was queued before — the wrong song.
        if (state != PlaybackState.STATE_ERROR && !controller.isPlayingOrBuffering()) {
            controller.transportControls.play()
        }
    }

    /**
     * Which app plays it: the default PLAY_FROM_SEARCH handler if one is set; else whichever
     * known player has a live session (it's the one in use); else the first known player
     * installed. Null leaves it to the system chooser.
     */
    private fun musicPackage(): String? {
        val pm = context.packageManager
        val resolved = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).resolveActivity(pm)?.packageName
        // "android" / a resolver package means no default is set and a chooser would show.
        if (resolved != null && resolved != "android" && !resolved.contains("resolver")) return resolved
        val live = activeSessions().map { it.packageName }
        KNOWN_PLAYERS.firstOrNull { it in live }?.let { return it }
        return KNOWN_PLAYERS.firstOrNull { pkg -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess }
    }

    /** Empty without Notification Access — getActiveSessions throws SecurityException then. */
    private fun activeSessions(): List<MediaController> = runCatching {
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return emptyList()
        manager.getActiveSessions(ComponentName(context, CompanionNotificationListener::class.java))
    }.onFailure { Log.w(TAG, "no media session access (Notification Access not bound): ${it.message}") }
        .getOrDefault(emptyList())

    private fun MediaController.supportsPlayFromSearch(): Boolean =
        (playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L

    private fun MediaController.isPlayingOrBuffering(): Boolean =
        playbackState?.state == PlaybackState.STATE_PLAYING ||
            playbackState?.state == PlaybackState.STATE_BUFFERING

    /**
     * `audioOnly` is not a YouTube feature — it's a deliberate downgrade. Moving, we hand the query
     * to a music app instead of the video app, so nothing renders a moving picture in the driver's
     * eyeline.
     */
    override suspend fun playVideo(query: String, audioOnly: Boolean): Boolean {
        if (audioOnly) return playMusic(query)
        return runCatching {
            val uri = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    override suspend fun pause(): Boolean = sendKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
    override suspend fun next(): Boolean = sendKey(KeyEvent.KEYCODE_MEDIA_NEXT)

    /**
     * [targetPackage] is a preference, not a requirement — for plain pause/next whatever's active
     * is correct by definition. Without Notification Access (reinstalls drop it) there are no
     * sessions to see; [AudioManager.dispatchMediaKeyEvent] needs no permission and the system
     * routes it to the most recently active media session — the player we just launched.
     */
    private fun sendKey(keyCode: Int, targetPackage: String? = null): Boolean = runCatching {
        val controller = activeSessions().pick(targetPackage)
        Log.d(TAG, "sendKey($keyCode, target=$targetPackage): picked=${controller?.packageName ?: "(system routing)"}")
        if (controller != null) {
            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        } else {
            val audio = context.getSystemService(AudioManager::class.java) ?: return@runCatching false
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        true
    }.onFailure { Log.e(TAG, "sendKey($keyCode, target=$targetPackage) threw", it) }.getOrDefault(false)

    private fun List<MediaController>.pick(targetPackage: String?): MediaController? =
        (targetPackage?.let { pkg -> firstOrNull { it.packageName == pkg } }) ?: firstOrNull()

    private companion object {
        const val TAG = "SystemMediaControls"

        const val YT_MUSIC = "com.google.android.apps.youtube.music"
        val VIDEO_ID = Regex(""""videoRenderer":\{"videoId":"([A-Za-z0-9_-]{11})"""")
        const val LOOKUP_TIMEOUT_MS = 4_000L
        const val SEARCH_VERDICT_MS = 600L

        const val BROWSER_CONNECT_TIMEOUT_MS = 3_000L
        const val BROWSER_HOLD_MS = 5_000L
        const val ENSURE_PLAYING_AFTER_MS = 2_500L
        // A cold YouTube Music launch plus search can take several seconds.
        const val LOAD_WAIT_MS = 8_000L
        const val POLL_MS = 300L
        // A freshly loaded track can ignore a play press for a beat while it prepares.
        const val SETTLE_MS = 400L

        val KNOWN_PLAYERS = listOf(
            "com.google.android.apps.youtube.music",
            "com.spotify.music",
            "com.jio.media.jiobeats",   // JioSaavn
            "com.gaana",
            "com.bsbportal.music",      // Wynk
            "com.amazon.mp3",
            "com.sec.android.app.music" // Samsung Music
        )
    }
}
