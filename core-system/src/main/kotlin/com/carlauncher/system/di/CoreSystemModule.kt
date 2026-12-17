package com.carlauncher.system.di

import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.system.oem.DefaultOemSystemBridge
import com.carlauncher.system.prefs.DefaultLauncherPreferencesRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class CoreSystemModule {

    @Binds
    @Singleton
    abstract fun bindLauncherPreferencesRepository(
        impl: DefaultLauncherPreferencesRepository
    ): LauncherPreferencesRepository

    @Binds
    @Singleton
    abstract fun bindOemSystemBridge(
        impl: DefaultOemSystemBridge
    ): OemSystemBridge
}
