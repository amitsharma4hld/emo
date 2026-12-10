package com.amit.emopal.data.account

import android.content.SharedPreferences
import com.amit.emopal.domain.ports.Region

/**
 * Prefs `region_report` (wiped on sign-out): the last (state, city) seen while driving, and the
 * last pair successfully reported to the server for each uid. Text only, never coordinates.
 */
class RegionStore(private val prefs: SharedPreferences) {
    fun seen(): Region? = read("seen")?.takeIf { it.state.isNotBlank() && it.city.isNotBlank() }
    fun setSeen(region: Region) = write("seen", region)

    /** A fix that resolved a state but no city: forget the old pair rather than keep reporting a stale city. */
    fun record(state: String, city: String) = write("seen", Region(state, city))

    fun reported(uid: String): Region? = if (prefs.getString("reported_uid", null) == uid) read("reported") else null
    fun setReported(uid: String, region: Region) {
        prefs.edit().putString("reported_uid", uid).apply()
        write("reported", region)
    }

    private fun read(prefix: String): Region? {
        val state = prefs.getString("${prefix}_state", null) ?: return null
        val city = prefs.getString("${prefix}_city", null) ?: return null
        return Region(state, city)
    }

    private fun write(prefix: String, region: Region) {
        prefs.edit().putString("${prefix}_state", region.state).putString("${prefix}_city", region.city).apply()
    }

    companion object {
        const val NAME = "region_report"
    }
}
