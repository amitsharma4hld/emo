package com.amit.emopal.domain.ports

/**
 * The *only* place this app still asks Bluetooth anything, and only ever as a one-shot "what's
 * connected right now" lookup — never a receiver, never running unless
 * [CarConnectionState.isConnectedToCar] has already said yes. [CarConnectionState] answers
 * *whether* we're in a car; this answers *which* one, so EMO can tell your Brezza from someone
 * else's Swift.
 */
interface ConnectedCarDetector {
    /** Null if nothing resolvable is connected, or if the permission isn't granted — this is a
     *  nice-to-have, never worth failing loudly over. */
    suspend fun currentCarAddress(): String?
}
