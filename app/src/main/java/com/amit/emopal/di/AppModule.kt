package com.amit.emopal.di

import com.amit.emopal.core.Clock
import com.amit.emopal.core.DefaultDispatcherProvider
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.core.SystemClock
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideClock(): Clock = SystemClock()

    @Provides
    @Singleton
    fun provideDispatchers(): DispatcherProvider = DefaultDispatcherProvider()
}
