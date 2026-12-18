package com.carlauncher.launcher.gps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.carlauncher.contracts.navigation.GpsLiveFix
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Rastreador GPS satelital nativo (100% offline, no requiere tarjeta SIM ni datos móviles).
 * Provee velocidad satelital de respaldo cuando el OBD-II está desconectado, rumbo y altitud.
 */
@Singleton
class GpsLocationTracker @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val _liveFix = MutableStateFlow(
        GpsLiveFix(
            latitude = DEFAULT_MEXICO_LAT,
            longitude = DEFAULT_MEXICO_LON,
            speedKmh = 0,
            altitudeMeters = null,
            bearingDegrees = null,
            compassDirection = "--",
            hasFix = false,
            updatedAtMillis = 0L
        )
    )
    val liveFix: StateFlow<GpsLiveFix> = _liveFix.asStateFlow()

    @Volatile
    private var tracking = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            updateFromLocation(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startTracking() {
        if (tracking || !hasLocationPermission()) return
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return

        try {
            val providers = lm.getProviders(true)
            var bestLastKnown: Location? = null
            for (p in providers) {
                val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (bestLastKnown == null || loc.time > bestLastKnown.time) {
                    bestLastKnown = loc
                }
            }
            if (bestLastKnown != null) {
                updateFromLocation(bestLastKnown)
            }

            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    750L,
                    1.5f,
                    listener,
                    Looper.getMainLooper()
                )
                tracking = true
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    2500L,
                    5f,
                    listener,
                    Looper.getMainLooper()
                )
                tracking = true
            }
        } catch (_: Throwable) {
            // Protección defensiva para ROMs de estéreos chinos
        }
    }

    @Synchronized
    fun stopTracking() {
        if (!tracking) return
        tracking = false
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        runCatching { lm.removeUpdates(listener) }
    }

    private fun updateFromLocation(loc: Location) {
        val rawKmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        val cleanSpeedKmh = if (rawKmh < 1.8f) 0 else rawKmh.roundToInt()
        val bearing = if (rawKmh >= MIN_BEARING_SPEED_KMH && loc.hasBearing()) {
            loc.bearing
        } else {
            _liveFix.value.bearingDegrees
        }
        val altitude = if (loc.hasAltitude()) loc.altitude.roundToInt() else _liveFix.value.altitudeMeters

        _liveFix.value = GpsLiveFix(
            latitude = loc.latitude,
            longitude = loc.longitude,
            speedKmh = cleanSpeedKmh,
            altitudeMeters = altitude,
            bearingDegrees = bearing,
            compassDirection = bearingToCardinalEs(bearing),
            hasFix = true,
            updatedAtMillis = System.currentTimeMillis(),
            rawSpeedKmh = rawKmh
        )
    }

    companion object {
        // Centro inicial en México (CDMX / Zócalo - Reforma) antes de adquirir satélites
        const val DEFAULT_MEXICO_LAT = 19.4326
        const val DEFAULT_MEXICO_LON = -99.1332
        const val MIN_BEARING_SPEED_KMH = 3.0f

        internal fun bearingToCardinalEs(bearing: Float?): String {
            if (bearing == null || bearing.isNaN()) return "--"
            val norm = ((bearing % 360f) + 360f) % 360f
            return when {
                norm >= 337.5f || norm < 22.5f -> "N"
                norm < 67.5f -> "NE"
                norm < 112.5f -> "E"
                norm < 157.5f -> "SE"
                norm < 202.5f -> "S"
                norm < 247.5f -> "SO"
                norm < 292.5f -> "O"
                else -> "NO"
            }
        }
    }
}
