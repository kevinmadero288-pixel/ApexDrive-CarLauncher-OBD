package com.carlauncher.obd.protocol

import com.carlauncher.contracts.obd.DtcStatus
import com.carlauncher.contracts.obd.ModeSupportState
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.RawDtcItem
import com.carlauncher.obd.transport.ObdTransportException
import java.util.Locale

/**
 * Parser OBD-II / ELM327 100% Kotlin puro.
 * - Limpia eco, SEARCHING..., prompts y bytes nulos.
 * - Parsea Modo 01 (0C RPM, 05 Coolant, 0D Speed, 42/ATRV Voltage, 01 MIL+DTC Count).
 * - Parsea Modo 04 (44 vs rechazo 7F 04 22).
 * - Parsea Modos 03/07/0A (CAN simple, ISO-TP multiframe 0:/1:/2: y Legacy sin byte de conteo).
 * - QA-05: NO DATA en CAN para 07/0A devuelve SUPPORTED (0 fallas);
 *          7F <srv> 11/12/31 o NO DATA en Legacy para 07/0A devuelve NOT_SUPPORTED.
 */
object ObdProtocolParser {

    data class MilStatus(
        val milOn: Boolean,
        val storedDtcCount: Int
    )

    data class ParsedDtcMode(
        val codes: List<RawDtcItem>,
        val supportState: ModeSupportState
    )

    private val BUS_ABORT_TOKENS = listOf(
        "UNABLE TO CONNECT",
        "CAN ERROR",
        "BUS ERROR",
        "FB ERROR",
        "DATA ERROR",
        "BUFFER FULL",
        "STOPPED",
        "ACT ALERT",
        "LV RESET"
    )

    private val UNSUPPORTED_NRC_CODES = setOf("11", "12", "31", "7E", "7F")

