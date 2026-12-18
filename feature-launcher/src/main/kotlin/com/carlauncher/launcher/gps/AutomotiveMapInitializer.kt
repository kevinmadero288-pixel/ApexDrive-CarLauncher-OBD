package com.carlauncher.launcher.gps

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.ViewGroup
import android.widget.FrameLayout
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory.backgroundColor
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Inicializador y estilizador vectorial GPU (MapLibre GL OpenGL ES):
 * - Renderiza en TextureView (textureMode = true) para recortarse limpiamente dentro de tarjetas
 *   con bordes redondeados de 22-24dp y evitar fallos EGL/SurfaceView en estéreos Android chinos.
 * - Usa cartografía vectorial OpenFreeMap (esquema OpenMapTiles) donde el nivel z14 vectorial
 *   contiene toda la geometría de calles y se reescala con nitidez total hasta zoom 18+ offline.
 * - Incluye fallback local instantáneo en assets si arranca por primera vez sin red ni caché.
 */
object AutomotiveMapInitializer {

    const val DARK_COCKPIT_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"
    const val DAY_COCKPIT_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    const val FALLBACK_STYLE_URL = "asset://map_style_cockpit_fallback.json"

    const val VEHICLE_ICON_ID = "apexdrive-vehicle-puck"
    const val DESTINATION_ICON_ID = "apexdrive-dest-pin"

    private val initialized = AtomicBoolean(false)

    fun ensureInitialized(context: Context): Boolean {
        return runCatching {
            val appCtx = context.applicationContext
            MapLibre.getInstance(appCtx)
            if (initialized.compareAndSet(false, true)) {
                runCatching {
                    OfflineManager.getInstance(appCtx).setOfflineMapboxTileCountLimit(150_000L)
                }
            }
            true
        }.getOrDefault(false)
    }

    fun setNetworkConnected(context: Context, connected: Boolean) {
        if (!ensureInitialized(context)) return
        runCatching {
            MapLibre.setConnected(connected)
        }
    }

    /**
     * Crea e inserta de forma segura un [MapView] acelerado en [container].
     * Si el entorno carece de OpenGL ES válido, captura cualquier excepción sin crashear el launcher.
     */
    fun attachCockpitMapView(
        container: FrameLayout,
        interactive: Boolean = true
    ): MapView? {
        val ctx = container.context
        if (!ensureInitialized(ctx)) return null
        return runCatching {
            container.removeAllViews()
            val options = MapLibreMapOptions.createFromAttributes(ctx)
                .textureMode(true)
                .compassEnabled(false)
                .logoEnabled(false)
                .attributionEnabled(false)
                .minZoomPreference(4.0)
                .maxZoomPreference(18.5)
                .rotateGesturesEnabled(interactive)
                .scrollGesturesEnabled(interactive)
                .zoomGesturesEnabled(interactive)
                .tiltGesturesEnabled(interactive)
                .doubleTapGesturesEnabled(interactive)

            MapView(ctx, options).also { mv ->
                mv.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                container.addView(mv)
            }
        }.getOrNull()
    }

