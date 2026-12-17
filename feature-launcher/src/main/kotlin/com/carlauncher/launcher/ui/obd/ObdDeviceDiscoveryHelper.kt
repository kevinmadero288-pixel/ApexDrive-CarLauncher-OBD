package com.carlauncher.launcher.ui.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdTransportType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Descubrimiento defensivo de adaptadores OBD-II para API 26–35:
 * - Lista dispositivos Bluetooth Clásico vinculados en la Head Unit.
 * - Escaneo BLE acotado estrictamente a 10 segundos con cierre garantizado en finally.
 */
@Singleton
class ObdDeviceDiscoveryHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasBleScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED && hasConnectPermission()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredRuntimePermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    fun getBondedClassicDevices(): List<ObdAdapterProfile> {
        if (!hasConnectPermission()) return emptyList()
        val adapter = getBluetoothAdapter() ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()

        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        return bonded
            .mapNotNull { dev ->
                val addr = runCatching { dev.address }.getOrNull() ?: return@mapNotNull null
                val name = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: addr
                ObdAdapterProfile(
                    id = addr,
                    displayName = name,
                    transportType = ObdTransportType.BLUETOOTH_CLASSIC
                )
            }
            .sortedWith(
                compareByDescending<ObdAdapterProfile> { looksLikeObdAdapter(it.displayName) }
                    .thenBy { it.displayName.lowercase(Locale.ROOT) }
            )
    }

    /**
     * Escaneo BLE acotado a [durationMs] (10 s por defecto) para proteger radio/CPU.
     */
    @SuppressLint("MissingPermission")
    suspend fun scanBleDevicesBounded(
        durationMs: Long = 10_000L,
        onDevicesUpdated: (List<ObdAdapterProfile>) -> Unit
    ) {
        if (!hasBleScanPermission()) return
        val adapter = getBluetoothAdapter() ?: return
        if (!adapter.isEnabled) return
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull() ?: return

        val discovered = LinkedHashMap<String, ObdAdapterProfile>()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val device = result?.device ?: return
                val addr = runCatching { device.address }.getOrNull() ?: return
                val name = runCatching { device.name }.getOrNull()
                    ?: result.scanRecord?.deviceName
                    ?: "BLE $addr"

                val profile = ObdAdapterProfile(
                    id = addr,
                    displayName = name,
                    transportType = ObdTransportType.BLE
                )
                synchronized(discovered) {
                    discovered[addr] = profile
                }
                val snapshot = synchronized(discovered) {
                    discovered.values.sortedWith(
                        compareByDescending<ObdAdapterProfile> { looksLikeObdAdapter(it.displayName) }
                            .thenBy { it.displayName.lowercase(Locale.ROOT) }
                    )
                }
                onDevicesUpdated(snapshot)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            withContext(Dispatchers.Main.immediate) {
                scanner.startScan(null, settings, callback)
            }
            delay(durationMs.coerceIn(1_000L, 10_000L))
        } finally {
            withContext(Dispatchers.Main.immediate) {
                runCatching { scanner.stopScan(callback) }
            }
        }
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    companion object {
        private val OBD_NAME_HINTS = listOf(
            "obd", "elm", "v-link", "vlink", "vgate", "icar", "veepeak", "konnwei", "viecar", "chx", "ios-vlink"
        )

        fun looksLikeObdAdapter(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return OBD_NAME_HINTS.any { lower.contains(it) }
        }
    }
}
