package com.carlauncher.optimizer.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.carlauncher.contracts.optimizer.CacheClearResult
import com.carlauncher.contracts.optimizer.OptimizationAction
import com.carlauncher.contracts.optimizer.OptimizationRecommendation
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.contracts.optimizer.PerformanceConfig
import com.carlauncher.contracts.optimizer.PerformanceProfile
import com.carlauncher.contracts.optimizer.RecommendationSeverity
import com.carlauncher.contracts.optimizer.SystemResourceSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.optimizerDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "apexdrive_optimizer_prefs"
)

/**
 * Implementación honesta de OptimizerRepository con parche QA-10 integrado:
 * - QA-10: Inicializa _performanceConfig sincrónicamente con lectura rápida de RAM total
 *   antes de conciliar con DataStore, evitando destellos de Modo Calidad en estéreos de 2 GB RAM.
 * - clearOwnLauncherCache() borra exclusivamente cacheDir y externalCacheDir propios.
 */
@Singleton
class DefaultOptimizerRepository internal constructor(
    private val metricsSource: MetricsDataSource,
    private val cacheDirsProvider: () -> List<File>,
    private val dataStore: DataStore<Preferences>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : OptimizerRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        systemMetricsReader: SystemMetricsReader
    ) : this(
        metricsSource = systemMetricsReader,
        cacheDirsProvider = {
            listOfNotNull(context.cacheDir, context.externalCacheDir)
        },
        dataStore = context.optimizerDataStore,
        ioDispatcher = Dispatchers.IO
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    // QA-10: Lectura rápida sincrónica de RAM total antes de emitir desde DataStore
    private val hardwareDefaultProfile: PerformanceProfile =
        profileForTotalRamMb(metricsSource.readFastTotalRamMb())

    private val _performanceConfig = MutableStateFlow(
        PerformanceConfig.forProfile(hardwareDefaultProfile)
    )
    override val performanceConfig: StateFlow<PerformanceConfig> = _performanceConfig.asStateFlow()

    private val _resourceSnapshot = MutableStateFlow<SystemResourceSnapshot?>(null)
    override val resourceSnapshot: StateFlow<SystemResourceSnapshot?> = _resourceSnapshot.asStateFlow()

    init {
        scope.launch {
            dataStore.data
                .catch { e ->
                    if (e is IOException) emit(emptyPreferences()) else throw e
                }
                .collect { prefs ->
                    val savedProfile = prefs[KEY_PERFORMANCE_PROFILE]
                        ?.let { runCatching { PerformanceProfile.valueOf(it) }.getOrNull() }
                        ?: hardwareDefaultProfile
                    _performanceConfig.value = PerformanceConfig.forProfile(savedProfile)
                }
        }
    }

    override suspend fun setPerformanceProfile(profile: PerformanceProfile) {
        _performanceConfig.value = PerformanceConfig.forProfile(profile)
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[KEY_PERFORMANCE_PROFILE] = profile.name
            }
        }
    }

    override suspend fun getRecommendedProfileForDevice(): PerformanceProfile =
        withContext(ioDispatcher) {
            profileForTotalRamMb(metricsSource.readFastTotalRamMb())
        }

    override suspend fun refreshSystemSnapshot(): SystemResourceSnapshot =
        withContext(ioDispatcher) {
            val snap = metricsSource.readSnapshot()
            _resourceSnapshot.value = snap
            snap
        }

    override suspend fun getRecommendations(): List<OptimizationRecommendation> =
        withContext(ioDispatcher) {
            val snap = _resourceSnapshot.value ?: refreshSystemSnapshot()
            val currentProfile = _performanceConfig.value.profile
            val recommendations = mutableListOf<OptimizationRecommendation>()

            if ((snap.totalRamMb <= LOW_RAM_HEAD_UNIT_THRESHOLD_MB || snap.availableRamMb < 450L) &&
                currentProfile != PerformanceProfile.PERFORMANCE
            ) {
                recommendations += OptimizationRecommendation(
                    id = "enable_performance_mode",
                    severity = RecommendationSeverity.WARNING,
                    titleKey = "opt_rec_perf_title",
                    detailKey = "opt_rec_perf_detail",
                    action = OptimizationAction.EnablePerformanceMode
                )
            }

            if (snap.isLowStorageWarning) {
                recommendations += OptimizationRecommendation(
                    id = "low_storage_warning",
                    severity = RecommendationSeverity.WARNING,
                    titleKey = "opt_rec_storage_title",
                    detailKey = "opt_rec_storage_detail",
                    action = OptimizationAction.OpenStorageSettings
                )
            }

            val cacheBytes = computeOwnCacheSizeBytes()
            if (cacheBytes > CACHE_RECOMMENDATION_THRESHOLD_BYTES) {
                recommendations += OptimizationRecommendation(
                    id = "clear_own_cache",
                    severity = RecommendationSeverity.INFO,
                    titleKey = "opt_rec_cache_title",
                    detailKey = "opt_rec_cache_detail",
                    action = OptimizationAction.ClearLauncherCache
                )
            }

            recommendations += OptimizationRecommendation(
                id = "review_installed_apps",
                severity = RecommendationSeverity.INFO,
                titleKey = "opt_rec_apps_title",
                detailKey = "opt_rec_apps_detail",
                action = OptimizationAction.OpenHeavyAppsList
            )

            recommendations
        }

    override suspend fun clearOwnLauncherCache(): CacheClearResult =
        withContext(ioDispatcher) {
            var freedBytes = 0L
            var allOk = true
            for (root in cacheDirsProvider()) {
                if (!root.exists() || !root.isDirectory) continue
                val children = root.listFiles() ?: continue
                for (child in children) {
                    val result = deleteRecursivelyCountingBytes(child)
                    freedBytes += result.first
                    if (!result.second) allOk = false
                }
            }
            CacheClearResult(freedBytes = freedBytes, success = allOk)
        }

    private fun computeOwnCacheSizeBytes(): Long {
        var total = 0L
        for (root in cacheDirsProvider()) {
            if (!root.exists()) continue
            total += directorySizeBytes(root)
        }
        return total
    }

    private fun directorySizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { directorySizeBytes(it) } ?: 0L
    }

    private fun deleteRecursivelyCountingBytes(target: File): Pair<Long, Boolean> {
        if (!target.exists()) return 0L to true
        var freed = 0L
        var ok = true
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                val (childFreed, childOk) = deleteRecursivelyCountingBytes(child)
                freed += childFreed
                if (!childOk) ok = false
            }
            if (!target.delete() && target.exists()) {
                ok = false
            }
        } else {
            val len = target.length().coerceAtLeast(0L)
            if (target.delete()) {
                freed += len
            } else if (target.exists()) {
                ok = false
            }
        }
        return freed to ok
    }

    companion object {
        private val KEY_PERFORMANCE_PROFILE = stringPreferencesKey("performance_profile")
        internal const val LOW_RAM_HEAD_UNIT_THRESHOLD_MB = 2560L
        private const val CACHE_RECOMMENDATION_THRESHOLD_BYTES = 512L * 1024L

        internal fun profileForTotalRamMb(totalRamMb: Long): PerformanceProfile =
            if (totalRamMb <= LOW_RAM_HEAD_UNIT_THRESHOLD_MB) {
                PerformanceProfile.PERFORMANCE
            } else {
                PerformanceProfile.QUALITY
            }
    }
}
