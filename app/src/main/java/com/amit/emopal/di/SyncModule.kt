package com.amit.emopal.di

import android.content.Context
import com.amit.emopal.data.account.AccountRepository
import com.amit.emopal.data.account.EmoApi
import com.amit.emopal.data.billing.DebugPlanOverride
import com.amit.emopal.data.local.CabinMemberDao
import com.amit.emopal.data.local.CarDao
import com.amit.emopal.data.local.EmoDatabase
import com.amit.emopal.data.local.JournalDao
import com.amit.emopal.data.local.MemoryDao
import com.amit.emopal.data.local.PetDao
import com.amit.emopal.data.local.PlaceDao
import com.amit.emopal.data.local.SyncStateDao
import com.amit.emopal.data.sync.CabinMemberSyncSource
import com.amit.emopal.data.sync.CarSyncSource
import com.amit.emopal.data.sync.LocalDataWiper
import com.amit.emopal.data.sync.MemoryFactSyncSource
import com.amit.emopal.data.sync.PersonSyncSource
import com.amit.emopal.data.sync.PetSyncSource
import com.amit.emopal.data.sync.PlaceSyncSource
import com.amit.emopal.data.sync.PrefsSyncStore
import com.amit.emopal.data.sync.ProactiveSettingsAccess
import com.amit.emopal.data.sync.RelationshipSyncSource
import com.amit.emopal.data.sync.SettingSyncSource
import com.amit.emopal.data.sync.SyncCoordinator
import com.amit.emopal.data.sync.SyncOwnerGuard
import com.amit.emopal.data.account.DeviceRegistrar
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await
import com.amit.emopal.data.sync.SyncRepository
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.event.DrivingEventBus
import com.amit.emopal.domain.ports.AuthSession
import com.amit.emopal.domain.ports.CabinMemberRepository
import com.amit.emopal.domain.ports.ProactiveStateStore
import com.amit.emopal.domain.service.PersonaController
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SyncModule {

    @Provides
    @Singleton
    fun provideSyncStore(@ApplicationContext context: Context): PrefsSyncStore =
        PrefsSyncStore(context.getSharedPreferences(PrefsSyncStore.NAME, Context.MODE_PRIVATE))

    @Provides
    @Singleton
    fun provideLocalDataWiper(
        @ApplicationContext context: Context,
        db: EmoDatabase,
        persona: PersonaController,
        proactiveState: ProactiveStateStore,
        debugPlan: DebugPlanOverride,
        cabinMembers: CabinMemberRepository,
    ): LocalDataWiper = LocalDataWiper(
        clearDatabase = { db.clearAllTables() },
        prefs = { name -> context.getSharedPreferences(name, Context.MODE_PRIVATE) },
        faceDirs = listOf(
            File(context.filesDir, "cabin_members"), // member thumbnails (CabinMemberRepositoryImpl)
            File(context.cacheDir, "face_crops"), // embedder crops (FaceEmbedderImpl)
            File(context.cacheDir, "enroll_tmp"), // enrollment camera shots
        ),
        resets = listOf(
            { persona.set(proactiveState.persona()) }, // prefs cleared: back to the default persona
            { debugPlan.set(null) },
            { cabinMembers.setRecognitionEnabled(false) }, // its default
        ),
        files = LocalDataWiper.personalFiles(context.getExternalFilesDir(null), context.filesDir),
    )

    /** No AccountRepository here: AccountRepository asks this guard before going Active. */
    @Provides
    @Singleton
    fun provideSyncOwnerGuard(store: PrefsSyncStore, wiper: LocalDataWiper, auth: AuthSession): SyncOwnerGuard =
        SyncOwnerGuard(store, wiper, currentUid = { auth.uid.value })

    @Provides
    @Singleton
    fun provideSyncRepository(
        @ApplicationContext context: Context,
        auth: AuthSession,
        accounts: AccountRepository,
        api: EmoApi,
        stateDao: SyncStateDao,
        store: PrefsSyncStore,
        wiper: LocalDataWiper,
        owner: SyncOwnerGuard,
        petDao: PetDao,
        memoryDao: MemoryDao,
        placeDao: PlaceDao,
        carDao: CarDao,
        journalDao: JournalDao,
        cabinDao: CabinMemberDao,
        proactiveState: ProactiveStateStore,
        persona: PersonaController,
    ): SyncRepository = SyncRepository(
        auth = auth,
        accountState = accounts.state,
        backend = api,
        stateDao = stateDao,
        sources = listOf(
            PetSyncSource(petDao),
            PersonSyncSource(memoryDao),
            MemoryFactSyncSource(memoryDao),
            PlaceSyncSource(placeDao),
            CarSyncSource(carDao),
            RelationshipSyncSource(journalDao),
            SettingSyncSource(ProactiveSettingsAccess(proactiveState, persona)),
            CabinMemberSyncSource(cabinDao, store, clock = System::currentTimeMillis, deleteFile = { File(it).delete() }),
        ),
        store = store,
        wiper = wiper,
        clock = System::currentTimeMillis,
        owner = owner,
        beforeSignOut = {
            // Only the token this phone registered for this account (DeviceRegistrar's record of it).
            val reg = context.getSharedPreferences(DeviceRegistrar.NAME, Context.MODE_PRIVATE)
            val token = reg.getString("token", null)
            if (token != null && reg.getString("uid", null) == auth.uid.value) api.forgetDevice(token)
        },
        afterSignOut = {
            // Stop pushes for the signed-out account reaching this phone (best effort; FirebaseApp may not exist).
            if (auth.configured) runCatching { FirebaseMessaging.getInstance().deleteToken().await() }
            context.getSharedPreferences(DeviceRegistrar.NAME, Context.MODE_PRIVATE).edit().clear().commit()
        },
    )

    @Provides
    @Singleton
    fun provideSyncCoordinator(
        accounts: AccountRepository,
        sync: SyncRepository,
        bus: DrivingEventBus,
        trigger: SyncTrigger,
    ): SyncCoordinator = SyncCoordinator(accounts.state, sync, bus, trigger)
}
