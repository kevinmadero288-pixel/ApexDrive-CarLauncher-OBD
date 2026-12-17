package com.carlauncher.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.StrictMode
import androidx.appcompat.app.AppCompatDelegate
import com.carlauncher.launcher.ui.home.HomeActivity
import com.carlauncher.optimizer.ui.OptimizerActivity
import com.carlauncher.system.power.AccLifecycleMonitor
import com.carlauncher.ui.navigation.HomeNavigationHost
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Aplicación principal ApexDrive Car Launcher + OBD-II:
 * - @HiltAndroidApp
 * - Implementa HomeNavigationHost para desacoplar :feature-launcher y :feature-optimizer
 * - Activa Modo Noche (#0B0E14) por defecto
 * - Activa StrictMode en BuildConfig.DEBUG
 * - Arranca AccLifecycleMonitor para detección de Fake Sleep en MCU china
 */
@HiltAndroidApp
class CarLauncherApp : Application(), HomeNavigationHost {

    @Inject
    lateinit var accLifecycleMonitor: AccLifecycleMonitor

    override fun onCreate() {
        // Modo Noche automotriz como tema por defecto antes de inflar vistas
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)

        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectNetwork()
                    .detectCustomSlowCalls()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .penaltyLog()
                    .build()
            )
        }

        super.onCreate()
        accLifecycleMonitor.start()
    }

    override fun openOptimizer(context: Context) {
        val intent = Intent(context, OptimizerActivity::class.java).apply {
            if (context === this@CarLauncherApp) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
    }

    override fun openHome(context: Context) {
        val intent = Intent(context, HomeActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
    }
}
