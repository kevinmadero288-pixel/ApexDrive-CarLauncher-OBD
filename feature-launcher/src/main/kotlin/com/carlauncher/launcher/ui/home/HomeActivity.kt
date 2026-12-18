package com.carlauncher.launcher.ui.home

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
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
import com.carlauncher.contracts.obd.ObdDiagnosticSnapshot
import com.carlauncher.launcher.R
import com.carlauncher.launcher.databinding.ActivityHomeBinding
import com.carlauncher.launcher.gps.AutomotiveMapInitializer
import com.carlauncher.launcher.gps.DrivingMapController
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Cabina Principal Automotriz M2 (v2.1 — Motor Vectorial MapLibre GL + Cockpit OEM):
 * - Mapa vectorial 3D ligero con zoom equilibrado (14.8), controles +/- persistentes y 0 crashes.
 * - Alternancia instantánea Vista MAPA <-> Vista SPORT (instrumentos Porsche PCM con numeración radial).
 * - Widget multimedia protagonista con carátula grande redondeada, badge de app activa y Ambient Glow.
 * - Tablero deportivo OBD-II permanente de 3 columnas (RPM, Temperatura, Batería) + conexión en 1 toque.
 */
@AndroidEntryPoint
class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding
    private val viewModel: HomeViewModel by viewModels()

    private var timeTickReceiverRegistered = false
    private var onboardingAutoPromptedThisProcess = false
    private lateinit var drivingMapController: DrivingMapController
    private var albumArtDecodeJob: Job? = null
    private var currentBoundArtPath: String? = null

    private val albumGlowColors = HashMap<String, Int>()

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
                drivingMapController.syncDayNightStyle()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AutomotiveMapInitializer.ensureInitialized(this)
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.rootHome)

        binding.btnDockHome.isSelected = true

        // Inicializar mapa vectorial MapLibre GL en TextureView (sin crashes de SurfaceView ni Marker nulo)
        drivingMapController = DrivingMapController(
            container = binding.homeMapContainer,
            lifecycleOwner = this,
            savedInstanceState = savedInstanceState,
            interactive = true
        ) { following ->
            updateRecenterButtonTint(following)
        }
        updateRecenterButtonTint(following = true)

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
                binding.tvObdStatusPill,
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

    override fun onStop() {
        unregisterTimeTickReceiver()
        viewModel.setLivePollingActive(false)
        super.onStop()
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

    private fun updateRecenterButtonTint(following: Boolean) {
        val colorRes = if (following) {
            com.carlauncher.ui.R.color.hmi_text_secondary
        } else {
            com.carlauncher.ui.R.color.hmi_accent
        }
        binding.btnRecenterHomeMap.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun bindClickListeners() {
        binding.btnSwitchCockpitMode.setOnClickListener { viewModel.toggleCockpitMode() }
        binding.btnToggleDockSide.setOnClickListener { viewModel.toggleDockPosition() }
        binding.btnToggleTheme.setOnClickListener { viewModel.cycleThemeMode() }
        binding.btnOpenOnboarding.setOnClickListener {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
        binding.tvObdStatusPill.setOnClickListener {
            startActivity(Intent(this, ObdConnectActivity::class.java))
        }

        // Dock lateral minimalista
        binding.btnDockHome.setOnClickListener {
            if (viewModel.settings.value.cockpitMode != CockpitMode.MAP_PROTAGONIST) {
                viewModel.toggleCockpitMode()
            } else {
                drivingMapController.recenter(viewModel.performanceConfig.value.animationsEnabled)
            }
        }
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

        // Controles del Mapa Vectorial + Zoom +/- persistente
        val openNavigator = View.OnClickListener {
            startActivity(Intent(this, GpsNavigatorActivity::class.java))
        }
        val openMexicoStates = View.OnClickListener {
            startActivity(Intent(this, MexicoOfflineMapsActivity::class.java))
        }
        binding.btnRecenterHomeMap.setOnClickListener {
            drivingMapController.recenter(viewModel.performanceConfig.value.animationsEnabled)
        }
        binding.btnMapZoomIn.setOnClickListener {
            drivingMapController.zoomIn(viewModel.performanceConfig.value.animationsEnabled)
        }
        binding.btnMapZoomOut.setOnClickListener {
            drivingMapController.zoomOut(viewModel.performanceConfig.value.animationsEnabled)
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

        // Multimedia: portada o badge abren app de música; pulsación larga elige app preferida
        binding.btnMediaPrev.setOnClickListener { viewModel.dispatchMediaAction(SwcAction.PREVIOUS_TRACK) }
        binding.btnMediaPlayPause.setOnClickListener { viewModel.dispatchMediaAction(SwcAction.PLAY_PAUSE) }
        binding.btnMediaNext.setOnClickListener { viewModel.dispatchMediaAction(SwcAction.NEXT_TRACK) }

        val openMusic = View.OnClickListener {
            openSlotWithPickerFallback(OemAppSlot.PREFERRED_MUSIC)
        }
        val pickMusic = View.OnLongClickListener {
            showPickerForSlot(OemAppSlot.PREFERRED_MUSIC)
            true
        }
        binding.cardAlbumFrame.setOnClickListener(openMusic)
        binding.cardAlbumFrame.setOnLongClickListener(pickMusic)
        binding.ivAlbumCover.setOnClickListener(openMusic)
        binding.ivAlbumCover.setOnLongClickListener(pickMusic)
        binding.tvMediaSourceBadge.setOnClickListener(openMusic)
        binding.tvMediaSourceBadge.setOnLongClickListener(pickMusic)

        binding.btnGrantMediaPerm.setOnClickListener {
            viewModel.openNotificationListenerSettings()
        }

        // OBD
        binding.btnObdQuickConnect.setOnClickListener {
            startActivity(Intent(this, ObdConnectActivity::class.java))
        }
        binding.btnObdMenu.setOnClickListener { showObdMenuDialog() }
    }

    private fun showObdMenuDialog() {
        val items = arrayOf(
            getString(R.string.launcher_obd_connect_btn),
            getString(R.string.launcher_dtc_scanner_btn),
            "Log / Diagnóstico rápido ELM327"
        )
        AlertDialog.Builder(this)
            .setTitle("Herramientas OBD-II")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, ObdConnectActivity::class.java))
                    1 -> startActivity(Intent(this, DtcScannerActivity::class.java))
                    else -> showQuickObdDiagnosticsDialog()
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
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
                            buttons = emptyList(),
                            animatedContainers = listOf(binding.dashboardContent)
                        )
                    }
                }

                launch {
                    viewModel.offlineOnlyMaps.collect { offlineOnly ->
                        drivingMapController.setNetworkEnabled(!offlineOnly)
                    }
                }

                launch {
                    viewModel.settings.collect { settings ->
                        ThemeController.applyThemeMode(settings.themeMode)
                        drivingMapController.syncDayNightStyle()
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
                        val musicLabel = mappings[OemAppSlot.PREFERRED_MUSIC]?.displayLabel
                        binding.tvNavAppSubtitle.text = if (!navLabel.isNullOrBlank()) {
                            "Mapa Vectorial MX • $navLabel"
                        } else {
                            "Mapa Vectorial México • 32 Estados"
                        }
                        if (!viewModel.mediaPlaybackState.value.hasActiveSession && !musicLabel.isNullOrBlank()) {
                            binding.tvMediaSourceBadge.text = "● $musicLabel"
                        }
                    }
                }

                launch {
                    viewModel.mediaPlaybackState.collect { media ->
                        binding.tvMediaTitle.text = media.title?.takeIf { it.isNotBlank() }
                            ?: "Multimedia Cabina"
                        val subtitle = listOfNotNull(
                            media.artist?.takeIf { it.isNotBlank() },
                            media.album?.takeIf { it.isNotBlank() }
                        ).joinToString(" • ").ifBlank {
                            if (media.hasActiveSession) {
                                HmiUiFormatters.friendlyMediaSourceName(media.sourcePackage)
                            } else {
                                "Toca la portada para abrir Spotify o tu reproductor"
                            }
                        }
                        binding.tvMediaArtist.text = subtitle

                        val prefMusic = viewModel.oemMappings.value[OemAppSlot.PREFERRED_MUSIC]?.displayLabel
                        val sourceLabel = when {
                            !media.sourcePackage.isNullOrBlank() ->
                                HmiUiFormatters.friendlyMediaSourceName(media.sourcePackage)
                            !prefMusic.isNullOrBlank() -> prefMusic
                            else -> "Spotify / Audio"
                        }
                        binding.tvMediaSourceBadge.text = "● $sourceLabel"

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
                        renderObdConnectionState(state, viewModel.obdDiagnosticSnapshot.value)
                        refreshUnifiedSpeedAndGauges()
                    }
                }

                launch {
                    viewModel.obdDiagnosticSnapshot.collect { snap ->
                        val state = viewModel.obdConnectionState.value
                        if (state is ObdConnectionState.Error || state is ObdConnectionState.InitializingEcu) {
                            renderObdConnectionState(state, snap)
                        }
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
        binding.btnSwitchCockpitMode.text = if (isMap) "MAPA ⇄" else "SPORT ⇄"
    }

    private fun bindAlbumCoverAsync(artPath: String?) {
        if (artPath.isNullOrBlank()) {
            currentBoundArtPath = null
            albumArtDecodeJob?.cancel()
            binding.ivAlbumCover.setImageResource(com.carlauncher.ui.R.drawable.ic_hmi_music_placeholder)
            applyAmbientGlow(null)
            return
        }
        if (artPath == currentBoundArtPath) return
        currentBoundArtPath = artPath

        val cached = albumBitmapLru.get(artPath)
        if (cached != null) {
            binding.ivAlbumCover.setImageBitmap(cached)
            applyAmbientGlow(albumGlowColors[artPath])
            return
        }

        albumArtDecodeJob?.cancel()
        albumArtDecodeJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(artPath)
                    if (f.exists() && f.canRead()) {
                        val bmp = BitmapFactory.decodeFile(f.absolutePath)
                        bmp?.let { it to AmbientColor.dominant(it) }
                    } else null
                }.getOrNull()
            }
            if (currentBoundArtPath == artPath) {
                if (result != null) {
                    albumBitmapLru.put(artPath, result.first)
                    albumGlowColors[artPath] = result.second
                    binding.ivAlbumCover.setImageBitmap(result.first)
                    applyAmbientGlow(result.second)
                } else {
                    binding.ivAlbumCover.setImageResource(com.carlauncher.ui.R.drawable.ic_hmi_music_placeholder)
                    applyAmbientGlow(null)
                }
            }
        }
    }

    private fun applyAmbientGlow(dominant: Int?) {
        val density = resources.displayMetrics.density
        val color = dominant ?: 0xFFFFFFFF.toInt()
        val alpha = if (dominant != null) 0x34 else 0x10
        val start = (color and 0x00FFFFFF) or (alpha shl 24)
        val end = color and 0x00FFFFFF
        val drawable = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(start, end)
        ).apply { cornerRadius = 22f * density }
        binding.viewAmbientGlow.background = drawable
    }

    private fun updateEmbeddedMapFromGps(fix: GpsLiveFix) {
        val altPart = fix.altitudeMeters?.let { " • ${it}m" }.orEmpty()
        binding.tvCompassAltPill.text = if (fix.hasFix) {
            "Rumbo ${fix.compassDirection}$altPart"
        } else {
            "GPS México"
        }

        val obdConnected = viewModel.obdConnectionState.value is ObdConnectionState.Connected
        val obdSpeedKmh = if (obdConnected) viewModel.liveTelemetry.value?.vehicleSpeedKmh else null
        drivingMapController.updateVehicleFix(
            fix = fix,
            obdSpeedKmh = obdSpeedKmh,
            animationsEnabled = viewModel.performanceConfig.value.animationsEnabled
        )
    }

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
            else -> null to "GPS EN ESPERA"
        }

        if (rawSpeedKmh != null) {
            val converted = if (isImperial) (rawSpeedKmh * 0.621371f).roundToInt() else rawSpeedKmh
            binding.tvSpeedValue.text = converted.toString()
            binding.tvSpeedSourceBadge.text = sourceLabel
            binding.gaugeSpeed.updateReading(converted.toFloat(), badge = sourceLabel, unit = unitStr)
        } else {
            binding.tvSpeedValue.text = "0"
            binding.tvSpeedSourceBadge.text = sourceLabel
            binding.gaugeSpeed.updateReading(null, badge = "VELOCIDAD", unit = unitStr)
        }

        binding.tvMetricCoolantLabel.text = if (isImperial) "MOTOR °F" else "MOTOR °C"

        if (!obdConnected) {
            binding.gaugeRpm.updateReading(null, badge = "TACÓMETRO OBD", unit = "RPM")
            val mutedColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_text_muted)
            binding.tvMetricRpm.text = "--"
            binding.tvMetricCoolant.text = "--"
            binding.tvMetricVoltage.text = "--.-"
            binding.tvMetricRpm.setTextColor(mutedColor)
            binding.tvMetricCoolant.setTextColor(mutedColor)
            binding.tvMetricVoltage.setTextColor(mutedColor)
            binding.tvMilBadge.visibility = View.GONE
            return
        }

        val primaryColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_text_primary)
        binding.tvMetricRpm.setTextColor(primaryColor)
        binding.tvMetricCoolant.setTextColor(primaryColor)
        binding.tvMetricVoltage.setTextColor(primaryColor)

        val rpm = telemetry?.rpm
        binding.gaugeRpm.updateReading(rpm?.toFloat(), badge = "MOTOR ECU", unit = "RPM")
        binding.tvMetricRpm.text = rpm?.toString() ?: "--"

        val coolantC = telemetry?.coolantTempCelsius
        binding.tvMetricCoolant.text = if (coolantC != null) {
            if (isImperial) "${((coolantC * 9f / 5f) + 32f).roundToInt()}" else "$coolantC"
        } else {
            "--"
        }

        val voltage = telemetry?.batteryVoltage
        binding.tvMetricVoltage.text = if (voltage != null) {
            String.format(Locale.US, "%.1f", voltage)
        } else {
            "--.-"
        }

        binding.tvMilBadge.visibility = View.VISIBLE
        when (telemetry?.milOn) {
            true -> {
                val count = telemetry.storedDtcCount ?: 1
                binding.tvMilBadge.text = "Check Engine activo • $count código(s)"
                binding.tvMilBadge.setTextColor(
                    ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_severity_critical)
                )
                setObdDot(com.carlauncher.ui.R.color.hmi_status_warn)
            }
            false -> {
                binding.tvMilBadge.text = "ECU OK • Sin alertas DTC"
                binding.tvMilBadge.setTextColor(
                    ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_status_ok)
                )
                setObdDot(com.carlauncher.ui.R.color.hmi_status_ok)
            }
            null -> {
                binding.tvMilBadge.text = "Monitoreando ECU en tiempo real..."
                binding.tvMilBadge.setTextColor(
                    ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_text_secondary)
                )
            }
        }
    }

    private fun renderObdConnectionState(
        state: ObdConnectionState,
        diag: ObdDiagnosticSnapshot = viewModel.obdDiagnosticSnapshot.value
    ) {
        when (state) {
            ObdConnectionState.Disconnected -> {
                binding.tvObdStatusPill.text = "OBD: Desconectado"
                setObdDot(com.carlauncher.ui.R.color.hmi_text_muted)
                binding.tvObdHeadline.text = "OBD-II • Listo para enlazar"
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.btnObdQuickConnect.visibility = View.VISIBLE
                binding.tvObdDisconnectedHint.setText(R.string.launcher_obd_disconnected_hint)
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            ObdConnectionState.ConnectingAdapter -> {
                binding.tvObdStatusPill.text = "OBD: Conectando..."
                setObdDot(com.carlauncher.ui.R.color.hmi_status_warn)
                binding.tvObdHeadline.text = "Fase 1/2 • Enlazando ELM327..."
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.btnObdQuickConnect.visibility = View.GONE
                binding.tvObdDisconnectedHint.text = "Abriendo canal Bluetooth / BLE / Wi-Fi..."
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            ObdConnectionState.InitializingEcu -> {
                binding.tvObdStatusPill.text = "OBD: Negociando ECU..."
                setObdDot(com.carlauncher.ui.R.color.hmi_status_warn)
                binding.tvObdHeadline.text = "Fase 2/2 • Negociando ECU..."
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.btnObdQuickConnect.visibility = View.GONE
                val protoPart = diag.protocolTried ?: "ATZ → ATSP0"
                val rawPart = diag.lastRawResponse?.let { " (${diag.lastCommand ?: "-"} → $it)" }.orEmpty()
                binding.tvObdDisconnectedHint.text = "Protocolo $protoPart$rawPart"
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            is ObdConnectionState.Reconnecting -> {
                setObdDot(com.carlauncher.ui.R.color.hmi_status_warn)
                binding.tvObdStatusPill.text = "OBD: Reconectando (${state.attempt}/${state.maxAttempts})"
                binding.tvObdHeadline.text = "Reconectando ${state.adapter.displayName}"
                binding.btnObdQuickConnect.visibility = View.GONE
                binding.tvObdDisconnectedHint.text = "Reintentando enlace ELM327 automáticamente..."
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
            is ObdConnectionState.Connected -> {
                binding.tvObdStatusPill.text = "OBD: ${state.protocolName}"
                setObdDot(com.carlauncher.ui.R.color.hmi_status_ok)
                binding.tvObdHeadline.text = "ECU Conectada • OK (${state.protocolName})"
                binding.tvCloneV21Badge.visibility =
                    if (state.compatibilityMode == AdapterCompatibilityMode.BASIC_CLONE_V21) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                binding.btnObdQuickConnect.visibility = View.GONE
                binding.tvObdDisconnectedHint.visibility = View.GONE
            }
            is ObdConnectionState.Error -> {
                binding.tvObdStatusPill.text = "OBD: Atención"
                setObdDot(com.carlauncher.ui.R.color.hmi_severity_critical)
                binding.tvObdHeadline.text = HmiUiFormatters.describeObdErrorShort(state.error)
                binding.tvCloneV21Badge.visibility = View.GONE
                binding.btnObdQuickConnect.visibility = View.VISIBLE
                val fullMessage = HmiUiFormatters.describeObdError(state.error)
                val rawSummary = when {
                    !diag.lastRawResponse.isNullOrBlank() ->
                        " [${diag.lastCommand ?: "-"}: ${diag.lastRawResponse}]"
                    !state.technicalDetail.isNullOrBlank() ->
                        " [${state.technicalDetail}]"
                    else -> ""
                }
                binding.tvObdDisconnectedHint.text = "$fullMessage$rawSummary"
                binding.tvObdDisconnectedHint.visibility = View.VISIBLE
            }
        }
    }

    private fun setObdDot(colorRes: Int) {
        binding.viewObdStatusDot.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    private fun showQuickObdDiagnosticsDialog() {
        val snap = viewModel.obdDiagnosticSnapshot.value
        val state = viewModel.obdConnectionState.value
        val header = buildString {
            appendLine("Estado: ${state::class.java.simpleName}")
            appendLine("Protocolo probado: ${snap.protocolTried ?: "N/A"}")
            appendLine("Último comando: ${snap.lastCommand ?: "-"}")
            appendLine("Última respuesta cruda: ${snap.lastRawResponse ?: "-"}")
            if (state is ObdConnectionState.Error && !state.technicalDetail.isNullOrBlank()) {
                appendLine("Detalle técnico: ${state.technicalDetail}")
            }
            appendLine()
            appendLine("--- Traza reciente ELM327 ---")
            if (snap.logLines.isEmpty()) {
                appendLine("(Sin comandos registrados todavía; intenta conectar desde Conexión OBD)")
            } else {
                snap.logLines.forEach { appendLine(it) }
            }
        }.trimEnd()

        AlertDialog.Builder(this)
            .setTitle("Diagnóstico Rápido ELM327")
            .setMessage(header)
            .setPositiveButton("Conectar OBD") { _, _ ->
                startActivity(Intent(this, ObdConnectActivity::class.java))
            }
            .setNeutralButton("Copiar log") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("ApexDrive OBD Log", header))
                Toast.makeText(this, "Log OBD copiado al portapapeles", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cerrar", null)
            .show()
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
