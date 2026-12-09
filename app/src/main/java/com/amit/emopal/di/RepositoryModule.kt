package com.amit.emopal.di

import com.amit.emopal.data.repository.PetRepositoryImpl
import com.amit.emopal.data.usage.PrefsTurnLedger
import com.amit.emopal.domain.ports.TurnLedger
import com.amit.emopal.domain.repository.PetRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    /** @Binds, not @Provides: the implementation is already constructor-injectable. */
    @Binds
    @Singleton
    abstract fun bindPetRepository(impl: PetRepositoryImpl): PetRepository

    @Binds
    @Singleton
    abstract fun bindTurnLedger(impl: PrefsTurnLedger): TurnLedger
}
