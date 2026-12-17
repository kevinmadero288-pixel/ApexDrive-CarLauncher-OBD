package com.carlauncher.dtc.decoder

import com.carlauncher.contracts.dtc.DtcCodeOrigin
import com.carlauncher.contracts.dtc.DtcEntry
import com.carlauncher.contracts.dtc.DtcSeverity
import java.util.Locale

/**
 * Decodificador offline SAE J2012 / ISO 15031-6 100% Kotlin puro por prefijo (P/C/B/U),
 * alcance (estándar SAE/ISO vs específico del fabricante) y subsistema (0..C).
 */
object SaeJ2012FallbackDecoder {

    private val DTC_REGEX = Regex("""^([PCBU])([0-3])([0-9A-F])([0-9A-F]{2})$""")

    fun decode(rawCode: String): DtcEntry {
        val normalized = rawCode.trim().uppercase(Locale.ROOT)
        val match = DTC_REGEX.matchEntire(normalized)
            ?: return buildUnrecognizedCodeFallback(normalized.ifBlank { "UNKNOWN" })

        val prefix = match.groupValues[1].first()
        val scopeDigit = match.groupValues[2].first()
        val subsystemChar = match.groupValues[3].first()
        val detailHex = match.groupValues[4]

        val isManufacturerSpecific = when (prefix) {
            'P' -> scopeDigit == '1' || (scopeDigit == '3' && subsystemChar in '0'..'3')
            'C', 'B', 'U' -> scopeDigit == '1' || scopeDigit == '2'
            else -> scopeDigit == '1'
        }

        val scopeLabel = if (isManufacturerSpecific) {
            "específico del fabricante"
        } else {
            "estándar SAE/ISO"
        }
        val compactScopeTag = if (isManufacturerSpecific) "fabricante" else "SAE/ISO"

        val (domainName, subsystemLabel, severity) = resolveHierarchy(prefix, subsystemChar)

        val maxSubLen = 60 - compactScopeTag.length - 3
        val trimmedSub = if (subsystemLabel.length <= maxSubLen) {
            subsystemLabel
        } else {
            subsystemLabel.take(maxSubLen).trimEnd()
        }
        val shortTitle = "$trimmedSub ($compactScopeTag)"

        val explanation = "El código $normalized pertenece a $domainName ($subsystemLabel) y es de alcance " +
            "$scopeLabel (índice interno $detailHex). No figura en el catálogo resumido local, pero su " +
            "estructura SAE J2012 indica revisar sensores, conectores y cableado de dicho subsistema."

        val symptoms = when (prefix) {
            'P' -> listOf(
                "Luz Check Engine encendida en el tablero",
                "Posible variación en consumo, potencia o suavidad de marcha",
                "Modo de protección electrónico si la falla afecta tracción o caja"
            )
            'C' -> listOf(
                "Testigo ABS, control de tracción o estabilidad activo",
                "Asistencias electrónicas de frenado temporalmente deshabilitadas"
            )
            'B' -> listOf(
                "Aviso en tablero de carrocería, confort o seguridad pasiva",
                "Función eléctrica accesoria o módulo interior inoperante"
            )
            else -> listOf(
                "Aviso electrónico intermitente en uno o varios módulos",
                "Falta de datos compartidos por la red CAN/LIN del vehículo"
            )
        }

        val causes = listOf(
            "Conector flojo, sulfatado o con humedad en el subsistema involucrado",
            "Fusible auxiliar o alimentación de 12V/5V inestable (verificar voltaje de batería)",
            "Cableado rozado o con falso contacto en el arnés",
            "Sensor o actuador de $subsystemLabel fuera de rango",
            "Módulo electrónico que requiere diagnóstico con escáner OEM de la marca"
        )

        val drivingAdvice = when (severity) {
            DtcSeverity.CRITICAL, DtcSeverity.HIGH ->
                "Conduce con precaución evitando exigir el vehículo. Si notas tironeos fuertes, alerta roja de temperatura/frenos o pérdida de potencia, detente en un lugar seguro."
            DtcSeverity.MEDIUM ->
                "Puedes trasladarte con manejo moderado hacia revisión mecánica si el vehículo responde y frena con normalidad."
            DtcSeverity.LOW ->
                "No suele impedir el traslado normal, pero conviene agendar revisión preventiva."
        }

        val firstChecks = listOf(
            "Inspeccionar visualmente conectores, mangueras y fusibles relacionados con $domainName",
            "Verificar que el voltaje de batería en reposo y carga sea estable (13.5V - 14.5V en marcha)",
            "Consultar el manual de servicio específico de la marca para el código $normalized"
        )

        val preClearNote =
            "Anota el código $normalized antes de borrarlo. Si la causa física persiste, volverá a registrarse en los próximos ciclos de manejo."

        return DtcEntry(
            code = normalized,
            origin = DtcCodeOrigin.FALLBACK_DECODED,
            system = "$domainName • $subsystemLabel",
            titleEs = shortTitle,
            plainExplanation = explanation,
            symptoms = symptoms,
            probableCauses = causes,
            severity = severity,
            drivingAdvice = drivingAdvice,
            firstChecks = firstChecks,
            preClearNote = preClearNote
        )
    }

