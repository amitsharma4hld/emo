package com.amit.emopal.di

import com.amit.emopal.data.account.FirebaseAuthSession
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.ProxyAuth
import com.amit.emopal.data.account.AccountProxyAuth
import com.amit.emopal.BuildConfig
import android.content.Context
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.account.LocalLanguage
import com.amit.emopal.domain.model.ConversationLanguage
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.data.account.PrefsAccountStore
import com.amit.emopal.data.account.EmoApi
import com.amit.emopal.data.sync.SyncOwnerGuard
import com.amit.emopal.domain.event.DrivingEvent
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.notification.DrivingStatus
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
abstract class AccountModule {
    @Binds
    @Singleton
    abstract fun bindAuthSession(impl: FirebaseAuthSession): AuthSession

    companion object {
        /** Dedicated client (not GeminiClient's); EmoApi sets its own timeouts. */
        @Provides
        @Singleton
        fun provideEmoApi(auth: AuthSession): EmoApi =
            EmoApi(BuildConfig.EMO_API_URL.trim().trimEnd('/'), OkHttpClient(), auth)

        @Provides
        @Singleton
        fun provideProxyAuth(auth: AuthSession, accounts: AccountRepository): ProxyAuth =
            AccountProxyAuth(auth, accounts)

        @Provides
        @Singleton
        fun provideAccountRepository(
            @ApplicationContext context: Context,
            auth: AuthSession,
            api: EmoApi,
            proactiveState: ProactiveStateStore,
            ownerGuard: SyncOwnerGuard,
            drivingStatus: DrivingStatus,
            bus: DrivingEventBus,
        ): AccountRepository = AccountRepository(
            auth = auth,
            backend = api,
            store = PrefsAccountStore(context),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            clock = System::currentTimeMillis,
            debugBuild = BuildConfig.DEBUG,
            localLanguage = object : LocalLanguage {
                override fun get() = proactiveState.conversationLanguage()
                override fun set(language: ConversationLanguage) = proactiveState.setConversationLanguage(language)
            },
            ownerGuard = ownerGuard,
            moving = { drivingStatus.moving },
            driveEnds = bus.events.filter { it == DrivingEvent.DriveEnded }.map { },
        )
    }
}
