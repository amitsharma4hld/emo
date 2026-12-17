package com.amit.emopal.service

import com.amit.emopal.data.account.AccountRepository
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import com.amit.emopal.domain.account.allowsCompanion
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.amit.emopal.MainActivity
import com.amit.emopal.R
import com.amit.emopal.domain.ports.CabinPerception
import com.amit.emopal.domain.ports.CarConnectionState
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.ports.WakeWordDetector
import dagger.hilt.android.AndroidEntryPoint
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps the wake-word listener alive past the Activity's own lifecycle — the screen sleeping or
 * another app coming forward shouldn't mean "Hey EMO" stops working. The cabin camera is much
 * more occasional (a brief scan at trip start, plus whatever attention-monitoring window the
 * driver asks for — see `HomeViewModel`), but still runs under this same service so it survives
 * the same lifecycle events. The camera and microphone foreground-service types are what make
 * holding either one legal on Android 14+, and they force a visible, persistent indicator —
 * correct here: a companion that can hear and see the cabin should never be able to do so
 * invisibly.
 *
 * [onTaskRemoved] is what tells the difference between "screen off" and "user swiped the app
 * away" — only the latter should actually stop listening.
 */
@AndroidEntryPoint
class CompanionService : Service() {

    @Inject lateinit var wakeWord: WakeWordDetector
    @Inject lateinit var cabin: CabinPerception
    @Inject lateinit var carConnectionState: CarConnectionState
    @Inject lateinit var proactiveState: ProactiveStateStore
    @Inject lateinit var account: AccountRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var carConnectionWatchStarted = false
    private var accountWatchStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }


    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()

        // Declaring a foreground-service type the app doesn't currently hold the matching
        // runtime permission for is a hard SecurityException on Android 14+, not a soft no-op —
        // this can start before the user has answered the permission prompt, so only ask for the
        // types we can actually back right now.
        // With neither permission (a fresh install, or one revoked) the type would be "none", which
        // Android 14+ refuses with a crash. Nothing to listen with anyway: stop until a screen
        // starts us again once a permission is granted.
        if (!canRunInForeground(Build.VERSION.SDK_INT, hasPermission(Manifest.permission.CAMERA),
                hasPermission(Manifest.permission.RECORD_AUDIO))) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), foregroundTypes())
        // A stale start (sticky restart, old pending intent) must not listen for an account that
        // isn't allowed. startForeground ran first because skipping it after startForegroundService crashes.
        if (!account.state.value.allowsCompanion) {
            stopSelf()
            return START_NOT_STICKY
        }
        watchAccount()
        watchCarConnection()
        return START_STICKY
    }

    private fun watchAccount() {
        if (accountWatchStarted) return
        accountWatchStarted = true
        scope.launch {
            account.state.collect { state ->
                if (!state.allowsCompanion) {
                    wakeWord.stop()
                    cabin.stop()
                    stopSelf()
                }
            }
        }
    }

    /**
     * onStartCommand can fire many times over this service's life (every
     * [com.amit.emopal.presentation.home.HomeViewModel.ensureListening] call), but this should
     * only ever be subscribed once — guarded the same way [wakeWord]/[cabin] avoid double-starting
     * elsewhere in this app.
     */
    private fun watchCarConnection() {
        if (carConnectionWatchStarted) return
        carConnectionWatchStarted = true
        scope.launch {
            var wasConnected = false
            carConnectionState.observe().collect { connected ->
                if (connected && !wasConnected && proactiveState.autoLaunchEnabled()) {
                    val request = OneTimeWorkRequestBuilder<CarConnectWorker>()
                        .setInitialDelay(proactiveState.autoLaunchDelaySeconds().toLong(), TimeUnit.SECONDS)
                        .build()
                    WorkManager.getInstance(applicationContext)
                        .enqueueUniqueWork(WORK_NAME_CAR_CONNECT, ExistingWorkPolicy.REPLACE, request)
                }
                wasConnected = connected
            }
        }
    }

    private fun foregroundTypes(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0
        var type = 0
        if (hasPermission(Manifest.permission.CAMERA)) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        return type
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /** The user asked the app to go away — respect that, stop listening, and check back once. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // Separate scope that onDestroy does NOT cancel: stopSelf() below destroys the service and
        // would cancel [scope] before the stops run. Not runBlocking either: cabin.stop() does
        // withContext(Dispatchers.Main), which would deadlock against a blocked main thread.
        cleanupScope.launch {
            withTimeoutOrNull(STOP_TIMEOUT_MS) {
                wakeWord.stop()
                cabin.stop()
            }
        }
        ProactiveNudgeScheduler.schedule(applicationContext)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Emo is listening")
            .setContentText("Say \"Hey EMO\" any time")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
            .build()

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Companion", NotificationManager.IMPORTANCE_LOW)
        )
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L
        private const val CHANNEL_ID = "companion"
        private const val NOTIFICATION_ID = 2001
        private const val WORK_NAME_CAR_CONNECT = "car_connect"

        /** Starts listening, if there is anything to listen with yet (see [canRunInForeground]). */
        fun start(context: Context) {
            fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
            if (!canRunInForeground(Build.VERSION.SDK_INT, granted(Manifest.permission.CAMERA), granted(Manifest.permission.RECORD_AUDIO))) return
            context.startForegroundService(Intent(context, CompanionService::class.java))
        }

        /** On Android 14+ a foreground service needs a type, and ours come only from the camera and
         *  microphone permissions: with neither, starting it is a crash. */
        fun canRunInForeground(sdk: Int, camera: Boolean, microphone: Boolean): Boolean =
            sdk < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || camera || microphone

        fun stop(context: Context) =
            context.stopService(Intent(context, CompanionService::class.java))
    }
}
