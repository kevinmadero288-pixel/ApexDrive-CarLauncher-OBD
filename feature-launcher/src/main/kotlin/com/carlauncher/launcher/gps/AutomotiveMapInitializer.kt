package com.carlauncher.launcher.gps

import android.content.Context
import android.content.res.Configuration as AndroidConfig
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Inicializador y estilizador automotriz para MapView (osmdroid):
 * - Almacena mapas offline en filesDir/osmdroid (fuera de cacheDir para que limpiar caché
 *   del launcher nunca borre los estados de México descargados por el usuario).
 * - Aplica filtro matricial nocturno de cabina premium (#0B0E14 grafito + vías cian/ámbar)
 *   con costo cero de RAM extra y 60 FPS en GPU.
 */
object AutomotiveMapInitializer {

    private val initialized = AtomicBoolean(false)

    // Matriz oscura estilo cabina BMW iDrive / Tesla: invierte luminancia y entona hacia azul grafito #0B0E14
    private val NIGHT_COCKPIT_COLOR_FILTER: ColorMatrixColorFilter by lazy {
        val invertAndTint = ColorMatrix(
            floatArrayOf(
                -0.82f, 0.0f, 0.0f, 0.0f, 215f,
                0.0f, -0.80f, 0.0f, 0.0f, 222f,
                0.0f, 0.0f, -0.72f, 0.0f, 236f,
                0.0f, 0.0f, 0.0f, 1.0f, 0f
            )
        )
        val desaturate = ColorMatrix().apply { setSaturation(0.65f) }
        desaturate.postConcat(invertAndTint)
        ColorMatrixColorFilter(desaturate)
    }

    fun ensureInitialized(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            val appCtx = context.applicationContext
            val baseDir = File(appCtx.filesDir, "osmdroid").apply { mkdirs() }
            val tileCache = File(baseDir, "tiles").apply { mkdirs() }

            val cfg = Configuration.getInstance()
            cfg.userAgentValue = "${appCtx.packageName}/ApexDrive-2.0"
            cfg.osmdroidBasePath = baseDir
            cfg.osmdroidTileCache = tileCache
            cfg.tileFileSystemCacheMaxBytes = 2L * 1024L * 1024L * 1024L // Hasta 2 GB para múltiples estados
            cfg.tileFileSystemCacheTrimBytes = 1800L * 1024L * 1024L
        }
    }

    fun styleMapViewForCockpit(mapView: MapView, interactive: Boolean = true) {
        ensureInitialized(mapView.context)
        mapView.setTileSource(TileSourceFactory.MAPNIK)
        mapView.setMultiTouchControls(interactive)
        mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        mapView.isTilesScaledToDpi = true
        syncMapDayNightFilter(mapView)
    }

    fun syncMapDayNightFilter(mapView: MapView) {
        val uiNight = (mapView.context.resources.configuration.uiMode and
            AndroidConfig.UI_MODE_NIGHT_MASK) == AndroidConfig.UI_MODE_NIGHT_YES
        mapView.overlayManager.tilesOverlay.setColorFilter(
            if (uiNight) NIGHT_COCKPIT_COLOR_FILTER else null
        )
        mapView.invalidate()
    }
}
