package com.carlauncher.obd.protocol

import com.carlauncher.contracts.obd.AdapterCompatibilityMode
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.obd.transport.ObdTransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Inicializador defensivo ELM327 v1.5 (incluyendo Kingbolen BT/Wi-Fi) y clones v2.1:
 * 1) Purga buffer de entrada antes de iniciar.
 * 2) Envía ATZ (con respaldo ATWS) y espera 1200 ms + purga residual.
 * 3) Envía en orden seguro con pausas de 180 ms: ATE0 -> ATL0 -> ATS0 -> ATH0 -> ATSP0
 *    (si alguno devuelve '?' degrada a BASIC_CLONE_V21 sin abortar).
 * 4) Ignora respuestas parciales SEARCHING... y espera hasta 10 s en el primer 0100.
 * 5) Si ATSP0 falla, ejecuta fallback secuencial por ATSP6, ATSP7, ATSP3, ATSP4 y ATSP5.
 */
object Elm327Initializer {

    data class InitTiming(
        val postResetDelayMs: Long = 1_200L,
        val commandPaceDelayMs: Long = 180L,
        val resetTimeoutMs: Long = 3_500L,
        val atCmdTimeoutMs: Long = 2_000L,
        val firstEcuHandshakeTimeoutMs: Long = 10_000L,
        val fallbackEcuHandshakeTimeoutMs: Long = 6_500L,
        val searchingRetryDelayMs: Long = 350L
    ) {
        companion object {
            val DEFAULT = InitTiming()
            val FAST_TEST = InitTiming(
                postResetDelayMs = 1L,
                commandPaceDelayMs = 1L,
                resetTimeoutMs = 1_500L,
                atCmdTimeoutMs = 1_000L,
                firstEcuHandshakeTimeoutMs = 2_000L,
                fallbackEcuHandshakeTimeoutMs = 1_500L,
                searchingRetryDelayMs = 1L
            )
        }
    }

    internal data class FallbackProtocol(
        val command: String,
        val label: String,
        val isCan: Boolean
    )

    data class InitOutcome(
        val protocolName: String,
        val isCanProtocol: Boolean,
        val compatibilityMode: AdapterCompatibilityMode
    )

    private val ORDERED_SETUP_COMMANDS = listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")

    internal val FALLBACK_PROTOCOLS = listOf(
        FallbackProtocol("ATSP6", "ISO 15765-4 (CAN 11/500)", isCan = true),
        FallbackProtocol("ATSP7", "ISO 15765-4 (CAN 29/500)", isCan = true),
        FallbackProtocol("ATSP3", "ISO 9141-2", isCan = false),
        FallbackProtocol("ATSP4", "ISO 14230-4 (KWP 5-baud)", isCan = false),
        FallbackProtocol("ATSP5", "ISO 14230-4 (KWP Fast)", isCan = false)
    )

