package com.carlauncher.dtc.repository

import com.carlauncher.contracts.dtc.DtcEntry
import com.carlauncher.contracts.dtc.DtcRepository
import com.carlauncher.dtc.data.DtcDao
import com.carlauncher.dtc.data.DtcEntity
import com.carlauncher.dtc.data.DtcJsonCatalogImporter
import com.carlauncher.dtc.decoder.SaeJ2012FallbackDecoder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repositorio offline de códigos DTC con Room + fallback SAE J2012.
 * QA-07: En ensureSeeded(), marca catalogReady = true ÚNICAMENTE cuando dao.countAll() > 0.
 */
@Singleton
class DefaultDtcRepository internal constructor(
    private val dao: DtcDao,
    private val catalogLoader: () -> List<DtcEntity>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : DtcRepository {

    @Inject
    constructor(
        dao: DtcDao,
        importer: DtcJsonCatalogImporter
    ) : this(
        dao = dao,
        catalogLoader = { importer.loadFromAssets() },
        ioDispatcher = Dispatchers.IO
    )

    private val seedMutex = Mutex()

    @Volatile
    internal var catalogReady: Boolean = false
        private set

    override suspend fun resolveCode(code: String): DtcEntry = withContext(ioDispatcher) {
        ensureSeeded()
        val normalized = code.trim().uppercase(Locale.ROOT)
        dao.findByCode(normalized)?.toDomain()
            ?: SaeJ2012FallbackDecoder.decode(normalized)
    }

    override suspend fun resolveBatch(codes: List<String>): Map<String, DtcEntry> =
        withContext(ioDispatcher) {
            if (codes.isEmpty()) return@withContext emptyMap()
            ensureSeeded()
            val normalizedList = codes.map { it.trim().uppercase(Locale.ROOT) }.distinct()
            val foundMap = dao.findByCodes(normalizedList).associate { it.code to it.toDomain() }

            val result = LinkedHashMap<String, DtcEntry>(normalizedList.size)
            for (norm in normalizedList) {
                result[norm] = foundMap[norm] ?: SaeJ2012FallbackDecoder.decode(norm)
            }
            result
        }

    override suspend fun searchLocalCatalog(query: String, limit: Int): List<DtcEntry> =
        withContext(ioDispatcher) {
            ensureSeeded()
            val safeLimit = limit.coerceIn(1, 100)
            val cleanQuery = query.trim()
            val entities = if (cleanQuery.isEmpty()) {
                dao.listInitial(safeLimit)
            } else {
                dao.search(cleanQuery, safeLimit)
            }
            entities.map { it.toDomain() }
        }

    override suspend fun getCatalogCount(): Int = withContext(ioDispatcher) {
        ensureSeeded()
        dao.countAll()
    }

    internal suspend fun ensureSeeded() {
        if (catalogReady) return
        seedMutex.withLock {
            if (catalogReady) return
            if (dao.countAll() > 0) {
                catalogReady = true
                return
            }

            val imported = runCatching { catalogLoader() }.getOrDefault(emptyList())
            if (imported.isNotEmpty()) {
                dao.upsertAll(imported)
            }

            // QA-07: Marcar catalogReady = true ÚNICAMENTE cuando dao.countAll() > 0
            if (dao.countAll() > 0) {
                catalogReady = true
            }
        }
    }
}
