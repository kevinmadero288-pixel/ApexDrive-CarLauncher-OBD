package com.carlauncher.obd.transport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Lector de streams ELM327 hasta prompt '>' con purga de bytes residuales.
 * QA-01: Captura TimeoutCancellationException ANTES que CancellationException,
 * re-lanzando CancellationException real para respetar concurrencia estructurada.
 */
object ObdStreamReader {

    fun purgeResidualBytes(input: InputStream) {
        try {
            val buffer = ByteArray(256)
            while (input.available() > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size, input.available()))
                if (read <= 0) break
            }
        } catch (_: Throwable) {
            // Algunos InputStreams de Bluetooth en Android lanzan IOException en available() si está vacío
        }
    }

    suspend fun sendAndReadUntilPrompt(
        input: InputStream,
        output: OutputStream,
        command: String,
        timeoutMs: Long,
        useBlockingRead: Boolean = false
    ): String {
        return try {
            withTimeout(timeoutMs) {
                withContext(Dispatchers.IO) {
                    purgeResidualBytes(input)
                    val payload = "${command.trim()}\r".toByteArray(Charsets.US_ASCII)
                    output.write(payload)
                    output.flush()

                    val sb = StringBuilder(128)
                    val chunk = ByteArray(128)

                    while (isActive) {
                        if (!useBlockingRead && input.available() <= 0) {
                            delay(8L)
                            continue
                        }
                        val readCount = input.read(chunk)
                        if (readCount == -1) {
                            throw IOException("Stream OBD cerrado por el adaptador")
                        }
                        for (i in 0 until readCount) {
                            val ch = chunk[i].toInt().and(0xFF).toChar()
                            if (ch == '\u0000') continue // Bytes nulos emitidos por clones v2.1 tras ATZ
                            if (ch == '>') {
                                return@withContext sb.toString().trim()
                            }
                            sb.append(ch)
                        }
                    }
                    throw CancellationException("Lectura OBD cancelada")
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            // QA-01: Capturar TimeoutCancellationException ANTES que CancellationException
            throw IOException("Timeout esperando prompt '>' para comando '$command' (${timeoutMs}ms)", timeout)
        } catch (cancelled: CancellationException) {
            // QA-01: Re-lanzar siempre CancellationException real
            throw cancelled
        }
    }
}
