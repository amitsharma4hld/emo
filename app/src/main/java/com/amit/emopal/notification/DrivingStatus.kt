package com.amit.emopal.notification

import com.amit.emopal.data.vehicle.DebugDriveOverride
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.perception.DrivingState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Whether a drive is in progress right now, from the drive start/end events — picks the notification channel. */
@Singleton
class DrivingStatus @Inject constructor(private val bus: DrivingEventBus) {
    @Volatile private var driving = false

    val moving: Boolean get() = driving || DebugDriveOverride.state.value is DrivingState.Moving

    fun start(scope: CoroutineScope) {
        scope.launch {
            bus.events.collect {
                when (it) {
                    DrivingEvent.DriveStarted -> driving = true
                    DrivingEvent.DriveEnded -> driving = false
                    else -> Unit
                }
            }
        }
    }
}
