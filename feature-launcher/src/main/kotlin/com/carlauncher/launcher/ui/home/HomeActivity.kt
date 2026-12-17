package com.carlauncher.launcher.ui.home

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.view.KeyEvent
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.carlauncher.contracts.launcher.CockpitMode
import com.carlauncher.contracts.launcher.DockPosition
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.SwcAction
import com.carlauncher.contracts.launcher.ThemeMode
import com.carlauncher.contracts.launcher.UnitSystem
import com.carlauncher.contracts.navigation.GpsLiveFix
import com.carlauncher.contracts.obd.AdapterCompatibilityMode
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.launcher.R
import com.carlauncher.launcher.databinding.ActivityHomeBinding
import com.carlauncher.launcher.gps.AutomotiveMapInitializer
import com.carlauncher.launcher.theme.ThemeController
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import com.carlauncher.launcher.ui.drawer.AppDrawerActivity
import com.carlauncher.launcher.ui.drawer.OemAppPickerDialog
import com.carlauncher.launcher.ui.dtc.DtcScannerActivity
import com.carlauncher.launcher.ui.gps.GpsNavigatorActivity
import com.carlauncher.launcher.ui.gps.MexicoOfflineMapsActivity
import com.carlauncher.launcher.ui.obd.ObdConnectActivity
import com.carlauncher.launcher.ui.onboarding.OnboardingActivity
import com.carlauncher.ui.HmiPerformanceBinder
import com.carlauncher.ui.navigation.HomeNavigationHost
import com.carlauncher.ui.touch.CompositeTouchDelegate
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Marker
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Cabina Principal Premium M2 (v2.0):
 * - Botón intercambiable en vivo: Vista MAPA Protagonista (Tesla/BMW) <-> Vista SPORT Gauges (Porsche PCM).
 * - Portada automática de álbum (Spotify / YouTube Music / descarga online con caché offline).
 * - Mapa GPS fluido integrado con soporte para descarga de los 32 Estados de México.
 * - Velocímetro dual inteligente (prioriza ECU OBD-II y usa GPS satelital como respaldo).
 * - Cumple QA-03, QA-08 y ocultación estricta de ceros falsos.
 */
