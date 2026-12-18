package com.carlauncher.obd.transport

import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.contracts.obd.ObdTransportType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject

/**
 * Transporte TCP Wi-Fi para adaptadores ELM327 (por defecto 192.168.0.10:35000 o AVD 10.0.2.2:35000)
 * con tcpNoDelay = true.
 */
class WifiTcpObdTransport @Inject constructor() : ObdTransport {

    override val type: ObdTransportType = ObdTransportType.WIFI_TCP

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    override val isOpen: Boolean
        get() {
            val s = socket ?: return false
            return s.isConnected && !s.isClosed && inputStream != null && outputStream != null
        }

    override suspend fun open(profile: ObdAdapterProfile, timeoutMs: Long) {
        close()
        val host = profile.host?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
        val port = profile.port?.takeIf { it in 1..65535 } ?: DEFAULT_PORT

        try {
            withTimeout(timeoutMs) {
                withContext(Dispatchers.IO) {
                    val candidate = Socket()
                    try {
                        candidate.tcpNoDelay = true
                        candidate.keepAlive = true
                        candidate.connect(InetSocketAddress(host, port), timeoutMs.toInt().coerceAtLeast(500))
                        socket = candidate
                        inputStream = candidate.getInputStream()
                        outputStream = candidate.getOutputStream()
                    } catch (t: Throwable) {
                        try {
                            candidate.close()
                        } catch (_: Throwable) {
                        }
                        throw t
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            close()
            throw ObdTransportException(
                ObdError.AdapterUnreachable,
                "Timeout conectando a $host:$port",
                timeout
            )
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        } catch (t: Throwable) {
            close()
            throw ObdTransportException(
                ObdError.AdapterUnreachable,
                "No se pudo conectar a ELM327 Wi-Fi en $host:$port",
                t
            )
        }
    }

    override suspend fun purgeInputBuffer() {
        val ins = inputStream ?: return
        withContext(Dispatchers.IO) {
            ObdStreamReader.purgeResidualBytes(ins)
        }
    }

    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
        val ins = inputStream ?: throw ObdTransportException(ObdError.ConnectionDropped, "Socket TCP sin entrada")
        val outs = outputStream ?: throw ObdTransportException(ObdError.ConnectionDropped, "Socket TCP sin salida")
        val sock = socket ?: throw ObdTransportException(ObdError.ConnectionDropped, "Socket TCP cerrado")

        return try {
            sock.soTimeout = timeoutMs.toInt().coerceAtLeast(250)
            ObdStreamReader.sendAndReadUntilPrompt(
                input = ins,
                output = outs,
                command = command,
                timeoutMs = timeoutMs,
                useBlockingRead = true
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (io: IOException) {
            throw ObdTransportException(
                ObdError.ConnectionDropped,
                io.message ?: "Conexión Wi-Fi OBD interrumpida",
                io
            )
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

    companion object {
        const val DEFAULT_HOST = "192.168.0.10"
        const val DEFAULT_PORT = 35000
    }
}
