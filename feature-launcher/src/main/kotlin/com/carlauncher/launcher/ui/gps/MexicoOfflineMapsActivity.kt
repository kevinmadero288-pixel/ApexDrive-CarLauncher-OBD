package com.carlauncher.launcher.ui.gps

import android.content.Intent
import android.os.Bundle
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.carlauncher.contracts.navigation.MexicoStateMapInfo
import com.carlauncher.contracts.navigation.StateDownloadStatus
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.launcher.databinding.ActivityMexicoOfflineMapsBinding
import com.carlauncher.launcher.databinding.ItemMexicoStateBinding
import com.carlauncher.launcher.gps.MexicoOfflineMapManager
import com.carlauncher.launcher.gps.MexicoStatesCatalog
import com.carlauncher.ui.HmiPerformanceBinder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Gestor de Mapas Offline de los 32 Estados de la República Mexicana.
 * Permite descargar cualquier estado completo (red carretera + ciudades principales)
 * para navegar sin gastar datos móviles en el estéreo.
 */
@AndroidEntryPoint
class MexicoOfflineMapsActivity : AppCompatActivity() {

    @Inject lateinit var offlineMapManager: MexicoOfflineMapManager
    @Inject lateinit var optimizerRepository: OptimizerRepository

    private lateinit var binding: ActivityMexicoOfflineMapsBinding
    private lateinit var stateAdapter: StateListAdapter
    private var allStates: List<MexicoStateMapInfo> = emptyList()
    private var filterQuery: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMexicoOfflineMapsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.root)

        stateAdapter = StateListAdapter(
            onPrimaryAction = { item ->
                when (item.status) {
                    StateDownloadStatus.NOT_DOWNLOADED, StateDownloadStatus.ERROR ->
                        offlineMapManager.startStateDownload(item.region.id)
                    StateDownloadStatus.DOWNLOADING, StateDownloadStatus.DOWNLOADED ->
                        offlineMapManager.cancelOrRemoveState(item.region.id)
                }
            },
            onViewOnMap = { item ->
                startActivity(
                    Intent(this, GpsNavigatorActivity::class.java)
                        .putExtra(GpsNavigatorActivity.EXTRA_FOCUS_LAT, item.region.centerLat)
                        .putExtra(GpsNavigatorActivity.EXTRA_FOCUS_LON, item.region.centerLon)
                        .putExtra(GpsNavigatorActivity.EXTRA_FOCUS_LABEL, item.region.name)
                )
            }
        )

        binding.rvMexicoStates.layoutManager = LinearLayoutManager(this)
        binding.rvMexicoStates.adapter = stateAdapter

        binding.btnMexicoBack.setOnClickListener { finish() }
        binding.btnToggleOfflineOnly.setOnClickListener {
            offlineMapManager.setOfflineOnlyMode(!offlineMapManager.offlineOnlyMode.value)
        }

        binding.etSearchMexicoState.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                filterQuery = s?.toString().orEmpty()
                applyFilter()
            }
        })

        observeState()
    }

    private fun applyFilter() {
        val matchingIds = MexicoStatesCatalog.searchStates(filterQuery).map { it.id }.toSet()
        stateAdapter.submit(allStates.filter { it.region.id in matchingIds })
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    optimizerRepository.performanceConfig.collect { cfg ->
                        HmiPerformanceBinder.bind(
                            config = cfg,
                            buttons = listOf(binding.btnMexicoBack, binding.btnToggleOfflineOnly),
                            animatedContainers = listOf(binding.rootMexicoMaps)
                        )
                    }
                }

                launch {
                    offlineMapManager.offlineOnlyMode.collect { offlineOnly ->
                        binding.btnToggleOfflineOnly.text =
                            if (offlineOnly) "Modo: 100% Offline" else "Modo: Híbrido Caché"
                    }
                }

                launch {
                    offlineMapManager.statesFlow.collect { list ->
                        allStates = list
                        val downloadedCount = list.count { it.status == StateDownloadStatus.DOWNLOADED }
                        binding.tvDownloadedSummary.text =
                            "$downloadedCount de 32 estados descargados en memoria interna • Cartografía Vectorial MapLibre • Calles nítidas en cualquier zoom"
                        applyFilter()
                    }
                }
            }
        }
    }

    private inner class StateListAdapter(
        private val onPrimaryAction: (MexicoStateMapInfo) -> Unit,
        private val onViewOnMap: (MexicoStateMapInfo) -> Unit
    ) : RecyclerView.Adapter<StateListAdapter.Holder>() {

        private val items = mutableListOf<MexicoStateMapInfo>()

        fun submit(newItems: List<MexicoStateMapInfo>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemMexicoStateBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(b)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class Holder(private val b: ItemMexicoStateBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(info: MexicoStateMapInfo) {
                val ctx = b.root.context
                b.tvStateName.text = info.region.name
                val cities = info.region.majorCities.joinToString(", ") { it.name }
                b.tvStateCities.text = "Capital: ${info.region.capital} • Ciudades: $cities"

                when (info.status) {
                    StateDownloadStatus.NOT_DOWNLOADED -> {
                        b.tvStateStatusBadge.text = "~${info.region.estimatedSizeMb} MB"
                        b.tvStateStatusBadge.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_text_muted)
                        )
                        b.btnStateDownloadAction.text = "Descargar Estado"
                        b.btnStateDownloadAction.setBackgroundResource(
                            com.carlauncher.ui.R.drawable.bg_hmi_accent_button
                        )
                        b.btnStateDownloadAction.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_accent_on)
                        )
                    }
                    StateDownloadStatus.DOWNLOADING -> {
                        b.tvStateStatusBadge.text = "Descargando ${info.progressPercent}%"
                        b.tvStateStatusBadge.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_accent)
                        )
                        b.btnStateDownloadAction.text = "Cancelar (${info.progressPercent}%)"
                        b.btnStateDownloadAction.setBackgroundResource(
                            com.carlauncher.ui.R.drawable.bg_hmi_button_performance
                        )
                        b.btnStateDownloadAction.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_severity_medium)
                        )
                    }
                    StateDownloadStatus.DOWNLOADED -> {
                        b.tvStateStatusBadge.text = "✓ LISTO OFFLINE"
                        b.tvStateStatusBadge.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_status_ok)
                        )
                        b.btnStateDownloadAction.text = "Borrar Mapa"
                        b.btnStateDownloadAction.setBackgroundResource(
                            com.carlauncher.ui.R.drawable.bg_hmi_button_performance
                        )
                        b.btnStateDownloadAction.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_text_secondary)
                        )
                    }
                    StateDownloadStatus.ERROR -> {
                        b.tvStateStatusBadge.text = "Sin red • Reintentar"
                        b.tvStateStatusBadge.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_severity_high)
                        )
                        b.btnStateDownloadAction.text = "Reintentar"
                        b.btnStateDownloadAction.setBackgroundResource(
                            com.carlauncher.ui.R.drawable.bg_hmi_accent_button
                        )
                        b.btnStateDownloadAction.setTextColor(
                            ContextCompat.getColor(ctx, com.carlauncher.ui.R.color.hmi_accent_on)
                        )
                    }
                }

                b.btnStateDownloadAction.setOnClickListener { onPrimaryAction(info) }
                b.btnViewStateOnMap.setOnClickListener { onViewOnMap(info) }
            }
        }
    }
}
