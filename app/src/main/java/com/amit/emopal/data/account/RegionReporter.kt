package com.amit.emopal.data.account

import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.ApiResult
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.ports.Region
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * At the end of a drive, tells the backend the last state and city seen — only when signed in and
 * online, and only when it differs from the last pair that reached the server for this uid. A
 * failed call is simply retried at the next drive end. Never sends coordinates.
 */
class RegionReporter(
    private val accountState: StateFlow<AccountState>,
    private val currentUid: () -> String?,
    private val events: Flow<DrivingEvent>,
    private val lastRegion: () -> Region?,
    private val store: RegionStore,
    private val put: suspend (state: String, city: String) -> ApiResult<Unit>,
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            events.filter { it == DrivingEvent.DriveEnded }.collect { scope.launch { report() } }
        }
    }

    suspend fun report() {
        val active = accountState.value as? AccountState.Active ?: return
        if (active.offline) return
        val uid = active.me.user.uid
        val region = lastRegion() ?: return
        val state = region.state.trim()
        val city = region.city.trim()
        if (state.isEmpty() || city.isEmpty()) return
        val pair = Region(state, city)
        if (store.reported(uid) == pair) return
        val result = put(state, city)
        if (currentUid() != uid) return // another account signed in during the call: its result isn't ours
        if (result is ApiResult.Ok) store.setReported(uid, pair)
    }
}
