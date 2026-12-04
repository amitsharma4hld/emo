package com.amit.emopal.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.amit.emopal.MainActivity
import com.amit.emopal.R
import com.amit.emopal.domain.ports.ReminderScheduler
import com.amit.emopal.domain.ports.SpeechOutput
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Remind me in twenty minutes to call Rahul." WorkManager rather than a coroutine `delay` so it
 * survives the app being swiped away — a reminder that dies with the process isn't one. Each
 * reminder is its own unique work so several can be pending at once.
 *
 * Why not AlarmManager: exact alarms need a special permission on Android 13+ and a reminder a
 * minute late is fine; WorkManager's "roughly on time" is the honest fit.
 */
@Singleton
class WorkManagerReminderScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : ReminderScheduler {

    override fun schedule(minutes: Int, note: String) {
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
            .setInputData(workDataOf(ReminderWorker.KEY_NOTE to note))
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }
}

/**
 * Speaks the reminder through platform TTS (heard over the car if EMO is still open, and
 * harmless if it isn't) and posts a notification so it's also there to read later.
 */
@HiltWorker
class ReminderWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val speech: SpeechOutput
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val note = inputData.getString(KEY_NOTE)?.takeIf { it.isNotBlank() } ?: "that thing you asked about"
        runCatching { speech.say("Hey — you asked me to remind you: $note", urgent = false) }
        if (hasNotificationPermission()) postNotification(note)
        return Result.success()
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            applicationContext, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun postNotification(note: String) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val openIntent = Intent(applicationContext, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext, id.hashCode(), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Reminder")
            .setContentText(note)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .build()
        manager.notify(id.hashCode(), notification)
    }

    companion object {
        const val KEY_NOTE = "note"
        private const val CHANNEL_ID = "reminders"
    }
}
