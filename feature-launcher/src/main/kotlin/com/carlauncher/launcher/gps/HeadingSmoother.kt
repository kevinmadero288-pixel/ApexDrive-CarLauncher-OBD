package com.carlauncher.launcher.gps

import kotlin.math.abs

/**
 * Suavizador de rumbo (Heading-Up) por arco más corto con congelamiento por debajo de 3 km/h:
 * - Si velocidad < 3.0 km/h (detenido o tráfico lento), congela el ángulo actual sin girar.
 * - Interpola a través de 0°/360° por el camino más corto evitando giros bruscos de 350°+.
 */
class HeadingSmoother(
    private val minRotationSpeedKmh: Float = MIN_ROTATION_SPEED_KMH,
    private val smoothingAlpha: Float = 0.28f,
    private val deadbandDegrees: Float = 1.0f
) {
    var currentHeadingDegrees: Float = 0f
        private set

    private var initialized = false

    fun update(targetBearingDegrees: Float?, speedKmh: Float): Float {
        if (targetBearingDegrees == null || targetBearingDegrees.isNaN()) {
            return currentHeadingDegrees
        }
        if (speedKmh < minRotationSpeedKmh) {
            return currentHeadingDegrees
        }

        val target = normalizeDegrees(targetBearingDegrees)
        if (!initialized) {
            initialized = true
            currentHeadingDegrees = target
            return currentHeadingDegrees
        }

        val delta = shortestAngleDelta(currentHeadingDegrees, target)
        if (abs(delta) < deadbandDegrees) {
            return currentHeadingDegrees
        }

        currentHeadingDegrees = normalizeDegrees(currentHeadingDegrees + delta * smoothingAlpha)
        return currentHeadingDegrees
    }

    companion object {
        const val MIN_ROTATION_SPEED_KMH = 3.0f

        fun normalizeDegrees(deg: Float): Float = ((deg % 360f) + 360f) % 360f

        fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float =
            ((normalizeDegrees(toDeg) - normalizeDegrees(fromDeg) + 540f) % 360f) - 180f
    }
}
