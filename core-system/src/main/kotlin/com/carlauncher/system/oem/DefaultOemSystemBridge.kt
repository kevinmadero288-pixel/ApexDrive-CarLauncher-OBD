package com.carlauncher.system.oem

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.carlauncher.contracts.launcher.AccPowerEvent
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.MediaPlaybackState
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.launcher.SwcAction
import com.carlauncher.system.media.MediaSessionRegistry
import com.carlauncher.system.power.AccLifecycleMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultOemSystemBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accLifecycleMonitor: AccLifecycleMonitor,
    private val mediaSessionRegistry: MediaSessionRegistry
) : OemSystemBridge {

    override val accPowerEvents: Flow<AccPowerEvent>
        get() = accLifecycleMonitor.events

    override val mediaPlaybackState: StateFlow<MediaPlaybackState>
        get() = mediaSessionRegistry.playbackState

    override suspend fun getInstalledLaunchableApps(): List<InstalledAppInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }

            val resolveInfos = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(mainIntent, 0)
                }
            } catch (_: Throwable) {
                // Defensa contra ROMs chinas que falsean SDK_INT o fallan con ResolveInfoFlags
                try {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(mainIntent, 0)
                } catch (_: Throwable) {
                    emptyList()
                }
            }

            val ownPkg = context.packageName
            val collator = Collator.getInstance(Locale("es", "MX"))

            resolveInfos
                .mapNotNull { ri ->
                    val ai = ri.activityInfo ?: return@mapNotNull null
                    val pkg = ai.packageName ?: return@mapNotNull null
                    if (pkg == ownPkg) return@mapNotNull null

                    val appFlags = ai.applicationInfo?.flags ?: 0
                    val isSystem = (appFlags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                        (appFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    val label = runCatching { ri.loadLabel(pm).toString().trim() }
                        .getOrDefault(pkg)
                        .ifBlank { pkg }

                    InstalledAppInfo(
                        packageName = pkg,
                        label = label,
                        isSystemApp = isSystem,
                        isSuggestedOemApp = OemPackageCatalog.isSuggestedOemApp(pkg, label, isSystem)
                    )
                }
                .distinctBy { it.packageName }
                .sortedWith { a, b -> collator.compare(a.label, b.label) }
        }

    override suspend fun detectSuggestedOemApps(): Map<OemAppSlot, InstalledAppInfo?> {
        val installed = getInstalledLaunchableApps()
        return OemPackageCatalog.suggestMappings(installed)
    }

    override fun launchPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            } ?: return false
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun openAppSystemDetails(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return startSafeIntent(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
        )
    }

    override fun openDefaultHomeSettings(): Boolean {
        if (startSafeIntent(Intent(Settings.ACTION_HOME_SETTINGS))) return true
        return startSafeIntent(Intent(Settings.ACTION_SETTINGS))
    }

    override fun openStorageSettings(): Boolean {
        if (startSafeIntent(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))) return true
        return startSafeIntent(Intent(Settings.ACTION_SETTINGS))
    }

    override fun openNotificationListenerSettings(): Boolean {
        if (startSafeIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) return true
        return startSafeIntent(Intent(Settings.ACTION_SETTINGS))
    }

    override fun openBluetoothSettings(): Boolean {
        if (startSafeIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return true
        return startSafeIntent(Intent(Settings.ACTION_SETTINGS))
    }

    override fun isDefaultHomeApp(): Boolean {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.resolveActivity(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolved?.activityInfo?.packageName == context.packageName
        } catch (_: Throwable) {
            false
        }
    }

    override fun dispatchMediaControl(action: SwcAction): Boolean =
        mediaSessionRegistry.dispatchMediaControl(context, action)

    private fun startSafeIntent(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
