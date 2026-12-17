package com.carlauncher.dtc.repository

import com.carlauncher.contracts.dtc.DtcCodeOrigin
import com.carlauncher.dtc.data.DtcDao
import com.carlauncher.dtc.data.DtcEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultDtcRepositoryTest {

    private class InMemoryDtcDao : DtcDao {
        private val map = linkedMapOf<String, DtcEntity>()

        override suspend fun findByCode(code: String): DtcEntity? = map[code]

        override suspend fun findByCodes(codes: List<String>): List<DtcEntity> =
            codes.mapNotNull { map[it] }

        override suspend fun search(query: String, limit: Int): List<DtcEntity> {
            val q = query.lowercase(Locale.ROOT)
            return map.values
                .filter {
                    it.code.lowercase(Locale.ROOT).contains(q) ||
                        it.titleEs.lowercase(Locale.ROOT).contains(q) ||
                        it.system.lowercase(Locale.ROOT).contains(q)
                }
                .sortedBy { it.code }
                .take(limit)
        }

        override suspend fun listInitial(limit: Int): List<DtcEntity> =
            map.values.sortedBy { it.code }.take(limit)

        override suspend fun countAll(): Int = map.size

        override suspend fun upsertAll(entries: List<DtcEntity>) {
            for (e in entries) {
                map[e.code] = e
            }
        }
    }

    private fun sampleP0420Entity() = DtcEntity(
        code = "P0420",
        origin = "CATALOG_GENERIC",
        system = "Emisiones y Escape",
        titleEs = "Eficiencia del catalizador por debajo del umbral (Banco 1)",
        plainExplanation = "Explicación clara.",
        symptomsPacked = DtcEntity.packList(listOf("Luz Check Engine")),
        probableCausesPacked = DtcEntity.packList(listOf("Fuga en escape", "Catalizador")),
        severity = "MEDIUM",
        drivingAdvice = "Puedes conducir normalmente.",
        firstChecksPacked = DtcEntity.packList(listOf("Revisar escape")),
        preClearNote = "Reinicia monitores."
    )

    @Test
    fun `QA-07 keeps catalogReady false when initial seed yields 0 rows and retries on next call`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dao = InMemoryDtcDao()
        var loaderCalls = 0

        val repo = DefaultDtcRepository(
            dao = dao,
            catalogLoader = {
                loaderCalls++
                if (loaderCalls == 1) {
                    emptyList() // Fallo transitorio en primera lectura
                } else {
                    listOf(sampleP0420Entity())
                }
            },
            ioDispatcher = dispatcher
        )

        // Primera llamada: loader devuelve vacío -> QA-07 debe dejar catalogReady = false y usar fallback
        val firstAttempt = repo.resolveCode("P0420")
        assertFalse(repo.catalogReady)
        assertEquals(DtcCodeOrigin.FALLBACK_DECODED, firstAttempt.origin)

        // Segunda llamada: reintenta sembrar porque catalogReady seguía en false -> ahora dao.countAll() > 0
        val secondAttempt = repo.resolveCode("P0420")
        assertTrue(repo.catalogReady)
        assertEquals(DtcCodeOrigin.CATALOG_GENERIC, secondAttempt.origin)
        assertEquals(1, repo.getCatalogCount())
    }

    @Test
    fun `resolveBatch combines local catalog hits with SAE J2012 fallback`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dao = InMemoryDtcDao()
        val repo = DefaultDtcRepository(
            dao = dao,
            catalogLoader = { listOf(sampleP0420Entity()) },
            ioDispatcher = dispatcher
        )

        val batch = repo.resolveBatch(listOf("p0420", "P1456"))
        assertEquals(2, batch.size)
        assertEquals(DtcCodeOrigin.CATALOG_GENERIC, batch["P0420"]?.origin)
        assertEquals(DtcCodeOrigin.FALLBACK_DECODED, batch["P1456"]?.origin)
    }
}
