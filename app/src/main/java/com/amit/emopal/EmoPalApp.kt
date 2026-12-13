package com.amit.emopal

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.amit.emopal.data.account.FirebaseBootstrap
import com.amit.emopal.domain.billing.PlanLimitsSource
import com.amit.emopal.domain.ports.Entitlements
import com.amit.emopal.data.sync.SyncCoordinator
import com.amit.emopal.data.account.DeviceRegistrar
import com.amit.emopal.data.account.RegionReporter
import com.amit.emopal.notification.DrivingStatus
import com.amit.emopal.notification.EmoNotifications
import com.amit.emopal.service.FillerRecordingWorker
import com.amit.emopal.service.SyncWorker
import com.google.firebase.FirebaseApp
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class EmoPalApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var planLimits: PlanLimitsSource

    @Inject lateinit var entitlements: Entitlements

    @Inject lateinit var syncCoordinator: SyncCoordinator

    @Inject lateinit var regionReporter: RegionReporter

    @Inject lateinit var deviceRegistrar: DeviceRegistrar

    @Inject lateinit var drivingStatus: DrivingStatus

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        // Must run BEFORE super.onCreate(): Hilt injects this class's @Inject fields there, and any of
        // them may (transitively) build FirebaseAuthSession, which needs FirebaseApp to already exist.
        // No google-services plugin: initialise Firebase from BuildConfig, only when it is configured.
        FirebaseBootstrap.options(
            BuildConfig.FIREBASE_APP_ID, BuildConfig.FIREBASE_API_KEY, BuildConfig.FIREBASE_PROJECT_ID,
        ).let { options ->
            if (options == null) {
                android.util.Log.w("EmoPalApp", "Firebase options missing: accounts not configured")
            } else if (FirebaseApp.getApps(this).isEmpty()) {
                val app = FirebaseApp.initializeApp(this, options)
                android.util.Log.i("EmoPalApp", "FirebaseApp initialised: ${app != null}")
            }
        }
        super.onCreate()
        appScope.launch { planLimits.refresh() }
        appScope.launch { entitlements.refresh() }
        FillerRecordingWorker.enqueue(this)
        syncCoordinator.start(appScope)
        EmoNotifications.createChannels(this)
        drivingStatus.start(appScope)
        regionReporter.start(appScope)
        deviceRegistrar.start(appScope)
        SyncWorker.schedule(this)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}
