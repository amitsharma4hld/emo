package com.amit.emopal.domain.model

/** What's actually playing on the phone right now, from whichever app currently holds the media
 *  session — see [com.amit.emopal.domain.ports.NowPlayingObserver]. */
data class NowPlayingTrack(
    val title: String?,
    val artist: String?,
    val isPlaying: Boolean,
    val packageName: String?,
    val timestamp: Long,
    /** How far into the track playback is, as of [timestamp] — what tells a song genuinely
     *  starting over apart from the same song merely being reported again. */
    val positionMs: Long = 0L
)
