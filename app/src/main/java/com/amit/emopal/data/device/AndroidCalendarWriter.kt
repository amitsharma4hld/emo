package com.amit.emopal.data.device

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import android.util.Log
import androidx.core.content.ContextCompat
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.domain.model.LocalStart
import com.amit.emopal.domain.ports.CalendarWriter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A direct [Events] insert rather than the ACTION_INSERT intent: the intent opens an editor the
 * driver would have to tap Save in. Goes into the primary writable calendar (the Google or Samsung
 * account one, which syncs), with a 10-minute pop-up reminder so it actually reminds.
 */
@Singleton
class AndroidCalendarWriter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider
) : CalendarWriter {

    override fun hasAccess(): Boolean = listOf(
        Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR
    ).all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    override suspend fun addEvent(title: String, start: LocalStart, durationMinutes: Int): Boolean =
        withContext(dispatchers.io) {
            if (!hasAccess()) return@withContext false
            runCatching {
                val calendarId = primaryCalendarId() ?: return@runCatching false
                val zone = TimeZone.getDefault()
                val startMillis = Calendar.getInstance(zone).apply {
                    clear()
                    set(start.year, start.month - 1, start.day, start.hour, start.minute)
                }.timeInMillis
                val event = ContentValues().apply {
                    put(Events.CALENDAR_ID, calendarId)
                    put(Events.TITLE, title)
                    put(Events.DTSTART, startMillis)
                    put(Events.DTEND, startMillis + durationMinutes * 60_000L)
                    put(Events.EVENT_TIMEZONE, zone.id)
                    put(Events.HAS_ALARM, 1)
                }
                val uri = context.contentResolver.insert(Events.CONTENT_URI, event)
                    ?: return@runCatching false
                val eventId = uri.lastPathSegment?.toLongOrNull() ?: return@runCatching true
                context.contentResolver.insert(Reminders.CONTENT_URI, ContentValues().apply {
                    put(Reminders.EVENT_ID, eventId)
                    put(Reminders.MINUTES, REMINDER_MINUTES)
                    put(Reminders.METHOD, Reminders.METHOD_ALERT)
                })
                Log.d(TAG, "added \"$title\" to calendar $calendarId as event $eventId")
                true
            }.onFailure { Log.w(TAG, "calendar insert failed", it) }.getOrDefault(false)
        }

    /** Primary first, then any calendar we can write to; never a read-only holidays calendar. */
    private fun primaryCalendarId(): Long? {
        val projection = arrayOf(Calendars._ID, Calendars.IS_PRIMARY)
        val selection = "${Calendars.VISIBLE} = 1 AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val args = arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        context.contentResolver.query(Calendars.CONTENT_URI, projection, selection, args, null)?.use { c ->
            var fallback: Long? = null
            while (c.moveToNext()) {
                if (c.getInt(1) == 1) return c.getLong(0)
                if (fallback == null) fallback = c.getLong(0)
            }
            return fallback
        }
        return null
    }

    private companion object {
        const val TAG = "CalendarWriter"
        const val REMINDER_MINUTES = 10
    }
}
