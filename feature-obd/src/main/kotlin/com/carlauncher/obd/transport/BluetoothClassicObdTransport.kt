package com.carlauncher.obd.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject

/**
 * Transporte Bluetooth Clásico RFCOMM SPP con triple estrategia para Head Units chinas:
 * 1) createRfcommSocketToServiceRecord(SPP_UUID)
 * 2) createInsecureRfcommSocketToServiceRecord(SPP_UUID)
 * 3) Reflexión aislada createRfcommSocket(1)
 * Cierra streams explícitamente en close() para evitar sockets zombis tras Fake Sleep.
 */
class BluetoothClassicObdTransport @Inject constructor(
    @ApplicationContext private val context: Context
) : ObdTransport {

    override val type: ObdTransportType = ObdTransportType.BLUETOOTH_CLASSIC

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    override val isOpen: Boolean
        get() = try {
            socket?.isConnected == true && inputStream != null && outputStream != null
        } catch (_: Throwable) {
            false
        }

    @SuppressLint("MissingPermission")
    override suspend fun open(profile: ObdAdapterProfile, timeoutMs: Long) {
        close()
        checkBluetoothPermission()

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = btManager?.adapter
            ?: throw ObdTransportException(ObdError.BluetoothDisabled, "Adaptador Bluetooth no disponible")

        if (!adapter.isEnabled) {
            throw ObdTransportException(ObdError.BluetoothDisabled, "Bluetooth desactivado")
        }

        val device: BluetoothDevice = try {
            adapter.getRemoteDevice(profile.id.trim().uppercase())
        } catch (e: IllegalArgumentException) {
            throw ObdTransportException(ObdError.AdapterUnreachable, "Dirección MAC inválida: ${profile.id}", e)
        }

        val bonded = try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (_: Throwable) {
            false
        }
        if (!bonded) {
            throw ObdTransportException(
                ObdError.AdapterNotPairedInHeadUnit,
                "El adaptador ${profile.displayName} debe vincularse primero en el Bluetooth del estéreo"
            )
        }

        try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
        } catch (_: Throwable) {
        }

        val attempts: List<() -> BluetoothSocket> = listOf(
            { device.createRfcommSocketToServiceRecord(SPP_UUID) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
            { createFallbackChannel1Socket(device) }
        )

        var lastException: Throwable? = null
        try {
            withTimeout(timeoutMs) {
                withContext(Dispatchers.IO) {
                    for (factory in attempts) {
                        var candidate: BluetoothSocket? = null
                        try {
                            candidate = factory()
                            candidate.connect()
                            val ins = candidate.inputStream
                            val outs = candidate.outputStream
                            socket = candidate
                            inputStream = ins
                            outputStream = outs
                            return@withContext
                        } catch (cancelled: CancellationException) {
                            closeQuietly(candidate)
                            throw cancelled
                        } catch (t: Throwable) {
                            lastException = t
                            closeQuietly(candidate)
                        }
                    }
                    throw ObdTransportException(
                        ObdError.AdapterUnreachable,
                        "No se pudo abrir socket RFCOMM tras 3 intentos",
                        lastException
                    )
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            close()
            throw ObdTransportException(ObdError.AdapterUnreachable, "Timeout conectando RFCOMM", timeout)
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        }
    }

    override suspend fun purgeInputBuffer() {
        val ins = inputStream ?: return
        withContext(Dispatchers.IO) {
            ObdStreamReader.purgeResidualBytes(ins)
        }
    }

    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
        val ins = inputStream ?: throw ObdTransportException(ObdError.ConnectionDropped, "InputStream cerrado")
        val outs = outputStream ?: throw ObdTransportException(ObdError.ConnectionDropped, "OutputStream cerrado")
        return try {
            ObdStreamReader.sendAndReadUntilPrompt(
                input = ins,
                output = outs,
                command = command,
                timeoutMs = timeoutMs,
                useBlockingRead = false
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (io: IOException) {
            throw ObdTransportException(ObdError.ConnectionDropped, io.message ?: "Error I/O Bluetooth", io)
        }
    }

    override suspend fun close() {
        withContext(Dispatchers.IO) {
            val ins = inputStream
            val outs = outputStream
            val sock = socket
            inputStream = null
            outputStream = null
            socket = null

            try {
                ins?.close()
            } catch (_: Throwable) {
            }
            try {
                outs?.close()
            } catch (_: Throwable) {
            }
            try {
                sock?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun checkBluetoothPermission() {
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

    private fun createFallbackChannel1Socket(device: BluetoothDevice): BluetoothSocket {
        val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        @Suppress("UNCHECKED_CAST")
        return method.invoke(device, 1) as BluetoothSocket
    }

    private fun closeQuietly(candidate: BluetoothSocket?) {
        if (candidate == null) return
        try {
            candidate.inputStream?.close()
        } catch (_: Throwable) {
        }
        try {
            candidate.outputStream?.close()
        } catch (_: Throwable) {
        }
        try {
            candidate.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
