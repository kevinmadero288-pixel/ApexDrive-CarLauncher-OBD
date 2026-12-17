package com.carlauncher.system.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolutor inteligente de portadas de canciones (Spotify, YouTube Music, Audio BT AVRCP, MP3):
 * 1) Usa el Bitmap embebido en MediaMetadata si existe (0 ms, offline).
 * 2) Revisa caché local en disco (cacheDir/album_art/) por artista+canción (offline).
 * 3) Si hay conexión a Internet activa, descarga automáticamente la carátula oficial en HD
 *    (iTunes Search API con fallback a Deezer API) en Dispatchers.IO y la guarda en disco
 *    para futuras reproducciones offline, respetando el presupuesto de memoria (<= 384 px).
 */
@Singleton
class AlbumArtResolver @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val artCacheDir = File(context.cacheDir, "album_art")

    suspend fun resolveCoverFilePath(
        title: String?,
        artist: String?,
        album: String?,
        embeddedBitmap: Bitmap?,
        artUriString: String?
    ): String? = withContext(Dispatchers.IO) {
        val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: return@withContext null
        val cleanArtist = artist?.trim().orEmpty()
        val cacheFileName = buildArtCacheFileName(cleanArtist, cleanTitle, album.orEmpty())
        val targetFile = File(artCacheDir, cacheFileName)

        // 1. Si ya está en disco por reproducción previa, devolver instantáneamente (100% offline)
        if (targetFile.exists() && targetFile.length() > 256L) {
            return@withContext targetFile.absolutePath
        }

        // 2. Si MediaSession ya entregó el Bitmap embebido (ej. Spotify local / Musicolet)
        if (embeddedBitmap != null && !embeddedBitmap.isRecycled) {
            if (saveScaledBitmap(embeddedBitmap, targetFile)) {
                return@withContext targetFile.absolutePath
            }
        }

        // 3. Si MediaMetadata incluye un content:// URI local
        if (!artUriString.isNullOrBlank() &&
            (artUriString.startsWith("content://") || artUriString.startsWith("file://"))
        ) {
            val localBmp = runCatching {
                context.contentResolver.openInputStream(Uri.parse(artUriString))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()
            if (localBmp != null && saveScaledBitmap(localBmp, targetFile)) {
                return@withContext targetFile.absolutePath
            }
        }

        // 4. Si hay conexión a Internet activa, descargar carátula online
        if (!isInternetAvailable()) {
            return@withContext null
        }

        // 4a. Si MediaMetadata ya dio una URL http/https directa (ej. Spotify CDN i.scdn.co)
        if (!artUriString.isNullOrBlank() &&
            (artUriString.startsWith("https://") || artUriString.startsWith("http://"))
        ) {
            val directBmp = downloadImageBitmap(artUriString)
            if (directBmp != null && saveScaledBitmap(directBmp, targetFile)) {
                return@withContext targetFile.absolutePath
            }
        }

        // 4b. Búsqueda automática por Artista + Canción (ideal para Bluetooth AVRCP o sesiones sin arte)
        val searchQuery = listOf(cleanArtist, cleanTitle)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()
        if (searchQuery.length < 2) return@withContext null

        val imageUrl = queryItunesArtworkUrl(searchQuery)
            ?: queryDeezerArtworkUrl(searchQuery)
            ?: return@withContext null

        val downloaded = downloadImageBitmap(imageUrl) ?: return@withContext null
        if (saveScaledBitmap(downloaded, targetFile)) {
            targetFile.absolutePath
        } else {
            null
        }
    }

    private fun isInternetAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNet = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNet) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    private fun queryItunesArtworkUrl(query: String): String? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://itunes.apple.com/search?term=$encoded&media=music&entity=song&limit=1"
            val json = httpGetText(url) ?: return null
            extractItunesCoverUrlFromJson(json)
        } catch (_: Throwable) {
            null
        }
    }

    private fun queryDeezerArtworkUrl(query: String): String? {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://api.deezer.com/search?q=$encoded&limit=1"
            val json = httpGetText(url) ?: return null
            extractDeezerCoverUrlFromJson(json)
        } catch (_: Throwable) {
            null
        }
    }

    private fun httpGetText(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                setRequestProperty("User-Agent", "ApexDriveCarLauncher/2.0")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadImageBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ApexDriveCarLauncher/2.0")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty() || bytes.size > MAX_IMAGE_DOWNLOAD_BYTES) return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun saveScaledBitmap(source: Bitmap, targetFile: File): Boolean {
        return try {
            if (!artCacheDir.exists()) {
                artCacheDir.mkdirs()
            }
            val maxDim = maxOf(source.width, source.height)
            val scaled = if (maxDim > TARGET_COVER_SIZE_PX && maxDim > 0) {
                val ratio = TARGET_COVER_SIZE_PX.toFloat() / maxDim.toFloat()
                val w = (source.width * ratio).toInt().coerceAtLeast(1)
                val h = (source.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(source, w, h, true)
            } else {
                source
            }
            FileOutputStream(targetFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                out.flush()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        private const val HTTP_TIMEOUT_MS = 4_500
        private const val TARGET_COVER_SIZE_PX = 360
        private const val MAX_IMAGE_DOWNLOAD_BYTES = 3 * 1024 * 1024

        internal fun buildArtCacheFileName(artist: String, title: String, album: String): String {
            val raw = "${artist.trim().lowercase(Locale.ROOT)}__${title.trim().lowercase(Locale.ROOT)}__${album.trim().lowercase(Locale.ROOT)}"
            val sb = StringBuilder(raw.length.coerceAtMost(96) + 8)
            for (ch in raw) {
                if (sb.length >= 96) break
                when {
                    ch in 'a'..'z' || ch in '0'..'9' || ch == '-' -> sb.append(ch)
                    ch == '_' -> sb.append('_')
                    else -> sb.append('_')
                }
            }
            return "${sb.toString().trim('_').ifEmpty { "track" }}.jpg"
        }

        internal fun extractItunesCoverUrlFromJson(rawJson: String): String? {
            return try {
                val root = JSONObject(rawJson)
                val results = root.optJSONArray("results") ?: return null
                if (results.length() == 0) return null
                val first = results.getJSONObject(0)
                val art100 = first.optString("artworkUrl100", "").trim()
                if (art100.isEmpty()) return null
                art100.replace("100x100bb", "600x600bb")
            } catch (_: Throwable) {
                null
            }
        }

        internal fun extractDeezerCoverUrlFromJson(rawJson: String): String? {
            return try {
                val root = JSONObject(rawJson)
                val data = root.optJSONArray("data") ?: return null
                if (data.length() == 0) return null
                val albumObj = data.getJSONObject(0).optJSONObject("album") ?: return null
                albumObj.optString("cover_big", "")
                    .ifBlank { albumObj.optString("cover_medium", "") }
                    .takeIf { it.isNotBlank() }
            } catch (_: Throwable) {
                null
            }
        }
    }
}
