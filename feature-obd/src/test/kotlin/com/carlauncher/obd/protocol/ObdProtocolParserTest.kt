package com.carlauncher.obd.protocol

import com.carlauncher.contracts.obd.DtcStatus
import com.carlauncher.contracts.obd.ModeSupportState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdProtocolParserTest {

    @Test
    fun `parses Mode 01 live telemetry PIDs with noise and echo`() {
        assertEquals(900, ObdProtocolParser.parseRpm("010C\rSEARCHING...\r41 0C 0E 10\r>"))
        assertEquals(90, ObdProtocolParser.parseCoolantTempCelsius("410582"))
        assertEquals(112, ObdProtocolParser.parseVehicleSpeedKmh("41 0D 70"))
        assertEquals(13.9f, ObdProtocolParser.parseAtRvVoltage("ATRV\r13.9V\r>") ?: 0f, 0.01f)
        assertEquals(13.9f, ObdProtocolParser.parseControlModuleVoltage("41 42 36 4C") ?: 0f, 0.01f)

        val mil = ObdProtocolParser.parseMilStatus("41 01 83 07 E5 00")
        assertNotNull(mil)
        assertTrue(mil!!.milOn)
        assertEquals(3, mil.storedDtcCount)
    }

    @Test
    fun `parses CAN single frame, ISO-TP multiframe and Legacy DTC frames`() {
        // CAN single-frame con byte de conteo: 2 DTCs (P0420, C0035 -> 40 35)
        val canSingle = ObdProtocolParser.parseDtcModeResponse(
            raw = "43 02 04 20 40 35 00 00",
            status = DtcStatus.ACTIVE,
            isCanProtocol = true
        )
        assertEquals(ModeSupportState.SUPPORTED, canSingle.supportState)
        assertEquals(listOf("P0420", "C0035"), canSingle.codes.map { it.code })

        // CAN ISO-TP multiframe: 4 DTCs (P0420, P0171, P0300, U0100 -> C1 00)
        val isoTp = ObdProtocolParser.parseDtcModeResponse(
            raw = "00A\r0: 43 04 04 20 01 71\r1: 03 00 C1 00 00 00",
            status = DtcStatus.ACTIVE,
            isCanProtocol = true
        )
        assertEquals(ModeSupportState.SUPPORTED, isoTp.supportState)
        assertEquals(listOf("P0420", "P0171", "P0300", "U0100"), isoTp.codes.map { it.code })

        // Legacy ISO 9141-2 sin byte de conteo: 2 DTCs (P0420, P0171 + padding 00 00)
        val legacy = ObdProtocolParser.parseDtcModeResponse(
            raw = "43 04 20 01 71 00 00",
            status = DtcStatus.ACTIVE,
            isCanProtocol = false
        )
        assertEquals(ModeSupportState.SUPPORTED, legacy.supportState)
        assertEquals(listOf("P0420", "P0171"), legacy.codes.map { it.code })
    }

    @Test
    fun `QA-05 distinguishes NO DATA in CAN vs Legacy and UDS 7F negative responses`() {
        // CAN NO DATA en 07 y 0A -> SUPPORTED (0 fallas)
        val canPending = ObdProtocolParser.parseDtcModeResponse("NO DATA", DtcStatus.PENDING, isCanProtocol = true)
        val canPerm = ObdProtocolParser.parseDtcModeResponse("NO DATA", DtcStatus.PERMANENT, isCanProtocol = true)
        assertEquals(ModeSupportState.SUPPORTED, canPending.supportState)
        assertTrue(canPending.codes.isEmpty())
        assertEquals(ModeSupportState.SUPPORTED, canPerm.supportState)
        assertTrue(canPerm.codes.isEmpty())

        // Legacy NO DATA en 07 y 7F 0A 11 en 0A -> NOT_SUPPORTED
        val legacyPending = ObdProtocolParser.parseDtcModeResponse("NO DATA", DtcStatus.PENDING, isCanProtocol = false)
        val legacyPerm = ObdProtocolParser.parseDtcModeResponse("7F 0A 11", DtcStatus.PERMANENT, isCanProtocol = false)
        assertEquals(ModeSupportState.NOT_SUPPORTED, legacyPending.supportState)
        assertEquals(ModeSupportState.NOT_SUPPORTED, legacyPerm.supportState)
    }

    @Test
    fun `parses Mode 04 clear success and 7F 04 22 rejection`() {
        assertTrue(ObdProtocolParser.parseClearDtcResponse("04\r44\r>").isSuccess)
        assertTrue(ObdProtocolParser.parseClearDtcResponse("7F 04 22").isFailure)
    }
}
