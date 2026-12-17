package com.carlauncher.ui.navigation

import android.content.Context

/**
 * Puente de navegación implementado por :app (CarLauncherApp) para permitir que
 * módulos :feature-* abran pantallas de otros módulos :feature-* sin acoplarse entre sí.
 */
interface HomeNavigationHost {
    fun openOptimizer(context: Context)
    fun openHome(context: Context)
}
