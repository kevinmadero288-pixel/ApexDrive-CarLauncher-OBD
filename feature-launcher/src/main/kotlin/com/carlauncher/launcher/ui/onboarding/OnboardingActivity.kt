package com.carlauncher.launcher.ui.onboarding

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.launcher.UnitSystem
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.contracts.optimizer.PerformanceProfile
import com.carlauncher.launcher.R
import com.carlauncher.launcher.databinding.ActivityOnboardingBinding
import com.carlauncher.launcher.ui.drawer.OemAppPickerDialog
import com.carlauncher.ui.HmiPerformanceBinder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Onboarding M1 en 4 pasos conmutables:
 * 1) Perfil hardware (Rendimiento <= 95 MB PSS vs Calidad)
 * 2) Home por defecto con guía de Ajustes de Fábrica para estéreos chinos
 * 3) Mapeo Apps OEM 2x2 (Radio, DSP, Teléfono BT, CANBUS)
 * 4) Permisos opcionales (Bluetooth ELM327 y MediaSession)
 */
@AndroidEntryPoint
class OnboardingActivity : AppCompatActivity() {

    @Inject lateinit var optimizerRepository: OptimizerRepository
    @Inject lateinit var preferencesRepository: LauncherPreferencesRepository
    @Inject lateinit var oemSystemBridge: OemSystemBridge

    private lateinit var binding: ActivityOnboardingBinding
    private var currentStep = 1
    private var installedApps: List<InstalledAppInfo> = emptyList()

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        val msg = if (allGranted) {
            "Permisos Bluetooth listos para ELM327"
        } else {
            "Puedes conceder los permisos más adelante al conectar el OBD-II"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        lifecycleScope.launch {
            val snap = optimizerRepository.refreshSystemSnapshot()
            val rec = optimizerRepository.getRecommendedProfileForDevice()
            val recName = if (rec == PerformanceProfile.PERFORMANCE) "Modo Rendimiento" else "Modo Calidad"
            binding.tvDetectedHardware.text =
                "RAM detectada: ${snap.totalRamMb} MB • Recomendado: $recName"

            installedApps = oemSystemBridge.getInstalledLaunchableApps()
            val currentMappings = preferencesRepository.oemMappings.value
            if (currentMappings.values.all { it.packageName.isNullOrBlank() }) {
                val suggested = oemSystemBridge.detectSuggestedOemApps()
                for ((slot, app) in suggested) {
                    if (app != null) {
                        preferencesRepository.setOemMapping(slot, app.packageName, app.label)
                    }
                }
            }
        }

        setupListeners()
        renderStep()
        observeState()
    }

    override fun onResume() {
        super.onResume()
        updateDefaultHomeStatus()
    }

    private fun setupListeners() {
        binding.btnCloseOnboarding.setOnClickListener { finish() }
        binding.btnSkipOnboarding.setOnClickListener { completeAndFinish() }

        binding.btnStep1Perf.setOnClickListener {
            lifecycleScope.launch {
                optimizerRepository.setPerformanceProfile(PerformanceProfile.PERFORMANCE)
            }
        }
        binding.btnStep1Quality.setOnClickListener {
            lifecycleScope.launch {
                optimizerRepository.setPerformanceProfile(PerformanceProfile.QUALITY)
            }
        }
        binding.btnUnitsMetric.setOnClickListener {
            lifecycleScope.launch { preferencesRepository.setUnitSystem(UnitSystem.METRIC) }
        }
        binding.btnUnitsImperial.setOnClickListener {
            lifecycleScope.launch { preferencesRepository.setUnitSystem(UnitSystem.IMPERIAL) }
        }

        binding.btnOpenHomeSettings.setOnClickListener {
            oemSystemBridge.openDefaultHomeSettings()
        }

        binding.btnOemSlotRadio.setOnClickListener { pickSlot(OemAppSlot.RADIO_FM) }
        binding.btnOemSlotDsp.setOnClickListener { pickSlot(OemAppSlot.DSP_EQUALIZER) }
        binding.btnOemSlotPhone.setOnClickListener { pickSlot(OemAppSlot.OEM_BLUETOOTH_PHONE) }
        binding.btnOemSlotCanbus.setOnClickListener { pickSlot(OemAppSlot.CANBUS_CAR_SETTINGS) }

        binding.btnRequestBtPermission.setOnClickListener {
            val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            btPermissionLauncher.launch(perms)
        }

        binding.btnOpenMediaListenerPerm.setOnClickListener {
            oemSystemBridge.openNotificationListenerSettings()
        }

        binding.btnPrevStep.setOnClickListener {
            if (currentStep > 1) {
                currentStep--
                renderStep()
            } else {
                finish()
            }
        }

        binding.btnNextOrFinish.setOnClickListener {
            if (currentStep < 4) {
                currentStep++
                renderStep()
            } else {
                completeAndFinish()
            }
        }
    }

