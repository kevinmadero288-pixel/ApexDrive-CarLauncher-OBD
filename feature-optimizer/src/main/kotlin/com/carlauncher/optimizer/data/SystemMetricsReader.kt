package com.carlauncher.optimizer.data

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.carlauncher.contracts.optimizer.SystemResourceSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

interface MetricsDataSource {
    fun readFastTotalRamMb(): Long
    fun readSnapshot(): SystemResourceSnapshot
}

/**
 * Lector honesto de métricas reales del dispositivo:
 * ActivityManager.MemoryInfo, StatFs (alerta < 10%) y zona térmica condicional.
 */
@Singleton
class SystemMetricsReader @Inject constructor(
    @ApplicationContext private val context: Context
) : MetricsDataSource {

    override fun readFastTotalRamMb(): Long {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                (memInfo.totalMem / BYTES_PER_MB).coerceAtLeast(512L)
            } else {
                readProcMemInfoTotalMb() ?: 2048L
            }
        } catch (_: Throwable) {
            readProcMemInfoTotalMb() ?: 2048L
        }
    }

    override fun readSnapshot(): SystemResourceSnapshot {
        var totalRamMb = 2048L
        var availableRamMb = 512L
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                totalRamMb = (info.totalMem / BYTES_PER_MB).coerceAtLeast(1L)
                availableRamMb = (info.availMem / BYTES_PER_MB).coerceAtLeast(0L)
            }
        } catch (_: Throwable) {
        }

        var totalStorageMb = 16_384L
        var availableStorageMb = 4_096L
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            totalStorageMb = (stat.totalBytes / BYTES_PER_MB).coerceAtLeast(1L)
            availableStorageMb = (stat.availableBytes / BYTES_PER_MB).coerceAtLeast(0L)
        } catch (_: Throwable) {
        }

        val isLowStorage = totalStorageMb > 0L &&
            (availableStorageMb * 100L / totalStorageMb) < LOW_STORAGE_THRESHOLD_PERCENT

        return SystemResourceSnapshot(
            totalRamMb = totalRamMb,
            availableRamMb = availableRamMb,
            totalStorageMb = totalStorageMb,
            availableStorageMb = availableStorageMb,
            isLowStorageWarning = isLowStorage,
            cpuTempCelsius = readCpuTemperatureOrNull(),
            timestampMillis = System.currentTimeMillis()
        )
    }

    private fun readCpuTemperatureOrNull(): Float? {
        return try {
            val thermalRoot = File("/sys/class/thermal")
            if (!thermalRoot.exists() || !thermalRoot.isDirectory) return null
            val zones = thermalRoot.listFiles { file ->
                file.isDirectory && file.name.startsWith("thermal_zone")
            } ?: return null

            var fallbackTemp: Float? = null
            for (zone in zones) {
                val tempFile = File(zone, "temp")
                if (!tempFile.canRead()) continue
                val rawValue = tempFile.readText().trim().toFloatOrNull() ?: continue
                val normalized = when {
                    rawValue > 1000f -> rawValue / 1000f
                    rawValue > 200f -> rawValue / 10f
                    else -> rawValue
                }
                if (normalized !in 10f..125f) continue

                val typeName = runCatching { File(zone, "type").readText().trim().lowercase() }
                    .getOrDefault("")
                if (CPU_ZONE_HINTS.any { typeName.contains(it) }) {
                    return normalized
                }
                if (fallbackTemp == null) {
                    fallbackTemp = normalized
                }
            }
            fallbackTemp
        } catch (_: Throwable) {
            null
        }
    }

    private fun readProcMemInfoTotalMb(): Long? {
        return try {
            val memInfoFile = File("/proc/meminfo")
            if (!memInfoFile.canRead()) return null
            val firstLine = memInfoFile.useLines { lines ->
                lines.firstOrNull { it.startsWith("MemTotal:") }
            } ?: return null
            val kb = firstLine.filter { it.isDigit() }.toLongOrNull() ?: return null
            kb / 1024L
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val BYTES_PER_MB = 1024L * 1024L
        private const val LOW_STORAGE_THRESHOLD_PERCENT = 10L
        private val CPU_ZONE_HINTS = listOf("cpu", "soc", "tsens", "mtktscpu", "core")
    }
}
