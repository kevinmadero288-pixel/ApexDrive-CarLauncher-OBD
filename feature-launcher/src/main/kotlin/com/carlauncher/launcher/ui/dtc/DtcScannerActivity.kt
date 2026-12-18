package com.carlauncher.launcher.ui.dtc

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.carlauncher.contracts.dtc.DtcEntry
import com.carlauncher.contracts.dtc.DtcRepository
import com.carlauncher.contracts.dtc.DtcSeverity
import com.carlauncher.contracts.obd.DtcClearResult
import com.carlauncher.contracts.obd.DtcStatus
import com.carlauncher.contracts.obd.ModeSupportState
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.launcher.databinding.ActivityDtcScannerBinding
import com.carlauncher.launcher.databinding.ItemDtcRowBinding
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import com.carlauncher.launcher.ui.obd.ObdConnectActivity
import com.carlauncher.ui.HmiPerformanceBinder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Escáner DTC M5:
 * - Escaneo agrupado por estado: Activos (Modo 03), Pendientes (Modo 07) y Permanentes (Modo 0A).
 * - Filas >= 76dp con barra lateral de semáforo de 6dp.
 * - Consulta offline instantánea al catálogo Room + decodificador SAE J2012.
 * - Diálogo modal obligatorio con 3 advertencias antes de Modo 04 y verificación posterior.
 */
@AndroidEntryPoint
class DtcScannerActivity : AppCompatActivity() {

    @Inject lateinit var obdSessionController: ObdSessionController
    @Inject lateinit var dtcRepository: DtcRepository
    @Inject lateinit var optimizerRepository: OptimizerRepository

    private lateinit var binding: ActivityDtcScannerBinding
    private lateinit var rowAdapter: DtcRowAdapter
    private var searchJob: Job? = null

    data class DtcUiRow(
        val entry: DtcEntry,
        val statusBadge: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDtcScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.root)

        rowAdapter = DtcRowAdapter { clicked ->
            startActivity(
                Intent(this, DtcDetailActivity::class.java)
                    .putExtra(DtcDetailActivity.EXTRA_DTC_CODE, clicked.entry.code)
                    .putExtra(DtcDetailActivity.EXTRA_DTC_STATUS_LABEL, clicked.statusBadge)
            )
        }
        binding.rvDtcList.layoutManager = LinearLayoutManager(this)
        binding.rvDtcList.adapter = rowAdapter