    private fun pickSlot(slot: OemAppSlot) {
        OemAppPickerDialog.show(this, slot, installedApps) { chosen ->
            lifecycleScope.launch {
                preferencesRepository.setOemMapping(slot, chosen?.packageName, chosen?.label)
            }
        }
    }

    private fun completeAndFinish() {
        lifecycleScope.launch {
            preferencesRepository.setOnboardingCompleted(true)
            finish()
        }
    }

    private fun renderStep() {
        binding.step1Hardware.visibility = if (currentStep == 1) View.VISIBLE else View.GONE
        binding.step2DefaultHome.visibility = if (currentStep == 2) View.VISIBLE else View.GONE
        binding.step3OemApps.visibility = if (currentStep == 3) View.VISIBLE else View.GONE
        binding.step4Permissions.visibility = if (currentStep == 4) View.VISIBLE else View.GONE

        binding.tvOnboardingStepHeader.setText(
            when (currentStep) {
                1 -> R.string.onb_step1_title
                2 -> R.string.onb_step2_title
                3 -> R.string.onb_step3_title
                else -> R.string.onb_step4_title
            }
        )
        binding.btnPrevStep.text = if (currentStep == 1) "Cerrar" else "Anterior"
        binding.btnNextOrFinish.text =
            if (currentStep < 4) "Siguiente" else "Finalizar y Abrir Cabina"
        updateDefaultHomeStatus()
    }

    private fun updateDefaultHomeStatus() {
        val isDefault = oemSystemBridge.isDefaultHomeApp()
        binding.tvDefaultHomeStatus.text = if (isDefault) {
            "Estado actual: ApexDrive YA es tu Launcher predeterminado."
        } else {
            "Estado actual: Aún no asignado como Inicio predeterminado."
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    optimizerRepository.performanceConfig.collect { cfg ->
                        HmiPerformanceBinder.bind(
                            config = cfg,
                            cards = listOf(binding.cardStepContainer),
                            buttons = listOf(
                                binding.btnCloseOnboarding,
                                binding.btnSkipOnboarding,
                                binding.btnStep1Perf,
                                binding.btnStep1Quality,
                                binding.btnUnitsMetric,
                                binding.btnUnitsImperial,
                                binding.btnRequestBtPermission,
                                binding.btnOpenMediaListenerPerm,
                                binding.btnPrevStep
                            )
                        )
                        val isPerf = cfg.profile == PerformanceProfile.PERFORMANCE
                        binding.btnStep1Perf.isSelected = isPerf
                        binding.btnStep1Quality.isSelected = !isPerf
                    }
                }

                launch {
                    preferencesRepository.settings.collect { settings ->
                        binding.btnUnitsMetric.isSelected = settings.unitSystem == UnitSystem.METRIC
                        binding.btnUnitsImperial.isSelected = settings.unitSystem == UnitSystem.IMPERIAL
                    }
                }

                launch {
                    preferencesRepository.oemMappings.collect { map ->
                        binding.btnOemSlotRadio.text =
                            "Radio FM:\n${map[OemAppSlot.RADIO_FM]?.displayLabel ?: "Sin asignar"}"
                        binding.btnOemSlotDsp.text =
                            "DSP / EQ:\n${map[OemAppSlot.DSP_EQUALIZER]?.displayLabel ?: "Sin asignar"}"
                        binding.btnOemSlotPhone.text =
                            "Teléfono BT:\n${map[OemAppSlot.OEM_BLUETOOTH_PHONE]?.displayLabel ?: "Sin asignar"}"
                        binding.btnOemSlotCanbus.text =
                            "CANBUS / Auto:\n${map[OemAppSlot.CANBUS_CAR_SETTINGS]?.displayLabel ?: "Sin asignar"}"
                    }
                }
            }
        }
    }
}
