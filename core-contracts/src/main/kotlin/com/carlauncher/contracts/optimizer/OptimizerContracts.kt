package com.carlauncher.contracts.optimizer

import kotlinx.coroutines.flow.StateFlow

enum class PerformanceProfile {
    PERFORMANCE,
    QUALITY
}

data class PerformanceConfig(
    val profile: PerformanceProfile,
    val animationsEnabled: Boolean,
    val iconCacheMaxMb: Int,
    val iconDecodeSizePx: Int,
    val telemetryPollIntervalMs: Long,
    val enableRichGradients: Boolean
) {
    companion object {
        fun forProfile(profile: PerformanceProfile): PerformanceConfig = when (profile) {
            PerformanceProfile.PERFORMANCE -> PerformanceConfig(
                profile = PerformanceProfile.PERFORMANCE,
                animationsEnabled = false,
                iconCacheMaxMb = 6,
                iconDecodeSizePx = 72,
                telemetryPollIntervalMs = 750L,
                enableRichGradients = false
            )
            PerformanceProfile.QUALITY -> PerformanceConfig(
                profile = PerformanceProfile.QUALITY,
                animationsEnabled = true,
                iconCacheMaxMb = 16,
                iconDecodeSizePx = 128,
                telemetryPollIntervalMs = 350L,
                enableRichGradients = true
            )
        }
    }
}

data class SystemResourceSnapshot(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val totalStorageMb: Long,
    val availableStorageMb: Long,
    val isLowStorageWarning: Boolean,
    val cpuTempCelsius: Float?,
    val timestampMillis: Long
)

enum class RecommendationSeverity {
    INFO,
    WARNING
}

sealed interface OptimizationAction {
    data object EnablePerformanceMode : OptimizationAction
    data object OpenStorageSettings : OptimizationAction
    data object OpenHeavyAppsList : OptimizationAction
    data object ClearLauncherCache : OptimizationAction
}

data class OptimizationRecommendation(
    val id: String,
    val severity: RecommendationSeverity,
    val titleKey: String,
    val detailKey: String,
    val action: OptimizationAction
)

data class CacheClearResult(
    val freedBytes: Long,
    val success: Boolean
)

interface OptimizerRepository {
    val performanceConfig: StateFlow<PerformanceConfig>
    val resourceSnapshot: StateFlow<SystemResourceSnapshot?>
    suspend fun setPerformanceProfile(profile: PerformanceProfile)
    suspend fun getRecommendedProfileForDevice(): PerformanceProfile
    suspend fun refreshSystemSnapshot(): SystemResourceSnapshot
    suspend fun getRecommendations(): List<OptimizationRecommendation>
    suspend fun clearOwnLauncherCache(): CacheClearResult
}
