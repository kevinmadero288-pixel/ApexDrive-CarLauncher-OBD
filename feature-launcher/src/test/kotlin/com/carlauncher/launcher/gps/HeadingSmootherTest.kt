package com.carlauncher.launcher.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadingSmootherTest {

    @Test
    fun `freezes rotation strictly when speed is below 3 kmh`() {
        val smoother = HeadingSmoother()

        // Rumbo inicial válido a 25 km/h
        val initial = smoother.update(targetBearingDegrees = 45f, speedKmh = 25.0f)
        assertEquals(45f, initial, 0.01f)

        // Detenido o a paso muy lento (< 3 km/h): no debe girar ante ruido GPS de rumbo
        assertEquals(45f, smoother.update(180f, 0f), 0.01f)
        assertEquals(45f, smoother.update(290f, 1.5f), 0.01f)
        assertEquals(45f, smoother.update(12f, 2.99f), 0.01f)

        // Al alcanzar >= 3.0 km/h reanuda suavizado hacia el nuevo rumbo
        val resumed = smoother.update(targetBearingDegrees = 100f, speedKmh = 3.0f)
        assertTrue(resumed > 45f && resumed < 100f)
    }

    @Test
    fun `interpolates along shortest arc across 360-0 North wrap-around`() {
        val smoother = HeadingSmoother()
        smoother.update(355f, 40f)

        // 355° -> 5° debe avanzar por 355..360..5, no retroceder por 180°
        val stepCw = smoother.update(5f, 40f)
        assertTrue(
            "Se esperaba avance horario cerca del Norte (355..360 o 0..5), obtenido $stepCw",
            stepCw > 355f || stepCw <= 5f
        )

        // Inverso: 5° -> 355° debe girar antihorario cruzando 0°
        val smootherCcw = HeadingSmoother()
        smootherCcw.update(5f, 40f)
        val stepCcw = smootherCcw.update(355f, 40f)
        assertTrue(
            "Se esperaba giro antihorario cerca del Norte (0..5 o >=355), obtenido $stepCcw",
            stepCcw < 5f || stepCcw >= 355f
        )
    }

    @Test
    fun `preserves last heading when bearing is null or NaN`() {
        val smoother = HeadingSmoother()
        smoother.update(120f, 50f)

        assertEquals(120f, smoother.update(null, 50f), 0.01f)
        assertEquals(120f, smoother.update(Float.NaN, 50f), 0.01f)
    }
}