    suspend fun initialize(
        transport: ObdTransport,
        timing: InitTiming = InitTiming.DEFAULT,
        onTrace: (command: String, rawResponse: String, protocolTried: String?) -> Unit = { _, _, _ -> }
    ): InitOutcome {
        // 0. Limpiar buffer residual antes de arrancar
        runCatching { transport.purgeInputBuffer() }
        onTrace("PURGE", "Buffer limpiado antes de ATZ", null)

        // 1. Reset del chip ELM327 y espera de estabilización de 1200 ms
        val resetResp = try {
            val r = transport.sendCommand("ATZ", timing.resetTimeoutMs)
            onTrace("ATZ", r, null)
            r
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            onTrace("ATZ", "ERROR: ${t.message ?: t.javaClass.simpleName}", null)
            try {
                val r2 = transport.sendCommand("ATWS", timing.resetTimeoutMs)
                onTrace("ATWS", r2, null)
                r2
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t2: Throwable) {
                onTrace("ATWS", "ERROR: ${t2.message ?: t2.javaClass.simpleName}", null)
                throw ObdTransportException(
                    ObdError.ProtocolInitFailed,
                    "Adaptador ELM327 no respondió a ATZ/ATWS: ${t2.message}",
                    t2
                )
            }
        }

        if (resetResp.isBlank()) {
            throw ObdTransportException(ObdError.ProtocolInitFailed, "Respuesta vacía en ATZ")
        }

        if (timing.postResetDelayMs > 0L) {
            delay(timing.postResetDelayMs)
        }
        runCatching { transport.purgeInputBuffer() }

        var compatibilityMode = AdapterCompatibilityMode.STANDARD

        // 2. Configuración ordenada con pausas seguras (150-200 ms): ATE0, ATL0, ATS0, ATH0, ATSP0
        for (cmd in ORDERED_SETUP_COMMANDS) {
            val protoTag = if (cmd == "ATSP0") "ATSP0 (Auto)" else null
            val resp = try {
                transport.sendCommand(cmd, timing.atCmdTimeoutMs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                onTrace(cmd, "ERROR: ${t.message ?: t.javaClass.simpleName}", protoTag)
                throw ObdTransportException(
                    ObdError.ProtocolInitFailed,
                    "Fallo configurando adaptador en $cmd: ${t.message}",
                    t
                )
            }

            onTrace(cmd, resp, protoTag)
            if (resp.contains("?")) {
                compatibilityMode = AdapterCompatibilityMode.BASIC_CLONE_V21
            }
            if (timing.commandPaceDelayMs > 0L) {
                delay(timing.commandPaceDelayMs)
            }
        }

        // 3. Handshake inicial con la ECU mediante 0100 y timeout amplio (8-10 s)
        val (primaryOk, primaryRaw) = probeEcuWith0100(
            transport = transport,
            timeoutMs = timing.firstEcuHandshakeTimeoutMs,
            protocolLabel = "ATSP0 (Auto)",
            timing = timing,
            onTrace = onTrace
        )

        var matchedFallback: FallbackProtocol? = null
        var lastRawProbe = primaryRaw

        // 4. Si ATSP0 falla, fallback secuencial por protocolos comunes
        if (!primaryOk) {
            for (proto in FALLBACK_PROTOCOLS) {
                val label = "${proto.command} • ${proto.label}"
                val protoSetResp = try {
                    transport.sendCommand(proto.command, timing.atCmdTimeoutMs)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    onTrace(proto.command, "ERROR: ${t.message ?: t.javaClass.simpleName}", label)
                    continue
                }
                onTrace(proto.command, protoSetResp, label)
                if (protoSetResp.contains("?")) {
                    compatibilityMode = AdapterCompatibilityMode.BASIC_CLONE_V21
                }
                if (timing.commandPaceDelayMs > 0L) {
                    delay(timing.commandPaceDelayMs)
                }

                val (ok, probeRaw) = probeEcuWith0100(
                    transport = transport,
                    timeoutMs = timing.fallbackEcuHandshakeTimeoutMs,
                    protocolLabel = label,
                    timing = timing,
                    onTrace = onTrace
                )
                lastRawProbe = probeRaw
                if (ok) {
                    matchedFallback = proto
                    break
                }
            }

            if (matchedFallback == null) {
                val cleanLast = ObdProtocolParser.sanitizeRawForLog(lastRawProbe)
                throw ObdTransportException(
                    ObdError.EcuNoResponse,
                    "Sin respuesta 4100 tras ATSP0 y fallback ATSP6/7/3/4/5. Última respuesta: $cleanLast"
                )
            }
        }

        // 5. Consultar protocolo activo real (ATDPN + ATDP) para distinguir CAN vs Legacy (QA-05)
        if (timing.commandPaceDelayMs > 0L) {
            delay(timing.commandPaceDelayMs)
        }
        val dpnRaw = runCatching {
            transport.sendCommand("ATDPN", timing.atCmdTimeoutMs).also {
                onTrace("ATDPN", it, matchedFallback?.let { fb -> "${fb.command} • ${fb.label}" })
            }
        }.getOrDefault("").trim()

        val dpRaw = runCatching {
            transport.sendCommand("ATDP", timing.atCmdTimeoutMs).also {
                onTrace("ATDP", it, matchedFallback?.let { fb -> "${fb.command} • ${fb.label}" })
            }
        }.getOrDefault("")
            .let { raw ->
                ObdProtocolParser.cleanLines(raw, "ATDP").firstOrNull()
                    ?.takeUnless { line -> line.contains("?") }
                    ?: matchedFallback?.label
                    ?: "AUTO"
            }

        val isCan = if (dpnRaw.isNotBlank() || dpRaw != "AUTO") {
            detectCanProtocol(dpnRaw = dpnRaw, dpName = dpRaw)
        } else {
            matchedFallback?.isCan ?: true
        }

        return InitOutcome(
            protocolName = dpRaw,
            isCanProtocol = isCan,
            compatibilityMode = compatibilityMode
        )
    }

    private suspend fun probeEcuWith0100(
        transport: ObdTransport,
        timeoutMs: Long,
        protocolLabel: String,
        timing: InitTiming,
        onTrace: (command: String, rawResponse: String, protocolTried: String?) -> Unit
    ): Pair<Boolean, String> {
        val rawFirst = try {
            transport.sendCommand("0100", timeoutMs).also {
                onTrace("0100", it, protocolLabel)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            val msg = "ERROR: ${t.message ?: t.javaClass.simpleName}"
            onTrace("0100", msg, protocolLabel)
            return false to msg
        }

        if (ObdProtocolParser.isValidMode01Pid00Response(rawFirst)) {
            return true to rawFirst
        }

        // Algunos adaptadores devuelven primero prompt con SEARCHING... / BUS INIT antes del frame final
        if (ObdProtocolParser.isOnlySearchingOrTransient(rawFirst)) {
            if (timing.searchingRetryDelayMs > 0L) {
                delay(timing.searchingRetryDelayMs)
            }
            val rawSecond = try {
                transport.sendCommand("0100", timeoutMs).also {
                    onTrace("0100 (reintento tras SEARCHING)", it, protocolLabel)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                val msg = "ERROR: ${t.message ?: t.javaClass.simpleName}"
                onTrace("0100", msg, protocolLabel)
                return false to msg
            }
            return ObdProtocolParser.isValidMode01Pid00Response(rawSecond) to rawSecond
        }

        return false to rawFirst
    }

    internal fun detectCanProtocol(dpnRaw: String, dpName: String): Boolean {
        val cleanDpn = ObdProtocolParser.cleanLines(dpnRaw, "ATDPN")
            .firstOrNull()
            ?.replace(" ", "")
            ?.uppercase(Locale.ROOT)
            ?.removePrefix("A")
            .orEmpty()

        if (cleanDpn.isNotEmpty() && !cleanDpn.contains("?")) {
            return cleanDpn.first() in setOf('6', '7', '8', '9', 'A', 'B', 'C')
        }
        val upperName = dpName.uppercase(Locale.ROOT)
        return upperName.contains("CAN") || upperName.contains("15765") || upperName.contains("J1939")
    }
}
