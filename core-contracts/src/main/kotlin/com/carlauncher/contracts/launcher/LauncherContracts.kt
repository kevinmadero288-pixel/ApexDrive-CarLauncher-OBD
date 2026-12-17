package com.carlauncher.contracts.launcher

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class OemAppSlot {
    RADIO_FM,
    DSP_EQUALIZER,
    OEM_BLUETOOTH_PHONE,
    CANBUS_CAR_SETTINGS,
    PREFERRED_NAVIGATION,
    PREFERRED_MUSIC
}

data class OemAppMapping(
    val slot: OemAppSlot,
    val packageName: String?,
    val displayLabel: String?
)

enum class ThemeMode {
    AUTO,
    DAY,
    NIGHT
}

enum class UnitSystem {
    METRIC,
    IMPERIAL
}

enum class DockPosition {
    LEFT,
    RIGHT
}

/**
 * Modo visual intercambiable de la cabina principal:
 * - MAP_PROTAGONIST: Estilo elegante (Tesla / BMW iDrive) con mapa GPS grande protagonista.
 * - SPORT_GAUGES: Estilo deportivo (Porsche PCM) con tacómetro y velocímetro en arco protagonistas + mini-mapa.
 */
enum class CockpitMode {
    MAP_PROTAGONIST,
    SPORT_GAUGES
}

data class LauncherSettings(
    val onboardingCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.NIGHT,
    val unitSystem: UnitSystem = UnitSystem.METRIC,
    val dockPosition: DockPosition = DockPosition.LEFT,
    val obdAutoConnectEnabled: Boolean = true,
    val cockpitMode: CockpitMode = CockpitMode.MAP_PROTAGONIST
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val isSuggestedOemApp: Boolean
)

data class MediaPlaybackState(
    val isPlaying: Boolean = false,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val sourcePackage: String? = null,
    val albumArtFilePath: String? = null,
    val hasActiveSession: Boolean = false,
    val permissionGranted: Boolean = false
)

enum class SwcAction {
    NEXT_TRACK,
    PREVIOUS_TRACK,
    PLAY_PAUSE,
    HOME,
    NAV_SHORTCUT,
    PHONE_SHORTCUT
}

sealed interface AccPowerEvent {
    data object EnteringSleep : AccPowerEvent
    data object ResumedFromSleep : AccPowerEvent
    data object ColdBootCompleted : AccPowerEvent
}

interface LauncherPreferencesRepository {
    val settings: StateFlow<LauncherSettings>
    val oemMappings: StateFlow<Map<OemAppSlot, OemAppMapping>>
    suspend fun setOnboardingCompleted(completed: Boolean)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setUnitSystem(unitSystem: UnitSystem)
    suspend fun setDockPosition(position: DockPosition)
    suspend fun setObdAutoConnectEnabled(enabled: Boolean)
    suspend fun setCockpitMode(mode: CockpitMode)
    suspend fun setOemMapping(slot: OemAppSlot, packageName: String?, displayLabel: String?)
}

interface OemSystemBridge {
    val accPowerEvents: Flow<AccPowerEvent>
    val mediaPlaybackState: StateFlow<MediaPlaybackState>
    suspend fun getInstalledLaunchableApps(): List<InstalledAppInfo>
    suspend fun detectSuggestedOemApps(): Map<OemAppSlot, InstalledAppInfo?>
    fun launchPackage(packageName: String): Boolean
    fun openAppSystemDetails(packageName: String): Boolean
    fun openDefaultHomeSettings(): Boolean
    fun openStorageSettings(): Boolean
    fun openNotificationListenerSettings(): Boolean
    fun openBluetoothSettings(): Boolean
    fun isDefaultHomeApp(): Boolean
    fun dispatchMediaControl(action: SwcAction): Boolean
}