@AndroidEntryPoint
class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding
    private val viewModel: HomeViewModel by viewModels()

    private var timeTickReceiverRegistered = false
    private var onboardingAutoPromptedThisProcess = false
    private var homeCarMarker: Marker? = null
    private var albumArtDecodeJob: Job? = null
    private var currentBoundArtPath: String? = null

    private val albumBitmapLru = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private val gpsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.onLocationPermissionGranted()
    }

    private val timeTickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshClockText()
            val mode = viewModel.settings.value.themeMode
            if (mode == ThemeMode.AUTO) {
                ThemeController.applyThemeMode(ThemeMode.AUTO)
                AutomotiveMapInitializer.syncMapDayNightFilter(binding.homeMapView)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AutomotiveMapInitializer.ensureInitialized(this)
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        HmiUiFormatters.enableStickyImmersiveMode(window)

        // Inicializar mapa embebido de cabina e instrumentos deportivos en arco
        AutomotiveMapInitializer.styleMapViewForCockpit(binding.homeMapView, interactive = true)
        val initialFix = viewModel.gpsLiveFix.value
        binding.homeMapView.controller.setZoom(if (initialFix.hasFix) 15.0 else 5.8)
        binding.homeMapView.controller.setCenter(GeoPoint(initialFix.latitude, initialFix.longitude))

        binding.gaugeSpeed.configureGauge(maxVal = 220f, unit = "km/h", badge = "VELOCIDAD")
        binding.gaugeRpm.configureGauge(maxVal = 8000f, unit = "RPM", badge = "TACÓMETRO")

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // No-op intencional en CATEGORY_HOME
                }
            }
        )

        // QA-03: Garantizar targets táctiles >= 56dp en barra superior
        CompositeTouchDelegate.installMinimumTouchTargets(
            parent = binding.topBar,
            targets = listOf(
                binding.btnSwitchCockpitMode,
                binding.btnToggleDockSide,
                binding.btnToggleTheme,
                binding.btnOpenOnboarding
            ),
            minSizeDp = 56
        )

        if (!viewModel.hasLocationPermission()) {
            gpsPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }

        bindClickListeners()
        refreshClockText()
        observeState()
    }

    override fun onStart() {
        super.onStart()
        viewModel.setLivePollingActive(true)
        refreshClockText()
        registerTimeTickReceiver()
    }

    override fun onResume() {
        super.onResume()
        binding.homeMapView.onResume()
        AutomotiveMapInitializer.syncMapDayNightFilter(binding.homeMapView)
    }

    override fun onPause() {
        binding.homeMapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        unregisterTimeTickReceiver()
        viewModel.setLivePollingActive(false)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            HmiUiFormatters.enableStickyImmersiveMode(window)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> viewModel.dispatchMediaAction(SwcAction.NEXT_TRACK)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> viewModel.dispatchMediaAction(SwcAction.PREVIOUS_TRACK)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK -> viewModel.dispatchMediaAction(SwcAction.PLAY_PAUSE)
            KeyEvent.KEYCODE_CALL -> {
                openSlotWithPickerFallback(OemAppSlot.OEM_BLUETOOTH_PHONE)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun bindClickListeners() {
        binding.btnSwitchCockpitMode.setOnClickListener { viewModel.toggleCockpitMode() }
        binding.btnToggleDockSide.setOnClickListener { viewModel.toggleDockPosition() }
        binding.btnToggleTheme.setOnClickListener { viewModel.cycleThemeMode() }
        binding.btnOpenOnboarding.setOnClickListener {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }

        // Dock persistente: botón GPS abre el navegador integrado y clic largo elige app GPS externa
        binding.btnDockNav.setOnClickListener {
            startActivity(Intent(this, GpsNavigatorActivity::class.java))
        }
        binding.btnDockNav.setOnLongClickListener {
            showPickerForSlot(OemAppSlot.PREFERRED_NAVIGATION)
            true
        }

        binding.btnDockRadio.setOnClickListener { openSlotWithPickerFallback(OemAppSlot.RADIO_FM) }
        binding.btnDockRadio.setOnLongClickListener {
            showPickerForSlot(OemAppSlot.RADIO_FM)
            true
        }

        binding.btnDockPhone.setOnClickListener { openSlotWithPickerFallback(OemAppSlot.OEM_BLUETOOTH_PHONE) }
        binding.btnDockPhone.setOnLongClickListener {
            showPickerForSlot(OemAppSlot.OEM_BLUETOOTH_PHONE)
            true
        }

        binding.btnDockObd.setOnClickListener {
            startActivity(Intent(this, DtcScannerActivity::class.java))
        }
        binding.btnDockOptimizer.setOnClickListener {
            (applicationContext as? HomeNavigationHost)?.openOptimizer(this)
        }
        binding.btnDockApps.setOnClickListener {
            startActivity(Intent(this, AppDrawerActivity::class.java))
        }

        // Botones del panel Mapa / Sport
        val openNavigator = View.OnClickListener {
            startActivity(Intent(this, GpsNavigatorActivity::class.java))
        }
        val openMexicoStates = View.OnClickListener {
            startActivity(Intent(this, MexicoOfflineMapsActivity::class.java))
        }
        binding.btnOpenFullNavigator.setOnClickListener(openNavigator)
        binding.btnSportOpenMap.setOnClickListener(openNavigator)
        binding.btnOpenMexicoMaps.setOnClickListener(openMexicoStates)
        binding.btnSportMexicoStates.setOnClickListener(openMexicoStates)

        binding.btnLaunchNav.setOnClickListener {
            openSlotWithPickerFallback(OemAppSlot.PREFERRED_NAVIGATION)
        }
        binding.btnLaunchNav.setOnLongClickListener {
            showPickerForSlot(OemAppSlot.PREFERRED_NAVIGATION)
            true
        }

        // Multimedia
        binding.btnMediaPrev.setOnClickListener { viewModel.dispatchMediaAction(SwcAction.PREVIOUS_TRACK) }
        binding.btnMediaPlayPause.setOnClickListener { viewModel.dispatchMediaAction(SwcAction.PLAY_PAUSE) }
        binding.btnMediaNext.setOnClickListener { viewModel.dispatchMediaAction(SwcAction.NEXT_TRACK) }
        binding.btnOpenMusicApp.setOnClickListener {
            openSlotWithPickerFallback(OemAppSlot.PREFERRED_MUSIC)
        }
        binding.btnOpenMusicApp.setOnLongClickListener {
            showPickerForSlot(OemAppSlot.PREFERRED_MUSIC)
            true
        }
        binding.ivAlbumCover.setOnClickListener {
            openSlotWithPickerFallback(OemAppSlot.PREFERRED_MUSIC)
        }
        binding.btnGrantMediaPerm.setOnClickListener {
            viewModel.openNotificationListenerSettings()
        }

        // OBD
        binding.btnOpenObdConnect.setOnClickListener {
            startActivity(Intent(this, ObdConnectActivity::class.java))
        }
        binding.btnOpenDtcScanner.setOnClickListener {
            startActivity(Intent(this, DtcScannerActivity::class.java))
        }
    }

    private fun openSlotWithPickerFallback(slot: OemAppSlot) {
        viewModel.launchOrPickOemSlot(slot) { targetSlot, apps ->
            OemAppPickerDialog.show(this, targetSlot, apps) { chosen ->
                viewModel.assignOemSlot(targetSlot, chosen)
            }
        }
    }

    private fun showPickerForSlot(slot: OemAppSlot) {
        val apps = viewModel.installedApps.value
        OemAppPickerDialog.show(this, slot, apps) { chosen ->
            viewModel.assignOemSlot(slot, chosen)
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.performanceConfig.collect { config ->
                        binding.gaugeSpeed.setAnimationsEnabled(config.animationsEnabled)
                        binding.gaugeRpm.setAnimationsEnabled(config.animationsEnabled)
                        HmiPerformanceBinder.bind(
                            config = config,
                            cards = listOf(binding.cardNavSpeed, binding.cardMedia, binding.cardObd),
                            buttons = listOf(
                                binding.btnToggleDockSide,
                                binding.btnToggleTheme,
                                binding.btnOpenOnboarding,
                                binding.btnLaunchNav,
                                binding.btnMediaPrev,
                                binding.btnMediaPlayPause,
                                binding.btnMediaNext,
                                binding.btnOpenMusicApp,
                                binding.btnOpenObdConnect,
                                binding.btnOpenDtcScanner,
                                binding.btnDockNav,
                                binding.btnDockRadio,
                                binding.btnDockPhone,
                                binding.btnDockObd,
                                binding.btnDockOptimizer,
                                binding.btnDockApps
                            ),
                            animatedContainers = listOf(binding.dashboardContent)
                        )
                    }
                }

                launch {
                    viewModel.offlineOnlyMaps.collect { offlineOnly ->
                        binding.homeMapView.setUseDataConnection(!offlineOnly)
                    }
                }

                launch {
                    viewModel.settings.collect { settings ->
                        ThemeController.applyThemeMode(settings.themeMode)
                        AutomotiveMapInitializer.syncMapDayNightFilter(binding.homeMapView)
                        applyLandscapeDockMirroring(settings.dockPosition)
                        applyCockpitMode(settings.cockpitMode)

                        binding.btnToggleDockSide.setText(
                            if (settings.dockPosition == DockPosition.LEFT) {
                                R.string.launcher_dock_toggle_l
                            } else {
                                R.string.launcher_dock_toggle_r
                            }
                        )
                        val isImperial = settings.unitSystem == UnitSystem.IMPERIAL
                        binding.tvSpeedUnit.text = if (isImperial) "mph" else "km/h"
                        binding.gaugeSpeed.configureGauge(
                            maxVal = if (isImperial) 140f else 220f,
                            unit = if (isImperial) "mph" else "km/h",
                            badge = "VELOCIDAD"
                        )
                        refreshUnifiedSpeedAndGauges()

                        if (!settings.onboardingCompleted && !onboardingAutoPromptedThisProcess) {
                            onboardingAutoPromptedThisProcess = true
                            startActivity(Intent(this@HomeActivity, OnboardingActivity::class.java))
                        }
                    }
                }

                launch {
                    viewModel.oemMappings.collect { mappings ->
                        val navLabel = mappings[OemAppSlot.PREFERRED_NAVIGATION]?.displayLabel
                        binding.tvNavAppSubtitle.text = if (!navLabel.isNullOrBlank()) {
                            "GPS México Offline • Ext: $navLabel"
                        } else {
                            "GPS México Offline (32 Estados)"
                        }
                    }
                }

                launch {
                    viewModel.mediaPlaybackState.collect { media ->
                        binding.tvMediaTitle.text = media.title ?: "Multimedia Premium (SWC)"
                        val subtitle = listOfNotNull(
                            media.artist?.takeIf { it.isNotBlank() },
                            media.album?.takeIf { it.isNotBlank() }
                        ).joinToString(" • ").ifBlank {
                            media.sourcePackage ?: "Portadas automáticas Spotify / Audio"
                        }
                        binding.tvMediaArtist.text = subtitle

                        binding.btnMediaPlayPause.setImageResource(
                            if (media.isPlaying) {
                                com.carlauncher.ui.R.drawable.ic_hmi_pause
                            } else {
                                com.carlauncher.ui.R.drawable.ic_hmi_play
                            }
                        )
                        binding.btnGrantMediaPerm.visibility =
                            if (!media.permissionGranted && !media.hasActiveSession) {
                                View.VISIBLE
                            } else {
                                View.GONE
                            }

                        bindAlbumCoverAsync(media.albumArtFilePath)
                    }
                }

                launch {
                    viewModel.obdConnectionState.collect { state ->
                        renderObdConnectionState(state)
                        refreshUnifiedSpeedAndGauges()
                    }
                }

                launch {
                    viewModel.liveTelemetry.collect {
                        refreshUnifiedSpeedAndGauges()
                    }
                }

                launch {
                    viewModel.gpsLiveFix.collect { fix ->
                        updateEmbeddedMapFromGps(fix)
                        refreshUnifiedSpeedAndGauges()
                    }
                }
            }
        }
    }

    private fun applyCockpitMode(mode: CockpitMode) {
        val isMap = mode == CockpitMode.MAP_PROTAGONIST
        binding.panelMapProtagonist.visibility = if (isMap) View.VISIBLE else View.GONE
        binding.panelSportGauges.visibility = if (isMap) View.GONE else View.VISIBLE
        binding.btnSwitchCockpitMode.text = if (isMap) "Vista: MAPA ⇄" else "Vista: SPORT ⇄"
    }

    private fun bindAlbumCoverAsync(artPath: String?) {
        if (artPath.isNullOrBlank()) {
            currentBoundArtPath = null
            albumArtDecodeJob?.cancel()
            binding.ivAlbumCover.setImageResource(com.carlauncher.ui.R.drawable.ic_hmi_music_placeholder)
            return
        }
        if (artPath == currentBoundArtPath) return
        currentBoundArtPath = artPath

        val cached = albumBitmapLru.get(artPath)
        if (cached != null) {
            binding.ivAlbumCover.setImageBitmap(cached)
            return
        }

        albumArtDecodeJob?.cancel()
        albumArtDecodeJob = lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(artPath)
                    if (f.exists() && f.canRead()) BitmapFactory.decodeFile(f.absolutePath) else null
                }.getOrNull()
            }
            if (currentBoundArtPath == artPath) {
                if (decoded != null) {
                    albumBitmapLru.put(artPath, decoded)
                    binding.ivAlbumCover.setImageBitmap(decoded)
                } else {
                    binding.ivAlbumCover.setImageResource(com.carlauncher.ui.R.drawable.ic_hmi_music_placeholder)
                }
            }
        }
    }

    private fun updateEmbeddedMapFromGps(fix: GpsLiveFix) {
        val altPart = fix.altitudeMeters?.let { " • ${it}m" }.orEmpty()
        binding.tvCompassAltPill.text = if (fix.hasFix) {
            "${fix.compassDirection}$altPart"
        } else {
            "GPS MX"
        }

        val pt = GeoPoint(fix.latitude, fix.longitude)
        if (homeCarMarker == null) {
            homeCarMarker = Marker(binding.homeMapView).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = ContextCompat.getDrawable(
                    this@HomeActivity,
                    com.carlauncher.ui.R.drawable.ic_hmi_nav
                )
                title = "Mi Auto"
            }
            binding.homeMapView.overlays.add(homeCarMarker)
        }
        homeCarMarker?.position = pt
        homeCarMarker?.rotation = -(fix.bearingDegrees ?: 0f)

        if (fix.hasFix) {
            if (binding.homeMapView.zoomLevelDouble < 13.0) {
                binding.homeMapView.controller.setZoom(15.2)
            }
            binding.homeMapView.controller.setCenter(pt)
        }
        binding.homeMapView.invalidate()
    }

    /**
     * Unifica velocidad ECU OBD-II (prioridad 1) con velocidad GPS satelital (prioridad 2),
     * garantizando cero lecturas falsas cuando ambos están inactivos.
     */
    private fun refreshUnifiedSpeedAndGauges() {
        val state = viewModel.obdConnectionState.value
        val telemetry = viewModel.liveTelemetry.value
        val gps = viewModel.gpsLiveFix.value
        val unitSystem = viewModel.settings.value.unitSystem
        val isImperial = unitSystem == UnitSystem.IMPERIAL
        val unitStr = if (isImperial) "mph" else "km/h"

        val obdConnected = state is ObdConnectionState.Connected
        val obdSpeedKmh = if (obdConnected) telemetry?.vehicleSpeedKmh else null

        val (rawSpeedKmh, sourceLabel) = when {
            obdSpeedKmh != null -> obdSpeedKmh to "ECU OBD"
            gps.hasFix -> gps.speedKmh to "GPS SAT"
            else -> null to "SIN SEÑAL"
        }

        if (rawSpeedKmh != null) {
            val converted = if (isImperial) (rawSpeedKmh * 0.621371f).roundToInt() else rawSpeedKmh
            binding.tvSpeedValue.text = converted.toString()
            binding.tvSpeedSourceBadge.text = sourceLabel
            binding.gaugeSpeed.updateReading(converted.toFloat(), badge = sourceLabel, unit = unitStr)
        } else {
            binding.tvSpeedValue.text = "--"
            binding.tvSpeedSourceBadge.text = "EN ESPERA"
            binding.gaugeSpeed.updateReading(null, badge = "VELOCIDAD", unit = unitStr)
        }

        // Tacómetro y telemetría de motor
        if (!obdConnected) {
            binding.gaugeRpm.updateReading(null, badge = "TACÓMETRO OBD", unit = "RPM")
            binding.rowObdLiveMetrics.visibility = View.GONE
            return
        }

        val rpm = telemetry?.rpm
        binding.gaugeRpm.updateReading(rpm?.toFloat(), badge = "MOTOR ECU", unit = "RPM")

        binding.rowObdLiveMetrics.visibility = View.VISIBLE
        binding.tvObdDisconnectedHint.visibility = View.GONE
        binding.tvMetricRpm.text = if (rpm != null) "$rpm RPM" else "-- RPM"

        val coolantC = telemetry?.coolantTempCelsius
        binding.tvMetricCoolant.text = if (coolantC != null) {
            if (isImperial) "${((coolantC * 9f / 5f) + 32f).roundToInt()} °F" else "$coolantC °C"
        } else {
            "-- °C"
        }

        val voltage = telemetry?.batteryVoltage
        binding.tvMetricVoltage.text = if (voltage != null) {
            String.format(Locale.US, "%.1f V", voltage)
        } else {
            "--.- V"
        }

        when (telemetry?.milOn) {
            true -> {
                val count = telemetry.storedDtcCount ?: 1
                binding.tvMilBadge.text = "ALERTA CHECK ENGINE ACTIVA ($count código(s))"
                binding.tvMilBadge.setTextColor(
                    ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_severity_critical)
                )
            }
            false -> {
                binding.tvMilBadge.text = "Motor OK • Sin alerta Check Engine"
                binding.tvMilBadge.setTextColor(
                    ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_status_ok)
                )
            }
            null -> {
                binding.tvMilBadge.text = "Leyendo estado Check Engine..."
                binding.tvMilBadge.setTextColor(
                    ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_text_secondary)
                )
            }
        }
    }

    private fun renderObdConnectionState(state: ObdConnectionState) {
        when (state) {
            ObdConnectionState.Disconnected -> {
                binding.tvObdStatusPill.text = "OBD: Desconectado"
                binding.tvObdHeadline.text = "Motor OBD-II • Sin conexión"
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.rowObdLiveMetrics.visibility = View.GONE
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            ObdConnectionState.ConnectingAdapter -> {
                binding.tvObdStatusPill.text = "OBD: Conectando..."
                binding.tvObdHeadline.text = "Fase 1/2: Enlazando ELM327..."
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.rowObdLiveMetrics.visibility = View.GONE
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            ObdConnectionState.InitializingEcu -> {
                binding.tvObdStatusPill.text = "OBD: Negociando ECU..."
                binding.tvObdHeadline.text = "Fase 2/2: Protocolo ECU..."
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.rowObdLiveMetrics.visibility = View.GONE
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            is ObdConnectionState.Reconnecting -> {
                binding.tvObdStatusPill.text =
                    "OBD: Reconectando (${state.attempt}/${state.maxAttempts})"
                binding.tvObdHeadline.text =
                    "Reconectando ${state.adapter.displayName} (${state.attempt}/${state.maxAttempts})"
                binding.rowObdLiveMetrics.visibility = View.GONE
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            is ObdConnectionState.Connected -> {
                binding.tvObdStatusPill.text = "OBD: ${state.adapter.displayName}"
                binding.tvObdHeadline.text = "ECU Conectada (${state.protocolName})"
                binding.tvCloneV21Badge.visibility =
                    if (state.compatibilityMode == AdapterCompatibilityMode.BASIC_CLONE_V21) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                binding.rowObdLiveMetrics.visibility = View.VISIBLE
                binding.tvObdDisconnectedHint.visibility = View.GONE
            }
            is ObdConnectionState.Error -> {
                binding.tvObdStatusPill.text = "OBD: Atención"
                binding.tvObdHeadline.text = HmiUiFormatters.describeObdError(state.error)
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.rowObdLiveMetrics.visibility = View.GONE
                binding.tvObdDisconnectedHint.visibility = View.GONE
            }
        }
    }

    private fun applyLandscapeDockMirroring(position: DockPosition) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!isLandscape) return

        val set = ConstraintSet()
        set.clone(binding.rootHome)
        set.clear(R.id.dockContainer, ConstraintSet.START)
        set.clear(R.id.dockContainer, ConstraintSet.END)
        set.clear(R.id.dashboardContent, ConstraintSet.START)
        set.clear(R.id.dashboardContent, ConstraintSet.END)

        if (position == DockPosition.LEFT) {
            set.connect(R.id.dockContainer, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            set.connect(R.id.dashboardContent, ConstraintSet.START, R.id.dockContainer, ConstraintSet.END)
            set.connect(R.id.dashboardContent, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        } else {
            set.connect(R.id.dockContainer, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            set.connect(R.id.dashboardContent, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            set.connect(R.id.dashboardContent, ConstraintSet.END, R.id.dockContainer, ConstraintSet.START)
        }
        set.applyTo(binding.rootHome)
    }

    private fun refreshClockText() {
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        binding.tvClock.text = formatter.format(Date())
    }

    private fun registerTimeTickReceiver() {
        if (timeTickReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(timeTickReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ContextCompat.registerReceiver(
                    this,
                    timeTickReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }
            timeTickReceiverRegistered = true
        } catch (_: Throwable) {
            try {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(timeTickReceiver, filter)
                timeTickReceiverRegistered = true
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterTimeTickReceiver() {
        if (!timeTickReceiverRegistered) return
        timeTickReceiverRegistered = false
        try {
            unregisterReceiver(timeTickReceiver)
        } catch (_: Throwable) {
        }
    }
}
