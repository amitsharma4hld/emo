package com.amit.emopal.domain.model

/** One callable person from the phone's contacts — already narrowed to a single best number
 *  (primary, then mobile, then whatever's first) so the model never has to pick between them. */
data class ContactMatch(val name: String, val number: String, val label: String?)

/**
 * A message another app posted as a notification that carried an inline reply action — WhatsApp,
 * Messages, Telegram and friends. [key] is opaque, only meaningful to the
 * [com.amit.emopal.domain.ports.MessageInbox] that produced it.
 */
data class IncomingMessage(
    val key: String,
    val sender: String,
    val text: String,
    val app: String,
    val postedAt: Long
)

/** A calendar date and wall-clock time, kept as plain fields: minSdk 24 has no `java.time`. */
data class LocalStart(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int) {
    fun spoken(): String {
        val monthName = MONTHS.getOrElse(month - 1) { month.toString() }
        val h12 = if (hour % 12 == 0) 12 else hour % 12
        val ampm = if (hour < 12) "am" else "pm"
        val mm = if (minute == 0) "" else ":" + minute.toString().padStart(2, '0')
        return "$day $monthName $year, $h12$mm $ampm"
    }

    private companion object {
        val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    }
}
