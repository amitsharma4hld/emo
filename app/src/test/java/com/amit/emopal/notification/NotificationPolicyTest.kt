package com.amit.emopal.notification

import com.amit.emopal.domain.account.AccountState
import com.amit.emopal.domain.account.Me
import com.amit.emopal.domain.account.MeUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationPolicyTest {
    @Test fun channel_is_quiet_only_while_moving() {
        assertEquals("emo_updates_quiet", NotificationPolicy.channelId(moving = true))
        assertEquals("emo_updates", NotificationPolicy.channelId(moving = false))
    }

    @Test fun links_map_to_destinations_and_unknown_is_ignored() {
        assertEquals(NotificationLink.PLANS, NotificationLink.fromValue("plans"))
        assertEquals(NotificationLink.SETTINGS, NotificationLink.fromValue("settings"))
        assertEquals(NotificationLink.CABIN_MEMBERS, NotificationLink.fromValue("cabin_members"))
        assertNull(NotificationLink.fromValue("https://evil.example"))
        assertNull(NotificationLink.fromValue("PLANS "))
        assertNull(NotificationLink.fromValue(""))
        assertNull(NotificationLink.fromValue(null))
    }

    @Test fun content_prefers_the_notification_payload_then_data() {
        val c = NotificationPolicy.content(
            notificationTitle = null, notificationBody = null,
            data = mapOf("title" to "Hi", "body" to "There", "link" to "plans"),
        )
        assertEquals(NotificationContent("Hi", "There", NotificationLink.PLANS), c)
        val d = NotificationPolicy.content("N", "B", mapOf("title" to "Hi", "link" to "nope"))
        assertEquals(NotificationContent("N", "B", null), d)
    }

    @Test fun nothing_to_show_without_title_and_body() {
        assertNull(NotificationPolicy.content(null, null, emptyMap()))
        assertNull(NotificationPolicy.content("  ", "", mapOf("link" to "plans")))
    }

    @Test fun open_extra_wins_and_link_is_the_background_push_fallback() {
        assertEquals(NotificationLink.PLANS, NotificationLink.fromExtras("plans", "settings"))
        assertEquals(NotificationLink.SETTINGS, NotificationLink.fromExtras(null, "settings"))
        assertNull(NotificationLink.fromExtras(null, "bogus"))
        assertNull(NotificationLink.fromExtras(null, null))
    }

    @Test fun pushes_are_shown_only_to_an_active_account() {
        val me = Me(user = MeUser(uid = "u1"), plan = "free", planSource = "none")
        assertTrue(NotificationPolicy.accepts(AccountState.Active(me, offline = false)))
        assertTrue(NotificationPolicy.accepts(AccountState.Active(me, offline = true)))
        for (s in listOf(AccountState.SignedOut, AccountState.Checking, AccountState.Suspended, AccountState.NotConfigured, AccountState.DebugBypass)) {
            assertFalse("$s", NotificationPolicy.accepts(s))
        }
    }
}
