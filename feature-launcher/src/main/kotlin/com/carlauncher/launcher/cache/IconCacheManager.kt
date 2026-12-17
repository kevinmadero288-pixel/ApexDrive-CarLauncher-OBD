package com.carlauncher.launcher.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.carlauncher.contracts.optimizer.OptimizerRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Caché de íconos en dos niveles:
 * - RAM LRU: 6 MB / 72px en Modo Rendimiento vs 16 MB / 128px en Modo Calidad.
 * - Disco en Dispatchers.IO.
 * QA-06: Recrea diskDir.mkdirs() antes de cada escritura (por si el usuario limpió cacheDir)
 *        y usa nombres sanitizados deterministas SIN hashCode() para evitar colisiones.
 */
@Singleton
class IconCacheManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val optimizerRepository: OptimizerRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val diskDir = File(context.cacheDir, "hmi_app_icons")

    @Volatile
    private var decodeSizePx: Int = optimizerRepository.performanceConfig.value.iconDecodeSizePx

    private val memoryCache = object : LruCache<String, Bitmap>(
        optimizerRepository.performanceConfig.value.iconCacheMaxMb * BYTES_PER_MB
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    init {
        scope.launch {
            optimizerRepository.performanceConfig.collect { cfg ->
                decodeSizePx = cfg.iconDecodeSizePx
                memoryCache.resize((cfg.iconCacheMaxMb * BYTES_PER_MB).coerceAtLeast(2 * BYTES_PER_MB))
            }
        }
    }

    fun getFromMemory(packageName: String): Bitmap? {
        val key = buildCacheKey(packageName, decodeSizePx)
        return memoryCache.get(key)
    }

    suspend fun loadAppIcon(packageName: String): Bitmap? = withContext(Dispatchers.IO) {
        val targetPx = decodeSizePx
        val key = buildCacheKey(packageName, targetPx)

        memoryCache.get(key)?.let { return@withContext it }

        val diskFile = File(diskDir, "$key.png")
        if (diskFile.exists() && diskFile.canRead()) {
            val fromDisk = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
            if (fromDisk != null) {
                memoryCache.put(key, fromDisk)
                return@withContext fromDisk
            }
        }

        val drawable = runCatching { context.packageManager.getApplicationIcon(packageName) }
            .getOrNull() ?: return@withContext null

        val rendered = renderDrawableToBitmap(drawable, targetPx)
        memoryCache.put(key, rendered)
        writeBitmapToDiskSafe(diskDir, "$key.png", rendered)
        rendered
    }

    private fun renderDrawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val safeSize = sizePx.coerceIn(36, 256)
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width == safeSize && src.height == safeSize) {
                return src
            }
            return Bitmap.createScaledBitmap(src, safeSize, safeSize, true)
        }
        val bitmap = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    companion object {
        private const val BYTES_PER_MB = 1024 * 1024

        /**
         * QA-06: Sanitización reversible/legible de nombre de paquete sin usar String.hashCode().
         */
        internal fun buildCacheKey(packageName: String, sizePx: Int): String {
            val sb = StringBuilder(packageName.length + 12)
            for (ch in packageName) {
                when {
                    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' -> sb.append(ch)
                    ch == '_' -> sb.append("__")
                    else -> {
                        sb.append('_')
                        sb.append(ch.code.toString(16))
                        sb.append('_')
                    }
                }
            }
            sb.append("_s").append(sizePx)
            return sb.toString()
        }

        /**
         * QA-06: Recrea diskDir.mkdirs() explícitamente antes de escribir cada archivo.
         */
        internal fun writeBitmapToDiskSafe(targetDir: File, fileName: String, bitmap: Bitmap): Boolean {
            return try {
                if (!targetDir.exists()) {
                    targetDir.mkdirs()
                }
                val file = File(targetDir, fileName)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                    out.flush()
                }
                true
            } catch (_: Throwable) {
                false
            }
        }

        internal fun ensureDiskDirAndWriteBytes(targetDir: File, fileName: String, bytes: ByteArray): File {
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }
            val out = File(targetDir, fileName)
            out.writeBytes(bytes)
            return out
        }
    }
}
