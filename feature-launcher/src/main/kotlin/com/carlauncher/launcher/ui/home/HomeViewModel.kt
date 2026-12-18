package com.carlauncher.launcher.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.carlauncher.contracts.launcher.CockpitMode
import com.carlauncher.contracts.launcher.DockPosition
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.LauncherSettings
import com.carlauncher.contracts.launcher.MediaPlaybackState
import com.carlauncher.contracts.launcher.OemAppMapping
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.launcher.SwcAction
import com.carlauncher.contracts.navigation.GpsLiveFix
import com.carlauncher.contracts.obd.LiveTelemetry
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdDiagnosticSnapshot
import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.contracts.optimizer.PerformanceConfig
import com.carlauncher.launcher.gps.GpsLocationTracker
import com.carlauncher.launcher.gps.MexicoOfflineMapManager
import com.carlauncher.launcher.theme.ThemeController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val preferencesRepository: LauncherPreferencesRepository,
    private val oemSystemBridge: OemSystemBridge,
    private val obdSessionController: ObdSessionController,
    private val optimizerRepository: OptimizerRepository,
    private val gpsLocationTracker: GpsLocationTracker,
    private val mexicoOfflineMapManager: MexicoOfflineMapManager
) : ViewModel() {

    val settings: StateFlow<LauncherSettings> = preferencesRepository.settings
    val oemMappings: StateFlow<Map<OemAppSlot, OemAppMapping>> = preferencesRepository.oemMappings
    val mediaPlaybackState: StateFlow<MediaPlaybackState> = oemSystemBridge.mediaPlaybackState
    val obdConnectionState: StateFlow<ObdConnectionState> = obdSessionController.connectionState
    val liveTelemetry: StateFlow<LiveTelemetry?> = obdSessionController.liveTelemetry
    val obdDiagnosticSnapshot: StateFlow<ObdDiagnosticSnapshot> = obdSessionController.diagnosticSnapshot
    val performanceConfig: StateFlow<PerformanceConfig> = optimizerRepository.performanceConfig
    val gpsLiveFix: StateFlow<GpsLiveFix> = gpsLocationTracker.liveFix
    val offlineOnlyMaps: StateFlow<Boolean> = mexicoOfflineMapManager.offlineOnlyMode

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    init {
        viewModelScope.launch {
            val apps = oemSystemBridge.getInstalledLaunchableApps()
            _installedApps.value = apps
            autoSeedOemSuggestionsIfEmpty()
        }
    }

    private suspend fun autoSeedOemSuggestionsIfEmpty() {
        val current = preferencesRepository.oemMappings.value
        val allEmpty = current.values.all { it.packageName.isNullOrBlank() }
        if (!allEmpty) return
        val suggested = oemSystemBridge.detectSuggestedOemApps()
        for ((slot, app) in suggested) {
            if (app != null) {
                preferencesRepository.setOemMapping(slot, app.packageName, app.label)
            }
        }
    }

    fun setLivePollingActive(active: Boolean) {
        obdSessionController.setLivePollingEnabled(active)
        if (active) {
            gpsLocationTracker.startTracking()
        } else {
            gpsLocationTracker.stopTracking()
        }
    }

    fun hasLocationPermission(): Boolean = gpsLocationTracker.hasLocationPermission()

    fun onLocationPermissionGranted() {
        gpsLocationTracker.startTracking()
    }

    fun toggleCockpitMode() {
        viewModelScope.launch {
            val next = if (settings.value.cockpitMode == CockpitMode.MAP_PROTAGONIST) {
                CockpitMode.SPORT_GAUGES
            } else {
                CockpitMode.MAP_PROTAGONIST
            }
            preferencesRepository.setCockpitMode(next)
        }
    }

    fun toggleDockPosition() {
        viewModelScope.launch {
            val next = if (settings.value.dockPosition == DockPosition.LEFT) {
                DockPosition.RIGHT
            } else {
                DockPosition.LEFT
            }
            preferencesRepository.setDockPosition(next)
        }
    }

    fun cycleThemeMode() {
        viewModelScope.launch {
            val next = ThemeController.nextThemeMode(settings.value.themeMode)
            preferencesRepository.setThemeMode(next)
            ThemeController.applyThemeMode(next)
        }
    }

    fun launchOrPickOemSlot(
        slot: OemAppSlot,
        onRequirePicker: (OemAppSlot, List<InstalledAppInfo>) -> Unit
    ) {
        val pkg = oemMappings.value[slot]?.packageName
        if (!pkg.isNullOrBlank() && oemSystemBridge.launchPackage(pkg)) {
            return
        }
        viewModelScope.launch {
            val apps = oemSystemBridge.getInstalledLaunchableApps()
            _installedApps.value = apps
            onRequirePicker(slot, apps)
        }
    }

    fun assignOemSlot(slot: OemAppSlot, app: InstalledAppInfo?) {
        viewModelScope.launch {
            preferencesRepository.setOemMapping(slot, app?.packageName, app?.label)
        }
    }

    fun dispatchMediaAction(action: SwcAction): Boolean =
        oemSystemBridge.dispatchMediaControl(action)

    fun openNotificationListenerSettings() {
        oemSystemBridge.openNotificationListenerSettings()
    }
}
