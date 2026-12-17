package com.carlauncher.dtc.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DtcCatalogIntegrityTest {

    private val expected25Codes = setOf(
        "P0420", "P0171", "P0172", "P0174",
        "P0300", "P0301", "P0302", "P0303", "P0304",
        "P0455", "P0442", "P0440",
        "P0128", "P0217",
        "P0135", "P0141",
        "P0101", "P0113",
        "P0335", "P0340",
        "P0505", "P0562", "P0700",
        "C0035", "U0100"
    )

    @Test
    fun `JSON catalog contains all 25 LatAm priority codes with titleEs under 60 chars and safe advice`() {
        val candidatePaths = listOf(
            File("src/main/assets/dtc/dtc_catalog_es_latam_v1.json"),
            File("feature-dtc/src/main/assets/dtc/dtc_catalog_es_latam_v1.json")
        )
        val jsonFile = candidatePaths.firstOrNull { it.exists() }
            ?: error("No se encontró dtc_catalog_es_latam_v1.json")

        val rawJson = jsonFile.readText(Charsets.UTF_8)
        val entries = DtcJsonCatalogImporter.parseJsonString(rawJson)

        val codes = entries.map { it.code }
        assertEquals("No debe haber códigos duplicados", codes.size, codes.toSet().size)
        assertTrue(
            "Deben estar los 25 códigos prioritarios completos",
            codes.toSet().containsAll(expected25Codes)
        )

        for (entity in entries) {
            val domain = entity.toDomain()
            assertTrue(
                "title_es de ${domain.code} excede 60 caracteres (${domain.titleEs.length}): ${domain.titleEs}",
                domain.titleEs.length <= 60
            )
            assertTrue("plainExplanation vacío en ${domain.code}", domain.plainExplanation.length >= 20)
            assertTrue("symptoms vacío en ${domain.code}", domain.symptoms.isNotEmpty())
            assertTrue(
                "probableCauses fuera de rango (2..6) en ${domain.code}",
                domain.probableCauses.size in 2..6
            )
            assertTrue("firstChecks vacío en ${domain.code}", domain.firstChecks.isNotEmpty())
            assertTrue("drivingAdvice vacío en ${domain.code}", domain.drivingAdvice.isNotEmpty())
            assertTrue("preClearNote vacío en ${domain.code}", domain.preClearNote.isNotEmpty())
        }

        // Validación explícita de seguridad térmica en P0217
        val p0217 = entries.first { it.code == "P0217" }.toDomain()
        val combinedP0217 = (p0217.drivingAdvice + " " + p0217.firstChecks.joinToString(" ")).lowercase()
        assertTrue(combinedP0217.contains("nunca abras"))
        assertFalse(combinedP0217.contains("abre el radiador caliente"))
    }
}
