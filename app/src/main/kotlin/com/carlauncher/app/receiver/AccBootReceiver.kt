package com.carlauncher.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.carlauncher.system.power.AccLifecycleMonitor
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Receptor de arranque frío (BOOT_COMPLETED y QUICKBOOT_POWERON de MCU Allwinner/FYT)
 * para iniciar ventana de estabilización ACC y reconexión OBD-II si está habilitada.
 */
class AccBootReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface BootEntryPoint {
        fun accLifecycleMonitor(): AccLifecycleMonitor
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val appCtx = context?.applicationContext ?: return
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == ACTION_QUICKBOOT_POWERON
        ) {
            runCatching {
                val entryPoint = EntryPointAccessors.fromApplication(
                    appCtx,
                    BootEntryPoint::class.java
                )
                entryPoint.accLifecycleMonitor().start()
                entryPoint.accLifecycleMonitor().notifyColdBootCompleted()
            }
        }
    }

    companion object {
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}
