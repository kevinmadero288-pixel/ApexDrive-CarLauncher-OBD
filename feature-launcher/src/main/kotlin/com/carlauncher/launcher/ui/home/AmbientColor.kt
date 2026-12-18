package com.carlauncher.launcher.ui.home

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Extracción ligera del color dominante de una carátula (equivalente simplificado a Palette "vibrant"):
 * reduce a 32x32, pondera por saturación/luminosidad y devuelve un color apto para resplandor ambiental.
 */
object AmbientColor {

    fun dominant(source: Bitmap): Int {
        val small = Bitmap.createScaledBitmap(source, 32, 32, true)
        val px = IntArray(32 * 32)
        small.getPixels(px, 0, 32, 0, 0, 32, 32)
        if (small !== source) small.recycle()

        var r = 0.0
        var g = 0.0
        var b = 0.0
        var wSum = 0.0
        val hsv = FloatArray(3)
        for (c in px) {
            Color.colorToHSV(c, hsv)
            val sat = hsv[1]
            val v = hsv[2]
            if (v < 0.12f) continue // ignora negros puros
            val weight = (0.15 + sat * sat * 1.6) * (if (v > 0.92f && sat < 0.1f) 0.3 else 1.0)
            r += Color.red(c) * weight
            g += Color.green(c) * weight
            b += Color.blue(c) * weight
            wSum += weight
        }
        if (wSum <= 0.0) return 0xFFFFFFFF.toInt()
        val avg = Color.rgb((r / wSum).toInt(), (g / wSum).toInt(), (b / wSum).toInt())
        Color.colorToHSV(avg, hsv)
        hsv[1] = (hsv[1] * 1.15f).coerceIn(0f, 1f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.95f)
        return Color.HSVToColor(hsv)
    }
}