    fun cleanLines(raw: String, echoedCommand: String? = null): List<String> {
        val echoUpper = echoedCommand?.replace(" ", "")?.uppercase(Locale.ROOT)
        return raw
            .replace("\u0000", "")
            .replace(">", "\n")
            .replace("\r", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { line ->
                val upper = line.uppercase(Locale.ROOT)
                upper.startsWith("SEARCHING") ||
                    upper.startsWith("BUS INIT") ||
                    (echoUpper != null && upper.replace(" ", "") == echoUpper)
            }
            .toList()
    }

    fun hasBusAbortError(raw: String): Boolean {
        val upper = raw.uppercase(Locale.ROOT)
        if (upper.contains("BUS INIT") && upper.contains("ERROR")) return true
        return BUS_ABORT_TOKENS.any { upper.contains(it) }
    }

    fun isValidMode01Pid00Response(raw: String): Boolean {
        if (raw.isBlank() || hasBusAbortError(raw)) return false
        val lines = cleanLines(raw, echoedCommand = "0100")
        for (line in lines) {
            val upper = line.uppercase(Locale.ROOT)
            if (upper.contains("NO DATA") || upper.contains("7F01") || upper.contains("7F 01")) continue
            val tokens = upper.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val normalizedCompact = if (tokens.size >= 2 && tokens.first().length == 3 && isPureHex(tokens.first())) {
                // Encabezado CAN 11-bit (ej. 7E8 06 41 00 ...)
                tokens.drop(1).joinToString("")
            } else {
                line.replace(" ", "").uppercase(Locale.ROOT)
            }
            if (!isPureHex(normalizedCompact)) continue
            if (findByteAlignedMarker(normalizedCompact, "4100") >= 0) {
                return true
            }
        }
        return false
    }

    fun isOnlySearchingOrTransient(raw: String): Boolean {
        if (raw.isBlank() || hasBusAbortError(raw)) return false
        val upper = raw.uppercase(Locale.ROOT)
        val hasTransient = upper.contains("SEARCHING") ||
            (upper.contains("BUS INIT") && !upper.contains("ERROR"))
        return hasTransient && cleanLines(raw, echoedCommand = "0100").isEmpty()
    }

    fun sanitizeRawForLog(raw: String, maxChars: Int = 180): String {
        val cleaned = raw
            .replace("\u0000", "")
            .replace(">", " ")
            .replace("\r\n", " | ")
            .replace("\r", " | ")
            .replace("\n", " | ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return "(vacío)"
        return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars - 1) + "…"
    }

    fun parseRpm(raw: String): Int? {
        val bytes = extractMode01PayloadBytes(raw, expectedPidHex = "0C", neededBytes = 2) ?: return null
        return ((bytes[0] * 256) + bytes[1]) / 4
    }

    fun parseCoolantTempCelsius(raw: String): Int? {
        val bytes = extractMode01PayloadBytes(raw, expectedPidHex = "05", neededBytes = 1) ?: return null
        return bytes[0] - 40
    }

    fun parseVehicleSpeedKmh(raw: String): Int? {
        val bytes = extractMode01PayloadBytes(raw, expectedPidHex = "0D", neededBytes = 1) ?: return null
        return bytes[0]
    }

    fun parseControlModuleVoltage(raw: String): Float? {
        val bytes = extractMode01PayloadBytes(raw, expectedPidHex = "42", neededBytes = 2) ?: return null
        val mv = (bytes[0] * 256) + bytes[1]
        if (mv <= 0) return null
        return mv / 1000.0f
    }

    fun parseAtRvVoltage(raw: String): Float? {
        val lines = cleanLines(raw, echoedCommand = "ATRV")
        val regex = Regex("""(\d{1,2}[.,]\d{1,2})\s*V?""", RegexOption.IGNORE_CASE)
        for (line in lines) {
            val match = regex.find(line) ?: continue
            val numeric = match.groupValues[1].replace(',', '.').toFloatOrNull()
            if (numeric != null && numeric in 5.0f..32.0f) {
                return numeric
            }
        }
        return null
    }

    fun parseMilStatus(raw: String): MilStatus? {
        val bytes = extractMode01PayloadBytes(raw, expectedPidHex = "01", neededBytes = 1) ?: return null
        val a = bytes[0]
        val milOn = (a and 0x80) != 0
        val count = a and 0x7F
        return MilStatus(milOn = milOn, storedDtcCount = count)
    }

    fun parseClearDtcResponse(raw: String): Result<Unit> {
        if (raw.isBlank() || hasBusAbortError(raw)) {
            return Result.failure(ObdTransportException(ObdError.ConnectionDropped, "Fallo de bus durante Modo 04"))
        }
        val lines = cleanLines(raw, echoedCommand = "04")
        for (line in lines) {
            val compact = line.replace(" ", "").uppercase(Locale.ROOT)
            if (compact.contains("7F04")) {
                return Result.failure(
                    ObdTransportException(
                        ObdError.ClearRejectedByEcu,
                        "La ECU rechazó el borrado Modo 04 ($line)"
                    )
                )
            }
        }
        for (line in lines) {
            val compact = line.replace(" ", "").uppercase(Locale.ROOT)
            if (compact == "44" || compact.startsWith("44") || compact == "OK") {
                return Result.success(Unit)
            }
        }
        return Result.failure(
            ObdTransportException(ObdError.ClearRejectedByEcu, "Respuesta inesperada a Modo 04: $raw")
        )
    }

    /**
     * Parsea respuestas de Modo 03 (ACTIVE), Modo 07 (PENDING) y Modo 0A (PERMANENT).
     * Integra QA-05 para diferenciar NO DATA en CAN vs Legacy y respuestas negativas 7F.
     */
    fun parseDtcModeResponse(
        raw: String,
        status: DtcStatus,
        isCanProtocol: Boolean
    ): ParsedDtcMode {
        val (requestHex, responseHex) = when (status) {
            DtcStatus.ACTIVE -> "03" to "43"
            DtcStatus.PENDING -> "07" to "47"
            DtcStatus.PERMANENT -> "0A" to "4A"
        }

        if (raw.isBlank() || hasBusAbortError(raw)) {
            return ParsedDtcMode(emptyList(), ModeSupportState.FAILED_MID_SCAN)
        }

        val lines = cleanLines(raw, echoedCommand = requestHex)
        if (lines.isEmpty()) {
            return ParsedDtcMode(emptyList(), ModeSupportState.FAILED_MID_SCAN)
        }

        // Verificar respuestas negativas UDS/OBD: 7F <requestHex> <NRC>
        for (line in lines) {
            val compact = line.replace(" ", "").uppercase(Locale.ROOT)
            val negPrefix = "7F$requestHex"
            val negIdx = compact.indexOf(negPrefix)
            if (negIdx >= 0 && compact.length >= negIdx + 6) {
                val nrc = compact.substring(negIdx + 4, negIdx + 6)
                if (nrc in UNSUPPORTED_NRC_CODES) {
                    return ParsedDtcMode(emptyList(), ModeSupportState.NOT_SUPPORTED)
                }
                if (nrc != "78") { // 78 = responsePending
                    return ParsedDtcMode(emptyList(), ModeSupportState.FAILED_MID_SCAN)
                }
            }
        }

        // QA-05: Manejo exacto de NO DATA según protocolo CAN vs Legacy
        if (lines.any { it.uppercase(Locale.ROOT).contains("NO DATA") }) {
            return when (status) {
                DtcStatus.ACTIVE -> ParsedDtcMode(emptyList(), ModeSupportState.SUPPORTED)
                DtcStatus.PENDING, DtcStatus.PERMANENT -> {
                    if (isCanProtocol) {
                        ParsedDtcMode(emptyList(), ModeSupportState.SUPPORTED)
                    } else {
                        ParsedDtcMode(emptyList(), ModeSupportState.NOT_SUPPORTED)
                    }
                }
            }
        }

        // Detectar ISO-TP Multiframe (ej. "0: 43 04 04 20 01 71", "1: 03 00 04 55 00 00")
        val isoTpRegex = Regex("""^([0-9A-Fa-f])\s*:\s*([0-9A-Fa-f\s]+)$""")
        val isoTpFrames = lines.mapNotNull { line ->
            val m = isoTpRegex.matchEntire(line) ?: return@mapNotNull null
            val seq = m.groupValues[1].toInt(16)
            val frameBytes = hexToBytes(m.groupValues[2])
            seq to frameBytes
        }

        val decodedCodes = linkedSetOf<String>()

        if (isoTpFrames.isNotEmpty()) {
            val combined = isoTpFrames
                .sortedBy { it.first }
                .flatMap { it.second }
            val srvByte = responseHex.toInt(16)
            val srvIdx = combined.indexOf(srvByte)
            if (srvIdx < 0) {
                return ParsedDtcMode(emptyList(), ModeSupportState.FAILED_MID_SCAN)
            }
            val afterSrv = combined.subList(srvIdx + 1, combined.size)
            // En ISO-TP multiframe CAN el primer byte tras 43/47/4A es el conteo de DTCs
            val dtcBytes = if (afterSrv.isNotEmpty()) afterSrv.subList(1, afterSrv.size) else emptyList()
            extractDtcPairs(dtcBytes, decodedCodes)
            return ParsedDtcMode(
                codes = decodedCodes.map { RawDtcItem(it, status) },
                supportState = ModeSupportState.SUPPORTED
            )
        }

        // Trama simple CAN o múltiples líneas Legacy (KWP2000 / ISO 9141-2 / J1850)
        var recognizedAnyFrame = false
        for (line in lines) {
            val compact = line.replace(" ", "").uppercase(Locale.ROOT)
            if (!isPureHex(compact)) continue

            // Si es encabezado de longitud ISO-TP suelto (ej. "00A") lo ignoramos
            if (compact.length == 3) continue

            val srvIdx = findServiceHeaderIndex(compact, responseHex)
            if (srvIdx < 0) continue
            recognizedAnyFrame = true

            val payloadHex = compact.substring(srvIdx + 2)
            val payloadBytes = hexToBytes(payloadHex)
            if (payloadBytes.isEmpty()) continue
            if (payloadBytes.size == 1 && payloadBytes[0] == 0) {
                // "43 00" -> 0 DTCs en CAN
                continue
            }

            val hasCountByte = if (isCanProtocol) {
                payloadBytes.size % 2 == 1 ||
                    (payloadBytes[0] * 2 <= payloadBytes.size - 1 &&
                        payloadBytes.drop(1 + payloadBytes[0] * 2).all { it == 0 })
            } else {
                payloadBytes.size % 2 == 1
            }

            val pairBytes = if (hasCountByte) payloadBytes.drop(1) else payloadBytes
            extractDtcPairs(pairBytes, decodedCodes)
        }

        if (!recognizedAnyFrame) {
            return ParsedDtcMode(emptyList(), ModeSupportState.FAILED_MID_SCAN)
        }

        return ParsedDtcMode(
            codes = decodedCodes.map { RawDtcItem(it, status) },
            supportState = ModeSupportState.SUPPORTED
        )
    }

    fun decodeDtcBytes(b1: Int, b2: Int): String? {
        if (b1 == 0 && b2 == 0) return null
        val prefix = when ((b1 ushr 6) and 0x03) {
            0 -> 'P'
            1 -> 'C'
            2 -> 'B'
            else -> 'U'
        }
        val secondDigit = ((b1 ushr 4) and 0x03).toString()
        val thirdHex = (b1 and 0x0F).toString(16).uppercase(Locale.ROOT)
        val lastTwoHex = String.format(Locale.ROOT, "%02X", b2 and 0xFF)
        return "$prefix$secondDigit$thirdHex$lastTwoHex"
    }

    private fun extractDtcPairs(bytes: List<Int>, target: MutableSet<String>) {
        var i = 0
        while (i + 1 < bytes.size) {
            val code = decodeDtcBytes(bytes[i], bytes[i + 1])
            if (code != null) {
                target.add(code)
            }
            i += 2
        }
    }

    private fun extractMode01PayloadBytes(
        raw: String,
        expectedPidHex: String,
        neededBytes: Int
    ): List<Int>? {
        if (raw.isBlank() || hasBusAbortError(raw)) return null
        val pidUpper = expectedPidHex.uppercase(Locale.ROOT)
        val lines = cleanLines(raw, echoedCommand = "01$pidUpper")
        val targetMarker = "41$pidUpper"

        for (line in lines) {
            if (line.uppercase(Locale.ROOT).contains("NO DATA")) return null
            val compact = line.replace(" ", "").uppercase(Locale.ROOT)
            if (!isPureHex(compact)) continue
            val idx = findByteAlignedMarker(compact, targetMarker)
            if (idx < 0) continue
            val dataHex = compact.substring(idx + targetMarker.length)
            val bytes = hexToBytes(dataHex)
            if (bytes.size >= neededBytes) {
                return bytes.take(neededBytes)
            }
        }
        return null
    }

    private fun findServiceHeaderIndex(compactHex: String, serviceHex: String): Int {
        if (compactHex.startsWith(serviceHex)) return 0
        return findByteAlignedMarker(compactHex, serviceHex)
    }

    private fun findByteAlignedMarker(compactHex: String, marker: String): Int {
        var searchFrom = 0
        while (searchFrom <= compactHex.length - marker.length) {
            val idx = compactHex.indexOf(marker, searchFrom)
            if (idx < 0) return -1
            if (idx % 2 == 0) return idx
            searchFrom = idx + 1
        }
        return -1
    }

    private fun isPureHex(s: String): Boolean =
        s.isNotEmpty() && s.all { it in '0'..'9' || it in 'A'..'F' }

    private fun hexToBytes(rawHex: String): List<Int> {
        val clean = rawHex.replace(" ", "").trim()
        val evenLen = clean.length - (clean.length % 2)
        if (evenLen <= 0) return emptyList()
        val out = ArrayList<Int>(evenLen / 2)
        var i = 0
        while (i < evenLen) {
            val byteVal = clean.substring(i, i + 2).toIntOrNull(16) ?: return emptyList()
            out.add(byteVal)
            i += 2
        }
        return out
    }
}
