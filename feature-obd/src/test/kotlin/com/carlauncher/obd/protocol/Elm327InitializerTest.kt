package com.carlauncher.obd.protocol

import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.obd.simulator.HostileElm327MockTransport
import com.carlauncher.obd.simulator.HostileElm327MockTransport.ChaosProfile
import com.carlauncher.obd.transport.ObdTransportException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Elm327InitializerTest {

    private val profile = ObdAdapterProfile(
        id = "AA:BB:CC:11:22:33",
        displayName = "Kingbolen ELM327 v1.5",
        transportType = ObdTransportType.BLUETOOTH_CLASSIC
    )

    @Test
    fun `production InitTiming defaults match Kingbolen 1200ms ATZ settle, 180ms pacing and 10s 0100 timeout`() {
        val timing = Elm327Initializer.InitTiming.DEFAULT
        assertEquals(1_200L, timing.postResetDelayMs)
        assertTrue(timing.commandPaceDelayMs in 150L..200L)
        assertTrue(timing.firstEcuHandshakeTimeoutMs >= 8_000L)
    }

    @Test
    fun `purges buffer, waits 1200ms post-ATZ and sends ATE0 ATL0 ATS0 ATH0 ATSP0 in exact order`() = runTest {
        val transport = HostileElm327MockTransport(
            profileMode = ChaosProfile.CLEAN_CAN_STANDARD,
            type = ObdTransportType.BLUETOOTH_CLASSIC
        )
        transport.open(profile, 2_000L)

        val startTime = currentTime
        val outcome = Elm327Initializer.initialize(transport)
        val elapsed = currentTime - startTime

        assertTrue(transport.purgeCount.get() >= 2)
        // 1200 ms post-ATZ + 6 * 180 ms pausas entre comandos = 2280 ms virtuales mínimo
        assertTrue("Se esperaba espera >= 2100 ms, fue $elapsed ms", elapsed >= 2_100L)
        assertEquals(
            listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0", "0100", "ATDPN", "ATDP"),
            transport.commandLog
        )
        assertTrue(outcome.isCanProtocol)
    }

    @Test
    fun `Kingbolen ATSP0 failure falls back sequentially and connects on ATSP6 CAN 11-500`() = runTest {
        val transport = HostileElm327MockTransport(
            profileMode = ChaosProfile.KINGBOLEN_ATSP0_FAILS_CAN6_SUCCEEDS,
            type = ObdTransportType.BLUETOOTH_CLASSIC
        )
        transport.open(profile, 2_000L)

        val outcome = Elm327Initializer.initialize(transport, Elm327Initializer.InitTiming.FAST_TEST)

        assertTrue(outcome.isCanProtocol)
        assertTrue(outcome.protocolName.contains("15765-4") || outcome.protocolName.contains("CAN"))
        assertEquals(
            listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0", "0100", "ATSP6", "0100", "ATDPN", "ATDP"),
            transport.commandLog
        )
    }

    @Test
    fun `ignores partial SEARCHING prompt and succeeds when ECU responds 41 00 on retry`() = runTest {
        val transport = HostileElm327MockTransport(
            profileMode = ChaosProfile.SEARCHING_TRANSIENT_THEN_VALID,
            type = ObdTransportType.BLUETOOTH_CLASSIC
        )
        transport.open(profile, 2_000L)

        val outcome = Elm327Initializer.initialize(transport, Elm327Initializer.InitTiming.FAST_TEST)

        assertTrue(outcome.isCanProtocol)
        assertEquals(2, transport.commandLog.count { it == "0100" })
    }

    @Test
    fun `tries all fallback protocols ATSP6 ATSP7 ATSP3 ATSP4 ATSP5 before throwing EcuNoResponse`() = runTest {
        val transport = HostileElm327MockTransport(
            profileMode = ChaosProfile.IGNITION_OFF_ECU_NO_RESPONSE,
            type = ObdTransportType.BLUETOOTH_CLASSIC
        )
        transport.open(profile, 2_000L)

        val err = try {
            Elm327Initializer.initialize(transport, Elm327Initializer.InitTiming.FAST_TEST)
            null
        } catch (ex: ObdTransportException) {
            ex
        }

        assertEquals(ObdError.EcuNoResponse, err?.obdError)
        assertTrue(err?.message?.contains("UNABLE TO CONNECT") == true)
        assertEquals(
            listOf("ATSP0", "ATSP6", "ATSP7", "ATSP3", "ATSP4", "ATSP5"),
            transport.commandLog.filter { it.startsWith("ATSP") }
        )
    }
}
