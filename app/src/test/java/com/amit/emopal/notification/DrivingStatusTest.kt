package com.amit.emopal.notification

import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.ports.CarConnectionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingStatusTest {
    private class FakeCar(var connected: Boolean) : CarConnectionState {
        override fun isConnectedToCar() = connected
        override fun observe(): Flow<Boolean> = emptyFlow()
    }

    @Test fun connected_to_the_car_counts_as_driving() {
        val car = FakeCar(false)
        val status = DrivingStatus(DrivingEventBus(), car)
        assertFalse(status.moving)
        car.connected = true
        assertTrue(status.moving)
    }
}
