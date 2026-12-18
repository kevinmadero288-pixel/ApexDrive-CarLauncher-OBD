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

    @Test
    fun `manual QUALITY selection on 4096 MB RAM persists across restart and is not overwritten by empty DataStore`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dsScope = TestScope(dispatcher)
        val dsDir = tempFolder.newFolder("ds4")
        val dsFile = File(dsDir, "opt.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { dsFile }
        val syncStore = InMemorySyncProfileStore()

        val fake4GbMetrics = FakeMetricsSource(
            fastRamMb = 4096L,
            snapshot = SystemResourceSnapshot(4096L, 2048L, 65536L, 32000L, false, null, 1000L)
        )

        val repo = DefaultOptimizerRepository(
            metricsSource = fake4GbMetrics,
            cacheDirsProvider = { emptyList() },
            dataStore = dataStore,
            ioDispatcher = dispatcher,
            syncProfileStore = syncStore
        )

        // Seleccionar Rendimiento y luego volver a Modo Calidad antes de avanzar DataStore
        repo.setPerformanceProfile(PerformanceProfile.PERFORMANCE)
        repo.setPerformanceProfile(PerformanceProfile.QUALITY)
        assertEquals(PerformanceProfile.QUALITY, repo.performanceConfig.value.profile)
        assertEquals(PerformanceProfile.QUALITY, syncStore.readManualProfile())

        advanceUntilIdle()
        assertEquals(PerformanceProfile.QUALITY, repo.performanceConfig.value.profile)

        // Simular reinicio del estéreo con SyncProfileStore preservado y DataStore nuevo/vacío
        val dsFileRestart = File(dsDir, "opt_restart.preferences_pb")
        val repoRestarted = DefaultOptimizerRepository(
            metricsSource = fake4GbMetrics,
            cacheDirsProvider = { emptyList() },
            dataStore = PreferenceDataStoreFactory.create(scope = dsScope) { dsFileRestart },
            ioDispatcher = dispatcher,
            syncProfileStore = syncStore
        )
        assertEquals(PerformanceProfile.QUALITY, repoRestarted.performanceConfig.value.profile)
        advanceUntilIdle()
        assertEquals(PerformanceProfile.QUALITY, repoRestarted.performanceConfig.value.profile)
    }

    @Test
    fun `manual QUALITY override on 2048 MB RAM beats hardware autodetection on simulated restart`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dsScope = TestScope(dispatcher)
        val dsDir = tempFolder.newFolder("ds5")
        val dsFile = File(dsDir, "opt.preferences_pb")
        val dataStoreFirst = PreferenceDataStoreFactory.create(scope = dsScope) { dsFile }
        val syncStore = InMemorySyncProfileStore()

        val fake2GbMetrics = FakeMetricsSource(
            fastRamMb = 2048L,
            snapshot = SystemResourceSnapshot(2048L, 650L, 16384L, 8000L, false, null, 1000L)
        )

        val repoFirstRun = DefaultOptimizerRepository(
            metricsSource = fake2GbMetrics,
            cacheDirsProvider = { emptyList() },
            dataStore = dataStoreFirst,
            ioDispatcher = dispatcher,
            syncProfileStore = syncStore
        )
        assertEquals(PerformanceProfile.PERFORMANCE, repoFirstRun.performanceConfig.value.profile)

        // Usuario fuerza manualmente Modo Calidad
        repoFirstRun.setPerformanceProfile(PerformanceProfile.QUALITY)
        advanceUntilIdle()
        assertEquals(PerformanceProfile.QUALITY, repoFirstRun.performanceConfig.value.profile)

        // Al reiniciar en estéreo de 2 GB RAM, la selección manual tiene prioridad sobre hardwareDefaultProfile
        val repoAfterReboot = DefaultOptimizerRepository(
            metricsSource = fake2GbMetrics,
            cacheDirsProvider = { emptyList() },
            dataStore = dataStoreFirst,
            ioDispatcher = dispatcher,
            syncProfileStore = syncStore
        )
        assertEquals(PerformanceProfile.QUALITY, repoAfterReboot.performanceConfig.value.profile)
        advanceUntilIdle()
        assertEquals(PerformanceProfile.QUALITY, repoAfterReboot.performanceConfig.value.profile)
    }
}
