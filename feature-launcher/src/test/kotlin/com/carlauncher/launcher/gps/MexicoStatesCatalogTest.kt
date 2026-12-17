package com.carlauncher.launcher.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MexicoStatesCatalogTest {

    @Test
    fun `contains all 32 Mexican states with valid geographic bounds and accent-insensitive offline search`() {
        assertEquals(32, MexicoStatesCatalog.ALL_32_STATES.size)
        assertEquals(32, MexicoStatesCatalog.ALL_32_STATES.map { it.id }.toSet().size)

        for (st in MexicoStatesCatalog.ALL_32_STATES) {
            assertTrue("Norte > Sur en ${st.name}", st.north > st.south)
            assertTrue("Este > Oeste en ${st.name}", st.east > st.west)
            assertTrue("Latitud dentro de México en ${st.name}", st.centerLat in 14.0..33.0)
            assertTrue("Longitud dentro de México en ${st.name}", st.centerLon in -118.0..-86.0)
            assertTrue("Ciudades principales no vacías en ${st.name}", st.majorCities.isNotEmpty())
        }

        // Búsqueda sin acentos
        val nl = MexicoStatesCatalog.searchStates("nuevo leon")
        assertEquals(1, nl.size)
        assertEquals("MX-NLE", nl.first().id)

        val places = MexicoStatesCatalog.searchOfflinePlaces("queretaro")
        assertTrue(places.isNotEmpty())
    }
}
