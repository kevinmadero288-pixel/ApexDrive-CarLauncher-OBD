package com.carlauncher.launcher.ui.gps

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.launcher.UnitSystem
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.launcher.databinding.ActivityGpsNavigatorBinding
import com.carlauncher.launcher.gps.AutomotiveMapInitializer
import com.carlauncher.launcher.gps.DrivingMapController
import com.carlauncher.launcher.gps.GpsLocationTracker
import com.carlauncher.launcher.gps.MexicoOfflineMapManager
import com.carlauncher.launcher.gps.MexicoStatesCatalog
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Navegador GPS Vectorial de Cabina (MapLibre GL) con soporte Offline de los 32 Estados de México,
 * búsqueda local instantánea de ciudades mexicanas, zoom +/- persistente y Modo Conducción 3D.
 */
@AndroidEntryPoint
class GpsNavigatorActivity : AppCompatActivity() {

    @Inject lateinit var gpsLocationTracker: GpsLocationTracker
    @Inject lateinit var offlineMapManager: MexicoOfflineMapManager
    @Inject lateinit var obdSessionController: ObdSessionController
    @Inject lateinit var preferencesRepository: LauncherPreferencesRepository
    @Inject lateinit var oemSystemBridge: OemSystemBridge
    @Inject lateinit var optimizerRepository: OptimizerRepository

