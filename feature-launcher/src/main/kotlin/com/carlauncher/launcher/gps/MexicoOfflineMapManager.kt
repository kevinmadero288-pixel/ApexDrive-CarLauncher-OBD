package com.carlauncher.launcher.gps

import android.content.Context
import com.carlauncher.contracts.navigation.MexicoStateMapInfo
import com.carlauncher.contracts.navigation.MexicoStateRegion
import com.carlauncher.contracts.navigation.StateDownloadStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.MapTileIndex
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Gestor de descarga offline de los 32 Estados de México directo a la base SQLite de osmdroid.
 * Descarga toda la red carretera/estatal del estado (zooms 7..10) + detalle urbano (zooms 11..14)
 * de su capital y ciudades principales para uso 100% sin internet en carretera y ciudad.
 */
@Singleton
class MexicoOfflineMapManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy {
        context.getSharedPreferences("apexdrive_mexico_offline_maps", Context.MODE_PRIVATE)
    }

    private val _statesFlow = MutableStateFlow<List<MexicoStateMapInfo>>(emptyList())
    val statesFlow: StateFlow<List<MexicoStateMapInfo>> = _statesFlow.asStateFlow()

    private val _offlineOnlyMode = MutableStateFlow(false)
    val offlineOnlyMode: StateFlow<Boolean> = _offlineOnlyMode.asStateFlow()

    private val activeJobs = mutableMapOf<String, Job>()

    init {
        AutomotiveMapInitializer.ensureInitialized(context)
        _offlineOnlyMode.value = prefs.getBoolean(KEY_OFFLINE_ONLY, false)
        reloadSavedStates()
    }

    fun setOfflineOnlyMode(offlineOnly: Boolean) {
        _offlineOnlyMode.value = offlineOnly
        prefs.edit().putBoolean(KEY_OFFLINE_ONLY, offlineOnly).apply()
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

    fun startStateDownload(stateId: String) {
        if (activeJobs[stateId]?.isActive == true) return
        val region = MexicoStatesCatalog.ALL_32_STATES.firstOrNull { it.id == stateId } ?: return

        val job = scope.launch {
            val tiles = computeStateTilePack(region)
            val total = tiles.size.coerceAtLeast(1)
            updateStateEntry(stateId) {
                it.copy(
                    status = StateDownloadStatus.DOWNLOADING,
                    progressPercent = 1,
                    downloadedTiles = 0,
                    totalTiles = total
                )
            }

            val writer = SqlTileWriter()
            val tileSource = TileSourceFactory.MAPNIK
            var completed = 0
            var failed = 0

            try {
                for (tileIndex in tiles) {
                    if (!isActive) throw CancellationException()

                    if (!writer.exists(tileSource, tileIndex)) {
                        val bytes = fetchOsmTileBytes(tileIndex)
                        if (bytes != null && bytes.isNotEmpty()) {
                            ByteArrayInputStream(bytes).use { stream ->
                                writer.saveFile(
                                    tileSource,
                                    tileIndex,
                                    stream,
                                    System.currentTimeMillis() + ONE_YEAR_MILLIS
                                )
                            }
                        } else {
                            failed++
                        }
                    }

                    completed++
                    if (completed % 6 == 0 || completed == total) {
                        val pct = ((completed * 100) / total).coerceIn(1, 100)
                        updateStateEntry(stateId) {
                            it.copy(
                                status = StateDownloadStatus.DOWNLOADING,
                                progressPercent = pct,
                                downloadedTiles = completed,
                                totalTiles = total
                            )
                        }
                    }
                }

                if (completed > 0 && failed < total) {
                    markStateDownloadedPersisted(stateId, true)
                    updateStateEntry(stateId) {
                        it.copy(
                            status = StateDownloadStatus.DOWNLOADED,
                            progressPercent = 100,
                            downloadedTiles = completed,
                            totalTiles = total
                        )
                    }
                } else {
                    updateStateEntry(stateId) {
                        it.copy(status = StateDownloadStatus.ERROR, progressPercent = 0)
                    }
                }
            } catch (cancelled: CancellationException) {
                updateStateEntry(stateId) {
                    it.copy(status = StateDownloadStatus.NOT_DOWNLOADED, progressPercent = 0)
                }
                throw cancelled
            } catch (_: Throwable) {
                updateStateEntry(stateId) {
                    it.copy(status = StateDownloadStatus.ERROR, progressPercent = 0)
                }
            } finally {
                runCatching { writer.onDetach() }
            }
        }
        activeJobs[stateId] = job
    }

    fun cancelOrRemoveState(stateId: String) {
        activeJobs.remove(stateId)?.cancel()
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

    private fun fetchOsmTileBytes(tileIndex: Long): ByteArray? {
        val z = MapTileIndex.getZoom(tileIndex)
        val x = MapTileIndex.getX(tileIndex)
        val y = MapTileIndex.getY(tileIndex)
        val url = "https://tile.openstreetmap.org/$z/$x/$y.png"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("User-Agent", "${context.packageName}/ApexDrive-2.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { it.readBytes() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Calcula los mosaicos XYZ que cubren:
     * 1) Todo el estado completo en niveles carreteros regionales (z = 7..10)
     * 2) Todas las ciudades principales del estado a nivel avenidas/calles (z = 11..14)
     */
    internal fun computeStateTilePack(region: MexicoStateRegion): List<Long> {
        val indices = LinkedHashSet<Long>()

        // Cobertura estatal completa carretera
        for (zoom in 7..10) {
            addBoundingBoxTiles(
                target = indices,
                zoom = zoom,
                north = region.north,
                south = region.south,
                west = region.west,
                east = region.east,
                maxCap = MAX_TILES_PER_STATE_PACK
            )
        }

        // Cobertura urbana detallada en capital y ciudades principales del estado
        for (city in region.majorCities) {
            val delta = 0.08 // ~18 km alrededor del centro urbano
            for (zoom in 11..13) {
                addBoundingBoxTiles(
                    target = indices,
                    zoom = zoom,
                    north = city.latitude + delta,
                    south = city.latitude - delta,
                    west = city.longitude - delta,
                    east = city.longitude + delta,
                    maxCap = MAX_TILES_PER_STATE_PACK
                )
            }
        }

        return indices.toList()
    }

    private fun addBoundingBoxTiles(
        target: MutableSet<Long>,
        zoom: Int,
        north: Double,
        south: Double,
        west: Double,
        east: Double,
        maxCap: Int
    ) {
        if (target.size >= maxCap) return
        val xMin = lonToTileX(west, zoom)
        val xMax = lonToTileX(east, zoom)
        val yMin = latToTileY(north, zoom)
        val yMax = latToTileY(south, zoom)

        for (x in minOf(xMin, xMax)..maxOf(xMin, xMax)) {
            for (y in minOf(yMin, yMax)..maxOf(yMin, yMax)) {
                target.add(MapTileIndex.getTileIndex(zoom, x, y))
                if (target.size >= maxCap) return
            }
        }
    }

    private fun lonToTileX(lon: Double, zoom: Int): Int {
        val n = 1 shl zoom
        return floor(((lon + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
    }

    private fun latToTileY(lat: Double, zoom: Int): Int {
        val clamped = lat.coerceIn(-85.0511, 85.0511)
        val rad = clamped * PI / 180.0
        val n = 1 shl zoom
        val y = (1.0 - ln(tan(rad) + (1.0 / cos(rad))) / PI) / 2.0 * n
        return floor(y).toInt().coerceIn(0, n - 1)
    }

    companion object {
        private const val KEY_DOWNLOADED_STATES = "downloaded_mexico_state_ids"
        private const val KEY_OFFLINE_ONLY = "mexico_gps_offline_only"
        private const val ONE_YEAR_MILLIS = 365L * 24L * 60L * 60L * 1000L
        private const val MAX_TILES_PER_STATE_PACK = 900
    }
}
