package com.carlauncher.launcher.gps

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.carlauncher.contracts.navigation.GpsLiveFix
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Controlador de Modo Conducción Vectorial sobre MapLibre GL:
 * - Elimina crashes por marcadores nulos o bloqueos SQLite de osmdroid.
 * - Zoom de conducción equilibrado (14.8 por defecto ≈ vista de 5–6 cuadras adelante)
 *   + controles directos +/- que ajustan y guardan el zoom preferido del conductor sin perder seguimiento.
 * - Perspectiva 3D ligera de cabina (32°) con vehículo desplazado al tercio inferior para ver camino adelante.
 * - Modo Heading-Up suavizado con congelamiento de rotación cuando velocidad < 3 km/h.
 */
class DrivingMapController(
    private val container: FrameLayout,
    lifecycleOwner: LifecycleOwner,
    savedInstanceState: Bundle? = null,
    interactive: Boolean = true,
    private val onFollowModeChanged: (Boolean) -> Unit
) {
    private val context: Context = container.context
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val headingSmoother = HeadingSmoother()

    private var mapView: MapView? = null
    private var mapLibreMap: MapLibreMap? = null
    private var currentStyle: Style? = null
    private var isDestroyed = false

    private var vehicleSource: GeoJsonSource? = null
    private var routeSource: GeoJsonSource? = null
    private var destinationSource: GeoJsonSource? = null

    var isFollowing: Boolean = true
        private set

    var preferredDrivingZoom: Double =
        prefs.getFloat(KEY_PREFERRED_ZOOM, DEFAULT_DRIVING_ZOOM.toFloat())
            .toDouble()
            .coerceIn(MIN_DRIVING_ZOOM, MAX_DRIVING_ZOOM)
        private set

    private var displayedHeadingDeg: Float = 0f
    private var lastFix: GpsLiveFix? = null
    private var destinationLatLng: LatLng? = null
    private var programmaticCameraMove = false
    private var initialFixCentered = false

    init {
        val mv = AutomotiveMapInitializer.attachCockpitMapView(container, interactive)
        mapView = mv
        runCatching { mv?.onCreate(savedInstanceState) }

        lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                if (!isDestroyed) runCatching { mapView?.onStart() }
            }

            override fun onResume(owner: LifecycleOwner) {
                if (!isDestroyed) runCatching { mapView?.onResume() }
            }

            override fun onPause(owner: LifecycleOwner) {
                if (!isDestroyed) runCatching { mapView?.onPause() }
            }

            override fun onStop(owner: LifecycleOwner) {
                if (!isDestroyed) runCatching { mapView?.onStop() }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                destroyInternal()
            }
        })

        mv?.getMapAsync { map ->
            if (isDestroyed) return@getMapAsync
            mapLibreMap = map

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && !programmaticCameraMove) {
                    if (isFollowing) {
                        isFollowing = false
                        onFollowModeChanged(false)
                    }
                }
            }

            loadOrReloadStyle()
        }
    }

    fun syncDayNightStyle() {
        if (isDestroyed || mapLibreMap == null) return
        loadOrReloadStyle()
    }

    fun setNetworkEnabled(enabled: Boolean) {
        AutomotiveMapInitializer.setNetworkConnected(context, enabled)
    }

    fun zoomIn(animationsEnabled: Boolean = true) {
        val map = mapLibreMap
        if (isFollowing) {
            preferredDrivingZoom = (preferredDrivingZoom + ZOOM_STEP).coerceAtMost(MAX_DRIVING_ZOOM)
            prefs.edit().putFloat(KEY_PREFERRED_ZOOM, preferredDrivingZoom.toFloat()).apply()
            applyCameraForCurrentState(animationsEnabled = animationsEnabled, durationMs = 220)
        } else if (map != null) {
            val next = (map.cameraPosition.zoom + ZOOM_STEP).coerceAtMost(18.2)
            moveOrEase(map, CameraUpdateFactory.zoomTo(next), animationsEnabled, 220)
        }
    }

    fun zoomOut(animationsEnabled: Boolean = true) {
        val map = mapLibreMap
        if (isFollowing) {
            preferredDrivingZoom = (preferredDrivingZoom - ZOOM_STEP).coerceAtLeast(MIN_DRIVING_ZOOM)
            prefs.edit().putFloat(KEY_PREFERRED_ZOOM, preferredDrivingZoom.toFloat()).apply()
            applyCameraForCurrentState(animationsEnabled = animationsEnabled, durationMs = 220)
        } else if (map != null) {
            val next = (map.cameraPosition.zoom - ZOOM_STEP).coerceAtLeast(4.5)
            moveOrEase(map, CameraUpdateFactory.zoomTo(next), animationsEnabled, 220)
        }
    }

    fun updateVehicleFix(
        fix: GpsLiveFix,
        obdSpeedKmh: Int?,
        animationsEnabled: Boolean
    ) {
        if (isDestroyed) return
        lastFix = fix

        val effectiveSpeedKmh = obdSpeedKmh?.toFloat() ?: fix.rawSpeedKmh
        val smoothedHeading = headingSmoother.update(fix.bearingDegrees, effectiveSpeedKmh)
        if (effectiveSpeedKmh >= HeadingSmoother.MIN_ROTATION_SPEED_KMH && fix.bearingDegrees != null) {
            displayedHeadingDeg = smoothedHeading
        }

        refreshGeoJsonOverlays()

        if (isFollowing) {
            if (fix.hasFix) {
                val firstFix = !initialFixCentered
                initialFixCentered = true
                applyCameraForCurrentState(
                    animationsEnabled = animationsEnabled && !firstFix,
                    durationMs = 380
                )
            } else if (!initialFixCentered) {
                applyOverviewMexicoCamera(fix)
            }
        }
    }

    fun recenter(animationsEnabled: Boolean = true) {
        if (isDestroyed) return
        isFollowing = true
        onFollowModeChanged(true)
        applyCameraForCurrentState(animationsEnabled = animationsEnabled, durationMs = 380)
    }

    fun focusExternalPoint(lat: Double, lon: Double, zoom: Double = 12.8, animationsEnabled: Boolean = true) {
        if (isDestroyed) return
        if (isFollowing) {
            isFollowing = false
            onFollowModeChanged(false)
        }
        val map = mapLibreMap ?: return
        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(zoom)
            .bearing(0.0)
            .tilt(0.0)
            .padding(0.0, 0.0, 0.0, 0.0)
            .build()
        moveOrEase(map, CameraUpdateFactory.newCameraPosition(pos), animationsEnabled, 450)
    }

    fun setDestination(lat: Double, lon: Double) {
        destinationLatLng = LatLng(lat, lon)
        refreshGeoJsonOverlays()
    }

    fun clearDestination() {
        destinationLatLng = null
        refreshGeoJsonOverlays()
    }

    fun onLowMemory() {
        if (!isDestroyed) runCatching { mapView?.onLowMemory() }
    }

    fun onSaveInstanceState(outState: Bundle) {
        if (!isDestroyed) runCatching { mapView?.onSaveInstanceState(outState) }
    }

    fun onDestroy() {
        destroyInternal()
    }

    private fun destroyInternal() {
        if (isDestroyed) return
        isDestroyed = true
        mapLibreMap = null
        currentStyle = null
        vehicleSource = null
        routeSource = null
        destinationSource = null
        runCatching { mapView?.onDestroy() }
        mapView = null
    }

    private fun loadOrReloadStyle() {
        val mv = mapView ?: return
        val map = mapLibreMap ?: return
        AutomotiveMapInitializer.applyCockpitStyle(mv, map) { style ->
            if (isDestroyed) return@applyCockpitStyle
            currentStyle = style
            installCockpitLayers(style)
            refreshGeoJsonOverlays()
            val fix = lastFix
            if (isFollowing && fix != null) {
                if (fix.hasFix) {
                    applyCameraForCurrentState(animationsEnabled = false, durationMs = 0)
                } else {
                    applyOverviewMexicoCamera(fix)
                }
            }
        }
    }

    private fun installCockpitLayers(style: Style) {
        runCatching {
            val rSrc = GeoJsonSource(SOURCE_ROUTE_ID, FeatureCollection.fromFeatures(emptyArray()))
            val dSrc = GeoJsonSource(SOURCE_DEST_ID, FeatureCollection.fromFeatures(emptyArray()))
            val vSrc = GeoJsonSource(SOURCE_VEHICLE_ID, FeatureCollection.fromFeatures(emptyArray()))

            if (style.getSource(SOURCE_ROUTE_ID) == null) style.addSource(rSrc)
            if (style.getSource(SOURCE_DEST_ID) == null) style.addSource(dSrc)
            if (style.getSource(SOURCE_VEHICLE_ID) == null) style.addSource(vSrc)

            routeSource = style.getSourceAs(SOURCE_ROUTE_ID)
            destinationSource = style.getSourceAs(SOURCE_DEST_ID)
            vehicleSource = style.getSourceAs(SOURCE_VEHICLE_ID)

            // Trazo luminoso de ruta estilo MBUX / CarPlay (halo + línea azul hielo)
            if (style.getLayer(LAYER_ROUTE_GLOW_ID) == null) {
                style.addLayer(
                    LineLayer(LAYER_ROUTE_GLOW_ID, SOURCE_ROUTE_ID).withProperties(
                        lineColor(Color.parseColor("#38BDF8")),
                        lineOpacity(0.28f),
                        lineWidth(11f),
                        lineCap(Property.LINE_CAP_ROUND),
                        lineJoin(Property.LINE_JOIN_ROUND)
                    )
                )
            }
            if (style.getLayer(LAYER_ROUTE_MAIN_ID) == null) {
                style.addLayer(
                    LineLayer(LAYER_ROUTE_MAIN_ID, SOURCE_ROUTE_ID).withProperties(
                        lineColor(Color.parseColor("#38BDF8")),
                        lineOpacity(0.95f),
                        lineWidth(5f),
                        lineCap(Property.LINE_CAP_ROUND),
                        lineJoin(Property.LINE_JOIN_ROUND)
                    )
                )
            }

            if (style.getLayer(LAYER_DEST_ID) == null) {
                style.addLayer(
                    SymbolLayer(LAYER_DEST_ID, SOURCE_DEST_ID).withProperties(
                        iconImage(AutomotiveMapInitializer.DESTINATION_ICON_ID),
                        iconAllowOverlap(true),
                        iconIgnorePlacement(true)
                    )
                )
            }

            if (style.getLayer(LAYER_VEHICLE_ID) == null) {
                val symbol = SymbolLayer(LAYER_VEHICLE_ID, SOURCE_VEHICLE_ID).withProperties(
                    iconImage(AutomotiveMapInitializer.VEHICLE_ICON_ID),
                    iconAnchor(Property.ICON_ANCHOR_CENTER),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true)
                )
                symbol.setProperties(
                    org.maplibre.android.style.layers.PropertyFactory.iconRotate(
                        org.maplibre.android.style.expressions.Expression.get(PROP_HEADING)
                    )
                )
                style.addLayer(symbol)
            }
        }
    }

    private fun refreshGeoJsonOverlays() {
        val fix = lastFix ?: return
        runCatching {
            val vehicleFeature = Feature.fromGeometry(Point.fromLngLat(fix.longitude, fix.latitude)).apply {
                addNumberProperty(PROP_HEADING, displayedHeadingDeg)
            }
            vehicleSource?.setGeoJson(vehicleFeature)

            val dest = destinationLatLng
            if (dest != null) {
                destinationSource?.setGeoJson(
                    Feature.fromGeometry(Point.fromLngLat(dest.longitude, dest.latitude))
                )
                val line = LineString.fromLngLats(
                    listOf(
                        Point.fromLngLat(fix.longitude, fix.latitude),
                        Point.fromLngLat(dest.longitude, dest.latitude)
                    )
                )
                routeSource?.setGeoJson(Feature.fromGeometry(line))
            } else {
                destinationSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
                routeSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            }
        }
    }

    private fun applyOverviewMexicoCamera(fix: GpsLiveFix) {
        val map = mapLibreMap ?: return
        val pos = CameraPosition.Builder()
            .target(LatLng(fix.latitude, fix.longitude))
            .zoom(5.6)
            .bearing(0.0)
            .tilt(0.0)
            .padding(0.0, 0.0, 0.0, 0.0)
            .build()
        programmaticCameraMove = true
        runCatching { map.moveCamera(CameraUpdateFactory.newCameraPosition(pos)) }
        programmaticCameraMove = false
    }

    private fun applyCameraForCurrentState(animationsEnabled: Boolean, durationMs: Int) {
        val map = mapLibreMap ?: return
        val fix = lastFix ?: return
        val h = container.height.takeIf { it > 0 } ?: 0
        // Desplaza el punto del vehículo al tercio inferior para ver ~70% camino hacia adelante
        val topPad = (h * LOOK_AHEAD_TOP_PADDING_FRACTION).toDouble()
        val zoom = if (fix.hasFix) preferredDrivingZoom else 6.0
        val tilt = if (fix.hasFix && preferredDrivingZoom >= 13.5) DRIVING_TILT_DEG else 0.0

        val pos = CameraPosition.Builder()
            .target(LatLng(fix.latitude, fix.longitude))
            .zoom(zoom)
            .bearing(displayedHeadingDeg.toDouble())
            .tilt(tilt)
            .padding(0.0, topPad, 0.0, 0.0)
            .build()

        moveOrEase(map, CameraUpdateFactory.newCameraPosition(pos), animationsEnabled, durationMs)
    }

    private fun moveOrEase(
        map: MapLibreMap,
        update: org.maplibre.android.camera.CameraUpdate,
        animationsEnabled: Boolean,
        durationMs: Int
    ) {
        programmaticCameraMove = true
        runCatching {
            if (animationsEnabled && durationMs > 0) {
                map.easeCamera(update, durationMs, object : MapLibreMap.CancelableCallback {
                    override fun onCancel() {
                        programmaticCameraMove = false
                    }

                    override fun onFinish() {
                        programmaticCameraMove = false
                    }
                })
            } else {
                map.moveCamera(update)
                programmaticCameraMove = false
            }
        }.onFailure {
            programmaticCameraMove = false
        }
    }

    companion object {
        const val DEFAULT_DRIVING_ZOOM = 14.8
        const val MIN_DRIVING_ZOOM = 11.0
        const val MAX_DRIVING_ZOOM = 17.2
        private const val ZOOM_STEP = 0.75
        private const val DRIVING_TILT_DEG = 32.0
        private const val LOOK_AHEAD_TOP_PADDING_FRACTION = 0.28f

        private const val PREFS_NAME = "apexdrive_driving_map_prefs"
        private const val KEY_PREFERRED_ZOOM = "preferred_driving_zoom_v21"

        private const val SOURCE_VEHICLE_ID = "apex-vehicle-src"
        private const val SOURCE_ROUTE_ID = "apex-route-src"
        private const val SOURCE_DEST_ID = "apex-dest-src"
        private const val LAYER_VEHICLE_ID = "apex-vehicle-layer"
        private const val LAYER_ROUTE_GLOW_ID = "apex-route-glow-layer"
        private const val LAYER_ROUTE_MAIN_ID = "apex-route-main-layer"
        private const val LAYER_DEST_ID = "apex-dest-layer"
        private const val PROP_HEADING = "heading"
    }
}
