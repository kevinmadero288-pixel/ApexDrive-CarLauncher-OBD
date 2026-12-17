package com.carlauncher.optimizer.ui

import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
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
            viewModel.selectProfile(PerformanceProfile.PERFORMANCE)
        }
        binding.btnModeQuality.setOnClickListener {
            viewModel.selectProfile(PerformanceProfile.QUALITY)
        }
        binding.btnClearOwnCache.setOnClickListener {
            viewModel.clearLauncherCache()
        }
        binding.btnOpenStorageSettings.setOnClickListener {
            viewModel.openStorageSettings()
        }

        observeState()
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
                                binding.btnModePerformance,
                                binding.btnModeQuality,
                                binding.btnClearOwnCache,
                                binding.btnOpenStorageSettings
                            ),
                            animatedContainers = listOf(binding.rootOptimizer)
                        )
                        val isPerf = config.profile == PerformanceProfile.PERFORMANCE
                        binding.btnModePerformance.isSelected = isPerf
                        binding.btnModeQuality.isSelected = !isPerf
                        binding.tvTransparencyList.setText(
                            if (isPerf) R.string.opt_transparency_perf else R.string.opt_transparency_quality
                        )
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
