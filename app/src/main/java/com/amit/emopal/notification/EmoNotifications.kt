package com.amit.emopal.notification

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
import com.amit.emopal.MainActivity
import com.amit.emopal.R

/** Creates the two update channels and posts a push as a notification (when the permission is granted). */
object EmoNotifications {
    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(NotificationPolicy.CHANNEL_DEFAULT, "EMO updates", NotificationManager.IMPORTANCE_DEFAULT)
        )
        manager.createNotificationChannel(
            NotificationChannel(NotificationPolicy.CHANNEL_QUIET, "EMO updates (while driving)", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    fun post(context: Context, content: NotificationContent, moving: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { content.link?.let { putExtra(MainActivity.EXTRA_OPEN, it.value) } }
        val tap = PendingIntent.getActivity(
            context, (System.nanoTime() and 0x7fffffff).toInt(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val channel = NotificationPolicy.channelId(moving)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(content.title.ifEmpty { context.getString(R.string.app_name) })
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setPriority(if (moving) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(moving)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        manager.notify((System.nanoTime() and 0x7fffffff).toInt(), notification)
    }
}
