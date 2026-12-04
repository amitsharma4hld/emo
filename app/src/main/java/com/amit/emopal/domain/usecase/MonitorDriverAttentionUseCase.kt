package com.amit.emopal.domain.usecase

import com.amit.emopal.core.Clock
import com.amit.emopal.domain.perception.AttentionTrack
import com.amit.emopal.domain.perception.CabinSnapshot
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.service.AttentionMonitor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import javax.inject.Inject

/**
 * Folds the snapshot stream through the state machine. `runningFold` is the whole trick: it keeps
 * the track between emissions without anyone holding mutable state, so the pipeline stays a
 * transformation of one flow into another.
 *
 * Returns the full [AttentionMonitor.Result], not just the alert — [alert] is sparse (null most
 * frames), but [com.amit.emopal.domain.usecase.PublishDrivingEventsUseCase] needs the running
 * [AttentionMonitor.Result.track] level too, to notice the driver's attention *recovering*, which
 * has no alert of its own to key off. Callers that only want spoken lines filter it themselves,
 * same as [com.amit.emopal.presentation.home.HomeViewModel.watchAttention] does.
 */
class MonitorDriverAttentionUseCase @Inject constructor(
    private val monitor: AttentionMonitor,
    private val clock: Clock
) {
    operator fun invoke(
        cabin: Flow<CabinSnapshot>,
        driving: Flow<DrivingState>
    ): Flow<AttentionMonitor.Result> =
        combine(cabin, driving) { snapshot, drivingState -> snapshot to drivingState }
            .runningFold(AttentionMonitor.Result(AttentionTrack(), null)) { acc, (snapshot, state) ->
                monitor.next(acc.track, snapshot, state, clock.now())
            }
}
