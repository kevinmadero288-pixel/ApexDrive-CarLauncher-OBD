package com.carlauncher.optimizer.di

import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.optimizer.data.DefaultOptimizerRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class OptimizerModule {

    @Binds
    @Singleton
    abstract fun bindOptimizerRepository(
        impl: DefaultOptimizerRepository
    ): OptimizerRepository
}
