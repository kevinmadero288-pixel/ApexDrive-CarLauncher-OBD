package com.carlauncher.obd.simulator

import com.carlauncher.contracts.obd.DtcClearResult
import com.carlauncher.contracts.obd.DtcStatus
import com.carlauncher.contracts.obd.ModeSupportState
import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.obd.protocol.Elm327Initializer
import com.carlauncher.obd.session.DefaultObdSessionController
import com.carlauncher.obd.simulator.HostileElm327MockTransport.ChaosProfile
import com.carlauncher.obd.transport.WifiTcpObdTransport
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdChaosIntegrationTest {

    @Test
    fun `end-to-end TCP Wi-Fi session against LocalElm327TcpSimulator across hostile profiles`() = runBlocking {
        val mock = HostileElm327MockTransport(ChaosProfile.CLEAN_CAN_STANDARD)
        LocalElm327TcpSimulator(requestedPort = 0, mockTransport = mock).use { simulator ->
            simulator.start(bindLoopbackOnly = true)

            val wifiProfile = ObdAdapterProfile(
                id = "127.0.0.1:${simulator.boundPort}",
                displayName = "Wi-Fi ELM327 Sim",
                transportType = ObdTransportType.WIFI_TCP,
                host = "127.0.0.1",
                port = simulator.boundPort
            )

            val controller = DefaultObdSessionController(
                transportFactory = { WifiTcpObdTransport() },
                accPowerEvents = emptyFlow(),
                autoConnectEnabledProvider = { false },
                pollIntervalMsProvider = { 300L },
                dataStore = null,
                initTiming = Elm327Initializer.InitTiming.FAST_TEST
            )

            // 1. Perfil CAN estándar con multiframe ISO-TP
            controller.connect(wifiProfile)
            assertTrue(controller.connectionState.value is ObdConnectionState.Connected)

            val scan1 = controller.scanDtcCodes().getOrThrow()
            assertFalse(scan1.isPartialResult)
            assertEquals(
                listOf("P0420", "P0171", "P0300"),
                scan1.codes.filter { it.status == DtcStatus.ACTIVE }.map { it.code }
            )
            assertEquals(
                listOf("P0455"),
                scan1.codes.filter { it.status == DtcStatus.PENDING }.map { it.code }
            )
            assertEquals(
                listOf("P0420"),
                scan1.codes.filter { it.status == DtcStatus.PERMANENT }.map { it.code }
            )

            // Borrar Modo 04: los activos desaparecen, pero el permanente P0420 persiste honestamente
            val clear1 = controller.clearDtcCodesAndVerify()
            assertTrue(clear1 is DtcClearResult.Success)
            val successClear = clear1 as DtcClearResult.Success
            assertTrue(successClear.remainingActiveCodes.isEmpty())
            assertEquals(listOf("P0420"), successClear.remainingPermanentCodes.map { it.code })
            controller.disconnect()

            // 2. Perfil Ignición apagada -> EcuNoResponse
            mock.resetState()
            mock.profileMode = ChaosProfile.IGNITION_OFF_ECU_NO_RESPONSE
            controller.connect(wifiProfile)
            val errState = controller.connectionState.value
            assertTrue(errState is ObdConnectionState.Error)
            assertEquals(ObdError.EcuNoResponse, (errState as ObdConnectionState.Error).error)

            // 3. Perfil Legacy ISO 9141-2 -> 07 y 0A NOT_SUPPORTED (QA-05)
            mock.resetState()
            mock.profileMode = ChaosProfile.LEGACY_ISO9141_NO_0A
            controller.connect(wifiProfile)
            assertTrue(controller.connectionState.value is ObdConnectionState.Connected)
            val legacyScan = controller.scanDtcCodes().getOrThrow()
            assertEquals(ModeSupportState.SUPPORTED, legacyScan.activeModeState)
            assertEquals(ModeSupportState.NOT_SUPPORTED, legacyScan.pendingModeState)
            assertEquals(ModeSupportState.NOT_SUPPORTED, legacyScan.permanentModeState)
            assertEquals(listOf("P0420", "P0171"), legacyScan.codes.map { it.code })
            controller.disconnect()

            // 4. Perfil ECU rechaza borrado con motor encendido (7F 04 22)
            mock.resetState()
            mock.profileMode = ChaosProfile.ECU_REJECTS_CLEAR_ENGINE_RUNNING
            controller.connect(wifiProfile)
            val rejected = controller.clearDtcCodesAndVerify()
            assertEquals(DtcClearResult.Failed(ObdError.ClearRejectedByEcu), rejected)
            controller.disconnect()

            // 5. Perfil con bytes nulos y eco sucio
            mock.resetState()
            mock.profileMode = ChaosProfile.GARBAGE_NULL_BYTES_AND_ECHO
            controller.connect(wifiProfile)
            assertTrue(controller.connectionState.value is ObdConnectionState.Connected)
            val noisyScan = controller.scanDtcCodes().getOrThrow()
            assertTrue(noisyScan.codes.any { it.code == "P0420" })
            controller.disconnect()

            // 6. Perfil Kingbolen v1.5: ATSP0 falla pero fallback ATSP6 conecta
            mock.resetState()
            mock.profileMode = ChaosProfile.KINGBOLEN_ATSP0_FAILS_CAN6_SUCCEEDS
            controller.connect(wifiProfile)
            assertTrue(controller.connectionState.value is ObdConnectionState.Connected)
            assertTrue(controller.diagnosticSnapshot.value.logLines.isNotEmpty())
            controller.disconnect()
        }
    }
}
