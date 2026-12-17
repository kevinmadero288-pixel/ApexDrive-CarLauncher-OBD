package com.carlauncher.ui

import android.animation.LayoutTransition
import android.view.View
import android.view.ViewGroup
import com.carlauncher.contracts.optimizer.PerformanceConfig

/**
 * Aplica [PerformanceConfig] en caliente a tarjetas, botones y contenedores sin recrear la Activity.
 */
object HmiPerformanceBinder {

    fun bind(
        config: PerformanceConfig,
        cards: List<View> = emptyList(),
        buttons: List<View> = emptyList(),
        animatedContainers: List<ViewGroup> = emptyList()
    ) {
        val cardRes = if (config.enableRichGradients) {
            R.drawable.bg_hmi_card_quality
        } else {
            R.drawable.bg_hmi_card_performance
        }

        val buttonRes = if (config.animationsEnabled) {
            R.drawable.bg_hmi_button_quality
        } else {
            R.drawable.bg_hmi_button_performance
        }

        cards.forEach { card ->
            val paddingLeft = card.paddingLeft
            val paddingTop = card.paddingTop
            val paddingRight = card.paddingRight
            val paddingBottom = card.paddingBottom
            card.setBackgroundResource(cardRes)
            card.setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
        }

        buttons.forEach { button ->
            val paddingLeft = button.paddingLeft
            val paddingTop = button.paddingTop
            val paddingRight = button.paddingRight
            val paddingBottom = button.paddingBottom
            button.setBackgroundResource(buttonRes)
            button.setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
        }

        animatedContainers.forEach { container ->
            if (config.animationsEnabled) {
                if (container.layoutTransition == null) {
                    container.layoutTransition = LayoutTransition()
                }
            } else {
                container.layoutTransition = null
            }
        }
    }
}
