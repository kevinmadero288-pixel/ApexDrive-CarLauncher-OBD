package com.carlauncher.optimizer.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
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
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

private val Context.optimizerDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "apexdrive_optimizer_prefs"
)

internal interface SyncProfileStore {
    fun readManualProfile(): PerformanceProfile?
    fun writeManualProfile(profile: PerformanceProfile, commitNow: Boolean = false)
}

internal class InMemorySyncProfileStore(
    initialProfile: PerformanceProfile? = null
) : SyncProfileStore {
    private val ref = AtomicReference(initialProfile)
    override fun readManualProfile(): PerformanceProfile? = ref.get()
    override fun writeManualProfile(profile: PerformanceProfile, commitNow: Boolean) {
        ref.set(profile)
    }
}

private class SharedPrefsSyncProfileStore(context: Context) : SyncProfileStore {
    private val prefs = context.applicationContext.getSharedPreferences(
        "apexdrive_optimizer_sync_prefs",
        Context.MODE_PRIVATE
    )

    override fun readManualProfile(): PerformanceProfile? {
        if (!prefs.getBoolean(KEY_SYNC_USER_OVERRIDE, false)) return null
        val name = prefs.getString(KEY_SYNC_MANUAL_PROFILE, null) ?: return null
        return runCatching { PerformanceProfile.valueOf(name) }.getOrNull()
    }

    override fun writeManualProfile(profile: PerformanceProfile, commitNow: Boolean) {
        val editor = prefs.edit()
            .putString(KEY_SYNC_MANUAL_PROFILE, profile.name)
            .putBoolean(KEY_SYNC_USER_OVERRIDE, true)
        if (commitNow) {
            editor.commit()
        } else {
            editor.apply()
        }
    }

    companion object {
        private const val KEY_SYNC_MANUAL_PROFILE = "manual_performance_profile"
        private const val KEY_SYNC_USER_OVERRIDE = "user_profile_override"
    }
}

/**
 * Implementación honesta de OptimizerRepository con parche QA-10 integrado:
 * - QA-10: Inicializa _performanceConfig sincrónicamente con lectura rápida de RAM total
 *   antes de conciliar con DataStore, evitando destellos de Modo Calidad en estéreos de 2 GB RAM.
 * - Prioridad manual estricta: cualquier elección manual del usuario se guarda sincrónicamente
 *   en SharedPreferences + DataStore con user_profile_override=true y nunca es sobrescrita por
 *   la autodetección de hardware ni por emisiones vacías iniciales de DataStore.
 * - clearOwnLauncherCache() borra exclusivamente cacheDir y externalCacheDir propios.
 */
@Singleton
class DefaultOptimizerRepository internal constructor(
    private val metricsSource: MetricsDataSource,
    private val cacheDirsProvider: () -> List<File>,
    private val dataStore: DataStore<Preferences>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val syncProfileStore: SyncProfileStore = InMemorySyncProfileStore()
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
        ioDispatcher = Dispatchers.IO,
        syncProfileStore = SharedPrefsSyncProfileStore(context)
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    // QA-10: Lectura rápida sincrónica de RAM total si aún no existe selección manual del usuario
    private val hardwareDefaultProfile: PerformanceProfile =
        profileForTotalRamMb(metricsSource.readFastTotalRamMb())

    private val manualOverrideRef = AtomicReference<PerformanceProfile?>(
        syncProfileStore.readManualProfile()
    )

    private val _performanceConfig = MutableStateFlow(
        PerformanceConfig.forProfile(manualOverrideRef.get() ?: hardwareDefaultProfile)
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
                    val isUserOverride = prefs[KEY_USER_PROFILE_OVERRIDE] ?: (savedProfile != null)
                    val currentManual = manualOverrideRef.get()

                    when {
                        currentManual != null -> {
                            // La selección manual en curso o guardada en SharedPrefs tiene prioridad absoluta
                            if (_performanceConfig.value.profile != currentManual) {
                                _performanceConfig.value = PerformanceConfig.forProfile(currentManual)
                            }
                        }
                        savedProfile != null && isUserOverride -> {
                            // Migración limpia desde versiones previas guardadas solo en DataStore
                            if (manualOverrideRef.compareAndSet(null, savedProfile)) {
                                syncProfileStore.writeManualProfile(savedProfile, commitNow = false)
                                _performanceConfig.value = PerformanceConfig.forProfile(savedProfile)
                            }
                        }
                        else -> {
                            // Sin selección manual aún: mantener autodetección por RAM (QA-10)
                            if (_performanceConfig.value.profile != hardwareDefaultProfile) {
                                _performanceConfig.value = PerformanceConfig.forProfile(hardwareDefaultProfile)
                            }
                        }
                    }
                }
        }
    }

    override suspend fun setPerformanceProfile(profile: PerformanceProfile) {
        manualOverrideRef.set(profile)
        _performanceConfig.value = PerformanceConfig.forProfile(profile)
        syncProfileStore.writeManualProfile(profile, commitNow = false)
        withContext(ioDispatcher) {
            syncProfileStore.writeManualProfile(profile, commitNow = true)
            dataStore.edit { prefs ->
                prefs[KEY_PERFORMANCE_PROFILE] = profile.name
                prefs[KEY_USER_PROFILE_OVERRIDE] = true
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
        private val KEY_USER_PROFILE_OVERRIDE = booleanPreferencesKey("user_profile_override")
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
