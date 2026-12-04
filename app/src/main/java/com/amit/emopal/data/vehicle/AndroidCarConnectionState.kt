package com.amit.emopal.data.vehicle

import android.content.Context
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import com.amit.emopal.domain.ports.CarConnectionState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

@Singleton
class AndroidCarConnectionState @Inject constructor(
    @ApplicationContext context: Context
) : CarConnectionState {

    private val carConnection = CarConnection(context)

    override fun isConnectedToCar(): Boolean =
        carConnection.type.value == CarConnection.CONNECTION_TYPE_PROJECTION

    override fun observe(): Flow<Boolean> = callbackFlow {
        // observeForever, not observe(lifecycleOwner, ...) — this needs to keep working for as
        // long as CompanionService does, independent of any one screen being visible.
        val observer = Observer<Int> { type ->
            trySend(type == CarConnection.CONNECTION_TYPE_PROJECTION)
        }
        carConnection.type.observeForever(observer)
        awaitClose { carConnection.type.removeObserver(observer) }
    }
        // LiveData.observeForever/removeObserver are hard main-thread-only calls — CompanionService
        // collects this on Dispatchers.Default, which crashed immediately without this. flowOn only
        // moves the producer (this block); downstream collection still happens on whatever
        // dispatcher the caller already uses.
        .flowOn(Dispatchers.Main.immediate)
        .distinctUntilChanged()
}
