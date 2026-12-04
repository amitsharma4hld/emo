package com.amit.emopal.domain.event

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Publishers (see [com.amit.emopal.domain.usecase.PublishDrivingEventsUseCase]) emit here;
 * anything that wants to react — today, [com.amit.emopal.presentation.home.HomeViewModel] —
 * subscribes to [events]. Deliberately dumb: the bus doesn't decide what an event means or debounce
 * it, it only makes sure everyone interested hears it.
 *
 * A domain singleton, not scoped to the ViewModel, for the same reason as [com.amit.emopal.domain.service.EmoBrain]
 * — a detector like the drive-started/ended edge should keep running independent of any one
 * screen's lifecycle, and a second collector (a future notification, a log) shouldn't need its own
 * copy of the detection logic to see the same events.
 */
@Singleton
class DrivingEventBus @Inject constructor() {

    private val _events = MutableSharedFlow<DrivingEvent>(extraBufferCapacity = 16)
    val events: Flow<DrivingEvent> = _events.asSharedFlow()

    fun emit(event: DrivingEvent) {
        _events.tryEmit(event)
    }
}
