package com.carlauncher.obd.di

import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.obd.session.DefaultObdSessionController
import com.carlauncher.obd.transport.DefaultObdTransportFactory
import com.carlauncher.obd.transport.ObdTransportFactory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ObdModule {

    @Binds
    @Singleton
    abstract fun bindObdTransportFactory(
        impl: DefaultObdTransportFactory
    ): ObdTransportFactory

    @Binds
    @Singleton
    abstract fun bindObdSessionController(
        impl: DefaultObdSessionController
    ): ObdSessionController
}
