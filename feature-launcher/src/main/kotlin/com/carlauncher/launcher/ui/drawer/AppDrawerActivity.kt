package com.carlauncher.launcher.ui.drawer

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.LauncherPreferencesRepository
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.launcher.OemSystemBridge
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.launcher.cache.IconCacheManager
import com.carlauncher.launcher.databinding.ActivityAppDrawerBinding
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import com.carlauncher.ui.HmiPerformanceBinder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/**
 * Cajón de Apps Automotriz:
 * - Franja superior fija OEM (Radio, DSP, Teléfono, CANBUS, Ajustes).
 * - Búsqueda colapsada por defecto para no invadir la pantalla con teclado virtual.
 * - GridLayoutManager responsivo: 4 columnas en vertical, 5 en 1024x600 y 6 en 1280x720+.
 */
@AndroidEntryPoint
class AppDrawerActivity : AppCompatActivity() {

    @Inject lateinit var oemSystemBridge: OemSystemBridge
    @Inject lateinit var preferencesRepository: LauncherPreferencesRepository
    @Inject lateinit var optimizerRepository: OptimizerRepository
    @Inject lateinit var iconCacheManager: IconCacheManager

    private lateinit var binding: ActivityAppDrawerBinding
    private lateinit var adapter: AppDrawerAdapter
    private var allApps: List<InstalledAppInfo> = emptyList()
    private var currentQuery: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppDrawerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.root)

        adapter = AppDrawerAdapter(
            iconCacheManager = iconCacheManager,
            uiScope = lifecycleScope,
            onAppClick = { app ->
                oemSystemBridge.launchPackage(app.packageName)
            },
            onAppLongClick = { app ->
                showAppOptionsDialog(app)
            }
        )

        binding.rvAppGrid.layoutManager = GridLayoutManager(this, resolveResponsiveSpanCount())
        binding.rvAppGrid.setHasFixedSize(true)
        binding.rvAppGrid.adapter = adapter

        setupHeaderAndOemStrip()
        loadInstalledApps()
        observeState()
    }

    private fun resolveResponsiveSpanCount(): Int {
        val cfg = resources.configuration
        if (cfg.orientation != Configuration.ORIENTATION_LANDSCAPE) {
            return 4
        }
        val widthPx = resources.displayMetrics.widthPixels
        val widthDp = cfg.screenWidthDp
        return if (widthPx >= 1200 || widthDp >= 720) 6 else 5
    }

    private fun setupHeaderAndOemStrip() {
        binding.btnDrawerBack.setOnClickListener { finish() }

        binding.btnToggleSearch.setOnClickListener {
            val expanding = binding.etDrawerSearch.visibility != View.VISIBLE
            binding.etDrawerSearch.visibility = if (expanding) View.VISIBLE else View.GONE
            binding.tvDrawerTitle.visibility = if (expanding) View.GONE else View.VISIBLE
            if (!expanding) {
                binding.etDrawerSearch.setText("")
            } else {
                binding.etDrawerSearch.requestFocus()
            }
        }

        binding.etDrawerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString().orEmpty().trim()
                applySearchFilter()
            }
        })

        bindOemStripButton(binding.btnStripRadio, OemAppSlot.RADIO_FM)
        bindOemStripButton(binding.btnStripDsp, OemAppSlot.DSP_EQUALIZER)
        bindOemStripButton(binding.btnStripPhone, OemAppSlot.OEM_BLUETOOTH_PHONE)
        bindOemStripButton(binding.btnStripCanbus, OemAppSlot.CANBUS_CAR_SETTINGS)

        binding.btnStripAndroidSettings.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun bindOemStripButton(button: View, slot: OemAppSlot) {
        button.setOnClickListener {
            val mappedPkg = preferencesRepository.oemMappings.value[slot]?.packageName
            if (!mappedPkg.isNullOrBlank() && oemSystemBridge.launchPackage(mappedPkg)) {
                return@setOnClickListener
            }
            OemAppPickerDialog.show(this, slot, allApps) { chosen ->
                lifecycleScope.launch {
                    preferencesRepository.setOemMapping(slot, chosen?.packageName, chosen?.label)
                }
            }
        }
        button.setOnLongClickListener {
            OemAppPickerDialog.show(this, slot, allApps) { chosen ->
                lifecycleScope.launch {
                    preferencesRepository.setOemMapping(slot, chosen?.packageName, chosen?.label)
                }
            }
            true
        }
    }

    private fun loadInstalledApps() {
        lifecycleScope.launch {
            allApps = oemSystemBridge.getInstalledLaunchableApps()
            applySearchFilter()
        }
    }

    private fun applySearchFilter() {
        val filtered = if (currentQuery.isEmpty()) {
            allApps
        } else {
            val q = currentQuery.lowercase(Locale.ROOT)
            allApps.filter {
                it.label.lowercase(Locale.ROOT).contains(q) ||
                    it.packageName.lowercase(Locale.ROOT).contains(q)
            }
        }
        adapter.submitList(filtered)
    }

    private fun showAppOptionsDialog(app: InstalledAppInfo) {
        val actions = arrayOf(
            "Información de la aplicación (Android)",
            "Asignar como ${HmiUiFormatters.slotDisplayTitle(OemAppSlot.RADIO_FM)}",
            "Asignar como ${HmiUiFormatters.slotDisplayTitle(OemAppSlot.DSP_EQUALIZER)}",
            "Asignar como ${HmiUiFormatters.slotDisplayTitle(OemAppSlot.OEM_BLUETOOTH_PHONE)}",
            "Asignar como ${HmiUiFormatters.slotDisplayTitle(OemAppSlot.CANBUS_CAR_SETTINGS)}",
            "Asignar como ${HmiUiFormatters.slotDisplayTitle(OemAppSlot.PREFERRED_NAVIGATION)}",
            "Asignar como ${HmiUiFormatters.slotDisplayTitle(OemAppSlot.PREFERRED_MUSIC)}"
        )

        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(actions) { dialog, which ->
                if (which == 0) {
                    oemSystemBridge.openAppSystemDetails(app.packageName)
                } else {
                    val slot = OemAppSlot.entries[which - 1]
                    lifecycleScope.launch {
                        preferencesRepository.setOemMapping(slot, app.packageName, app.label)
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    optimizerRepository.performanceConfig.collect { cfg ->
                        HmiPerformanceBinder.bind(
                            config = cfg,
                            buttons = listOf(
                                binding.btnDrawerBack,
                                binding.btnToggleSearch,
                                binding.btnStripRadio,
                                binding.btnStripDsp,
                                binding.btnStripPhone,
                                binding.btnStripCanbus,
                                binding.btnStripAndroidSettings
                            ),
                            animatedContainers = listOf(binding.rootAppDrawer)
                        )
                    }
                }

                launch {
                    preferencesRepository.oemMappings.collect { map ->
                        binding.btnStripRadio.text =
                            map[OemAppSlot.RADIO_FM]?.displayLabel?.let { "Radio: $it" } ?: "Radio FM"
                        binding.btnStripDsp.text =
                            map[OemAppSlot.DSP_EQUALIZER]?.displayLabel?.let { "DSP: $it" } ?: "DSP / EQ"
                        binding.btnStripPhone.text =
                            map[OemAppSlot.OEM_BLUETOOTH_PHONE]?.displayLabel?.let { "Tel: $it" } ?: "Teléfono BT"
                        binding.btnStripCanbus.text =
                            map[OemAppSlot.CANBUS_CAR_SETTINGS]?.displayLabel?.let { "Auto: $it" } ?: "Auto / CANBUS"
                    }
                }
            }
        }
    }
}