    private fun resolveHierarchy(prefix: Char, subsystem: Char): Triple<String, String, DtcSeverity> {
        return when (prefix) {
            'P' -> {
                val (sub, sev) = when (subsystem) {
                    '0', '1' -> "Medición de aire y combustible" to DtcSeverity.MEDIUM
                    '2' -> "Circuito de inyección de combustible/aire" to DtcSeverity.HIGH
                    '3' -> "Sistema de encendido o falla de cilindro" to DtcSeverity.HIGH
                    '4' -> "Control de emisiones auxiliares" to DtcSeverity.LOW
                    '5' -> "Control de ralentí y velocidad del vehículo" to DtcSeverity.MEDIUM
                    '6' -> "Circuitos internos de computadora ECU" to DtcSeverity.HIGH
                    '7', '8', '9' -> "Control de transmisión y caja" to DtcSeverity.HIGH
                    'A', 'B', 'C' -> "Propulsión híbrida o eléctrica" to DtcSeverity.HIGH
                    else -> "Subsistema general del tren motriz" to DtcSeverity.MEDIUM
                }
                Triple("Tren Motriz", sub, sev)
            }
            'C' -> {
                val (sub, sev) = when (subsystem) {
                    '0' -> "Sensores ABS y control de frenado/tracción" to DtcSeverity.HIGH
                    '1', '2' -> "Dirección, suspensión o estabilidad" to DtcSeverity.HIGH
                    else -> "Subsistema electrónico de chasis" to DtcSeverity.MEDIUM
                }
                Triple("Chasis", sub, sev)
            }
            'B' -> {
                val (sub, sev) = when (subsystem) {
                    '0' -> " Retención suplementaria / Airbags (SRS)" to DtcSeverity.HIGH
                    '1', '2' -> "Climatización, iluminación o confort interior" to DtcSeverity.LOW
                    else -> "Módulo eléctrico de carrocería (BCM)" to DtcSeverity.LOW
                }
                Triple("Carrocería", sub.trim(), sev)
            }
            else -> {
                val (sub, sev) = when (subsystem) {
                    '0', '1' -> "Comunicación en bus de red CAN/LIN" to DtcSeverity.HIGH
                    '2', '3' -> "Datos inválidos o software entre módulos" to DtcSeverity.MEDIUM
                    else -> "Red multiplexada del vehículo" to DtcSeverity.MEDIUM
                }
                Triple("Red de Comunicación", sub, sev)
            }
        }
    }

    private fun buildUnrecognizedCodeFallback(code: String): DtcEntry = DtcEntry(
        code = code,
        origin = DtcCodeOrigin.FALLBACK_DECODED,
        system = "Diagnóstico General OBD-II",
        titleEs = "Código OBD-II no estándar ($code)".take(60),
        plainExplanation = "El adaptador reportó el identificador '$code' fuera del formato SAE J2012 habitual.",
        symptoms = listOf("Luz de advertencia activa en el tablero"),
        probableCauses = listOf(
            "Lectura parcial o interferencia en el adaptador OBD-II",
            "Código propietario del módulo electrónico del fabricante"
        ),
        severity = DtcSeverity.MEDIUM,
        drivingAdvice = "Repite el escaneo con el motor apagado e ignición en ON para confirmar la lectura.",
        firstChecks = listOf("Verificar firmeza del conector OBD-II de 16 pines y repetir escaneo"),
        preClearNote = "Confirma el código con un segundo escaneo antes de ejecutar Modo 04."
    )
}
