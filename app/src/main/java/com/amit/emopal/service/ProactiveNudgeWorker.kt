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
import androidx.work.WorkerParameters
import com.amit.emopal.MainActivity
import com.amit.emopal.R
import com.amit.emopal.core.Clock
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.service.InitiativeEngine
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Fires once, twenty minutes after the app was swiped away — never mid-drive, since by the time
 * this runs [CompanionService] has already been told to stop listening. A mute set before the
 * app closed still has to be honored, so it's read from [ProactiveStateStore] rather than the
 * in-memory path [InitiativeEngine] uses live, since the process that stops the foreground
 * service is usually not the one this worker runs in.
 */
@HiltWorker
class ProactiveNudgeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val store: ProactiveStateStore,
    private val clock: Clock
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (clock.now() < store.mutedUntil()) return Result.success()
        // Focus mode means "don't start anything" — that holds for a notification as much as for
        // a spoken opener.
        if (store.persona() == DrivePersona.FOCUS) return Result.success()
        if (!hasNotificationPermission()) return Result.success()
        postNotification()
        return Result.success()
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            applicationContext, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun postNotification() {
        createChannel()
        val openIntent = Intent(applicationContext, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPENER, InitiativeEngine.randomOpener(store.persona()))
        val pendingIntent = PendingIntent.getActivity(
            applicationContext, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Sarthi")
            .setContentText("Still there? Tap to say hi.")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .build()
        applicationContext.getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        applicationContext.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Check-ins", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private companion object {
        const val CHANNEL_ID = "proactive_nudge"
        const val NOTIFICATION_ID = 2002
    }
}