    private lateinit var binding: ActivityGpsNavigatorBinding
    private lateinit var drivingMapController: DrivingMapController
    private var destinationLat: Double? = null
    private var destinationLon: Double? = null
    private var destinationName: String? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        gpsLocationTracker.startTracking()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AutomotiveMapInitializer.ensureInitialized(this)
        super.onCreate(savedInstanceState)
        binding = ActivityGpsNavigatorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.rootGpsNavigator)

        drivingMapController = DrivingMapController(
            container = binding.fullMapContainer,
            lifecycleOwner = this,
            savedInstanceState = savedInstanceState,
            interactive = true
        ) { following ->
            updateCenterButtonTint(following)
        }
        updateCenterButtonTint(following = true)

        val focusLat = intent.getDoubleExtra(EXTRA_FOCUS_LAT, Double.NaN)
        val focusLon = intent.getDoubleExtra(EXTRA_FOCUS_LON, Double.NaN)
        val focusLabel = intent.getStringExtra(EXTRA_FOCUS_LABEL)

        if (!focusLat.isNaN() && !focusLon.isNaN()) {
            if (!focusLabel.isNullOrBlank()) {
                applyDestination(focusLat, focusLon, focusLabel)
            }
            binding.fullMapContainer.post {
                drivingMapController.focusExternalPoint(
                    lat = focusLat,
                    lon = focusLon,
                    zoom = 11.2,
                    animationsEnabled = false
                )
            }
        }

        if (!gpsLocationTracker.hasLocationPermission()) {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }

        setupControls()
        observeTelemetry()
    }

    override fun onResume() {
        super.onResume()
        drivingMapController.syncDayNightStyle()
        gpsLocationTracker.startTracking()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::drivingMapController.isInitialized) {
            drivingMapController.onLowMemory()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::drivingMapController.isInitialized) {
            drivingMapController.onSaveInstanceState(outState)
        }
    }

    private fun updateCenterButtonTint(following: Boolean) {
        val colorRes = if (following) {
            com.carlauncher.ui.R.color.hmi_text_secondary
        } else {
            com.carlauncher.ui.R.color.hmi_accent
        }
        binding.btnCenterMyCar.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun setupControls() {
        binding.btnNavBack.setOnClickListener { finish() }
        binding.btnOpenMexicoStates.setOnClickListener {
            startActivity(Intent(this, MexicoOfflineMapsActivity::class.java))
        }
        binding.btnCenterMyCar.setOnClickListener {
            drivingMapController.recenter(optimizerRepository.performanceConfig.value.animationsEnabled)
        }
        binding.btnFullMapZoomIn.setOnClickListener {
            drivingMapController.zoomIn(optimizerRepository.performanceConfig.value.animationsEnabled)
        }
        binding.btnFullMapZoomOut.setOnClickListener {
            drivingMapController.zoomOut(optimizerRepository.performanceConfig.value.animationsEnabled)
        }
        binding.btnSearchDestination.setOnClickListener {
            showOfflineMexicoSearchDialog()
        }
        binding.btnExternalGpsApp.setOnClickListener {
            val dLat = destinationLat
            val dLon = destinationLon
            if (dLat != null && dLon != null) {
                val geoUri = Uri.parse(
                    "geo:$dLat,$dLon?q=$dLat,$dLon(${Uri.encode(destinationName ?: "Destino")})"
                )
                val geoIntent = Intent(Intent.ACTION_VIEW, geoUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { startActivity(geoIntent) }.isSuccess) return@setOnClickListener
            }
            val prefNav = preferencesRepository.oemMappings.value[OemAppSlot.PREFERRED_NAVIGATION]?.packageName
            if (!prefNav.isNullOrBlank()) {
                oemSystemBridge.launchPackage(prefNav)
            }
        }
    }

    private fun showOfflineMexicoSearchDialog() {
        val input = EditText(this).apply {
            hint = "Ej. Guadalajara, Monterrey, Culiacán, Cancún, Querétaro..."
            setPadding(36, 28, 36, 28)
        }
        AlertDialog.Builder(this)
            .setTitle("Buscar Ciudad / Destino en México (Offline)")
            .setView(input)
            .setPositiveButton("Buscar") { _, _ ->
                val q = input.text?.toString().orEmpty()
                val results = MexicoStatesCatalog.searchOfflinePlaces(q, limit = 25)
                if (results.isEmpty()) return@setPositiveButton
                val labels = results.map { "${it.displayName} (${it.stateName})" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Selecciona Destino")
                    .setItems(labels) { d2, idx ->
                        val chosen = results[idx]
                        applyDestination(
                            chosen.latitude,
                            chosen.longitude,
                            "${chosen.displayName}, ${chosen.stateName}"
                        )
                        drivingMapController.focusExternalPoint(
                            lat = chosen.latitude,
                            lon = chosen.longitude,
                            zoom = 13.0,
                            animationsEnabled = optimizerRepository.performanceConfig.value.animationsEnabled
                        )
                        d2.dismiss()
                    }
                    .show()
            }
            .setNeutralButton("Limpiar ruta") { _, _ ->
                destinationLat = null
                destinationLon = null
                destinationName = null
                binding.btnSearchDestination.text = "Buscar ciudad o destino en México (Offline)..."
                drivingMapController.clearDestination()
                drivingMapController.recenter(optimizerRepository.performanceConfig.value.animationsEnabled)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun applyDestination(lat: Double, lon: Double, label: String) {
        destinationLat = lat
        destinationLon = lon
        destinationName = label
        binding.btnSearchDestination.text = "Destino: $label"
        drivingMapController.setDestination(lat, lon)
    }

    private fun observeTelemetry() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    offlineMapManager.offlineOnlyMode.collect { offlineOnly ->
                        drivingMapController.setNetworkEnabled(!offlineOnly)
                    }
                }

                launch {
                    gpsLocationTracker.liveFix.collect { fix ->
                        val unitSystem = preferencesRepository.settings.value.unitSystem
                        val obdConnected = obdSessionController.connectionState.value is ObdConnectionState.Connected
                        val obdSpeed = if (obdConnected) {
                            obdSessionController.liveTelemetry.value?.vehicleSpeedKmh
                        } else {
                            null
                        }

                        drivingMapController.updateVehicleFix(
                            fix = fix,
                            obdSpeedKmh = obdSpeed,
                            animationsEnabled = optimizerRepository.performanceConfig.value.animationsEnabled
                        )

                        val rawSpeedKmh = when {
                            obdSpeed != null -> obdSpeed
                            fix.hasFix -> fix.speedKmh
                            else -> null
                        }

                        val unitLabel = if (unitSystem == UnitSystem.IMPERIAL) "mph" else "km/h"
                        binding.tvNavHudSpeed.text = if (rawSpeedKmh != null) {
                            val v = if (unitSystem == UnitSystem.IMPERIAL) {
                                (rawSpeedKmh * 0.621371f).roundToInt()
                            } else {
                                rawSpeedKmh
                            }
                            "$v $unitLabel"
                        } else {
                            "0 $unitLabel"
                        }

                        val altStr = fix.altitudeMeters?.let { " • $it m s.n.m." }.orEmpty()
                        val srcStr = when {
                            obdSpeed != null -> "ECU OBD"
                            fix.hasFix -> "GPS Satelital"
                            else -> "Buscando satélites..."
                        }
                        binding.tvNavHudMeta.text = "$srcStr • Rumbo ${fix.compassDirection}$altStr"
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_FOCUS_LAT = "extra_focus_lat"
        const val EXTRA_FOCUS_LON = "extra_focus_lon"
        const val EXTRA_FOCUS_LABEL = "extra_focus_label"
    }
}
