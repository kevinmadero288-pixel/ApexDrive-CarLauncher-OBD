package com.carlauncher.launcher.gps

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.carlauncher.contracts.navigation.MexicoStateMapInfo
import com.carlauncher.contracts.navigation.MexicoStateRegion
import com.carlauncher.contracts.navigation.StateDownloadStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gestor nativo MapLibre GL de Mapas Vectoriales Offline para los 32 Estados de México:
 * - Almacena mosaicos vectoriales (.pbf), fuentes y sprites en mbgl-offline.db.
 * - Descarga:
 *   1) Red carretera completa de todo el estado (z = 6..11).
 *   2) Geometría vectorial urbana completa z = 12..14 (~30 km alrededor de su capital y ciudades
 *      principales). En OpenMapTiles, z14 vectorial contiene el 100% de las calles residenciales y
 *      nombres viales, por lo que MapLibre las renderiza nítidas hasta zoom 18+ sin internet.
 */
@Singleton
class MexicoOfflineMapManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val _statesFlow = MutableStateFlow<List<MexicoStateMapInfo>>(emptyList())
    val statesFlow: StateFlow<List<MexicoStateMapInfo>> = _statesFlow.asStateFlow()

    private val _offlineOnlyMode = MutableStateFlow(false)
    val offlineOnlyMode: StateFlow<Boolean> = _offlineOnlyMode.asStateFlow()

    private val activeRegionsByState = mutableMapOf<String, MutableList<OfflineRegion>>()
    private val activeStatesDownloading = mutableSetOf<String>()

    init {
        AutomotiveMapInitializer.ensureInitialized(context)
        val offlineOnly = prefs.getBoolean(KEY_OFFLINE_ONLY, false)
        _offlineOnlyMode.value = offlineOnly
        AutomotiveMapInitializer.setNetworkConnected(context, !offlineOnly)
        reloadSavedStates()
        syncWithNativeOfflineDatabase()
    }

    fun setOfflineOnlyMode(offlineOnly: Boolean) {
        _offlineOnlyMode.value = offlineOnly
        prefs.edit().putBoolean(KEY_OFFLINE_ONLY, offlineOnly).apply()
        AutomotiveMapInitializer.setNetworkConnected(context, !offlineOnly)
    }

    private fun reloadSavedStates() {
        val downloadedSet = prefs.getStringSet(KEY_DOWNLOADED_STATES, emptySet()).orEmpty()
        _statesFlow.value = MexicoStatesCatalog.ALL_32_STATES.map { region ->
            val isDownloaded = region.id in downloadedSet
            MexicoStateMapInfo(
                region = region,
                status = if (isDownloaded) StateDownloadStatus.DOWNLOADED else StateDownloadStatus.NOT_DOWNLOADED,
                progressPercent = if (isDownloaded) 100 else 0
            )
        }
    }

    private fun syncWithNativeOfflineDatabase() {
        mainHandler.post {
            if (!AutomotiveMapInitializer.ensureInitialized(context)) return@post
            runCatching {
                OfflineManager.getInstance(context).listOfflineRegions(
                    object : OfflineManager.ListOfflineRegionsCallback {
                        override fun onList(offlineRegions: Array<OfflineRegion>?) {
                            val regions = offlineRegions ?: return
                            regions.forEach { reg ->
                                val stateId = extractStateId(reg.metadata) ?: return@forEach
                                activeRegionsByState.getOrPut(stateId) { mutableListOf() }.add(reg)
                            }
                        }

                        override fun onError(error: String) = Unit
                    }
                )
            }
        }
    }

    fun startStateDownload(stateId: String) {
        val state = MexicoStatesCatalog.ALL_32_STATES.firstOrNull { it.id == stateId } ?: return
        mainHandler.post {
            if (stateId in activeStatesDownloading) return@post
            if (!AutomotiveMapInitializer.ensureInitialized(context)) {
                updateStateEntry(stateId) { it.copy(status = StateDownloadStatus.ERROR, progressPercent = 0) }
                return@post
            }

            // Para descargar siempre habilitamos temporalmente red en MapLibre
            if (_offlineOnlyMode.value) {
                AutomotiveMapInitializer.setNetworkConnected(context, true)
            }

            activeStatesDownloading.add(stateId)
            updateStateEntry(stateId) {
                it.copy(
                    status = StateDownloadStatus.DOWNLOADING,
                    progressPercent = 2,
                    downloadedTiles = 0,
                    totalTiles = 100
                )
            }

            val definitions = buildVectorDefinitionsForState(state)
            val totalParts = definitions.size
            val createdRegions = mutableListOf<OfflineRegion>()
            val partCompleted = IntArray(totalParts)
            val partRequired = IntArray(totalParts) { 1 }
            val partDone = BooleanArray(totalParts)
            var failedOnce = false

            val manager = OfflineManager.getInstance(context)
            runCatching { manager.setOfflineMapboxTileCountLimit(150_000L) }

            definitions.forEachIndexed { idx, (tag, def) ->
                val metaBytes = JSONObject()
                    .put("stateId", stateId)
                    .put("part", tag)
                    .toString()
                    .toByteArray(Charsets.UTF_8)

                manager.createOfflineRegion(
                    def,
                    metaBytes,
                    object : OfflineManager.CreateOfflineRegionCallback {
                        override fun onCreate(offlineRegion: OfflineRegion) {
                            if (stateId !in activeStatesDownloading) {
                                runCatching { offlineRegion.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                    override fun onDelete() = Unit
                                    override fun onError(error: String) = Unit
                                }) }
                                return
                            }
                            createdRegions.add(offlineRegion)
                            activeRegionsByState.getOrPut(stateId) { mutableListOf() }.add(offlineRegion)

                            offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                                override fun onStatusChanged(status: OfflineRegionStatus) {
                                    partCompleted[idx] = status.completedResourceCount.toInt().coerceAtLeast(0)
                                    partRequired[idx] = status.requiredResourceCount.toInt().coerceAtLeast(1)

                                    if (status.isComplete) {
                                        partDone[idx] = true
                                        offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                    }

                                    val sumDone = partCompleted.sum()
                                    val sumReq = partRequired.sum().coerceAtLeast(1)
                                    val pct = ((sumDone * 100L) / sumReq).toInt().coerceIn(2, 99)

                                    if (partDone.all { it }) {
                                        activeStatesDownloading.remove(stateId)
                                        markStateDownloadedPersisted(stateId, true)
                                        if (_offlineOnlyMode.value) {
                                            AutomotiveMapInitializer.setNetworkConnected(context, false)
                                        }
                                        updateStateEntry(stateId) {
                                            it.copy(
                                                status = StateDownloadStatus.DOWNLOADED,
                                                progressPercent = 100,
                                                downloadedTiles = sumDone,
                                                totalTiles = sumReq
                                            )
                                        }
                                    } else if (stateId in activeStatesDownloading) {
                                        updateStateEntry(stateId) {
                                            it.copy(
                                                status = StateDownloadStatus.DOWNLOADING,
                                                progressPercent = pct,
                                                downloadedTiles = sumDone,
                                                totalTiles = sumReq
                                            )
                                        }
                                    }
                                }

                                override fun onError(error: OfflineRegionError) {
                                    if (!failedOnce && stateId in activeStatesDownloading) {
                                        failedOnce = true
                                        activeStatesDownloading.remove(stateId)
                                        createdRegions.forEach {
                                            runCatching { it.setDownloadState(OfflineRegion.STATE_INACTIVE) }
                                        }
                                        updateStateEntry(stateId) {
                                            it.copy(status = StateDownloadStatus.ERROR, progressPercent = 0)
                                        }
                                    }
                                }

                                override fun mapboxTileCountLimitExceeded(limit: Long) {
                                    runCatching { manager.setOfflineMapboxTileCountLimit(limit + 100_000L) }
                                }
                            })

                            offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                        }

                        override fun onError(error: String) {
                            if (!failedOnce) {
                                failedOnce = true
                                activeStatesDownloading.remove(stateId)
                                updateStateEntry(stateId) {
                                    it.copy(status = StateDownloadStatus.ERROR, progressPercent = 0)
                                }
                            }
                        }
                    }
                )
            }
        }
    }

    fun cancelOrRemoveState(stateId: String) {
        mainHandler.post {
            activeStatesDownloading.remove(stateId)
            val regions = activeRegionsByState.remove(stateId).orEmpty()
            regions.forEach { reg ->
                runCatching {
                    reg.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    reg.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                        override fun onDelete() = Unit
                        override fun onError(error: String) = Unit
                    })
                }
            }
            markStateDownloadedPersisted(stateId, false)
            updateStateEntry(stateId) {
                it.copy(
                    status = StateDownloadStatus.NOT_DOWNLOADED,
                    progressPercent = 0,
                    downloadedTiles = 0,
                    totalTiles = 0
                )
            }
        }
    }

    private fun buildVectorDefinitionsForState(
        region: MexicoStateRegion
    ): List<Pair<String, OfflineTilePyramidRegionDefinition>> {
        val styleUrl = AutomotiveMapInitializer.DARK_COCKPIT_STYLE_URL
        val pixelRatio = context.resources.displayMetrics.density.coerceIn(1.0f, 2.0f)
        val defs = mutableListOf<Pair<String, OfflineTilePyramidRegionDefinition>>()

        // 1. Cobertura estatal completa (autopistas, carreteras federales/estatales y cabeceras)
        val stateBounds = LatLngBounds.Builder()
            .include(LatLng(region.north, region.east))
            .include(LatLng(region.south, region.west))
            .build()
        defs += "state-roads" to OfflineTilePyramidRegionDefinition(
            styleUrl,
            stateBounds,
            6.0,
            11.0,
            pixelRatio,
            false
        )

        // 2. Cobertura urbana vectorial z12..z14 (en OpenMapTiles z14 contiene el 100% de calles
        //    locales y nombres; MapLibre hace overzoom vectorial nítido hasta z18+ offline)
        val cityDelta = 0.13 // ~28 km de diámetro urbano por ciudad principal
        region.majorCities.forEachIndexed { i, city ->
            val cityBounds = LatLngBounds.Builder()
                .include(LatLng(city.latitude + cityDelta, city.longitude + cityDelta))
                .include(LatLng(city.latitude - cityDelta, city.longitude - cityDelta))
                .build()
            defs += "city-$i" to OfflineTilePyramidRegionDefinition(
                styleUrl,
                cityBounds,
                11.5,
                14.0,
                pixelRatio,
                false
            )
        }
        return defs
    }

    private fun extractStateId(metadata: ByteArray?): String? {
        if (metadata == null || metadata.isEmpty()) return null
        return runCatching {
            JSONObject(String(metadata, Charsets.UTF_8)).optString("stateId").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun markStateDownloadedPersisted(stateId: String, downloaded: Boolean) {
        val current = prefs.getStringSet(KEY_DOWNLOADED_STATES, emptySet()).orEmpty().toMutableSet()
        if (downloaded) current.add(stateId) else current.remove(stateId)
        prefs.edit().putStringSet(KEY_DOWNLOADED_STATES, current).apply()
    }

    private fun updateStateEntry(
        stateId: String,
        transform: (MexicoStateMapInfo) -> MexicoStateMapInfo
    ) {
        _statesFlow.value = _statesFlow.value.map { item ->
            if (item.region.id == stateId) transform(item) else item
        }
    }

    companion object {
        private const val PREFS_NAME = "apexdrive_mexico_vector_maps_v21"
        private const val KEY_DOWNLOADED_STATES = "downloaded_mexico_vector_state_ids"
        private const val KEY_OFFLINE_ONLY = "mexico_vector_gps_offline_only"
    }
}
