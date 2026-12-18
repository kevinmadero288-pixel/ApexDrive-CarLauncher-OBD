package com.carlauncher.obd.session

import com.carlauncher.contracts.launcher.AccPowerEvent
import com.carlauncher.contracts.obd.AdapterCompatibilityMode
import com.carlauncher.contracts.obd.DtcClearResult
import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.obd.simulator.HostileElm327MockTransport
import com.carlauncher.obd.simulator.HostileElm327MockTransport.ChaosProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultObdSessionControllerTest {

    private val sampleAdapter = ObdAdapterProfile(
        id = "AA:BB:CC:DD:EE:FF",
        displayName = "OBDII ELM327",
        transportType = ObdTransportType.BLUETOOTH_CLASSIC
    )

    @Test
    fun `QA-02 silentReconnect never flickers Error or ConnectingAdapter during ACC wakeup`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val accFlow = MutableSharedFlow<AccPowerEvent>(extraBufferCapacity = 4)
        val mockTransport = HostileElm327MockTransport(
            profileMode = ChaosProfile.CLEAN_CAN_STANDARD,
            type = ObdTransportType.BLUETOOTH_CLASSIC
        )

        val controller = DefaultObdSessionController(
            transportFactory = { mockTransport },
            accPowerEvents = accFlow,
            autoConnectEnabledProvider = { true },
            pollIntervalMsProvider = { 500L },
            dataStore = null,
            ioDispatcher = dispatcher
        )

        val observedStates = mutableListOf<ObdConnectionState>()
        val collectorJob = backgroundScope.launch(dispatcher) {
            controller.connectionState.collect { observedStates.add(it) }
        }

        // Conectar inicialmente de forma normal
        controller.connect(sampleAdapter)
        advanceUntilIdle()
        assertTrue(controller.connectionState.value is ObdConnectionState.Connected)

        // Simular Fake Sleep de MCU china y despertar con adaptador inestable (conecta en intento 3)
        accFlow.emit(AccPowerEvent.EnteringSleep)
        advanceUntilIdle()
        assertEquals(ObdConnectionState.Disconnected, controller.connectionState.value)

        observedStates.clear()
        mockTransport.resetState()
        mockTransport.profileMode = ChaosProfile.FLAKY_RECONNECT_SUCCEEDS_ON_ATTEMPT_3

        accFlow.emit(AccPowerEvent.ResumedFromSleep)
        // Avanzar ventana ACC 4000ms + intento 1 (2000ms) + intento 2 (5000ms) + intento 3 (10000ms)
        advanceTimeBy(4_000L + 2_000L + 5_000L + 10_000L + 500L)
        advanceUntilIdle()

        assertTrue(controller.connectionState.value is ObdConnectionState.Connected)
        // QA-02: Durante la reconexión automática NUNCA debe haber parpadeado Error ni ConnectingAdapter
        assertFalse(observedStates.any { it is ObdConnectionState.Error })
        assertFalse(observedStates.any { it is ObdConnectionState.ConnectingAdapter })
        assertFalse(observedStates.any { it is ObdConnectionState.InitializingEcu })
        assertTrue(observedStates.any { it is ObdConnectionState.Reconnecting && it.attempt == 3 })

        collectorJob.cancel()
    }

    @Test
    fun `QA-09 clearDtcCodesAndVerify detects FAILED_MID_SCAN during Mode 0A verification`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val accFlow = MutableSharedFlow<AccPowerEvent>()
        val mockTransport = HostileElm327MockTransport(
            profileMode = ChaosProfile.DROP_MID_PERMANENT_VERIFY
        )

        val controller = DefaultObdSessionController(
            transportFactory = { mockTransport },
            accPowerEvents = accFlow,
            autoConnectEnabledProvider = { false },
            pollIntervalMsProvider = { 500L },
            dataStore = null,
            ioDispatcher = dispatcher
        )

        controller.connect(sampleAdapter)
        advanceUntilIdle()
        assertTrue(controller.connectionState.value is ObdConnectionState.Connected)

        val clearResult = controller.clearDtcCodesAndVerify()
        assertTrue(clearResult is DtcClearResult.Failed)
        assertEquals(ObdError.ConnectionDropped, (clearResult as DtcClearResult.Failed).error)
    }

    @Test
    fun `degrades pirated v2_1 clone returning question mark to BASIC_CLONE_V21 without failing`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mockTransport = HostileElm327MockTransport(
            profileMode = ChaosProfile.CLONE_V21_REJECTS_ATAT1
        )
        val controller = DefaultObdSessionController(
            transportFactory = { mockTransport },
            accPowerEvents = MutableSharedFlow(),
            autoConnectEnabledProvider = { false },
            pollIntervalMsProvider = { 500L },
            dataStore = null,
            ioDispatcher = dispatcher
        )

        controller.connect(sampleAdapter)
        advanceUntilIdle()

        val state = controller.connectionState.value
        assertTrue(state is ObdConnectionState.Connected)
        assertEquals(
            AdapterCompatibilityMode.BASIC_CLONE_V21,
            (state as ObdConnectionState.Connected).compatibilityMode
        )
    }

    @Test
    fun `diagnosticSnapshot exposes last raw response and fallback progress on Kingbolen & Error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mockTransport = HostileElm327MockTransport(
            profileMode = ChaosProfile.IGNITION_OFF_ECU_NO_RESPONSE
        )
        val controller = DefaultObdSessionController(
            transportFactory = { mockTransport },
            accPowerEvents = MutableSharedFlow(),
            autoConnectEnabledProvider = { false },
            pollIntervalMsProvider = { 500L },
            dataStore = null,
            ioDispatcher = dispatcher
        )

        controller.connect(sampleAdapter)
        advanceUntilIdle()

        val state = controller.connectionState.value
        assertTrue(state is ObdConnectionState.Error)
        val err = state as ObdConnectionState.Error
        assertEquals(ObdError.EcuNoResponse, err.error)
        assertTrue(!err.technicalDetail.isNullOrBlank())

        val diag = controller.diagnosticSnapshot.value
        assertTrue(diag.logLines.isNotEmpty())
        assertTrue(diag.logLines.any { it.contains("ATSP6") })
        assertTrue(!diag.lastRawResponse.isNullOrBlank())
    }
}
