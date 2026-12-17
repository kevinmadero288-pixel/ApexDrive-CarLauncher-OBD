package com.carlauncher.launcher.theme

import androidx.appcompat.app.AppCompatDelegate
import com.carlauncher.contracts.launcher.ThemeMode
import java.util.Calendar

/**
 * Controlador de tema Día / Noche / Auto basado en reloj local para estéreos chinos
 * que carecen de sensor de luz ambiental confiable.
 */
object ThemeController {

    fun resolveNightModeFlag(mode: ThemeMode, currentHour24: Int = currentLocalHour()): Int {
        return when (mode) {
            ThemeMode.NIGHT -> AppCompatDelegate.MODE_NIGHT_YES
            ThemeMode.DAY -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.AUTO -> {
                if (currentHour24 in DAY_START_HOUR until NIGHT_START_HOUR) {
                    AppCompatDelegate.MODE_NIGHT_NO
                } else {
                    AppCompatDelegate.MODE_NIGHT_YES
                }
            }
        }
    }

    fun applyThemeMode(mode: ThemeMode, currentHour24: Int = currentLocalHour()) {
        val targetFlag = resolveNightModeFlag(mode, currentHour24)
        if (AppCompatDelegate.getDefaultNightMode() != targetFlag) {
            AppCompatDelegate.setDefaultNightMode(targetFlag)
        }
    }

    fun nextThemeMode(current: ThemeMode): ThemeMode = when (current) {
        ThemeMode.NIGHT -> ThemeMode.DAY
        ThemeMode.DAY -> ThemeMode.AUTO
        ThemeMode.AUTO -> ThemeMode.NIGHT
    }

    private fun currentLocalHour(): Int =
        Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    private const val DAY_START_HOUR = 7
    private const val NIGHT_START_HOUR = 19
}
