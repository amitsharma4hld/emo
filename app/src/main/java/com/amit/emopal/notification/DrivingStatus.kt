package com.amit.emopal.notification

import com.amit.emopal.data.vehicle.DebugDriveOverride
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.perception.DrivingState
import com.amit.emopal.domain.ports.CarConnectionState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Whether a drive is in progress right now, from the drive start/end events — picks the notification channel. */
@Singleton
class DrivingStatus @Inject constructor(
    private val bus: DrivingEventBus,
    private val car: CarConnectionState,
) {
    @Volatile private var driving = false

    /** Connected to the car counts as driving too, so a cold push wake mid-drive stays quiet. */
    val moving: Boolean get() = driving || car.isConnectedToCar() || DebugDriveOverride.state.value is DrivingState.Moving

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