    fun resolvePreferredStyleUrl(context: Context): String {
        val uiNight = (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return if (uiNight) DARK_COCKPIT_STYLE_URL else DAY_COCKPIT_STYLE_URL
    }

    fun applyCockpitStyle(
        mapView: MapView,
        map: MapLibreMap,
        onStyleReady: (Style) -> Unit
    ) {
        val targetUrl = resolvePreferredStyleUrl(mapView.context)
        val isNight = targetUrl == DARK_COCKPIT_STYLE_URL
        var fallbackApplied = false

        mapView.addOnDidFailLoadingMapListener {
            if (!fallbackApplied) {
                fallbackApplied = true
                runCatching {
                    map.setStyle(Style.Builder().fromUri(FALLBACK_STYLE_URL)) { fallbackStyle ->
                        registerCockpitIcons(mapView.context, fallbackStyle)
                        onStyleReady(fallbackStyle)
                    }
                }
            }
        }

        map.setStyle(Style.Builder().fromUri(targetUrl)) { style ->
            if (isNight) {
                tuneDarkCockpitPalette(style)
            }
            registerCockpitIcons(mapView.context, style)
            onStyleReady(style)
        }
    }

    private fun tuneDarkCockpitPalette(style: Style) {
        runCatching {
            (style.getLayer("background") as? BackgroundLayer)?.setProperties(
                backgroundColor(Color.parseColor("#0C0F16"))
            )
            (style.getLayer("water") as? FillLayer)?.setProperties(
                fillColor(Color.parseColor("#0E1D2D"))
            )
            (style.getLayer("building") as? FillLayer)?.setProperties(
                fillColor(Color.parseColor("#141923"))
            )
            (style.getLayer("landuse_park") as? FillLayer)?.setProperties(
                fillColor(Color.parseColor("#101D19"))
            )
            (style.getLayer("landcover_wood") as? FillLayer)?.setProperties(
                fillColor(Color.parseColor("#101D19"))
            )
        }
    }

    private fun registerCockpitIcons(context: Context, style: Style) {
        runCatching {
            if (style.getImage(VEHICLE_ICON_ID) == null) {
                style.addImage(VEHICLE_ICON_ID, buildVehiclePuckBitmap(context))
            }
            if (style.getImage(DESTINATION_ICON_ID) == null) {
                style.addImage(DESTINATION_ICON_ID, buildDestinationPinBitmap(context))
            }
        }
    }

    /**
     * Renderiza un puntero automotriz tipo MBUX / CarPlay con cono direccional de luz cian,
     * halo translúcido y flecha blanca/azul hielo de alto contraste apuntando a 0° Norte.
     */
    private fun buildVehiclePuckBitmap(context: Context): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val sizePx = (76f * density).toInt().coerceAtLeast(96)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = sizePx / 2f
        val cy = sizePx * 0.56f

        // 1. Cono frontal sutil de faros apuntando hacia adelante (arriba)
        val beamPath = Path().apply {
            moveTo(cx, cy)
            lineTo(cx - sizePx * 0.30f, sizePx * 0.03f)
            lineTo(cx + sizePx * 0.30f, sizePx * 0.03f)
            close()
        }
        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, cy, cx, sizePx * 0.03f,
                intArrayOf(
                    Color.argb(90, 56, 189, 248),
                    Color.argb(28, 56, 189, 248),
                    Color.argb(0, 56, 189, 248)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(beamPath, beamPaint)

        // 2. Halo radial alrededor del vehículo
        val haloRadius = sizePx * 0.27f
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx, cy, haloRadius,
                intArrayOf(
                    Color.argb(96, 56, 189, 248),
                    Color.argb(36, 56, 189, 248),
                    Color.argb(0, 56, 189, 248)
                ),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, haloRadius, haloPaint)

        // 3. Flecha automotriz biselada con borde blanco puro y núcleo azul hielo #38BDF8
        val r = sizePx * 0.19f
        val arrowPath = Path().apply {
            moveTo(cx, cy - r * 1.18f)
            lineTo(cx + r * 0.92f, cy + r * 0.95f)
            lineTo(cx, cy + r * 0.46f)
            lineTo(cx - r * 0.92f, cy + r * 0.95f)
            close()
        }

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(115, 0, 0, 0)
        }
        canvas.save()
        canvas.translate(0f, 2f * density)
        canvas.drawPath(arrowPath, shadowPaint)
        canvas.restore()

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#38BDF8")
        }
        canvas.drawPath(arrowPath, fillPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * density
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        canvas.drawPath(arrowPath, borderPaint)

        return bmp
    }

    private fun buildDestinationPinBitmap(context: Context): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val sizePx = (36f * density).toInt().coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = sizePx / 2f
        val cy = sizePx / 2f

        val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#38BDF8")
        }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
            color = Color.WHITE
        }
        val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#080A0E")
        }
        val rad = sizePx * 0.34f
        canvas.drawCircle(cx, cy, rad, outer)
        canvas.drawCircle(cx, cy, rad, ring)
        canvas.drawCircle(cx, cy, rad * 0.42f, inner)
        return bmp
    }
}
