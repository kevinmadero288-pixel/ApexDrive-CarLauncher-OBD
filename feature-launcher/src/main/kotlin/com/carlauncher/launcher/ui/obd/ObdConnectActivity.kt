package com.carlauncher.launcher.ui.obd

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.obd.AdapterCompatibilityMode
import com.carlauncher.contracts.obd.ObdAdapterProfile
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdError
import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.contracts.obd.ObdTransportType
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.launcher.databinding.ActivityObdConnectBinding
import com.carlauncher.launcher.databinding.ItemObdDeviceBinding
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import com.carlauncher.launcher.ui.dtc.DtcScannerActivity
import com.carlauncher.ui.HmiPerformanceBinder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Pantalla de Conexión OBD-II M4:
 * - 3 pestañas: BT Clásico / BLE (escaneo acotado a 10 s) / Wi-Fi TCP (192.168.0.10:35000).
 * - Guía específica para Bluetooth MCU de estéreos chinos.
 * - Stepper de 2 fases (1. Adaptador -> 2. ECU).
 * - Banner informativo NO bloqueante para clones v2.1.
 */
@AndroidEntryPoint
class ObdConnectActivity : AppCompatActivity() {

    @Inject lateinit var obdSessionController: ObdSessionController
    @Inject lateinit var discoveryHelper: ObdDeviceDiscoveryHelper
    @Inject lateinit var preferencesRepository: LauncherPreferencesRepository
    @Inject lateinit var oemSystemBridge: OemSystemBridge
    @Inject lateinit var optimizerRepository: OptimizerRepository

    private lateinit var binding: ActivityObdConnectBinding
    private lateinit var deviceAdapter: ObdDeviceListAdapter

