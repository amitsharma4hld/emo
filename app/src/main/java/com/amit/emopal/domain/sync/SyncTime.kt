package com.amit.emopal.domain.sync

import java.util.Locale

/** ISO-8601 helpers without java.time (minSdk 24, no desugaring). Wire format: UTC, millis, `Z`. */
object SyncTime {
    // Escapes: only a literal ] or } would need it (Android ICU); none appear here.
    private val ISO = Regex("^(\\d{4})-(\\d{2})-(\\d{2})[Tt](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d+))?([Zz]|[+-]\\d{2}(?::?\\d{2})?)$")

    fun format(epochMillis: Long): String {
        val days = Math.floorDiv(epochMillis, 86_400_000L)
        val ms = Math.floorMod(epochMillis, 86_400_000L)
        val (y, m, d) = civilFromDays(days)
        val h = ms / 3_600_000; val mi = ms / 60_000 % 60; val s = ms / 1000 % 60; val milli = ms % 1000
        return String.format(Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ", y, m, d, h, mi, s, milli)
    }

    /** Epoch millis, or null if unparseable. Accepts `Z` or `±HH:MM` and any fraction length. */
    fun parse(iso: String): Long? {
        val g = ISO.matchEntire(iso.trim())?.groupValues ?: return null
        val frac = g[7]
        val milli = if (frac.isEmpty()) 0L else (frac + "00").substring(0, 3).toLong()
        val days = daysFromCivil(g[1].toLong(), g[2].toLong(), g[3].toLong())
        var t = days * 86_400_000L + g[4].toLong() * 3_600_000 + g[5].toLong() * 60_000 + g[6].toLong() * 1000 + milli
        val z = g[8]
        if (z != "Z" && z != "z") {
            val sign = if (z[0] == '-') -1 else 1
            val digits = z.substring(1).replace(":", "")
            val mins = if (digits.length > 2) digits.substring(2).toLong() else 0L
            t -= sign * (digits.substring(0, 2).toLong() * 3_600_000 + mins * 60_000)
        }
        return t
    }

    // Howard Hinnant's civil-date algorithms.
    private fun daysFromCivil(y0: Long, m: Long, d: Long): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    private fun civilFromDays(z0: Long): Triple<Long, Long, Long> {
        val z = z0 + 719_468
        val era = Math.floorDiv(z, 146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        return Triple(yoe + era * 400 + (if (m <= 2) 1 else 0), m, d)
    }
}