        setupListeners()
        loadInitialCatalogPreview()
        observeState()
    }

    private fun setupListeners() {
        binding.btnScannerBack.setOnClickListener { finish() }
        binding.btnScannerOpenConnection.setOnClickListener {
            startActivity(Intent(this, ObdConnectActivity::class.java))
        }

        binding.btnRunDtcScan.setOnClickListener {
            performVehicleScan()
        }

        binding.btnClearDtcMode04.setOnClickListener {
            if (obdSessionController.connectionState.value !is ObdConnectionState.Connected) {
                binding.tvScanSummaryBanner.text =
                    "Conecta primero el adaptador ELM327 para enviar Modo 04 a la ECU."
                return@setOnClickListener
            }
            ClearDtcConfirmationDialog.show(this) {
                performClearAndVerify()
            }
        }

        binding.btnToggleCatalogSearch.setOnClickListener {
            val showing = binding.etOfflineDtcQuery.visibility == View.VISIBLE
            if (showing) {
                binding.etOfflineDtcQuery.visibility = View.GONE
                binding.etOfflineDtcQuery.setText("")
            } else {
                binding.etOfflineDtcQuery.visibility = View.VISIBLE
                binding.etOfflineDtcQuery.requestFocus()
                queryOfflineCatalog("")
            }
        }

        binding.etOfflineDtcQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (binding.etOfflineDtcQuery.visibility == View.VISIBLE) {
                    queryOfflineCatalog(s?.toString().orEmpty())
                }
            }
        })
    }

    private fun loadInitialCatalogPreview() {
        lifecycleScope.launch {
            val count = dtcRepository.getCatalogCount()
            if (obdSessionController.connectionState.value is ObdConnectionState.Connected) {
                binding.tvScanSummaryBanner.text =
                    "ECU conectada. Toca 'Escanear Vehículo' para leer fallas Activas, Pendientes y Permanentes."
            } else {
                val preview = dtcRepository.searchLocalCatalog("", limit = 25)
                rowAdapter.submit(preview.map { DtcUiRow(it, "CATÁLOGO OFFLINE") })
                binding.tvScanSummaryBanner.text =
                    "Modo consulta offline ($count códigos verificados + decodificador SAE J2012). Conecta OBD para escanear tu vehículo."
            }
        }
    }

    private fun queryOfflineCatalog(rawQuery: String) {
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            val q = rawQuery.trim()
            val matches = dtcRepository.searchLocalCatalog(q, limit = 25)
            if (matches.isNotEmpty()) {
                rowAdapter.submit(matches.map { DtcUiRow(it, "CATÁLOGO OFFLINE") })
                binding.tvScanSummaryBanner.text =
                    "${matches.size} código(s) encontrados en catálogo local. Toca cualquiera para abrir su ficha."
            } else if (q.length >= 4) {
                val decoded = dtcRepository.resolveCode(q)
                rowAdapter.submit(listOf(DtcUiRow(decoded, "DECODIFICADOR SAE J2012")))
                binding.tvScanSummaryBanner.text =
                    "Código no listado en catálogo rápido: decodificado offline mediante norma SAE J2012."
            } else {
                rowAdapter.submit(emptyList())
                binding.tvScanSummaryBanner.text = "Escribe un código (ej. P0420 o P1352) o síntoma."
            }
        }
    }

    private fun performVehicleScan() {
        if (obdSessionController.connectionState.value !is ObdConnectionState.Connected) {
            binding.tvScanSummaryBanner.text =
                "Adaptador OBD no conectado. Toca 'Adaptador OBD' arriba para enlazar tu ELM327."
            return
        }

        binding.etOfflineDtcQuery.visibility = View.GONE
        binding.tvScanSummaryBanner.text =
            "Escaneando ECU (pausando telemetría en vivo • Modos 03, 07 y 0A)..."

        lifecycleScope.launch {
            val outcome = obdSessionController.scanDtcCodes()
            outcome.fold(
                onSuccess = { result ->
                    val orderedRaw = buildList {
                        addAll(result.codes.filter { it.status == DtcStatus.ACTIVE })
                        addAll(result.codes.filter { it.status == DtcStatus.PENDING })
                        addAll(result.codes.filter { it.status == DtcStatus.PERMANENT })
                    }
                    val resolvedMap = dtcRepository.resolveBatch(orderedRaw.map { it.code })
                    val rows = orderedRaw.mapNotNull { rawItem ->
                        val entry = resolvedMap[rawItem.code] ?: return@mapNotNull null
                        val badge = when (rawItem.status) {
                            DtcStatus.ACTIVE -> "ACTIVO (Modo 03)"
                            DtcStatus.PENDING -> "PENDIENTE (Modo 07)"
                            DtcStatus.PERMANENT -> "PERMANENTE (Modo 0A)"
                        }
                        DtcUiRow(entry, badge)
                    }
                    rowAdapter.submit(rows)

                    val activeCnt = result.codes.count { it.status == DtcStatus.ACTIVE }
                    val pendingCnt = result.codes.count { it.status == DtcStatus.PENDING }
                    val permCnt = result.codes.count { it.status == DtcStatus.PERMANENT }
                    val permNote = if (result.permanentModeState == ModeSupportState.NOT_SUPPORTED) {
                        " • Modo 0A no soportado por ECU Legacy"
                    } else {
                        ""
                    }
                    val partialNote = if (result.isPartialResult) " (Lectura parcial por corte en bus)" else ""

                    binding.tvScanSummaryBanner.text = if (rows.isEmpty() && !result.isPartialResult) {
                        "Vehículo sin códigos de falla registrados (0 Activos, 0 Pendientes, 0 Permanentes$permNote)."
                    } else {
                        "Resultado: $activeCnt Activos • $pendingCnt Pendientes • $permCnt Permanentes$permNote$partialNote"
                    }
                },
                onFailure = {
                    binding.tvScanSummaryBanner.text =
                        "No se pudo completar el escaneo DTC. Verifica ignición en ON y firmeza del ELM327."
                }
            )
        }
    }

    private fun performClearAndVerify() {
        binding.tvScanSummaryBanner.text =
            "Enviando Modo 04 y verificando registros Activos (03) y Permanentes (0A)..."
        lifecycleScope.launch {
            when (val clearResult = obdSessionController.clearDtcCodesAndVerify()) {
                is DtcClearResult.Success -> {
                    val remActive = clearResult.remainingActiveCodes
                    val remPerm = clearResult.remainingPermanentCodes
                    val allRemaining = remActive + remPerm
                    val resolved = dtcRepository.resolveBatch(allRemaining.map { it.code })
                    val rows = allRemaining.mapNotNull { item ->
                        val entry = resolved[item.code] ?: return@mapNotNull null
                        val badge = if (item.status == DtcStatus.PERMANENT) {
                            "PERMANENTE (Requiere ciclos manejo)"
                        } else {
                            "ACTIVO PERSISTENTE"
                        }
                        DtcUiRow(entry, badge)
                    }
                    rowAdapter.submit(rows)

                    binding.tvScanSummaryBanner.text = when {
                        remActive.isEmpty() && remPerm.isEmpty() ->
                            "Borrado verificado: 0 códigos activos y 0 permanentes."
                        remActive.isEmpty() && remPerm.isNotEmpty() ->
                            "Códigos activos borrados. Quedan ${remPerm.size} código(s) Permanente(s) (Modo 0A) que la ECU borrará sola tras varios ciclos de manejo sin falla."
                        else ->
                            "Atención: ${remActive.size} código(s) activo(s) reaparecieron de inmediato porque la falla física sigue presente."
                    }
                }
                is DtcClearResult.Failed -> {
                    binding.tvScanSummaryBanner.text = HmiUiFormatters.describeObdError(clearResult.error)
                }
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                optimizerRepository.performanceConfig.collect { cfg ->
                    HmiPerformanceBinder.bind(
                        config = cfg,
                        cards = listOf(binding.cardScannerControls),
                        buttons = listOf(
                            binding.btnScannerBack,
                            binding.btnScannerOpenConnection,
                            binding.btnClearDtcMode04,
                            binding.btnToggleCatalogSearch
                        ),
                        animatedContainers = listOf(binding.rootDtcScanner)
                    )
                }
            }
        }
    }

    private inner class DtcRowAdapter(
        private val onRowClick: (DtcUiRow) -> Unit
    ) : RecyclerView.Adapter<DtcRowAdapter.Holder>() {

        private val items = mutableListOf<DtcUiRow>()

        fun submit(newItems: List<DtcUiRow>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemDtcRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(b)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class Holder(private val b: ItemDtcRowBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(row: DtcUiRow) {
                val colorRes = when (row.entry.severity) {
                    DtcSeverity.LOW -> com.carlauncher.ui.R.color.hmi_severity_low
                    DtcSeverity.MEDIUM -> com.carlauncher.ui.R.color.hmi_severity_medium
                    DtcSeverity.HIGH -> com.carlauncher.ui.R.color.hmi_severity_high
                    DtcSeverity.CRITICAL -> com.carlauncher.ui.R.color.hmi_severity_critical
                }
                b.viewSeverityStripe.setBackgroundColor(
                    ContextCompat.getColor(b.root.context, colorRes)
                )
                b.tvRowDtcCode.text = row.entry.code
                b.tvRowDtcStatusBadge.text = row.statusBadge
                b.tvRowDtcSystem.text = row.entry.system
                b.tvRowDtcTitle.text = row.entry.titleEs
                b.itemDtcRowRoot.setOnClickListener { onRowClick(row) }
            }
        }
    }
}
