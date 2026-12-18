package com.carlauncher.obd.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.carlauncher.contracts.launcher.AccPowerEvent
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.obd.DtcClearResult
import com.carlauncher.contracts.obd.DtcScanResult
import com.carlauncher.contracts.obd.DtcStatus
import com.carlauncher.contracts.obd.LiveTelemetry
import com.carlauncher.contracts.obd.ModeSupportState
import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdDiagnosticSnapshot
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.obd.protocol.Elm327Initializer
import com.carlauncher.obd.protocol.ObdProtocolParser
import com.carlauncher.obd.transport.ObdTransportException
import com.carlauncher.obd.transport.ObdTransportFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

private val Context.obdDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "apexdrive_obd_prefs"
)

/**
 * Controlador principal de sesión OBD-II con serialización por Mutex y reconexión ACC:
 * - Pausa polling Modo 01 durante scanDtcCodes() y clearDtcCodesAndVerify().
 * - QA-02: establishSessionLocked(..., silentReconnect = true) evita parpadear Error/Connecting
 *   mientras está en estado Reconnecting.
 * - QA-09: clearDtcCodesAndVerify() verifica FAILED_MID_SCAN tanto en Modo 03 como en Modo 0A.
 * - Ventana de estabilización ACC de 4000 ms + backoff 2s -> 5s -> 10s -> 20s (máx. 4 intentos).
 */
