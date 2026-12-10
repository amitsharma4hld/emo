package com.amit.emopal.di

import com.amit.emopal.data.account.FirebaseAuthSession
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.account.EmoApi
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
    }
}
