package com.carlauncher.obd.simulator

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Simulador TCP ELM327 local (por defecto puerto 35000, accesible desde AVD en 10.0.2.2:35000
 * o en 127.0.0.1:<ephemeralPort> durante pruebas de integración).
 */
class LocalElm327TcpSimulator(
    private val requestedPort: Int = 35000,
    val mockTransport: HostileElm327MockTransport = HostileElm327MockTransport()
) : Closeable {

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    val boundPort: Int
        get() = serverSocket?.localPort ?: requestedPort

    fun start(bindLoopbackOnly: Boolean = false) {
        if (!running.compareAndSet(false, true)) return
        val bindAddr = if (bindLoopbackOnly) InetAddress.getByName("127.0.0.1") else null
        val server = ServerSocket(requestedPort, 8, bindAddr)
        serverSocket = server

        executor.execute {
            while (running.get() && !server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                executor.execute { handleClient(client) }
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.tcpNoDelay = true
            val input: InputStream = sock.getInputStream()
            val output: OutputStream = sock.getOutputStream()
            val lineBuf = StringBuilder()

            while (running.get() && !sock.isClosed) {
                val b = try {
                    input.read()
                } catch (_: Throwable) {
                    -1
                }
                if (b == -1) break
                val ch = b.toChar()
                if (ch == '\r' || ch == '\n') {
                    if (lineBuf.isEmpty()) continue
                    val cmd = lineBuf.toString()
                    lineBuf.setLength(0)

                    val reply = try {
                        mockTransport.respondToCommand(cmd)
                    } catch (_: Throwable) {
                        // Simular caída abrupta del socket TCP (ej. DROP_MID_PERMANENT_VERIFY)
                        break
                    }
                    val framed = "$reply\r>"
                    output.write(framed.toByteArray(Charsets.US_ASCII))
                    output.flush()
                } else {
                    lineBuf.append(ch)
                }
            }
        }
    }

    override fun close() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
        }
        executor.shutdownNow()
    }
}
