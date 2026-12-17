package com.carlauncher.optimizer.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.carlauncher.contracts.optimizer.OptimizationAction
import com.carlauncher.contracts.optimizer.PerformanceProfile
import com.carlauncher.contracts.optimizer.SystemResourceSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultOptimizerRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeMetricsSource(
        private val fastRamMb: Long,
        private val snapshot: SystemResourceSnapshot
    ) : MetricsDataSource {
        override fun readFastTotalRamMb(): Long = fastRamMb
        override fun readSnapshot(): SystemResourceSnapshot = snapshot
    }

    @Test
    fun `QA-10 initializes PERFORMANCE immediately on 2GB RAM before DataStore emits`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dsScope = TestScope(dispatcher)
        val dsFile = File(tempFolder.newFolder("ds1"), "opt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { dsFile }

        val fakeMetrics = FakeMetricsSource(
            fastRamMb = 1980L, // Estéreo chino típico de 2 GB RAM
            snapshot = SystemResourceSnapshot(
                totalRamMb = 1980L,
                availableRamMb = 520L,
                totalStorageMb = 16384L,
                availableStorageMb = 8192L,
                isLowStorageWarning = false,
                cpuTempCelsius = 54.5f,
                timestampMillis = 1000L
            )
        )

        val repo = DefaultOptimizerRepository(
            metricsSource = fakeMetrics,
            cacheDirsProvider = { emptyList() },
            dataStore = dataStore,
            ioDispatcher = dispatcher
        )

        // Sin avanzar corrutinas: el valor inicial sincrónico YA debe ser PERFORMANCE (6 MB / 72 px)
        assertEquals(PerformanceProfile.PERFORMANCE, repo.performanceConfig.value.profile)
        assertEquals(6, repo.performanceConfig.value.iconCacheMaxMb)
        assertFalse(repo.performanceConfig.value.enableRichGradients)

        advanceUntilIdle()
        assertEquals(PerformanceProfile.PERFORMANCE, repo.performanceConfig.value.profile)
    }

    @Test
    fun `QA-10 initializes QUALITY on 4GB RAM and persists user toggle`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dsScope = TestScope(dispatcher)
        val dsFile = File(tempFolder.newFolder("ds2"), "opt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { dsFile }

        val fakeMetrics = FakeMetricsSource(
            fastRamMb = 3950L,
            snapshot = SystemResourceSnapshot(
                totalRamMb = 3950L,
                availableRamMb = 1800L,
                totalStorageMb = 65536L,
                availableStorageMb = 4096L, // < 10%
                isLowStorageWarning = true,
                cpuTempCelsius = null,
                timestampMillis = 1000L
            )
        )

        val repo = DefaultOptimizerRepository(
            metricsSource = fakeMetrics,
            cacheDirsProvider = { emptyList() },
            dataStore = dataStore,
            ioDispatcher = dispatcher
        )

        assertEquals(PerformanceProfile.QUALITY, repo.performanceConfig.value.profile)
        repo.setPerformanceProfile(PerformanceProfile.PERFORMANCE)
        advanceUntilIdle()
        assertEquals(PerformanceProfile.PERFORMANCE, repo.performanceConfig.value.profile)

        val recs = repo.getRecommendations()
        assertTrue(recs.any { it.action == OptimizationAction.OpenStorageSettings })
    }

    @Test
    fun `clearOwnLauncherCache deletes only own cache files and returns exact freed bytes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dsScope = TestScope(dispatcher)
        val dsFile = File(tempFolder.newFolder("ds3"), "opt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { dsFile }

        val internalCache = tempFolder.newFolder("cache_internal")
        val externalCache = tempFolder.newFolder("cache_external")
        val iconsSubDir = File(internalCache, "icons").apply { mkdirs() }
        File(iconsSubDir, "com_syu_radio.png").writeBytes(ByteArray(2048))
        File(externalCache, "thumb.tmp").writeBytes(ByteArray(1024))

        val fakeMetrics = FakeMetricsSource(
            fastRamMb = 2048L,
            snapshot = SystemResourceSnapshot(2048L, 600L, 16384L, 8000L, false, null, 1000L)
        )

        val repo = DefaultOptimizerRepository(
            metricsSource = fakeMetrics,
            cacheDirsProvider = { listOf(internalCache, externalCache) },
            dataStore = dataStore,
            ioDispatcher = dispatcher
        )

        val result = repo.clearOwnLauncherCache()
        assertTrue(result.success)
        assertEquals(3072L, result.freedBytes)
        assertTrue(internalCache.exists())
        assertEquals(0, internalCache.listFiles()?.size ?: 0)
    }
}
