package com.carlauncher.launcher.ui.dtc

import android.os.Bundle
import com.carlauncher.launcher.ui.common.HmiUiFormatters
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.carlauncher.contracts.dtc.DtcCodeOrigin
import com.carlauncher.contracts.dtc.DtcEntry
import com.carlauncher.contracts.dtc.DtcRepository
import com.carlauncher.contracts.dtc.DtcSeverity
import com.carlauncher.contracts.optimizer.OptimizerRepository
import com.carlauncher.launcher.databinding.ActivityDtcDetailBinding
import com.carlauncher.ui.HmiPerformanceBinder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Ficha técnica detallada M5 con 5 tarjetas estructuradas:
 * 1) Significado claro
 * 2) Causas probables numeradas 1..6 (de más común/económica a más grave)
 * 3) Síntomas habituales
 * 4) Primeras comprobaciones seguras
 * 5) Nota importante pre-borrado
 */
@AndroidEntryPoint
class DtcDetailActivity : AppCompatActivity() {

    @Inject lateinit var dtcRepository: DtcRepository
    @Inject lateinit var optimizerRepository: OptimizerRepository

    private lateinit var binding: ActivityDtcDetailBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDtcDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        HmiUiFormatters.enableStickyImmersiveMode(window)
        HmiUiFormatters.applySafeSystemInsets(binding.root)

        binding.btnDetailBack.setOnClickListener { finish() }

        val code = intent.getStringExtra(EXTRA_DTC_CODE)?.trim().orEmpty().ifBlank { "P0420" }
        val statusLabel = intent.getStringExtra(EXTRA_DTC_STATUS_LABEL).orEmpty()

        if (statusLabel.isNotBlank()) {
            binding.tvDetailTopTitle.text = "Ficha Técnica $code • $statusLabel"
        }

        lifecycleScope.launch {
            val entry = dtcRepository.resolveCode(code)
            renderEntry(entry)
        }

        observePerformanceProfile()
    }

    private fun renderEntry(entry: DtcEntry) {
        val (severityText, colorRes) = when (entry.severity) {
            DtcSeverity.LOW -> "Severidad BAJA" to com.carlauncher.ui.R.color.hmi_severity_low
            DtcSeverity.MEDIUM -> "Severidad MEDIA" to com.carlauncher.ui.R.color.hmi_severity_medium
            DtcSeverity.HIGH -> "Severidad ALTA" to com.carlauncher.ui.R.color.hmi_severity_high
            DtcSeverity.CRITICAL -> "Severidad CRÍTICA" to com.carlauncher.ui.R.color.hmi_severity_critical
        }
        val colorInt = ContextCompat.getColor(this, colorRes)

        binding.viewHeaderSeverityBar.setBackgroundColor(colorInt)
        binding.tvDetailCode.text = entry.code
        binding.tvDetailSeverityBadge.text = severityText
        binding.tvDetailSeverityBadge.setTextColor(colorInt)

        binding.tvDetailOriginBadge.text = when (entry.origin) {
            DtcCodeOrigin.CATALOG_GENERIC -> "Catálogo local verificado (SAE)"
            DtcCodeOrigin.CATALOG_MANUFACTURER -> "Catálogo fabricante"
            DtcCodeOrigin.FALLBACK_DECODED -> "Decodificado offline SAE J2012"
        }

        binding.tvDetailTitleEs.text = entry.titleEs
        binding.tvDetailSystem.text = "Sistema: ${entry.system}"
        binding.tvDetailDrivingAdvice.text = "Recomendación al volante: ${entry.drivingAdvice}"

        binding.tvPlainExplanation.text = entry.plainExplanation

        binding.tvProbableCauses.text = entry.probableCauses
            .take(6)
            .mapIndexed { idx, cause -> "${idx + 1}. $cause" }
            .joinToString("\n\n")

        binding.tvSymptoms.text = entry.symptoms
            .joinToString("\n") { "• $it" }

        binding.tvFirstChecks.text = entry.firstChecks
            .mapIndexed { idx, check -> "${idx + 1}. $check" }
            .joinToString("\n\n")

        binding.tvPreClearNote.text = entry.preClearNote
    }

    private fun observePerformanceProfile() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                optimizerRepository.performanceConfig.collect { cfg ->
                    HmiPerformanceBinder.bind(
                        config = cfg,
                        cards = listOf(
                            binding.cardStickyHeader,
                            binding.cardMeaning,
                            binding.cardProbableCauses,
                            binding.cardSymptoms,
                            binding.cardFirstChecks
                        ),
                        buttons = listOf(binding.btnDetailBack),
                        animatedContainers = listOf(binding.rootDtcDetail)
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_DTC_CODE = "extra_dtc_code"
        const val EXTRA_DTC_STATUS_LABEL = "extra_dtc_status_label"
    }
}
