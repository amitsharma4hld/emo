package com.amit.emopal.di

import android.content.Context
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.account.DeviceRegistrar
import com.amit.emopal.data.account.EmoApi
import com.amit.emopal.data.account.RegionReporter
import com.amit.emopal.data.account.RegionStore
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.RegionObserver
import com.google.firebase.messaging.FirebaseMessaging
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Drive-end region report and FCM device registration. */
@Module
@InstallIn(SingletonComponent::class)
object UpdatesModule {
    @Provides
    @Singleton
    fun provideRegionStore(@ApplicationContext context: Context): RegionStore =
        RegionStore(context.getSharedPreferences(RegionStore.NAME, Context.MODE_PRIVATE))

    @Provides
    @Singleton
    fun provideRegionReporter(
        accounts: AccountRepository,
        auth: AuthSession,
        bus: DrivingEventBus,
        region: RegionObserver,
        store: RegionStore,
        api: EmoApi,
    ): RegionReporter = RegionReporter(accounts.state, { auth.uid.value }, bus.events, region::lastRegion, store, api::putRegion)

    @Provides
    @Singleton
    fun provideDeviceRegistrar(
        @ApplicationContext context: Context,
        accounts: AccountRepository,
        auth: AuthSession,
        api: EmoApi,
    ): DeviceRegistrar = DeviceRegistrar(
        accountState = accounts.state,
        currentUid = { auth.uid.value },
        prefs = context.getSharedPreferences(DeviceRegistrar.NAME, Context.MODE_PRIVATE),
        appVersion = BuildConfig.VERSION_NAME,
        // FirebaseApp only exists when sign-in is configured; otherwise skip silently.
        fetchToken = { if (auth.configured) fcmToken() else null },
        put = api::putDevice,
    )

    private suspend fun fcmToken(): String? = suspendCancellableCoroutine { cont ->
        runCatching {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { cont.resume(if (it.isSuccessful) it.result else null) }
        }.onFailure { cont.resume(null) }
    }
}
