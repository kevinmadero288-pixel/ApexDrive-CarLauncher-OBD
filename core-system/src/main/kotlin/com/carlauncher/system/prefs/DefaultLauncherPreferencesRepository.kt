package com.carlauncher.system.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.carlauncher.contracts.launcher.CockpitMode
import com.carlauncher.contracts.launcher.DockPosition
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.LauncherSettings
import com.carlauncher.contracts.launcher.OemAppMapping
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.ThemeMode
import com.carlauncher.contracts.launcher.UnitSystem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.launcherDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "apexdrive_launcher_prefs"
)

@Singleton
class DefaultLauncherPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) : LauncherPreferencesRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(LauncherSettings())
    override val settings: StateFlow<LauncherSettings> = _settings.asStateFlow()

    private val _oemMappings = MutableStateFlow(defaultEmptyMappings())
    override val oemMappings: StateFlow<Map<OemAppSlot, OemAppMapping>> = _oemMappings.asStateFlow()

    init {
        scope.launch {
            context.launcherDataStore.data
                .catch { e ->
                    if (e is IOException) emit(emptyPreferences()) else throw e
                }
                .collect { prefs ->
                    _settings.value = LauncherSettings(
                        onboardingCompleted = prefs[KEY_ONBOARDING_COMPLETED] ?: false,
                        themeMode = prefs[KEY_THEME_MODE]
                            ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                            ?: ThemeMode.NIGHT,
                        unitSystem = prefs[KEY_UNIT_SYSTEM]
                            ?.let { runCatching { UnitSystem.valueOf(it) }.getOrNull() }
                            ?: UnitSystem.METRIC,
                        dockPosition = prefs[KEY_DOCK_POSITION]
                            ?.let { runCatching { DockPosition.valueOf(it) }.getOrNull() }
                            ?: DockPosition.LEFT,
                        obdAutoConnectEnabled = prefs[KEY_OBD_AUTO_CONNECT] ?: true,
                        cockpitMode = prefs[KEY_COCKPIT_MODE]
                            ?.let { runCatching { CockpitMode.valueOf(it) }.getOrNull() }
                            ?: CockpitMode.MAP_PROTAGONIST
                    )

                    val mapped = mutableMapOf<OemAppSlot, OemAppMapping>()
                    for (slot in OemAppSlot.entries) {
                        val pkg = prefs[slotPkgKey(slot)]
                        val label = prefs[slotLabelKey(slot)]
                        mapped[slot] = OemAppMapping(
                            slot = slot,
                            packageName = pkg?.takeIf { it.isNotBlank() },
                            displayLabel = label?.takeIf { it.isNotBlank() }
                        )
                    }
                    _oemMappings.value = mapped
                }
        }
    }

    override suspend fun setOnboardingCompleted(completed: Boolean) {
        context.launcherDataStore.edit { it[KEY_ONBOARDING_COMPLETED] = completed }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        context.launcherDataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    override suspend fun setUnitSystem(unitSystem: UnitSystem) {
        context.launcherDataStore.edit { it[KEY_UNIT_SYSTEM] = unitSystem.name }
    }

    override suspend fun setDockPosition(position: DockPosition) {
        context.launcherDataStore.edit { it[KEY_DOCK_POSITION] = position.name }
    }

    override suspend fun setObdAutoConnectEnabled(enabled: Boolean) {
        context.launcherDataStore.edit { it[KEY_OBD_AUTO_CONNECT] = enabled }
    }

    override suspend fun setCockpitMode(mode: CockpitMode) {
        context.launcherDataStore.edit { it[KEY_COCKPIT_MODE] = mode.name }
    }

    override suspend fun setOemMapping(slot: OemAppSlot, packageName: String?, displayLabel: String?) {
        context.launcherDataStore.edit { prefs ->
            val pkgKey = slotPkgKey(slot)
            val lblKey = slotLabelKey(slot)
            if (packageName.isNullOrBlank()) {
                prefs.remove(pkgKey)
                prefs.remove(lblKey)
            } else {
                prefs[pkgKey] = packageName
                if (!displayLabel.isNullOrBlank()) {
                    prefs[lblKey] = displayLabel
                } else {
                    prefs.remove(lblKey)
                }
            }
        }
    }

    private fun slotPkgKey(slot: OemAppSlot) = stringPreferencesKey("oem_pkg_${slot.name}")
    private fun slotLabelKey(slot: OemAppSlot) = stringPreferencesKey("oem_lbl_${slot.name}")

    companion object {
        private val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_UNIT_SYSTEM = stringPreferencesKey("unit_system")
        private val KEY_DOCK_POSITION = stringPreferencesKey("dock_position")
        private val KEY_OBD_AUTO_CONNECT = booleanPreferencesKey("obd_auto_connect")
        private val KEY_COCKPIT_MODE = stringPreferencesKey("cockpit_mode")

        private fun defaultEmptyMappings(): Map<OemAppSlot, OemAppMapping> =
            OemAppSlot.entries.associateWith { slot ->
                OemAppMapping(slot = slot, packageName = null, displayLabel = null)
            }
    }
}
