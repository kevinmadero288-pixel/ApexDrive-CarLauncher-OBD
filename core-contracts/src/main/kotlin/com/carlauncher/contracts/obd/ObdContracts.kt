package com.carlauncher.contracts.obd

import kotlinx.coroutines.flow.StateFlow

enum class ObdTransportType {
    BLUETOOTH_CLASSIC,
    BLE,
    WIFI_TCP
}

data class ObdAdapterProfile(
    val id: String,
    val displayName: String,
    val transportType: ObdTransportType,
    val host: String? = null,
    val port: Int? = null
)

enum class AdapterCompatibilityMode {
    STANDARD,
    BASIC_CLONE_V21
}

sealed interface ObdError {
    data object BluetoothDisabled : ObdError
    data object PermissionMissing : ObdError
    data object AdapterNotPairedInHeadUnit : ObdError
    data object AdapterUnreachable : ObdError
    data object EcuNoResponse : ObdError
    data object ProtocolInitFailed : ObdError
    data object ConnectionDropped : ObdError
    data object ClearRejectedByEcu : ObdError
    data class Unexpected(val technicalMessage: String) : ObdError
}

sealed interface ObdConnectionState {
    data object Disconnected : ObdConnectionState
    data object ConnectingAdapter : ObdConnectionState
    data object InitializingEcu : ObdConnectionState
    data class Connected(
        val adapter: ObdAdapterProfile,
        val protocolName: String,
        val compatibilityMode: AdapterCompatibilityMode
    ) : ObdConnectionState
    data class Reconnecting(
        val adapter: ObdAdapterProfile,
        val attempt: Int,
        val maxAttempts: Int
    ) : ObdConnectionState
    data class Error(
        val error: ObdError,
        val adapter: ObdAdapterProfile? = null,
        val technicalDetail: String? = null
    ) : ObdConnectionState
}

data class ObdDiagnosticSnapshot(
    val lastCommand: String? = null,
    val lastRawResponse: String? = null,
    val protocolTried: String? = null,
    val logLines: List<String> = emptyList(),
    val updatedAtMillis: Long = 0L
)

data class LiveTelemetry(
    val rpm: Int?,
    val coolantTempCelsius: Int?,
    val vehicleSpeedKmh: Int?,
    val batteryVoltage: Float?,
    val milOn: Boolean?,
    val storedDtcCount: Int?,
    val updatedAtMillis: Long
)

enum class DtcStatus {
    ACTIVE,
    PENDING,
    PERMANENT
}

data class RawDtcItem(
    val code: String,
    val status: DtcStatus
)

enum class ModeSupportState {
    SUPPORTED,
    NOT_SUPPORTED,
    FAILED_MID_SCAN
}

data class DtcScanResult(
    val codes: List<RawDtcItem>,
    val activeModeState: ModeSupportState,
    val pendingModeState: ModeSupportState,
    val permanentModeState: ModeSupportState,
    val isPartialResult: Boolean,
    val scannedAtMillis: Long
)

sealed interface DtcClearResult {
    data class Success(
        val remainingActiveCodes: List<RawDtcItem>,
        val remainingPermanentCodes: List<RawDtcItem>
    ) : DtcClearResult
    data class Failed(val error: ObdError) : DtcClearResult
}

interface ObdTransport {
    val type: ObdTransportType
    val isOpen: Boolean
    suspend fun open(profile: ObdAdapterProfile, timeoutMs: Long)
    suspend fun purgeInputBuffer() {}
    suspend fun sendCommand(command: String, timeoutMs: Long): String
    suspend fun close()
}

interface ObdSessionController {
    val connectionState: StateFlow<ObdConnectionState>
    val liveTelemetry: StateFlow<LiveTelemetry?>
    val savedAdapter: StateFlow<ObdAdapterProfile?>
    val diagnosticSnapshot: StateFlow<ObdDiagnosticSnapshot>
    suspend fun connect(profile: ObdAdapterProfile)
    suspend fun disconnect()
    fun setLivePollingEnabled(enabled: Boolean)
    suspend fun scanDtcCodes(): Result<DtcScanResult>
    suspend fun clearDtcCodesAndVerify(): DtcClearResult
}
