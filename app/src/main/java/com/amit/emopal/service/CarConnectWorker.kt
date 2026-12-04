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
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Fires once, [com.amit.emopal.domain.ports.ProactiveStateStore.autoLaunchDelaySeconds] after
 * [CompanionService] sees [com.amit.emopal.domain.ports.CarConnectionState] report Android Auto
 * connected — the delay gives whatever else the connection kicks off (Android Auto itself, a
 * music app resuming) a head start before EmoPal pops over it.
 *
 * Deliberately identity-agnostic: this is just "wake up and say hi." Figuring out *whose* car
 * this is happens afterward, once a conversation is actually live — see
 * [com.amit.emopal.presentation.home.HomeViewModel]'s post-session car-identity check — because
 * that's a curious follow-up, not a prerequisite to opening at all.
 *
 * Auto-open is best-effort: [NotificationCompat.Builder.setFullScreenIntent] tries to bring
 * [MainActivity] forward the way an incoming call would, but on Android 14+ that permission is
 * restricted to call/alarm-style apps unless the user grants it once via Settings. If it's not
 * granted, the platform's own documented fallback is to show this as a plain heads-up notification
 * instead — no extra handling needed here for that to degrade gracefully.
 */
@HiltWorker
class CarConnectWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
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
        val hint = "the phone just connected to the car via Android Auto — greet them warmly and briefly"
        val openIntent = Intent(applicationContext, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPENER, hint)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Connected to the car")
            .setContentText("Tap to say hi.")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pendingIntent)
            .setFullScreenIntent(pendingIntent, true)
            .build()
        applicationContext.getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        applicationContext.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Car connected", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private companion object {
        const val CHANNEL_ID = "car_connect"
        const val NOTIFICATION_ID = 2003
    }
}
