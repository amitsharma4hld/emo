package com.amit.emopal.data.sync

import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * When to sync: the account becoming Active online (sign-in, app start), the end of a drive, and
 * 30 s after the last local write. The 6-hourly run is [com.amit.emopal.service.SyncWorker].
 * [SyncRepository.sync] itself refuses anything but Active, so DebugBypass never syncs.
 */
class SyncCoordinator(
    private val accountState: StateFlow<AccountState>,
    private val sync: SyncRepository,
    private val drivingEvents: DrivingEventBus,
    private val trigger: SyncTrigger,
) {
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        scope.launch { sync.finishPendingWipe() } // a sign-out interrupted before its wipe finished
        scope.launch {
            accountState.map { (it as? AccountState.Active)?.takeIf { a -> !a.offline }?.me?.user?.uid }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { scope.launch { sync.sync() } }
        }
        scope.launch {
            accountState.collect { if (it !is AccountState.Active) sync.abortRestorePrompt() }
        }
        scope.launch {
            drivingEvents.events.filter { it == DrivingEvent.DriveEnded }.collect { scope.launch { sync.sync() } }
        }
        scope.launch {
            trigger.pokes.debounce(POKE_DEBOUNCE_MS).collect { sync.sync() }
        }
    }

    companion object {
        const val POKE_DEBOUNCE_MS = 30_000L
    }
}
