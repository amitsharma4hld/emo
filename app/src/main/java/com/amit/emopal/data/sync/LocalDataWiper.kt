package com.amit.emopal.data.sync

import android.content.SharedPreferences
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Removes everything personal from this phone on sign-out / account deletion, so the next account
 * signing in here never sees this one's memory, faces or settings.
 *
 * Clears: the whole Room database (every table, sync_state included), the prefs in [WIPED_PREFS],
 * the face files ([faceDirs]: member thumbnails, embedder crops, enrollment temp shots), the
 * [files] from [personalFiles] (Live turn metrics, which carry transcripts in debug builds, and the
 * per-session usage log), then runs
 * [resets] so in-memory mirrors (persona, debug plan, face-recognition toggle) drop the old values.
 * Keeps (ruling R3): `turn_ledger` (per-device usage counters) and `plan_limits` (not personal).
 * Prefs are cleared through the same SharedPreferences instances the app holds, so live readers see it at once.
 */
class LocalDataWiper(
    private val clearDatabase: suspend () -> Unit,
    private val prefs: (String) -> SharedPreferences,
    private val faceDirs: List<File>,
    private val resets: List<suspend () -> Unit>,
    private val files: List<File> = emptyList(),
) : LocalWipe {

    override suspend fun wipeAll(keepAccount: Boolean) = withContext(Dispatchers.IO) {
        clearDatabase()
        for (name in WIPED_PREFS) {
            if (keepAccount && name in ACCOUNT_PREFS) continue
            prefs(name).edit().clear().commit()
        }
        faceDirs.forEach { it.deleteRecursively() }
        files.forEach { it.delete() }
        resets.forEach { it() }
    }

    companion object {
        val WIPED_PREFS = listOf(
            "account", "verified_purchases", "cabin_member_state", "proactive_state", "play_entitlements",
            "debug_plan", "live_metrics", "usage_log", PrefsSyncStore.NAME,
            "region_report", "device_registration",
        )

        /**
         * Per-account files outside Room and prefs: `metrics/live_turns.csv` in the external files dir
         * ([com.amit.emopal.data.ai.LiveMetricsRecorder]) and `usage/live_sessions.jsonl`
         * ([com.amit.emopal.data.usage.UsageLog]). [externalFiles] is null when external storage is unavailable.
         */
        fun personalFiles(externalFiles: File?, filesDir: File): List<File> = listOfNotNull(
            externalFiles?.let { File(it, "metrics/live_turns.csv") },
            File(filesDir, "usage/live_sessions.jsonl"),
        )

        /** The signed-in account's own state (or the Play account's): kept when wiping another account's leftovers. */
        val ACCOUNT_PREFS = listOf("account", "verified_purchases", "play_entitlements", "debug_plan")
    }
}
