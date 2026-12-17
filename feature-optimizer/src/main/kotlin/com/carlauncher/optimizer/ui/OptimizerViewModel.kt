package com.carlauncher.optimizer.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.optimizer.CacheClearResult
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.contracts.optimizer.PerformanceConfig
import com.carlauncher.contracts.optimizer.PerformanceProfile
import com.carlauncher.contracts.optimizer.SystemResourceSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OptimizerViewModel @Inject constructor(
    private val optimizerRepository: OptimizerRepository,
    private val oemSystemBridge: OemSystemBridge
) : ViewModel() {

    val performanceConfig: StateFlow<PerformanceConfig> = optimizerRepository.performanceConfig
    val resourceSnapshot: StateFlow<SystemResourceSnapshot?> = optimizerRepository.resourceSnapshot

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _lastCacheResult = MutableStateFlow<CacheClearResult?>(null)
    val lastCacheResult: StateFlow<CacheClearResult?> = _lastCacheResult.asStateFlow()

    init {
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch {
            optimizerRepository.refreshSystemSnapshot()
            _installedApps.value = oemSystemBridge.getInstalledLaunchableApps()
        }
    }

    fun selectProfile(profile: PerformanceProfile) {
        viewModelScope.launch {
            optimizerRepository.setPerformanceProfile(profile)
        }
    }

    fun clearLauncherCache() {
        viewModelScope.launch {
            _lastCacheResult.value = optimizerRepository.clearOwnLauncherCache()
            optimizerRepository.refreshSystemSnapshot()
        }
    }

    fun openStorageSettings() {
        oemSystemBridge.openStorageSettings()
    }

    fun openAppDetails(packageName: String) {
        oemSystemBridge.openAppSystemDetails(packageName)
    }
}
