package com.carlauncher.optimizer.ui

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.carlauncher.contracts.optimizer.PerformanceProfile
import com.carlauncher.optimizer.R
import com.carlauncher.optimizer.databinding.ActivityOptimizerBinding
import com.carlauncher.ui.HmiPerformanceBinder
import com.carlauncher.ui.touch.CompositeTouchDelegate
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.util.Locale

@AndroidEntryPoint
class OptimizerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOptimizerBinding
    private val viewModel: OptimizerViewModel by viewModels()
    private lateinit var appAdapter: InstalledAppAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOptimizerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        appAdapter = InstalledAppAdapter { app ->
            viewModel.openAppDetails(app.packageName)
        }
        binding.rvInstalledApps.layoutManager = LinearLayoutManager(this)
        binding.rvInstalledApps.adapter = appAdapter

        CompositeTouchDelegate.installMinimumTouchTargets(
            parent = binding.topBar,
            targets = listOf(binding.btnBack, binding.btnRefreshMetrics),
            minSizeDp = 56
        )

        binding.btnBack.setOnClickListener { finish() }
        binding.btnRefreshMetrics.setOnClickListener { viewModel.refreshAll() }
        binding.btnModePerformance.setOnClickListener {
            renderProfileSelectorUi(PerformanceProfile.PERFORMANCE)
            viewModel.selectProfile(PerformanceProfile.PERFORMANCE)
        }
        binding.btnModeQuality.setOnClickListener {
            renderProfileSelectorUi(PerformanceProfile.QUALITY)
            viewModel.selectProfile(PerformanceProfile.QUALITY)
        }
        binding.btnClearOwnCache.setOnClickListener {
            viewModel.clearLauncherCache()
        }
        binding.btnOpenStorageSettings.setOnClickListener {
            viewModel.openStorageSettings()
        }

        renderProfileSelectorUi(viewModel.performanceConfig.value.profile)
        observeState()
    }

    private fun renderProfileSelectorUi(profile: PerformanceProfile) {
        val isPerf = profile == PerformanceProfile.PERFORMANCE
        val accentColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_accent)
        val primaryColor = ContextCompat.getColor(this, com.carlauncher.ui.R.color.hmi_text_primary)
        val selectedBg = com.carlauncher.ui.R.drawable.bg_hmi_option_card_selected
        val unselectedBg = com.carlauncher.ui.R.drawable.bg_hmi_option_card_unselected

        applySelectorChipUi(binding.btnModePerformance, isPerf, selectedBg, unselectedBg, accentColor, primaryColor)
        applySelectorChipUi(binding.btnModeQuality, !isPerf, selectedBg, unselectedBg, accentColor, primaryColor)
        binding.tvTransparencyList.setText(
            if (isPerf) R.string.opt_transparency_perf else R.string.opt_transparency_quality
        )
    }

    private fun applySelectorChipUi(
        button: TextView,
        selected: Boolean,
        selectedBg: Int,
        unselectedBg: Int,
        accentColor: Int,
        primaryColor: Int
    ) {
        val l = button.paddingLeft
        val t = button.paddingTop
        val r = button.paddingRight
        val b = button.paddingBottom
        button.isSelected = selected
        button.setBackgroundResource(if (selected) selectedBg else unselectedBg)
        button.setPadding(l, t, r, b)
        button.setTextColor(if (selected) accentColor else primaryColor)
        if (selected) {
            val check = ContextCompat.getDrawable(this, com.carlauncher.ui.R.drawable.ic_hmi_check_circle)
                ?.mutate()
                ?.let { raw ->
                    val wrapped = DrawableCompat.wrap(raw)
                    DrawableCompat.setTint(wrapped, accentColor)
                    wrapped.setBounds(0, 0, wrapped.intrinsicWidth.coerceAtLeast(1), wrapped.intrinsicHeight.coerceAtLeast(1))
                    wrapped
                }
            button.compoundDrawablePadding = (6 * resources.displayMetrics.density).toInt()
            button.setCompoundDrawablesRelative(check, null, null, null)
        } else {
            button.setCompoundDrawablesRelative(null, null, null, null)
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.performanceConfig.collect { config ->
                        HmiPerformanceBinder.bind(
                            config = config,
                            cards = listOf(
                                binding.cardProfileSelector,
                                binding.cardSystemMonitor,
                                binding.cardInstalledApps
                            ),
                            buttons = listOf(
                                binding.btnBack,
                                binding.btnRefreshMetrics,
                                binding.btnClearOwnCache,
                                binding.btnOpenStorageSettings
                            ),
                            animatedContainers = listOf(binding.rootOptimizer)
                        )
                        renderProfileSelectorUi(config.profile)
                    }
                }

                launch {
                    viewModel.resourceSnapshot.collect { snap ->
                        if (snap == null) return@collect
                        val usedRam = (snap.totalRamMb - snap.availableRamMb).coerceAtLeast(0L)
                        binding.tvRamMetric.text = String.format(
                            Locale.US,
                            "RAM: %d MB libres de %d MB (en uso %d MB)",
                            snap.availableRamMb,
                            snap.totalRamMb,
                            usedRam
                        )
                        val freePct = if (snap.totalStorageMb > 0L) {
                            (snap.availableStorageMb * 100L) / snap.totalStorageMb
                        } else {
                            0L
                        }
                        binding.tvStorageMetric.text = String.format(
                            Locale.US,
                            "Almacenamiento: %d MB libres de %d MB (%d%%)",
                            snap.availableStorageMb,
                            snap.totalStorageMb,
                            freePct
                        )
                        binding.tvStorageAlert.visibility =
                            if (snap.isLowStorageWarning) View.VISIBLE else View.GONE

                        val temp = snap.cpuTempCelsius
                        if (temp != null) {
                            binding.rowCpuTemp.visibility = View.VISIBLE
                            binding.tvCpuTempMetric.text = String.format(
                                Locale.US,
                                "Temperatura CPU: %.1f °C",
                                temp
                            )
                        } else {
                            binding.rowCpuTemp.visibility = View.GONE
                        }
                    }
                }

                launch {
                    viewModel.installedApps.collect { apps ->
                        appAdapter.submitList(apps)
                    }
                }

                launch {
                    viewModel.lastCacheResult.collect { res ->
                        if (res == null) return@collect
                        val kb = res.freedBytes / 1024L
                        binding.tvCacheFeedback.text = if (res.freedBytes > 0L) {
                            "Caché propia limpiada: $kb KB reales liberados."
                        } else {
                            "Caché propia ya estaba limpia (0 KB pendientes)."
                        }
                    }
                }
            }
        }
    }
}
