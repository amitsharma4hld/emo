package com.amit.emopal.service

import com.amit.emopal.data.account.DeviceRegistrar
import com.amit.emopal.notification.DrivingStatus
import com.amit.emopal.notification.EmoNotifications
import com.amit.emopal.notification.NotificationPolicy
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Push updates: shown as a notification (silent channel while driving), never spoken. */
@AndroidEntryPoint
class EmoMessagingService : FirebaseMessagingService() {
    @Inject lateinit var registrar: DeviceRegistrar
    @Inject lateinit var drivingStatus: DrivingStatus

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        scope.launch { registrar.onNewToken(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val content = NotificationPolicy.content(message.notification?.title, message.notification?.body, message.data) ?: return
        EmoNotifications.post(applicationContext, content, drivingStatus.moving)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
