package com.amit.emopal.notification

import com.amit.emopal.domain.account.AccountState

/** Where a notification tap lands. Anything else just opens the app. */
enum class NotificationLink(val value: String) {
    PLANS("plans"), SETTINGS("settings"), CABIN_MEMBERS("cabin_members");

    companion object {
        fun fromValue(value: String?): NotificationLink? = entries.firstOrNull { it.value == value }

        /** `open` is what EMO's own notifications carry; a system-shown background push carries its data key `link`. */
        fun fromExtras(open: String?, link: String?): NotificationLink? = fromValue(open ?: link)
    }
}

data class NotificationContent(val title: String, val body: String, val link: NotificationLink?)

/** Pure decisions behind the push notifications; EMO never speaks one. */
object NotificationPolicy {
    const val CHANNEL_DEFAULT = "emo_updates"
    const val CHANNEL_QUIET = "emo_updates_quiet"

    /** Pushes are for the signed-in account only: anything but Active (signed out, suspended, checking) drops them. */
    fun accepts(state: AccountState): Boolean = state is AccountState.Active

    /** Silent, low-importance channel while the car is moving; the normal one otherwise. */
    fun channelId(moving: Boolean) = if (moving) CHANNEL_QUIET else CHANNEL_DEFAULT

    /** The FCM notification payload wins over data keys; null when there's nothing to show. */
    fun content(notificationTitle: String?, notificationBody: String?, data: Map<String, String>): NotificationContent? {
        val title = (notificationTitle ?: data["title"]).orEmpty().trim()
        val body = (notificationBody ?: data["body"]).orEmpty().trim()
        if (title.isEmpty() && body.isEmpty()) return null
        return NotificationContent(title, body, NotificationLink.fromValue(data["link"]))
    }
}
