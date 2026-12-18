package com.carlauncher.obd.simulator

import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.obd.transport.ObdTransportException
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simulador de caos ELM327 con perfiles hostiles para pruebas unitarias, integración TCP
 * y validación de clones piratas v2.1, adaptadores Kingbolen v1.5, vehículos Legacy y fallos a mitad de operación.
 */
class HostileElm327MockTransport(
    @Volatile var profileMode: ChaosProfile = ChaosProfile.CLEAN_CAN_STANDARD,
    override val type: ObdTransportType = ObdTransportType.WIFI_TCP
) : ObdTransport {

    enum class ChaosProfile {
        /** 1. ELM327 v1.5 estándar en CAN ISO 15765-4 con multiframe ISO-TP */
        CLEAN_CAN_STANDARD,

        /** 2. Clon chino v2.1 que devuelve '?' en ATAT1 y ATS0 (degrada a BASIC_CLONE_V21) */
        CLONE_V21_REJECTS_ATAT1,

        /** 3. Vehículo Legacy ISO 9141-2: tramas sin conteo, NO DATA en 07 y 7F 0A 11 en 0A (QA-05) */
        LEGACY_ISO9141_NO_0A,

        /** 4. Vehículo CAN sano con 0 fallas: NO DATA en 03, 07 y 0A -> SUPPORTED (QA-05) */
        CAN_ZERO_FAULTS_NO_DATA,

        /** 5. Adaptador responde ATZ pero ignición apagada -> 0100 devuelve UNABLE TO CONNECT */
        IGNITION_OFF_ECU_NO_RESPONSE,

        /** 6. Modo 04 OK y Modo 03 OK, pero desconexión súbita en Modo 0A (QA-09) */
        DROP_MID_PERMANENT_VERIFY,

        /** 7. ECU rechaza Modo 04 por motor encendido (7F 04 22) */
        ECU_REJECTS_CLEAR_ENGINE_RUNNING,

        /** 8. Inyección de bytes nulos \u0000, eco sucio y SEARCHING... */
        GARBAGE_NULL_BYTES_AND_ECHO,

        /** 9. Falla al abrir en los primeros 2 intentos y conecta al 3ro (QA-02 reconexión sin flicker) */
        FLAKY_RECONNECT_SUCCEEDS_ON_ATTEMPT_3,

        /** 10. Kingbolen v1.5: ATSP0 devuelve UNABLE TO CONNECT en 0100, pero ATSP6 (CAN 11/500) conecta */
        KINGBOLEN_ATSP0_FAILS_CAN6_SUCCEEDS,

        /** 11. Adaptador devuelve prompt parcial SEARCHING... en primer 0100 y responde 41 00 en el siguiente */
        SEARCHING_TRANSIENT_THEN_VALID
    }

    @Volatile
    private var opened: Boolean = false

    @Volatile
    private var dtcsCleared: Boolean = false

    @Volatile
    private var selectedProtocol: String = "0"

    private val openAttempts = AtomicInteger(0)
    private val mode0100Calls = AtomicInteger(0)

    val purgeCount = AtomicInteger(0)
    val commandLog: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override val isOpen: Boolean
        get() = opened

    override suspend fun open(profile: ObdAdapterProfile, timeoutMs: Long) {
        val attempt = openAttempts.incrementAndGet()
        if (profileMode == ChaosProfile.FLAKY_RECONNECT_SUCCEEDS_ON_ATTEMPT_3 && attempt < 3) {
            opened = false
            throw ObdTransportException(
                ObdError.AdapterUnreachable,
                "Fallo simulado de socket en intento #$attempt"
            )
        }
        opened = true
    }

    override suspend fun purgeInputBuffer() {
        purgeCount.incrementAndGet()
    }

    override suspend fun sendCommand(command: String, timeoutMs: Long): String {
        if (!opened) {
            throw ObdTransportException(ObdError.ConnectionDropped, "Transporte simulado cerrado")
        }
        return respondToCommand(command)
    }

    override suspend fun close() {
        opened = false
    }

    fun resetState() {
        dtcsCleared = false
        selectedProtocol = "0"
        openAttempts.set(0)
        mode0100Calls.set(0)
        purgeCount.set(0)
        commandLog.clear()
    }

    fun respondToCommand(rawCommand: String): String {
        val cmd = rawCommand.trim().replace(" ", "").uppercase(Locale.ROOT)
        commandLog.add(cmd)
        val noisy = profileMode == ChaosProfile.GARBAGE_NULL_BYTES_AND_ECHO

        val body: String = when {
            cmd == "ATZ" || cmd == "ATWS" -> {
                if (profileMode == ChaosProfile.CLONE_V21_REJECTS_ATAT1) {
                    "\u0000ELM327 v2.1"
                } else {
                    "ELM327 v1.5"
                }
            }
            cmd in setOf("ATE0", "ATL0", "ATH0") -> "OK"
            cmd == "ATS0" || cmd == "ATAT1" -> {
                if (profileMode == ChaosProfile.CLONE_V21_REJECTS_ATAT1) "?" else "OK"
            }
            cmd.startsWith("ATSP") && cmd.length == 5 -> {
                selectedProtocol = cmd.removePrefix("ATSP")
                "OK"
            }
            cmd == "ATDPN" -> when {
                profileMode == ChaosProfile.LEGACY_ISO9141_NO_0A -> "A3"
                selectedProtocol == "0" -> "A6"
                else -> selectedProtocol
            }
            cmd == "ATDP" -> when {
                profileMode == ChaosProfile.LEGACY_ISO9141_NO_0A -> "AUTO, ISO 9141-2"
                selectedProtocol == "6" -> "ISO 15765-4 (CAN 11/500)"
                selectedProtocol == "7" -> "ISO 15765-4 (CAN 29/500)"
                selectedProtocol == "3" -> "ISO 9141-2"
                selectedProtocol == "4" -> "ISO 14230-4 (KWP 5-baud)"
                selectedProtocol == "5" -> "ISO 14230-4 (KWP Fast)"
                else -> "AUTO, ISO 15765-4 (CAN 11/500)"
            }
            cmd == "ATRV" -> "13.9V"
            cmd == "0100" -> handleMode0100()
            cmd == "010C" -> "41 0C 0E 10" // 900 RPM
            cmd == "0105" -> "41 05 82"    // 90 °C
            cmd == "010D" -> "41 0D 3C"    // 60 km/h
            cmd == "0142" -> "41 42 36 4C" // 13.900 V
            cmd == "0101" -> if (dtcsCleared) "41 01 00 07 E5 00" else "41 01 83 07 E5 00"
            cmd == "03" -> handleMode03()
            cmd == "07" -> handleMode07()
            cmd == "0A" -> handleMode0A()
            cmd == "04" -> handleMode04()
            else -> "NO DATA"
        }

        return if (noisy) {
            "\u0000$cmd\rSEARCHING...\r$body\u0000"
        } else {
            body
        }
    }

    private fun handleMode0100(): String {
        val count = mode0100Calls.incrementAndGet()
        return when (profileMode) {
            ChaosProfile.IGNITION_OFF_ECU_NO_RESPONSE -> "SEARCHING...\rUNABLE TO CONNECT"
            ChaosProfile.KINGBOLEN_ATSP0_FAILS_CAN6_SUCCEEDS -> {
                if (selectedProtocol == "6") "41 00 BE 3E B8 11" else "SEARCHING...\rUNABLE TO CONNECT"
            }
            ChaosProfile.SEARCHING_TRANSIENT_THEN_VALID -> {
                if (count == 1) "SEARCHING..." else "41 00 BE 3E B8 11"
            }
            else -> "SEARCHING...\r41 00 BE 3E B8 11"
        }
    }

    private fun handleMode03(): String {
        if (dtcsCleared) return "43 00"
        return when (profileMode) {
            ChaosProfile.CAN_ZERO_FAULTS_NO_DATA -> "NO DATA"
            ChaosProfile.LEGACY_ISO9141_NO_0A -> {
                // Legacy sin byte de conteo: P0420 (04 20) y P0171 (01 71) + padding 00 00
                "43 04 20 01 71 00 00"
            }
            else -> {
                // ISO-TP Multiframe CAN con 3 códigos activos: P0420, P0171, P0300
                "008\r0: 43 03 04 20 01 71\r1: 03 00 00 00 00 00"
            }
        }
    }

    private fun handleMode07(): String {
        if (dtcsCleared) return "NO DATA"
        return when (profileMode) {
            ChaosProfile.CAN_ZERO_FAULTS_NO_DATA -> "NO DATA"
            ChaosProfile.LEGACY_ISO9141_NO_0A -> "NO DATA" // Legacy NO DATA -> NOT_SUPPORTED (QA-05)
            else -> "47 01 04 55 00 00 00" // P0455 pendiente
        }
    }

    private fun handleMode0A(): String {
        return when (profileMode) {
            ChaosProfile.CAN_ZERO_FAULTS_NO_DATA -> "NO DATA"
            ChaosProfile.LEGACY_ISO9141_NO_0A -> "7F 0A 11" // Service Not Supported
            ChaosProfile.DROP_MID_PERMANENT_VERIFY -> {
                if (dtcsCleared) {
                    opened = false
                    throw IOException("Corte abrupto simulado en verificación Modo 0A (QA-09)")
                }
                "4A 01 04 20"
            }
            else -> "4A 01 04 20" // P0420 permanente (permanece tras Modo 04 hasta completar drive cycles)
        }
    }

    private fun handleMode04(): String {
        if (profileMode == ChaosProfile.ECU_REJECTS_CLEAR_ENGINE_RUNNING) {
            return "7F 04 22" // Conditions Not Correct (motor en marcha)
        }
        dtcsCleared = true
        return "44"
    }
}
