package com.amit.emopal.di

import com.amit.emopal.data.account.FirebaseAuthSession
import com.amit.emopal.domain.ports.AuthSession
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AccountModule {
    @Binds
    @Singleton
    abstract fun bindAuthSession(impl: FirebaseAuthSession): AuthSession
}
