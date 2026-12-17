package com.carlauncher.launcher.ui.gps

import android.Manifest
import android.content.Intent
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
import com.carlauncher.launcher.databinding.ActivityGpsNavigatorBinding
import com.carlauncher.launcher.gps.AutomotiveMapInitializer
import com.carlauncher.launcher.gps.GpsLocationTracker
import com.carlauncher.launcher.gps.MexicoOfflineMapManager
import com.carlauncher.launcher.gps.MexicoStatesCatalog
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Navegador GPS Integrado de Cabina con soporte Offline por Estado de México,
 * búsqueda local instantánea de ciudades mexicanas y velocímetro dual OBD/GPS.
 */
@AndroidEntryPoint
class GpsNavigatorActivity : AppCompatActivity() {

    @Inject lateinit var gpsLocationTracker: GpsLocationTracker
    @Inject lateinit var offlineMapManager: MexicoOfflineMapManager
    @Inject lateinit var obdSessionController: ObdSessionController
    @Inject lateinit var preferencesRepository: LauncherPreferencesRepository
    @Inject lateinit var oemSystemBridge: OemSystemBridge

    private lateinit var binding: ActivityGpsNavigatorBinding
    private var vehicleMarker: Marker? = null
    private var destinationMarker: Marker? = null
    private var routeLine: Polyline? = null
    private var followVehicle: Boolean = true
    private var destinationPoint: GeoPoint? = null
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

        AutomotiveMapInitializer.styleMapViewForCockpit(binding.fullMapView, interactive = true)

        val focusLat = intent.getDoubleExtra(EXTRA_FOCUS_LAT, Double.NaN)
        val focusLon = intent.getDoubleExtra(EXTRA_FOCUS_LON, Double.NaN)
        val focusLabel = intent.getStringExtra(EXTRA_FOCUS_LABEL)

        if (!focusLat.isNaN() && !focusLon.isNaN()) {
            followVehicle = false
            val target = GeoPoint(focusLat, focusLon)
            binding.fullMapView.controller.setZoom(11.0)
            binding.fullMapView.controller.setCenter(target)
            if (!focusLabel.isNullOrBlank()) {
                setDestination(target, focusLabel)
            }
        } else {
            val current = gpsLocationTracker.liveFix.value
            binding.fullMapView.controller.setZoom(if (current.hasFix) 15.5 else 6.2)
            binding.fullMapView.controller.setCenter(GeoPoint(current.latitude, current.longitude))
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
        binding.fullMapView.onResume()
        AutomotiveMapInitializer.syncMapDayNightFilter(binding.fullMapView)
        gpsLocationTracker.startTracking()
    }

    override fun onPause() {
        binding.fullMapView.onPause()
        super.onPause()
    }

    private fun setupControls() {
        binding.btnNavBack.setOnClickListener { finish() }
        binding.btnOpenMexicoStates.setOnClickListener {
            startActivity(Intent(this, MexicoOfflineMapsActivity::class.java))
        }
        binding.btnCenterMyCar.setOnClickListener {
            followVehicle = true
            val fix = gpsLocationTracker.liveFix.value
            binding.fullMapView.controller.animateTo(GeoPoint(fix.latitude, fix.longitude), 15.5, 400L)
        }
        binding.btnSearchDestination.setOnClickListener {
            showOfflineMexicoSearchDialog()
        }
        binding.btnExternalGpsApp.setOnClickListener {
            val dest = destinationPoint
            if (dest != null) {
                val geoUri = Uri.parse("geo:${dest.latitude},${dest.longitude}?q=${dest.latitude},${dest.longitude}(${Uri.encode(destinationName ?: "Destino")})")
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
            hint = "Ej. Guadalajara, Monterrey, Cancún, Toluca, Querétaro..."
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
                        followVehicle = false
                        val pt = GeoPoint(chosen.latitude, chosen.longitude)
                        setDestination(pt, "${chosen.displayName}, ${chosen.stateName}")
                        binding.fullMapView.controller.animateTo(pt, 13.0, 500L)
                        d2.dismiss()
                    }
                    .show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun setDestination(point: GeoPoint, label: String) {
        destinationPoint = point
        destinationName = label
        binding.btnSearchDestination.text = "Destino: $label"

        if (destinationMarker == null) {
            destinationMarker = Marker(binding.fullMapView).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            binding.fullMapView.overlays.add(destinationMarker)
        }
        destinationMarker?.position = point
        destinationMarker?.title = label
        updateRouteLine()
        binding.fullMapView.invalidate()
    }

    private fun updateRouteLine() {
        val dest = destinationPoint ?: return
        val fix = gpsLocationTracker.liveFix.value
        val start = GeoPoint(fix.latitude, fix.longitude)
        if (routeLine == null) {
            routeLine = Polyline(binding.fullMapView).apply {
                outlinePaint.color = ContextCompat.getColor(
                    this@GpsNavigatorActivity,
                    com.carlauncher.ui.R.color.hmi_accent
                )
                outlinePaint.strokeWidth = 8f
            }
            binding.fullMapView.overlays.add(0, routeLine)
        }
        routeLine?.setPoints(listOf(start, dest))
    }

    private fun observeTelemetry() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    offlineMapManager.offlineOnlyMode.collect { offlineOnly ->
                        binding.fullMapView.setUseDataConnection(!offlineOnly)
                    }
                }

                launch {
                    gpsLocationTracker.liveFix.collect { fix ->
                        val pos = GeoPoint(fix.latitude, fix.longitude)
                        if (vehicleMarker == null) {
                            vehicleMarker = Marker(binding.fullMapView).apply {
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                icon = ContextCompat.getDrawable(
                                    this@GpsNavigatorActivity,
                                    com.carlauncher.ui.R.drawable.ic_hmi_nav
                                )
                                title = "Mi Vehículo"
                            }
                            binding.fullMapView.overlays.add(vehicleMarker)
                        }
                        vehicleMarker?.position = pos
                        vehicleMarker?.rotation = -(fix.bearingDegrees ?: 0f)

                        if (followVehicle && fix.hasFix) {
                            binding.fullMapView.controller.setCenter(pos)
                        }
                        updateRouteLine()
                        binding.fullMapView.invalidate()

                        val unitSystem = preferencesRepository.settings.value.unitSystem
                        val obdConnected = obdSessionController.connectionState.value is ObdConnectionState.Connected
                        val obdSpeed = obdSessionController.liveTelemetry.value?.vehicleSpeedKmh
                        val rawSpeedKmh = if (obdConnected && obdSpeed != null) {
                            obdSpeed
                        } else if (fix.hasFix) {
                            fix.speedKmh
                        } else {
                            null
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
                            "-- $unitLabel"
                        }

                        val altStr = fix.altitudeMeters?.let { " • $it m s.n.m." }.orEmpty()
                        val srcStr = if (obdConnected && obdSpeed != null) "ECU OBD" else if (fix.hasFix) "GPS Satelital" else "Buscando satélites..."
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
