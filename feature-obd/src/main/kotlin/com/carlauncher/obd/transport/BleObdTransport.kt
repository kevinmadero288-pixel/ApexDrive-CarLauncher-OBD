package com.carlauncher.obd.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.contracts.obd.ObdTransportType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID
import javax.inject.Inject

/**
 * Transporte BLE GATT para adaptadores OBD-II (Vgate iCar Pro, Veepeak BLE, Nordic UART).
 * Perfiles soportados: FFF0/FFF2/FFF1, FFE0/FFE1 y Nordic UART (6e400001...).
 * QA-04: incomingChunks = Channel(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST).
 */
class BleObdTransport @Inject constructor(
    @ApplicationContext private val context: Context
) : ObdTransport {

    override val type: ObdTransportType = ObdTransportType.BLE

    // QA-04: Canal acotado para evitar acumulación ilimitada si llegan notificaciones BLE sin lector activo
    private val incomingChunks = Channel<String>(
        capacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    @Volatile
    private var bluetoothGatt: BluetoothGatt? = null

    @Volatile
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    @Volatile
    private var connected: Boolean = false

    @Volatile
    private var openDeferred: CompletableDeferred<Unit>? = null

    @Volatile
    private var writeDeferred: CompletableDeferred<Boolean>? = null

    override val isOpen: Boolean
        get() = connected && bluetoothGatt != null && writeCharacteristic != null

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                connected = false
                openDeferred?.completeExceptionally(
                    ObdTransportException(ObdError.AdapterUnreachable, "Fallo GATT status=$status")
                )
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    try {
                        gatt.discoverServices()
                    } catch (t: Throwable) {
                        openDeferred?.completeExceptionally(
                            ObdTransportException(ObdError.AdapterUnreachable, "No se pudo descubrir servicios BLE", t)
                        )
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connected = false
                    openDeferred?.completeExceptionally(
                        ObdTransportException(ObdError.ConnectionDropped, "BLE desconectado")
                    )
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                openDeferred?.completeExceptionally(
                    ObdTransportException(ObdError.AdapterUnreachable, "Error descubriendo servicios BLE ($status)")
                )
                return
            }

            val resolved = resolveObdCharacteristics(gatt)
            if (resolved == null) {
                openDeferred?.completeExceptionally(
                    ObdTransportException(ObdError.ProtocolInitFailed, "Perfil GATT OBD-II no encontrado")
                )
                return
            }

            val (writeChar, notifyChar) = resolved
            writeCharacteristic = writeChar

            try {
                gatt.setCharacteristicNotification(notifyChar, true)
                val cccd = notifyChar.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(cccd)
                    }
                } else {
                    connected = true
                    openDeferred?.complete(Unit)
                }
            } catch (t: Throwable) {
                // Algunos clones BLE no exponen descriptor CCCD pero sí notifican tras setCharacteristicNotification
                connected = true
                openDeferred?.complete(Unit)
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            connected = true
            openDeferred?.complete(Unit)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            writeDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        // API 33+
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            pushChunk(value)
        }

        // API 26-32
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value ?: return
                pushChunk(bytes)
            }
        }
    }

    private fun pushChunk(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val str = bytes.toString(Charsets.US_ASCII).replace("\u0000", "")
        if (str.isNotEmpty()) {
            incomingChunks.trySend(str)
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun open(profile: ObdAdapterProfile, timeoutMs: Long) {
        close()
        checkBlePermissions()

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = btManager?.adapter
            ?: throw ObdTransportException(ObdError.BluetoothDisabled, "Bluetooth no disponible")
        if (!adapter.isEnabled) {
            throw ObdTransportException(ObdError.BluetoothDisabled, "Bluetooth desactivado")
        }

        val device = try {
            adapter.getRemoteDevice(profile.id.trim().uppercase())
        } catch (e: IllegalArgumentException) {
            throw ObdTransportException(ObdError.AdapterUnreachable, "MAC BLE inválida: ${profile.id}", e)
        }

        val deferred = CompletableDeferred<Unit>()
        openDeferred = deferred

        try {
            withTimeout(timeoutMs) {
                withContext(Dispatchers.Main.immediate) {
                    bluetoothGatt = device.connectGatt(
                        context,
                        false,
                        gattCallback,
                        BluetoothDevice.TRANSPORT_LE
                    ) ?: throw ObdTransportException(ObdError.AdapterUnreachable, "connectGatt devolvió null")
                }
                deferred.await()
            }
        } catch (timeout: TimeoutCancellationException) {
            close()
            throw ObdTransportException(ObdError.AdapterUnreachable, "Timeout conectando BLE GATT", timeout)
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        } catch (e: ObdTransportException) {
            close()
            throw e
        } catch (t: Throwable) {
            close()
            throw ObdTransportException(ObdError.AdapterUnreachable, t.message ?: "Error BLE", t)
        } finally {
            openDeferred = null
        }
    }

    override suspend fun purgeInputBuffer() {
        while (incomingChunks.tryReceive().isSuccess) {
            // drain
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
        val gatt = bluetoothGatt ?: throw ObdTransportException(ObdError.ConnectionDropped, "GATT cerrado")
        val characteristic = writeCharacteristic
            ?: throw ObdTransportException(ObdError.ConnectionDropped, "Característica BLE nula")
        if (!connected) {
            throw ObdTransportException(ObdError.ConnectionDropped, "BLE no conectado")
        }

        // Purga chunks antiguos del canal
        purgeInputBuffer()

        val payload = "${command.trim()}\r".toByteArray(Charsets.US_ASCII)

        return try {
            withTimeout(timeoutMs) {
                for (offset in payload.indices step BLE_MTU_SAFE_CHUNK) {
                    val end = minOf(payload.size, offset + BLE_MTU_SAFE_CHUNK)
                    val slice = payload.copyOfRange(offset, end)
                    val wDeferred = CompletableDeferred<Boolean>()
                    writeDeferred = wDeferred

                    val started = writeSliceCompat(gatt, characteristic, slice)
                    if (!started) {
                        throw ObdTransportException(ObdError.ConnectionDropped, "Fallo al escribir comando BLE")
                    }
                    val ok = wDeferred.await()
                    if (!ok) {
                        throw ObdTransportException(ObdError.ConnectionDropped, "Escritura GATT rechazada")
                    }
                }

                val sb = StringBuilder(128)
                while (true) {
                    val chunk = incomingChunks.receive()
                    val promptIdx = chunk.indexOf('>')
                    if (promptIdx >= 0) {
                        sb.append(chunk.substring(0, promptIdx))
                        return@withTimeout sb.toString().trim()
                    } else {
                        sb.append(chunk)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                ""
            }
        } catch (timeout: TimeoutCancellationException) {
            // QA-01
            throw ObdTransportException(
                ObdError.ConnectionDropped,
                "Timeout BLE esperando respuesta a '$command'",
                timeout
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            writeDeferred = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeSliceCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        slice: ByteArray
    ): Boolean {
        val writeType = if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(characteristic, slice, writeType) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = writeType
                @Suppress("DEPRECATION")
                characteristic.value = slice
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(characteristic)
            }
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun close() {
        connected = false
        writeCharacteristic = null
        val gatt = bluetoothGatt
        bluetoothGatt = null
        while (incomingChunks.tryReceive().isSuccess) {
            // drain
        }
        if (gatt != null) {
            withContext(Dispatchers.Main.immediate) {
                try {
                    gatt.disconnect()
                } catch (_: Throwable) {
                }
                try {
                    gatt.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun checkBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                throw ObdTransportException(ObdError.PermissionMissing, "Falta permiso BLUETOOTH_CONNECT")
            }
        }
    }

    private fun resolveObdCharacteristics(
        gatt: BluetoothGatt
    ): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        for (profile in KNOWN_BLE_PROFILES) {
            val service = gatt.getService(profile.serviceUuid) ?: continue
            val notifyChar = service.getCharacteristic(profile.notifyUuid) ?: continue
            val writeChar = service.getCharacteristic(profile.writeUuid)
                ?: service.getCharacteristic(profile.notifyUuid)
                ?: continue
            return writeChar to notifyChar
        }
        return null
    }

    private data class BleGattProfile(
        val serviceUuid: UUID,
        val writeUuid: UUID,
        val notifyUuid: UUID
    )

    companion object {
        private const val BLE_MTU_SAFE_CHUNK = 20
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private val KNOWN_BLE_PROFILES = listOf(
            // Vgate iCar Pro / Veepeak BLE+ (FFF0 / FFF2 / FFF1)
            BleGattProfile(
                serviceUuid = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb"),
                writeUuid = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb"),
                notifyUuid = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
            ),
            // Clones HM-10 / Viecar BLE (FFE0 / FFE1)
            BleGattProfile(
                serviceUuid = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb"),
                writeUuid = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
                notifyUuid = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
            ),
            // Nordic UART Service (6E400001 / 6E400002 / 6E400003)
            BleGattProfile(
                serviceUuid = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
                writeUuid = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
                notifyUuid = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
            )
        )
    }
}
