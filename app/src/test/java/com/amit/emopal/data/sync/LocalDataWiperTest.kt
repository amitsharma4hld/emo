package com.amit.emopal.data.sync

import com.amit.emopal.data.FakePrefs
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDataWiperTest {
    @get:Rule val tmp = TemporaryFolder()

    private val prefs = mutableMapOf<String, FakePrefs>()
    private var dbCleared = 0
    private var resets = 0

    private fun wiper(): Pair<LocalDataWiper, List<File>> {
        val all = listOf(
            "account", "verified_purchases", "cabin_member_state", "proactive_state", "play_entitlements",
            "debug_plan", "live_metrics", "usage_log", "sync", "region_report", "device_registration",
            "turn_ledger", "plan_limits",
        )
        all.forEach { name -> prefs[name] = FakePrefs().apply { edit().putString("k", "v").apply() } }
        val dirs = listOf("cabin_members", "face_crops", "enroll_tmp").map { name ->
            tmp.newFolder(name).also { File(it, "x.jpg").writeText("face") }
        }
        val w = LocalDataWiper(
            clearDatabase = { dbCleared++ },
            prefs = { name -> prefs.getOrPut(name) { FakePrefs() } },
            faceDirs = dirs,
            resets = listOf({ resets++ }),
        )
        return w to dirs
    }

    @Test fun sign_out_wipe_clears_exactly_the_personal_stores() = runTest {
        val (w, dirs) = wiper()
        w.wipeAll()
        assertEquals(1, dbCleared)
        assertEquals(1, resets)
        assertEquals(
            listOf(
                "account", "verified_purchases", "cabin_member_state", "proactive_state", "play_entitlements",
                "debug_plan", "live_metrics", "usage_log", "sync", "region_report", "device_registration",
            ),
            LocalDataWiper.WIPED_PREFS,
        )
        for (name in LocalDataWiper.WIPED_PREFS) assertTrue("$name cleared", prefs[name]!!.all.isEmpty())
        assertTrue(prefs["region_report"]!!.all.isEmpty())
        assertTrue(prefs["device_registration"]!!.all.isEmpty())
        // Per-device usage counters and the non-personal plan limits cache stay (ruling R3).
        assertEquals("v", prefs["turn_ledger"]!!.getString("k", null))
        assertEquals("v", prefs["plan_limits"]!!.getString("k", null))
        dirs.forEach { assertFalse("${it.name} deleted", it.exists()) }
    }

    @Test fun account_switch_wipe_keeps_the_new_accounts_own_prefs() = runTest {
        val (w, dirs) = wiper()
        w.wipeAll(keepAccount = true)
        assertEquals(1, dbCleared)
        for (name in LocalDataWiper.ACCOUNT_PREFS) assertEquals("$name kept", "v", prefs[name]!!.getString("k", null))
        for (name in LocalDataWiper.WIPED_PREFS - LocalDataWiper.ACCOUNT_PREFS.toSet()) {
            assertTrue("$name cleared", prefs[name]!!.all.isEmpty())
        }
        dirs.forEach { assertFalse(it.exists()) }
    }
}
