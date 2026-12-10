package com.amit.emopal.service

import com.amit.emopal.data.account.AccountRepository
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
import kotlinx.coroutines.launch

/**
 * Push updates: shown as a notification (silent channel while driving), never spoken.
 * The server must send data-only pushes (title/body/link in `data`): a push with a `notification`
 * payload is shown by the system while the app is in the background, on the default channel,
 * so the quiet-while-driving channel can't apply.
 */
@AndroidEntryPoint
class EmoMessagingService : FirebaseMessagingService() {
    @Inject lateinit var registrar: DeviceRegistrar
    @Inject lateinit var drivingStatus: DrivingStatus
    @Inject lateinit var accounts: AccountRepository

    override fun onNewToken(token: String) {
        appScope.launch { registrar.onNewToken(token) } // outlives this service instance
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // A push that reaches a signed-out (or suspended) phone was meant for the previous account.
        if (!NotificationPolicy.accepts(accounts.state.value)) return
        val content = NotificationPolicy.content(message.notification?.title, message.notification?.body, message.data) ?: return
        EmoNotifications.post(applicationContext, content, drivingStatus.moving)
    }

    private companion object {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
