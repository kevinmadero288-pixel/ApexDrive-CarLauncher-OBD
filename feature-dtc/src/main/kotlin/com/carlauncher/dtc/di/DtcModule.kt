package com.carlauncher.dtc.di

import android.content.Context
import com.carlauncher.contracts.dtc.DtcRepository
import com.carlauncher.dtc.data.DtcDao
import com.carlauncher.dtc.data.DtcDatabase
import com.carlauncher.dtc.repository.DefaultDtcRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DtcModule {

    @Binds
    @Singleton
    abstract fun bindDtcRepository(
        impl: DefaultDtcRepository
    ): DtcRepository

    companion object {
        @Provides
        @Singleton
        fun provideDtcDatabase(
            @ApplicationContext context: Context
        ): DtcDatabase = DtcDatabase.build(context)

        @Provides
        @Singleton
        fun provideDtcDao(database: DtcDatabase): DtcDao = database.dtcDao()
    }
}
