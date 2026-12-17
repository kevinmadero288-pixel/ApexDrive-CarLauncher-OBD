package com.carlauncher.obd.simulator

import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.obd.transport.ObdTransportException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simulador de caos ELM327 con 9 perfiles hostiles para pruebas unitarias, integración TCP
 * y validación de clones piratas v2.1, vehículos Legacy y fallos a mitad de operación.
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
        FLAKY_RECONNECT_SUCCEEDS_ON_ATTEMPT_3
    }

    @Volatile
    private var opened: Boolean = false

    @Volatile
    private var dtcsCleared: Boolean = false

    private val openAttempts = AtomicInteger(0)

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
        openAttempts.set(0)
    }

    fun respondToCommand(rawCommand: String): String {
        val cmd = rawCommand.trim().replace(" ", "").uppercase(Locale.ROOT)
        val noisy = profileMode == ChaosProfile.GARBAGE_NULL_BYTES_AND_ECHO

        val body: String = when (cmd) {
            "ATZ", "ATWS" -> {
                if (profileMode == ChaosProfile.CLONE_V21_REJECTS_ATAT1) {
                    "\u0000ELM327 v2.1"
                } else {
                    "ELM327 v1.5"
                }
            }
            "ATE0", "ATL0", "ATH0", "ATSP0" -> "OK"
            "ATS0", "ATAT1" -> {
                if (profileMode == ChaosProfile.CLONE_V21_REJECTS_ATAT1) "?" else "OK"
            }
            "ATDPN" -> {
                if (profileMode == ChaosProfile.LEGACY_ISO9141_NO_0A) "A3" else "A6"
            }
            "ATDP" -> {
                if (profileMode == ChaosProfile.LEGACY_ISO9141_NO_0A) {
                    "AUTO, ISO 9141-2"
                } else {
                    "AUTO, ISO 15765-4 (CAN 11/500)"
                }
            }
            "ATRV" -> "13.9V"
            "0100" -> {
                if (profileMode == ChaosProfile.IGNITION_OFF_ECU_NO_RESPONSE) {
                    "SEARCHING...\rUNABLE TO CONNECT"
                } else {
                    "SEARCHING...\r41 00 BE 3E B8 11"
                }
            }
            "010C" -> "41 0C 0E 10" // 900 RPM
            "0105" -> "41 05 82"    // 90 °C
            "010D" -> "41 0D 3C"    // 60 km/h
            "0142" -> "41 42 36 4C" // 13.900 V
            "0101" -> if (dtcsCleared) "41 01 00 07 E5 00" else "41 01 83 07 E5 00"
            "03" -> handleMode03()
            "07" -> handleMode07()
            "0A" -> handleMode0A()
            "04" -> handleMode04()
            else -> "NO DATA"
        }

        return if (noisy) {
            "\u0000$cmd\rSEARCHING...\r$body\u0000"
        } else {
            body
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
