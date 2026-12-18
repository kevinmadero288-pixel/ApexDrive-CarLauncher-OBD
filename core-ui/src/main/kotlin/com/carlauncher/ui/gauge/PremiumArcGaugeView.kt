package com.carlauncher.ui.gauge

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.carlauncher.ui.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Instrumento automotriz premium en arco de 270° estilo Porsche PCM / Mercedes AMG:
 * - Esfera radial profunda con bisel fino, numeración escalada automática (km/h o RPM x1000),
 *   barrido luminoso con halo sutil y lectura central tabular (0 allocs por frame).
 */
class PremiumArcGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val arcRect = RectF()
    private val outerRingRect = RectF()

    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val dialFacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val redlineTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val glowArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val activeArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val scaleLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    private val tipDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val valueTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.08f
    }

    private var maxValue: Float = 220f
    private var displayedValue: Float = 0f
    private var hasValidReading: Boolean = false
    private var unitLabel: String = "km/h"
    private var sourceBadge: String = "VELOCÍMETRO"
    private var smoothAnimationEnabled: Boolean = true
    private var animator: ValueAnimator? = null

    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0
    private var dialShader: Shader? = null

    private var accentColor: Int = ContextCompat.getColor(context, R.color.hmi_accent)
    private var warningColor: Int = ContextCompat.getColor(context, R.color.hmi_severity_medium)
    private var criticalColor: Int = ContextCompat.getColor(context, R.color.hmi_severity_critical)
    private var textPrimaryColor: Int = ContextCompat.getColor(context, R.color.hmi_text_primary)
    private var textSecondaryColor: Int = ContextCompat.getColor(context, R.color.hmi_text_secondary)
    private var textMutedColor: Int = ContextCompat.getColor(context, R.color.hmi_text_muted)
    private var cardColor: Int = ContextCompat.getColor(context, R.color.hmi_card)
    private var borderColor: Int = ContextCompat.getColor(context, R.color.hmi_border)

    fun configureGauge(
        maxVal: Float,
        unit: String,
        badge: String,
        animationsEnabled: Boolean = smoothAnimationEnabled
    ) {
        maxValue = maxVal.coerceAtLeast(1f)
        unitLabel = unit
        sourceBadge = badge
        smoothAnimationEnabled = animationsEnabled
        refreshThemeColors()
        dialShader = null
        invalidate()
    }

    fun setAnimationsEnabled(enabled: Boolean) {
        smoothAnimationEnabled = enabled
        if (!enabled) {
            animator?.cancel()
        }
    }

    fun updateReading(value: Float?, badge: String? = null, unit: String? = null) {
        if (badge != null) sourceBadge = badge
        if (unit != null) unitLabel = unit

        if (value == null) {
            animator?.cancel()
            hasValidReading = false
            displayedValue = 0f
            invalidate()
            return
        }

        val clamped = value.coerceIn(0f, maxValue)
        val wasValid = hasValidReading
        hasValidReading = true

        if (!smoothAnimationEnabled || !wasValid) {
            animator?.cancel()
            displayedValue = clamped
            invalidate()
            return
        }

        animator?.cancel()
        animator = ValueAnimator.ofFloat(displayedValue, clamped).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                displayedValue = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun refreshThemeColors() {
        accentColor = ContextCompat.getColor(context, R.color.hmi_accent)
        warningColor = ContextCompat.getColor(context, R.color.hmi_severity_medium)
        criticalColor = ContextCompat.getColor(context, R.color.hmi_severity_critical)
        textPrimaryColor = ContextCompat.getColor(context, R.color.hmi_text_primary)
        textSecondaryColor = ContextCompat.getColor(context, R.color.hmi_text_secondary)
        textMutedColor = ContextCompat.getColor(context, R.color.hmi_text_muted)
        cardColor = ContextCompat.getColor(context, R.color.hmi_card)
        borderColor = ContextCompat.getColor(context, R.color.hmi_border)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 10f || h <= 10f) return

        val density = resources.displayMetrics.density
        val size = min(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val outerRadius = (size / 2f) - (4f * density)

        if (dialShader == null || cachedWidth != width || cachedHeight != height) {
            cachedWidth = width
            cachedHeight = height
            dialShader = RadialGradient(
                cx, cy - outerRadius * 0.15f, outerRadius.coerceAtLeast(8f),
                intArrayOf(
                    Color.argb(245, 28, 35, 50),
                    Color.argb(248, 16, 20, 29),
                    Color.argb(255, 10, 12, 18)
                ),
                floatArrayOf(0f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // 1. Esfera circular con profundidad radial y bisel fino
        outerRingRect.set(cx - outerRadius, cy - outerRadius, cx + outerRadius, cy + outerRadius)
        dialFacePaint.shader = dialShader
        dialFacePaint.color = cardColor
        canvas.drawOval(outerRingRect, dialFacePaint)

        bezelPaint.strokeWidth = 1.3f * density
        bezelPaint.color = borderColor
        canvas.drawOval(outerRingRect, bezelPaint)

        // 2. Pista del arco de 270° + zona roja deportiva (último 18%)
        val strokeW = (size * 0.062f).coerceIn(7f * density, 14f * density)
        val arcRadius = outerRadius - (11f * density) - (strokeW / 2f)
        arcRect.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)

        trackPaint.strokeWidth = strokeW
        trackPaint.color = Color.argb(38, 148, 163, 184)
        canvas.drawArc(arcRect, START_ANGLE, TOTAL_SWEEP, false, trackPaint)

        redlineTrackPaint.strokeWidth = strokeW * 0.58f
        redlineTrackPaint.color = Color.argb(85, Color.red(criticalColor), Color.green(criticalColor), Color.blue(criticalColor))
        canvas.drawArc(arcRect, START_ANGLE + (TOTAL_SWEEP * 0.82f), TOTAL_SWEEP * 0.18f, false, redlineTrackPaint)

        // 3. Marcas radiales y numeración de escala automotriz
        val tickOuter = arcRadius - (strokeW * 0.78f)
        val isTachThousands = maxValue >= 4000f
        scaleLabelPaint.textSize = (size * 0.056f).coerceIn(9f * density, 12.5f * density)

        for (i in 0..TICK_COUNT) {
            val fraction = i.toFloat() / TICK_COUNT.toFloat()
            val angleRad = Math.toRadians((START_ANGLE + fraction * TOTAL_SWEEP).toDouble())
            val isMajor = i % 3 == 0
            val tickLen = if (isMajor) 6.5f * density else 3.2f * density
            tickPaint.strokeWidth = if (isMajor) 1.9f * density else 1f * density
            tickPaint.color = when {
                fraction >= 0.82f -> criticalColor
                isMajor -> textSecondaryColor
                else -> textMutedColor
            }
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()
            canvas.drawLine(
                cx + cosA * (tickOuter - tickLen),
                cy + sinA * (tickOuter - tickLen),
                cx + cosA * tickOuter,
                cy + sinA * tickOuter,
                tickPaint
            )

            if (isMajor && size >= 135f * density) {
                val rawScale = maxValue * fraction
                val label = if (isTachThousands) {
                    (rawScale / 1000f).roundToInt().toString()
                } else {
                    ((rawScale / 10f).roundToInt() * 10).toString()
                }
                val labelRadius = tickOuter - tickLen - (9.5f * density)
                scaleLabelPaint.color = if (fraction >= 0.82f) criticalColor else textMutedColor
                canvas.drawText(
                    label,
                    cx + cosA * labelRadius,
                    cy + sinA * labelRadius + (scaleLabelPaint.textSize * 0.34f),
                    scaleLabelPaint
                )
            }
        }

        // 4. Barrido luminoso activo con halo sutil
        val fraction = if (hasValidReading) (displayedValue / maxValue).coerceIn(0f, 1f) else 0f
        val activeColor = when {
            fraction >= 0.84f -> criticalColor
            fraction >= 0.68f -> warningColor
            else -> accentColor
        }

        if (hasValidReading && fraction > 0.004f) {
            val sweep = TOTAL_SWEEP * fraction
            glowArcPaint.strokeWidth = strokeW * 1.65f
            glowArcPaint.color = Color.argb(46, Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor))
            canvas.drawArc(arcRect, START_ANGLE, sweep, false, glowArcPaint)

            activeArcPaint.strokeWidth = strokeW
            activeArcPaint.color = activeColor
            canvas.drawArc(arcRect, START_ANGLE, sweep, false, activeArcPaint)

            val tipAngleRad = Math.toRadians((START_ANGLE + sweep).toDouble())
            val tipX = cx + cos(tipAngleRad).toFloat() * arcRadius
            val tipY = cy + sin(tipAngleRad).toFloat() * arcRadius
            tipDotPaint.color = textPrimaryColor
            canvas.drawCircle(tipX, tipY, strokeW * 0.44f, tipDotPaint)
        }

        // 5. Lectura central tabular
        valueTextPaint.color = textPrimaryColor
        valueTextPaint.textSize = (size * 0.22f).coerceIn(22f * density, 50f * density)
        val displayStr = if (hasValidReading) displayedValue.roundToInt().toString() else "--"
        canvas.drawText(displayStr, cx, cy + (valueTextPaint.textSize * 0.22f), valueTextPaint)

        val displayUnit = if (isTachThousands) "$unitLabel ×1000" else unitLabel
        unitTextPaint.color = textSecondaryColor
        unitTextPaint.textSize = (size * 0.072f).coerceIn(10f * density, 14f * density)
        canvas.drawText(displayUnit, cx, cy + (valueTextPaint.textSize * 0.22f) + (unitTextPaint.textSize * 1.4f), unitTextPaint)

        badgeTextPaint.color = if (hasValidReading) activeColor else textMutedColor
        badgeTextPaint.textSize = (size * 0.058f).coerceIn(9.5f * density, 12f * density)
        canvas.drawText(sourceBadge, cx, cy - (valueTextPaint.textSize * 0.62f), badgeTextPaint)
    }

    companion object {
        private const val START_ANGLE = 135f
        private const val TOTAL_SWEEP = 270f
        private const val TICK_COUNT = 24
    }
}
