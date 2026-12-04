package com.amit.emopal.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.amit.emopal.data.device.NotificationMessageInbox
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Two jobs on one grant. It's what lets [android.media.session.MediaSessionManager.getActiveSessions]
 * accept us as a component (music control), and it feeds [NotificationMessageInbox] so EMO can
 * read out and reply to messages. Only notifications with an inline reply action are kept, in
 * memory, and nothing is read out unless someone asks.
 *
 * That grant looks alarming in Settings ("allow EmoPal to read all your notifications"), so ask for
 * it in context — the first time someone asks EMO to pause music or read messages — and explain
 * what it's for. Requesting it at onboarding gets it declined.
 */
@AndroidEntryPoint
class CompanionNotificationListener : NotificationListenerService() {

    @Inject lateinit var inbox: NotificationMessageInbox

    override fun onListenerConnected() {
        runCatching { activeNotifications }.getOrNull()?.forEach { inbox.onPosted(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = inbox.onPosted(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification) = inbox.onRemoved(sbn.key)
}
