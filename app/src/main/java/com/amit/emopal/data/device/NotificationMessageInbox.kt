package com.amit.emopal.data.device

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.IncomingMessage
import com.amit.emopal.domain.ports.MessageInbox
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fed by [com.amit.emopal.service.CompanionNotificationListener]. Keeps only notifications that
 * carry a free-text reply action — that's the definition of "a message" here, and the only kind
 * EMO could answer anyway. Replying fills that action's [RemoteInput] and fires its PendingIntent,
 * exactly what tapping Reply on the notification shade does, so it works for WhatsApp, Google
 * Messages, Samsung Messages and Telegram without any of their APIs.
 *
 * Memory only, and gone the moment the source app clears the notification (read on the phone,
 * replied, dismissed) — EMO answers "anything new?", it doesn't keep a message log.
 */
@Singleton
class NotificationMessageInbox @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: Clock
) : MessageInbox {

    private class Entry(val message: IncomingMessage, val action: NotificationCompat.Action)

    private val entries = LinkedHashMap<String, Entry>()

    fun onPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == context.packageName) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val action = replyAction(n) ?: return
        val (sender, text) = senderAndText(n) ?: return
        val message = IncomingMessage(sbn.key, sender, text, appLabel(sbn.packageName), sbn.postTime)
        synchronized(entries) {
            entries.remove(sbn.key)
            entries[sbn.key] = Entry(message, action)
            prune()
        }
        Log.d(TAG, "message from ${message.sender} via ${message.app}")
    }

    fun onRemoved(key: String) {
        synchronized(entries) { entries.remove(key) }
    }

    override fun recent(from: String?): List<IncomingMessage> = synchronized(entries) {
        prune()
        entries.values.map { it.message }
            .filter { from == null || it.sender.contains(from.trim(), ignoreCase = true) }
            .sortedByDescending { it.postedAt }
    }

    override suspend fun reply(messageKey: String, text: String): Boolean {
        val entry = synchronized(entries) { entries[messageKey] } ?: return false
        val inputs = entry.action.remoteInputs ?: return false
        val fill = Intent()
        RemoteInput.addResultsToIntent(
            inputs, fill, Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        )
        return runCatching {
            entry.action.actionIntent?.send(context, 0, fill) ?: return false
            true
        }.onFailure { Log.w(TAG, "reply to ${entry.message.sender} failed", it) }.getOrDefault(false)
    }

    private fun replyAction(n: Notification): NotificationCompat.Action? =
        (0 until NotificationCompat.getActionCount(n))
            .mapNotNull { NotificationCompat.getAction(n, it) }
            .firstOrNull { action ->
                action.actionIntent != null &&
                    action.remoteInputs?.any { it.allowFreeFormInput } == true
            }

    /**
     * MessagingStyle first — it names the actual sender and, in a group, the group. Plain title/text
     * otherwise. A group reply goes to the whole group, so a group reads as the group's name.
     * The last few lines of a conversation, not just the newest, since "on my way" alone loses
     * whatever it was answering.
     */
    private fun senderAndText(n: Notification): Pair<String, String>? {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val messages = style?.messages.orEmpty()
        if (style != null && messages.isNotEmpty()) {
            val last = messages.last()
            val sender = (if (style.isGroupConversation) style.conversationTitle else null)
                ?: last.person?.name
                ?: style.conversationTitle
                ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: return null
            val text = messages.takeLast(3).mapNotNull { it.text?.toString() }.joinToString(" / ")
            return sender.toString() to text
        }
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE) ?: return null
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT) ?: return null
        return title.toString() to text.toString()
    }

    private fun appLabel(packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    /** Called with [entries] held. */
    private fun prune() {
        val cutoff = clock.now() - MAX_AGE_MS
        entries.entries.removeAll { it.value.message.postedAt < cutoff }
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
    }

    private companion object {
        const val TAG = "MessageInbox"
        const val MAX_AGE_MS = 3 * 60 * 60_000L
        const val MAX_ENTRIES = 30
    }
}
