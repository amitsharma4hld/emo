package com.amit.emopal.data.sync

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Repositories call [poke] after a local write to synced data; [SyncCoordinator] syncs 30 s after the last poke. */
@Singleton
class SyncTrigger @Inject constructor() {
    private val _pokes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val pokes: Flow<Unit> = _pokes.asSharedFlow()

    fun poke() {
        _pokes.tryEmit(Unit)
    }
}
