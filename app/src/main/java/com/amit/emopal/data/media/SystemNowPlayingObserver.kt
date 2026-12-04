package com.amit.emopal.data.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import com.amit.emopal.domain.model.NowPlayingTrack
import com.amit.emopal.domain.ports.NowPlayingObserver
import com.amit.emopal.service.CompanionNotificationListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The other half of [SystemMediaControls.sendKey] — that method already fetches a [MediaController]
 * for pause/next and throws away everything on it except the ability to send a key event. This
 * class keeps hold of the same kind of controller instead, persistently, so title/artist/playback
 * state can be observed live rather than read once and discarded.
 *
 * Deliberately not shared with [SystemMediaControls]: that class's controller lookups are one-shot
 * (fetch, press one key, forget); this one's lifecycle spans the whole observation — a session can
 * change apps or disappear mid-drive, which the one-shot lookup never had to notice.
 */
@Singleton
class SystemNowPlayingObserver @Inject constructor(
    @ApplicationContext private val context: Context
) : NowPlayingObserver {

    private val manager: MediaSessionManager?
        get() = context.getSystemService(MediaSessionManager::class.java)

    private val component = ComponentName(context, CompanionNotificationListener::class.java)

    override fun hasAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    override suspend fun current(): NowPlayingTrack? = pickActive().toTrack()

    override fun observe(): Flow<NowPlayingTrack?> = callbackFlow {
        if (!hasAccess()) {
            trySend(null)
            awaitClose {}
            return@callbackFlow
        }

        var current: MediaController? = null
        lateinit var controllerCallback: MediaController.Callback

        fun attach(controller: MediaController?) {
            current?.unregisterCallback(controllerCallback)
            current = controller
            controller?.registerCallback(controllerCallback)
            trySend(controller.toTrack())
        }

        controllerCallback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                trySend(current.toTrack(metadata = metadata))
            }
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                trySend(current.toTrack(state = state))
            }
            override fun onSessionDestroyed() {
                attach(pickActive())
            }
        }

        val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            attach(controllers?.firstOrNull())
        }
        runCatching { manager?.addOnActiveSessionsChangedListener(sessionsListener, component) }

        attach(pickActive())

        awaitClose {
            current?.unregisterCallback(controllerCallback)
            runCatching { manager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        }
    }.distinctUntilChanged()

    /** [PlaybackState.getPosition] is as of its last update; while playing, the head has moved
     *  on by the time since, at the playback speed. */
    private fun PlaybackState.currentPositionMs(): Long {
        if (state != PlaybackState.STATE_PLAYING || lastPositionUpdateTime <= 0L) return position.coerceAtLeast(0L)
        val sinceUpdate = SystemClock.elapsedRealtime() - lastPositionUpdateTime
        return (position + (sinceUpdate * playbackSpeed).toLong()).coerceAtLeast(0L)
    }

    /** Access can be revoked in Settings while this is running — [getActiveSessions] throws a
     *  [SecurityException] rather than returning empty when that happens. */
    private fun pickActive(): MediaController? =
        runCatching { manager?.getActiveSessions(component)?.firstOrNull() }.getOrNull()

    private fun MediaController?.toTrack(
        metadata: MediaMetadata? = this?.metadata,
        state: PlaybackState? = this?.playbackState
    ): NowPlayingTrack? {
        if (this == null) return null
        return NowPlayingTrack(
            title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
            artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            isPlaying = state?.state == PlaybackState.STATE_PLAYING,
            packageName = packageName,
            timestamp = System.currentTimeMillis(),
            positionMs = state?.currentPositionMs() ?: 0L
        )
    }
}