    private var activeTab: ObdTransportType = ObdTransportType.BLUETOOTH_CLASSIC
    private var bleScanJob: Job? = null
    private var diagLogExpanded: Boolean = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshActiveTabDevices()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityObdConnectBinding.inflate(layoutInflater)
        setContentView(binding.root)
        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.root)

        deviceAdapter = ObdDeviceListAdapter { profile ->
            bleScanJob?.cancel()
            lifecycleScope.launch {
                obdSessionController.connect(profile)
            }
        }
        binding.rvObdDevices.layoutManager = LinearLayoutManager(this)
        binding.rvObdDevices.adapter = deviceAdapter

        setupListeners()
        selectTab(ObdTransportType.BLUETOOTH_CLASSIC)
        observeState()
    }

    override fun onStop() {
        bleScanJob?.cancel()
        bleScanJob = null
        super.onStop()
    }

    private fun setupListeners() {
        binding.btnObdBack.setOnClickListener { finish() }
        binding.btnGoToDtcFromObd.setOnClickListener {
            startActivity(Intent(this, DtcScannerActivity::class.java))
        }

        binding.tabBtClassic.setOnClickListener { selectTab(ObdTransportType.BLUETOOTH_CLASSIC) }
        binding.tabBle.setOnClickListener { selectTab(ObdTransportType.BLE) }
        binding.tabWifi.setOnClickListener { selectTab(ObdTransportType.WIFI_TCP) }

        binding.btnToggleAutoConnect.setOnClickListener {
            lifecycleScope.launch {
                val next = !preferencesRepository.settings.value.obdAutoConnectEnabled
                preferencesRepository.setObdAutoConnectEnabled(next)
            }
        }

        binding.btnToggleObdDiagLog.setOnClickListener {
            diagLogExpanded = !diagLogExpanded
            binding.tvObdDiagLogBox.visibility = if (diagLogExpanded) View.VISIBLE else View.GONE
            binding.btnToggleObdDiagLog.text = if (diagLogExpanded) "Ocultar Log" else "Log ELM327"
        }

        binding.btnDisconnectObd.setOnClickListener {
            lifecycleScope.launch { obdSessionController.disconnect() }
        }

        binding.btnOpenOemBtApp.setOnClickListener {
            val oemBtPkg = preferencesRepository.oemMappings.value[OemAppSlot.OEM_BLUETOOTH_PHONE]?.packageName
            if (oemBtPkg.isNullOrBlank() || !oemSystemBridge.launchPackage(oemBtPkg)) {
                oemSystemBridge.openBluetoothSettings()
            }
        }

        binding.btnOpenAndroidBtSettings.setOnClickListener {
            oemSystemBridge.openBluetoothSettings()
        }

        binding.btnRefreshOrScanDevices.setOnClickListener {
            refreshActiveTabDevices()
        }

        binding.btnPresetAvdSimulator.setOnClickListener {
            binding.etWifiHost.setText("10.0.2.2")
            binding.etWifiPort.setText("35000")
        }

        binding.btnConnectWifiObd.setOnClickListener {
            val host = binding.etWifiHost.text?.toString()?.trim().orEmpty().ifBlank { "192.168.0.10" }
            val port = binding.etWifiPort.text?.toString()?.trim()?.toIntOrNull() ?: 35000
            val profile = ObdAdapterProfile(
                id = "$host:$port",
                displayName = "Wi-Fi ELM327 ($host:$port)",
                transportType = ObdTransportType.WIFI_TCP,
                host = host,
                port = port
            )
            lifecycleScope.launch {
                obdSessionController.connect(profile)
            }
        }
    }

    private fun selectTab(type: ObdTransportType) {
        bleScanJob?.cancel()
        activeTab = type

        binding.tabBtClassic.isSelected = type == ObdTransportType.BLUETOOTH_CLASSIC
        binding.tabBle.isSelected = type == ObdTransportType.BLE
        binding.tabWifi.isSelected = type == ObdTransportType.WIFI_TCP

        val isWifi = type == ObdTransportType.WIFI_TCP
        binding.panelWifiForm.visibility = if (isWifi) View.VISIBLE else View.GONE
        binding.panelBtList.visibility = if (isWifi) View.GONE else View.VISIBLE
        binding.cardChineseBtGuide.visibility =
            if (type == ObdTransportType.BLUETOOTH_CLASSIC) View.VISIBLE else View.GONE

        if (!isWifi) {
            refreshActiveTabDevices()
        }
    }

    private fun refreshActiveTabDevices() {
        when (activeTab) {
            ObdTransportType.BLUETOOTH_CLASSIC -> {
                if (!discoveryHelper.hasConnectPermission()) {
                    binding.tvDeviceListStatus.text = "Solicitando permiso Bluetooth..."
                    permissionLauncher.launch(discoveryHelper.requiredRuntimePermissions())
                    return
                }
                val bonded = discoveryHelper.getBondedClassicDevices()
                deviceAdapter.submit(bonded)
                binding.btnRefreshOrScanDevices.text = "Actualizar vinculados"
                binding.tvDeviceListStatus.text = if (bonded.isEmpty()) {
                    "No hay dispositivos vinculados. Vincula el ELM327 en Teléfono BT OEM."
                } else {
                    "${bonded.size} dispositivo(s) vinculado(s) encontrado(s)"
                }
            }
            ObdTransportType.BLE -> {
                if (!discoveryHelper.hasBleScanPermission()) {
                    binding.tvDeviceListStatus.text = "Solicitando permiso para escaneo BLE..."
                    permissionLauncher.launch(discoveryHelper.requiredRuntimePermissions())
                    return
                }
                bleScanJob?.cancel()
                deviceAdapter.submit(emptyList())
                binding.btnRefreshOrScanDevices.text = "Escanear 10 s"
                binding.tvDeviceListStatus.text = "Escaneando adaptadores BLE durante 10 s..."
                bleScanJob = lifecycleScope.launch {
                    var foundCount = 0
                    discoveryHelper.scanBleDevicesBounded(10_000L) { list ->
                        foundCount = list.size
                        runOnUiThread {
                            deviceAdapter.submit(list)
                            binding.tvDeviceListStatus.text =
                                "Escaneando BLE (10 s)... $foundCount detectado(s)"
                        }
                    }
                    binding.tvDeviceListStatus.text =
                        "Escaneo BLE finalizado ($foundCount adaptador(es) encontrado(s))."
                }
            }
            ObdTransportType.WIFI_TCP -> Unit
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    optimizerRepository.performanceConfig.collect { cfg ->
                        HmiPerformanceBinder.bind(
                            config = cfg,
                            cards = listOf(binding.cardObdStepper, binding.panelBtList, binding.panelWifiForm),
                            buttons = listOf(
                                binding.btnObdBack,
                                binding.btnGoToDtcFromObd,
                                binding.btnToggleAutoConnect,
                                binding.btnToggleObdDiagLog,
                                binding.btnDisconnectObd,
                                binding.tabBtClassic,
                                binding.tabBle,
                                binding.tabWifi,
                                binding.btnOpenOemBtApp,
                                binding.btnOpenAndroidBtSettings,
                                binding.btnRefreshOrScanDevices,
                                binding.btnPresetAvdSimulator
                            ),
                            animatedContainers = listOf(binding.rootObdConnect)
                        )
                    }
                }

                launch {
                    preferencesRepository.settings.collect { settings ->
                        binding.btnToggleAutoConnect.text = if (settings.obdAutoConnectEnabled) {
                            "Reconexión ACC: SÍ"
                        } else {
                            "Reconexión ACC: NO"
                        }
                    }
                }

                launch {
                    obdSessionController.connectionState.collect { state ->
                        renderStepper(state)
                    }
                }

                launch {
                    obdSessionController.diagnosticSnapshot.collect { snap ->
                        val protoText = snap.protocolTried?.let { " [$it]" }.orEmpty()
                        val cmdText = snap.lastCommand ?: "-"
                        val respText = snap.lastRawResponse ?: "Sin actividad aún"
                        binding.tvLastRawAdapterResp.text =
                            "Última resp. ELM327$protoText: $cmdText → $respText"
                        binding.tvObdDiagLogBox.text = if (snap.logLines.isEmpty()) {
                            "Sin trazas registradas aún."
                        } else {
                            snap.logLines.takeLast(14).joinToString("\n")
                        }
                    }
                }
            }
        }
    }

    private fun renderStepper(state: ObdConnectionState) {
        val okColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_status_ok)
        val accentColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_accent)
        val mutedColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_text_secondary)
        val errColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_severity_critical)

        binding.tvCloneV21Banner.visibility = View.GONE

        when (state) {
            ObdConnectionState.Disconnected -> {
                binding.tvPhase1Adapter.text = "1. Adaptador: Sin conectar"
                binding.tvPhase1Adapter.setTextColor(mutedColor)
                binding.tvPhase2Ecu.text = "2. ECU Vehículo: En espera"
                binding.tvPhase2Ecu.setTextColor(mutedColor)
                binding.tvConnectionDetailMessage.text =
                    "Selecciona un adaptador ELM327 arriba o usa Wi-Fi TCP."
            }
            ObdConnectionState.ConnectingAdapter -> {
                binding.tvPhase1Adapter.text = "1. Adaptador: Conectando..."
                binding.tvPhase1Adapter.setTextColor(accentColor)
                binding.tvPhase2Ecu.text = "2. ECU Vehículo: Pendiente"
                binding.tvPhase2Ecu.setTextColor(mutedColor)
                binding.tvConnectionDetailMessage.text =
                    "Abriendo canal con el adaptador ELM327..."
            }
            ObdConnectionState.InitializingEcu -> {
                binding.tvPhase1Adapter.text = "1. Adaptador: OK"
                binding.tvPhase1Adapter.setTextColor(okColor)
                binding.tvPhase2Ecu.text = "2. ECU Vehículo: Negociando..."
                binding.tvPhase2Ecu.setTextColor(accentColor)
                binding.tvConnectionDetailMessage.text =
                    "Adaptador enlazado. Purgando buffer y negociando protocolo (ATSP0 y fallback CAN/ISO/KWP)..."
            }
            is ObdConnectionState.Reconnecting -> {
                binding.tvPhase1Adapter.text =
                    "1. Adaptador: Reconectando (${state.attempt}/${state.maxAttempts})"
                binding.tvPhase1Adapter.setTextColor(accentColor)
                binding.tvPhase2Ecu.text = "2. ECU Vehículo: En espera"
                binding.tvPhase2Ecu.setTextColor(mutedColor)
                binding.tvConnectionDetailMessage.text =
                    "Reintentando enlace automático con ${state.adapter.displayName}..."
            }
            is ObdConnectionState.Connected -> {
                binding.tvPhase1Adapter.text = "1. Adaptador: OK (${state.adapter.displayName})"
                binding.tvPhase1Adapter.setTextColor(okColor)
                binding.tvPhase2Ecu.text = "2. ECU: Conectada (${state.protocolName})"
                binding.tvPhase2Ecu.setTextColor(okColor)
                binding.tvConnectionDetailMessage.text =
                    "Sesión OBD-II lista. Puedes abrir el Escáner DTC o volver a la cabina."
                if (state.compatibilityMode == AdapterCompatibilityMode.BASIC_CLONE_V21) {
                    binding.tvCloneV21Banner.visibility = View.VISIBLE
                }
            }
            is ObdConnectionState.Error -> {
                val adapterOkButEcuOff = state.error == ObdError.EcuNoResponse
                binding.tvPhase1Adapter.text =
                    if (adapterOkButEcuOff) "1. Adaptador: OK" else "1. Adaptador: Falló"
                binding.tvPhase1Adapter.setTextColor(if (adapterOkButEcuOff) okColor else errColor)
                binding.tvPhase2Ecu.text =
                    if (adapterOkButEcuOff) "2. ECU: Sin respuesta (ignición/protocolo)" else "2. ECU: No alcanzada"
                binding.tvPhase2Ecu.setTextColor(errColor)
                val baseMsg = HmiUiFormatters.describeObdError(state.error)
                val detail = state.technicalDetail?.takeIf { it.isNotBlank() }?.let { "\nDetalle: $it" }.orEmpty()
                binding.tvConnectionDetailMessage.text = "$baseMsg$detail"
                if (!diagLogExpanded) {
                    diagLogExpanded = true
                    binding.tvObdDiagLogBox.visibility = View.VISIBLE
                    binding.btnToggleObdDiagLog.text = "Ocultar Log"
                }
            }
        }
    }

    private class ObdDeviceListAdapter(
        private val onConnectClick: (ObdAdapterProfile) -> Unit
    ) : RecyclerView.Adapter<ObdDeviceListAdapter.Holder>() {

        private val items = mutableListOf<ObdAdapterProfile>()

        fun submit(newItems: List<ObdAdapterProfile>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = ItemObdDeviceBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return Holder(binding)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class Holder(private val b: ItemObdDeviceBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(item: ObdAdapterProfile) {
                val hint = if (ObdDeviceDiscoveryHelper.looksLikeObdAdapter(item.displayName)) {
                    " • Sugerido OBD-II"
                } else {
                    ""
                }
                b.tvDeviceName.text = item.displayName
                b.tvDeviceAddress.text = "${item.id}$hint"
                b.btnConnectDevice.setOnClickListener { onConnectClick(item) }
            }
        }
    }
}