@Singleton
class DefaultObdSessionController internal constructor(
    private val transportFactory: ObdTransportFactory,
    private val accPowerEvents: Flow<AccPowerEvent>,
    private val autoConnectEnabledProvider: () -> Boolean,
    private val pollIntervalMsProvider: () -> Long,
    private val dataStore: DataStore<Preferences>?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val initTiming: Elm327Initializer.InitTiming = Elm327Initializer.InitTiming.DEFAULT
) : ObdSessionController {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        transportFactory: ObdTransportFactory,
        oemSystemBridge: OemSystemBridge,
        launcherPreferencesRepository: LauncherPreferencesRepository,
        optimizerRepository: OptimizerRepository
    ) : this(
        transportFactory = transportFactory,
        accPowerEvents = oemSystemBridge.accPowerEvents,
        autoConnectEnabledProvider = { launcherPreferencesRepository.settings.value.obdAutoConnectEnabled },
        pollIntervalMsProvider = { optimizerRepository.performanceConfig.value.telemetryPollIntervalMs },
        dataStore = context.obdDataStore,
        ioDispatcher = Dispatchers.IO
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val busMutex = Mutex()
    private val diagLock = Any()
    private val diagLinesBuffer = ArrayDeque<String>(MAX_DIAG_LOG_LINES)

    private val _connectionState = MutableStateFlow<ObdConnectionState>(ObdConnectionState.Disconnected)
    override val connectionState: StateFlow<ObdConnectionState> = _connectionState.asStateFlow()

    private val _liveTelemetry = MutableStateFlow<LiveTelemetry?>(null)
    override val liveTelemetry: StateFlow<LiveTelemetry?> = _liveTelemetry.asStateFlow()

    private val _savedAdapter = MutableStateFlow<ObdAdapterProfile?>(null)
    override val savedAdapter: StateFlow<ObdAdapterProfile?> = _savedAdapter.asStateFlow()

    private val _diagnosticSnapshot = MutableStateFlow(ObdDiagnosticSnapshot())
    override val diagnosticSnapshot: StateFlow<ObdDiagnosticSnapshot> = _diagnosticSnapshot.asStateFlow()

    @Volatile
    private var activeTransport: ObdTransport? = null

    @Volatile
    private var activeProfile: ObdAdapterProfile? = null

    @Volatile
    private var activeIsCanProtocol: Boolean = true

    private val livePollingRequested = AtomicBoolean(false)
    private val exclusiveDiagnosticOps = AtomicInteger(0)

    private var pollingJob: Job? = null
    private var reconnectJob: Job? = null
    private var pollTickCounter: Int = 0

    init {
        if (dataStore != null) {
            scope.launch {
                dataStore.data
                    .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
                    .collect { prefs ->
                        val id = prefs[KEY_ADAPTER_ID]
                        val name = prefs[KEY_ADAPTER_NAME]
                        val typeStr = prefs[KEY_ADAPTER_TYPE]
                        if (!id.isNullOrBlank() && !typeStr.isNullOrBlank()) {
                            val type = runCatching { ObdTransportType.valueOf(typeStr) }.getOrNull()
                            if (type != null) {
                                _savedAdapter.value = ObdAdapterProfile(
                                    id = id,
                                    displayName = name ?: id,
                                    transportType = type,
                                    host = prefs[KEY_ADAPTER_HOST],
                                    port = prefs[KEY_ADAPTER_PORT]
                                )
                            }
                        }
                    }
            }
        }

        scope.launch {
            accPowerEvents.collect { event ->
                when (event) {
                    AccPowerEvent.EnteringSleep -> handleEnteringSleep()
                    AccPowerEvent.ResumedFromSleep, AccPowerEvent.ColdBootCompleted -> {
                        handleWakeUpReconnect()
                    }
                }
            }
        }
    }

    override suspend fun connect(profile: ObdAdapterProfile) {
        reconnectJob?.cancel()
        reconnectJob = null
        stopPollingJob()

        persistAdapterProfile(profile)
        _savedAdapter.value = profile
        activeProfile = profile

        busMutex.withLock {
            establishSessionLocked(profile = profile, silentReconnect = false)
        }

        if (_connectionState.value is ObdConnectionState.Connected && livePollingRequested.get()) {
            startPollingLoopIfNeeded()
        }
    }

    override suspend fun disconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        stopPollingJob()

        busMutex.withLock {
            closeActiveTransportLocked()
            _liveTelemetry.value = null
            _connectionState.value = ObdConnectionState.Disconnected
        }
    }

    override fun setLivePollingEnabled(enabled: Boolean) {
        livePollingRequested.set(enabled)
        if (enabled) {
            if (_connectionState.value is ObdConnectionState.Connected) {
                startPollingLoopIfNeeded()
            }
        } else {
            stopPollingJob()
        }
    }

    override suspend fun scanDtcCodes(): Result<DtcScanResult> {
        exclusiveDiagnosticOps.incrementAndGet()
        return try {
            busMutex.withLock {
                val transport = activeTransport
                if (transport == null || _connectionState.value !is ObdConnectionState.Connected) {
                    return@withLock Result.failure(
                        ObdTransportException(ObdError.ConnectionDropped, "Adaptador OBD no conectado")
                    )
                }

                val isCan = activeIsCanProtocol
                val activeParsed = queryDtcModeSafe(transport, "03", DtcStatus.ACTIVE, isCan)
                val pendingParsed = queryDtcModeSafe(transport, "07", DtcStatus.PENDING, isCan)
                val permanentParsed = queryDtcModeSafe(transport, "0A", DtcStatus.PERMANENT, isCan)

                val allFailed = activeParsed.supportState == ModeSupportState.FAILED_MID_SCAN &&
                    pendingParsed.supportState == ModeSupportState.FAILED_MID_SCAN &&
                    permanentParsed.supportState == ModeSupportState.FAILED_MID_SCAN

                if (allFailed) {
                    return@withLock Result.failure(
                        ObdTransportException(ObdError.ConnectionDropped, "Conexión perdida durante escaneo DTC")
                    )
                }

                val isPartial = activeParsed.supportState == ModeSupportState.FAILED_MID_SCAN ||
                    pendingParsed.supportState == ModeSupportState.FAILED_MID_SCAN ||
                    permanentParsed.supportState == ModeSupportState.FAILED_MID_SCAN

                val combined = buildList {
                    addAll(activeParsed.codes)
                    addAll(pendingParsed.codes)
                    addAll(permanentParsed.codes)
                }

                Result.success(
                    DtcScanResult(
                        codes = combined,
                        activeModeState = activeParsed.supportState,
                        pendingModeState = pendingParsed.supportState,
                        permanentModeState = permanentParsed.supportState,
                        isPartialResult = isPartial,
                        scannedAtMillis = clockMillis()
                    )
                )
            }
        } finally {
            exclusiveDiagnosticOps.decrementAndGet()
        }
    }

    override suspend fun clearDtcCodesAndVerify(): DtcClearResult {
        exclusiveDiagnosticOps.incrementAndGet()
        return try {
            busMutex.withLock {
                val transport = activeTransport
                if (transport == null || _connectionState.value !is ObdConnectionState.Connected) {
                    return@withLock DtcClearResult.Failed(ObdError.ConnectionDropped)
                }

                val rawClear = try {
                    transport.sendCommand("04", CLEAR_DTC_TIMEOUT_MS).also {
                        recordDiagnostic("04", it)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: ObdTransportException) {
                    recordDiagnostic("04", "ERROR: ${e.message ?: e.obdError}")
                    return@withLock DtcClearResult.Failed(e.obdError)
                } catch (t: Throwable) {
                    recordDiagnostic("04", "ERROR: ${t.message ?: t.javaClass.simpleName}")
                    return@withLock DtcClearResult.Failed(ObdError.ConnectionDropped)
                }

                val clearOutcome = ObdProtocolParser.parseClearDtcResponse(rawClear)
                if (clearOutcome.isFailure) {
                    val err = (clearOutcome.exceptionOrNull() as? ObdTransportException)?.obdError
                        ?: ObdError.ClearRejectedByEcu
                    return@withLock DtcClearResult.Failed(err)
                }

                // Pausa breve para que la ECU actualice registros internos tras Modo 04
                delay(ECU_POST_CLEAR_SETTLE_MS)

                val isCan = activeIsCanProtocol
                val verifyActive = queryDtcModeSafe(transport, "03", DtcStatus.ACTIVE, isCan)
                val verifyPermanent = queryDtcModeSafe(transport, "0A", DtcStatus.PERMANENT, isCan)

                // QA-09: Verificar FAILED_MID_SCAN tanto en Modo 03 como en Modo 0A
                if (verifyActive.supportState == ModeSupportState.FAILED_MID_SCAN ||
                    verifyPermanent.supportState == ModeSupportState.FAILED_MID_SCAN
                ) {
                    return@withLock DtcClearResult.Failed(ObdError.ConnectionDropped)
                }

                DtcClearResult.Success(
                    remainingActiveCodes = verifyActive.codes,
                    remainingPermanentCodes = verifyPermanent.codes
                )
            }
        } finally {
            exclusiveDiagnosticOps.decrementAndGet()
        }
    }

    /**
     * QA-02: Cuando silentReconnect == true, NO altera _connectionState a ConnectingAdapter,
     * InitializingEcu ni Error intermedio, evitando parpadeos en la UI durante Reconnecting.
     */
    private suspend fun establishSessionLocked(
        profile: ObdAdapterProfile,
        silentReconnect: Boolean
    ): Result<Unit> {
        closeActiveTransportLocked()
        val transport = transportFactory.create(profile.transportType)

        if (!silentReconnect) {
            resetDiagnosticLog()
        }
        recordDiagnostic("OPEN(${profile.transportType})", "Conectando a ${profile.displayName} (${profile.id})...")

        return try {
            if (!silentReconnect) {
                _connectionState.value = ObdConnectionState.ConnectingAdapter
            }
            transport.open(profile, OPEN_TIMEOUT_MS)
            recordDiagnostic("OPEN", "Canal de transporte abierto")

            if (!silentReconnect) {
                _connectionState.value = ObdConnectionState.InitializingEcu
            }
            val initOutcome = Elm327Initializer.initialize(
                transport = transport,
                timing = initTiming
            ) { cmd, raw, protoTried ->
                recordDiagnostic(cmd, raw, protoTried)
            }

            activeTransport = transport
            activeProfile = profile
            activeIsCanProtocol = initOutcome.isCanProtocol
            pollTickCounter = 0

            recordDiagnostic("READY", "ECU lista (${initOutcome.protocolName})", initOutcome.protocolName)
            _connectionState.value = ObdConnectionState.Connected(
                adapter = profile,
                protocolName = initOutcome.protocolName,
                compatibilityMode = initOutcome.compatibilityMode
            )
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            runCatching { transport.close() }
            throw cancelled
        } catch (t: Throwable) {
            runCatching { transport.close() }
            val mappedError = mapThrowableToObdError(t)
            recordDiagnostic("ERROR", t.message ?: mappedError.toString())
            if (!silentReconnect) {
                _connectionState.value = ObdConnectionState.Error(
                    error = mappedError,
                    adapter = profile,
                    technicalDetail = t.message
                )
            }
            Result.failure(ObdTransportException(mappedError, t.message ?: "Error OBD", t))
        }
    }

    private suspend fun queryDtcModeSafe(
        transport: ObdTransport,
        command: String,
        status: DtcStatus,
        isCanProtocol: Boolean
    ): ObdProtocolParser.ParsedDtcMode {
        return try {
            val raw = transport.sendCommand(command, DTC_SCAN_TIMEOUT_MS)
            recordDiagnostic(command, raw)
            ObdProtocolParser.parseDtcModeResponse(raw = raw, status = status, isCanProtocol = isCanProtocol)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            recordDiagnostic(command, "ERROR: ${t.message ?: t.javaClass.simpleName}")
            ObdProtocolParser.ParsedDtcMode(emptyList(), ModeSupportState.FAILED_MID_SCAN)
        }
    }

    private fun startPollingLoopIfNeeded() {
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive && livePollingRequested.get()) {
                if (_connectionState.value !is ObdConnectionState.Connected) break

                if (exclusiveDiagnosticOps.get() > 0) {
                    delay(120L)
                    continue
                }

                var dropped = false
                busMutex.withLock {
                    if (exclusiveDiagnosticOps.get() > 0) return@withLock
                    val transport = activeTransport ?: return@withLock
                    if (_connectionState.value !is ObdConnectionState.Connected) return@withLock

                    try {
                        val rpmRaw = transport.sendCommand("010C", LIVE_PID_TIMEOUT_MS)
                        val speedRaw = transport.sendCommand("010D", LIVE_PID_TIMEOUT_MS)

                        val prev = _liveTelemetry.value
                        var coolant = prev?.coolantTempCelsius
                        var voltage = prev?.batteryVoltage
                        var milOn = prev?.milOn
                        var dtcCount = prev?.storedDtcCount

                        // PIDs lentos cada 4 ciclos para mantener fluidez en RPM y velocidad
                        if (pollTickCounter % 4 == 0) {
                            val coolRaw = transport.sendCommand("0105", LIVE_PID_TIMEOUT_MS)
                            coolant = ObdProtocolParser.parseCoolantTempCelsius(coolRaw) ?: coolant

                            val atRvRaw = runCatching { transport.sendCommand("ATRV", LIVE_PID_TIMEOUT_MS) }
                                .getOrDefault("")
                            voltage = ObdProtocolParser.parseAtRvVoltage(atRvRaw)
                                ?: runCatching {
                                    ObdProtocolParser.parseControlModuleVoltage(
                                        transport.sendCommand("0142", LIVE_PID_TIMEOUT_MS)
                                    )
                                }.getOrNull()
                                ?: voltage

                            val milRaw = runCatching { transport.sendCommand("0101", LIVE_PID_TIMEOUT_MS) }
                                .getOrDefault("")
                            val milParsed = ObdProtocolParser.parseMilStatus(milRaw)
                            if (milParsed != null) {
                                milOn = milParsed.milOn
                                dtcCount = milParsed.storedDtcCount
                            }
                        }
                        pollTickCounter++

                        _liveTelemetry.value = LiveTelemetry(
                            rpm = ObdProtocolParser.parseRpm(rpmRaw) ?: prev?.rpm,
                            coolantTempCelsius = coolant,
                            vehicleSpeedKmh = ObdProtocolParser.parseVehicleSpeedKmh(speedRaw)
                                ?: prev?.vehicleSpeedKmh,
                            batteryVoltage = voltage,
                            milOn = milOn,
                            storedDtcCount = dtcCount,
                            updatedAtMillis = clockMillis()
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        dropped = true
                    }
                }

                if (dropped) {
                    val target = activeProfile ?: _savedAdapter.value
                    if (target != null && autoConnectEnabledProvider()) {
                        scheduleAutoReconnect(target, includeAccStabilizationDelay = false)
                    } else {
                        busMutex.withLock {
                            closeActiveTransportLocked()
                            _connectionState.value = ObdConnectionState.Error(
                                error = ObdError.ConnectionDropped,
                                adapter = target,
                                technicalDetail = "Conexión interrumpida durante lectura en vivo"
                            )
                        }
                    }
                    break
                }

                delay(pollIntervalMsProvider().coerceAtLeast(200L))
            }
        }
    }

    private fun stopPollingJob() {
        pollingJob?.cancel()
        pollingJob = null
    }

    private suspend fun handleEnteringSleep() {
        reconnectJob?.cancel()
        reconnectJob = null
        stopPollingJob()
        busMutex.withLock {
            closeActiveTransportLocked()
            _liveTelemetry.value = null
            _connectionState.value = ObdConnectionState.Disconnected
        }
    }

    private fun handleWakeUpReconnect() {
        if (!autoConnectEnabledProvider()) return
        val target = activeProfile ?: _savedAdapter.value ?: return
        scheduleAutoReconnect(target, includeAccStabilizationDelay = true)
    }

    internal fun scheduleAutoReconnect(
        profile: ObdAdapterProfile,
        includeAccStabilizationDelay: Boolean
    ) {
        reconnectJob?.cancel()
        stopPollingJob()
        reconnectJob = scope.launch {
            val maxAttempts = RECONNECT_BACKOFF_MS.size
            _connectionState.value = ObdConnectionState.Reconnecting(
                adapter = profile,
                attempt = 1,
                maxAttempts = maxAttempts
            )

            if (includeAccStabilizationDelay) {
                delay(ACC_STABILIZATION_WINDOW_MS)
            }

            var lastError: ObdError = ObdError.AdapterUnreachable
            var lastDetail: String? = null

            for ((idx, backoffMs) in RECONNECT_BACKOFF_MS.withIndex()) {
                val attemptNumber = idx + 1
                _connectionState.value = ObdConnectionState.Reconnecting(
                    adapter = profile,
                    attempt = attemptNumber,
                    maxAttempts = maxAttempts
                )

                delay(backoffMs)

                val outcome = busMutex.withLock {
                    establishSessionLocked(profile = profile, silentReconnect = true)
                }

                if (outcome.isSuccess) {
                    if (livePollingRequested.get()) {
                        startPollingLoopIfNeeded()
                    }
                    return@launch
                } else {
                    val err = outcome.exceptionOrNull()
                    lastError = (err as? ObdTransportException)?.obdError
                        ?: ObdError.AdapterUnreachable
                    lastDetail = err?.message
                }
            }

            _connectionState.value = ObdConnectionState.Error(
                error = lastError,
                adapter = profile,
                technicalDetail = lastDetail
            )
        }
    }

    private fun resetDiagnosticLog() {
        synchronized(diagLock) {
            diagLinesBuffer.clear()
            _diagnosticSnapshot.value = ObdDiagnosticSnapshot(updatedAtMillis = clockMillis())
        }
    }

    private fun recordDiagnostic(
        command: String,
        rawResponse: String,
        protocolTried: String? = null
    ) {
        val now = clockMillis()
        val timeText = runCatching {
            DIAG_TIME_FORMATTER.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
        }.getOrDefault("--:--:--")
        val cleanRaw = ObdProtocolParser.sanitizeRawForLog(rawResponse)
        val entry = "[$timeText] $command -> $cleanRaw"

        synchronized(diagLock) {
            if (diagLinesBuffer.size >= MAX_DIAG_LOG_LINES) {
                diagLinesBuffer.removeFirst()
            }
            diagLinesBuffer.addLast(entry)
            val prev = _diagnosticSnapshot.value
            _diagnosticSnapshot.value = ObdDiagnosticSnapshot(
                lastCommand = command,
                lastRawResponse = cleanRaw,
                protocolTried = protocolTried ?: prev.protocolTried,
                logLines = diagLinesBuffer.toList(),
                updatedAtMillis = now
            )
        }
    }

    private suspend fun closeActiveTransportLocked() {
        val current = activeTransport
        activeTransport = null
        if (current != null) {
            runCatching { current.close() }
        }
    }

    private suspend fun persistAdapterProfile(profile: ObdAdapterProfile) {
        val ds = dataStore ?: return
        runCatching {
            ds.edit { prefs ->
                prefs[KEY_ADAPTER_ID] = profile.id
                prefs[KEY_ADAPTER_NAME] = profile.displayName
                prefs[KEY_ADAPTER_TYPE] = profile.transportType.name
                if (profile.host != null) {
                    prefs[KEY_ADAPTER_HOST] = profile.host!!
                } else {
                    prefs.remove(KEY_ADAPTER_HOST)
                }
                if (profile.port != null) {
                    prefs[KEY_ADAPTER_PORT] = profile.port!!
                } else {
                    prefs.remove(KEY_ADAPTER_PORT)
                }
            }
        }
    }

    private fun mapThrowableToObdError(t: Throwable): ObdError {
        if (t is ObdTransportException) return t.obdError
        if (t is SecurityException) return ObdError.PermissionMissing
        if (t is IOException) return ObdError.AdapterUnreachable
        return ObdError.Unexpected(t.message ?: t.javaClass.simpleName)
    }

    companion object {
        const val ACC_STABILIZATION_WINDOW_MS = 4_000L
        val RECONNECT_BACKOFF_MS = listOf(2_000L, 5_000L, 10_000L, 20_000L)

        private const val MAX_DIAG_LOG_LINES = 40
        private val DIAG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        private const val OPEN_TIMEOUT_MS = 6_000L
        private const val LIVE_PID_TIMEOUT_MS = 1_500L
        private const val DTC_SCAN_TIMEOUT_MS = 4_500L
        private const val CLEAR_DTC_TIMEOUT_MS = 4_000L
        private const val ECU_POST_CLEAR_SETTLE_MS = 250L

        private val KEY_ADAPTER_ID = stringPreferencesKey("saved_adapter_id")
        private val KEY_ADAPTER_NAME = stringPreferencesKey("saved_adapter_name")
        private val KEY_ADAPTER_TYPE = stringPreferencesKey("saved_adapter_type")
        private val KEY_ADAPTER_HOST = stringPreferencesKey("saved_adapter_host")
        private val KEY_ADAPTER_PORT = intPreferencesKey("saved_adapter_port")
    }
}
