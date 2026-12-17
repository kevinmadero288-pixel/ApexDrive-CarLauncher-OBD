package com.carlauncher.obd.protocol

import com.carlauncher.contracts.obd.AdapterCompatibilityMode
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.obd.transport.ObdTransportException
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Inicializador defensivo ELM327 v1.5 y clones chinos v2.1:
 * ATZ -> ATE0, ATL0, ATS0, ATH0, ATAT1 (si devuelven '?' degrada a BASIC_CLONE_V21 sin fallar)
 * -> ATSP0 -> 0100 (separa falla de adaptador vs EcuNoResponse) -> ATDPN / ATDP.
 */
object Elm327Initializer {

    data class InitOutcome(
        val protocolName: String,
        val isCanProtocol: Boolean,
        val compatibilityMode: AdapterCompatibilityMode
    )

    private val SETUP_COMMANDS = listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1")

    suspend fun initialize(transport: ObdTransport): InitOutcome {
        // 1. Reset del chip ELM327
        val resetResp = try {
            transport.sendCommand("ATZ", RESET_TIMEOUT_MS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            // Reintento rápido con warm-start ATWS para clones lentos tras ATZ
            try {
                transport.sendCommand("ATWS", RESET_TIMEOUT_MS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t2: Throwable) {
                throw ObdTransportException(
                    ObdError.ProtocolInitFailed,
                    "Adaptador ELM327 no respondió a ATZ/ATWS",
                    t2
                )
            }
        }

        if (resetResp.isBlank()) {
            throw ObdTransportException(ObdError.ProtocolInitFailed, "Respuesta vacía en ATZ")
        }

        var compatibilityMode = AdapterCompatibilityMode.STANDARD

        // 2. Comandos de formato y adaptive timing; si un clon v2.1 responde '?' se degrada sin fallar
        for (cmd in SETUP_COMMANDS) {
            val resp = try {
                transport.sendCommand(cmd, AT_CMD_TIMEOUT_MS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                throw ObdTransportException(
                    ObdError.ProtocolInitFailed,
                    "Fallo configurando adaptador en $cmd",
                    t
                )
            }

            if (resp.contains("?")) {
                compatibilityMode = AdapterCompatibilityMode.BASIC_CLONE_V21
            }
        }

        // 3. Selección automática de protocolo
        val spResp = try {
            transport.sendCommand("ATSP0", AT_CMD_TIMEOUT_MS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            throw ObdTransportException(ObdError.ProtocolInitFailed, "Fallo en ATSP0", t)
        }
        if (spResp.contains("?")) {
            compatibilityMode = AdapterCompatibilityMode.BASIC_CLONE_V21
        }

        // 4. Handshake con la ECU del vehículo (0100) — separa adaptador vivo vs ignición apagada
        val ecuHandshake = try {
            transport.sendCommand("0100", ECU_HANDSHAKE_TIMEOUT_MS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            throw ObdTransportException(
                ObdError.EcuNoResponse,
                "La ECU del vehículo no respondió a 0100 (verifica ignición ACC/ON)",
                t
            )
        }

        val upperHandshake = ecuHandshake.uppercase(Locale.ROOT)
        val compactHandshake = upperHandshake.replace(" ", "")
        if (upperHandshake.contains("NO DATA") ||
            ObdProtocolParser.hasBusAbortError(upperHandshake) ||
            !compactHandshake.contains("4100")
        ) {
            throw ObdTransportException(
                ObdError.EcuNoResponse,
                "Adaptador OK, pero la ECU no respondió ($ecuHandshake)"
            )
        }

        // 5. Detectar protocolo activo (ATDPN + ATDP) para distinguir CAN vs Legacy (QA-05)
        val dpnRaw = runCatching { transport.sendCommand("ATDPN", AT_CMD_TIMEOUT_MS) }
            .getOrDefault("")
            .trim()
        val dpRaw = runCatching { transport.sendCommand("ATDP", AT_CMD_TIMEOUT_MS) }
            .getOrDefault("AUTO")
            .let { ObdProtocolParser.cleanLines(it, "ATDP").firstOrNull() ?: "AUTO" }

        val isCan = detectCanProtocol(dpnRaw = dpnRaw, dpName = dpRaw)

        return InitOutcome(
            protocolName = dpRaw,
            isCanProtocol = isCan,
            compatibilityMode = compatibilityMode
        )
    }

    internal fun detectCanProtocol(dpnRaw: String, dpName: String): Boolean {
        val cleanDpn = ObdProtocolParser.cleanLines(dpnRaw, "ATDPN")
            .firstOrNull()
            ?.replace(" ", "")
            ?.uppercase(Locale.ROOT)
            ?.removePrefix("A")
            .orEmpty()

        if (cleanDpn.isNotEmpty()) {
            return cleanDpn.first() in setOf('6', '7', '8', '9', 'A', 'B', 'C')
        }
        val upperName = dpName.uppercase(Locale.ROOT)
        return upperName.contains("CAN") || upperName.contains("15765") || upperName.contains("J1939")
    }

    private const val RESET_TIMEOUT_MS = 2_500L
    private const val AT_CMD_TIMEOUT_MS = 1_200L
    private const val ECU_HANDSHAKE_TIMEOUT_MS = 5_500L
}
