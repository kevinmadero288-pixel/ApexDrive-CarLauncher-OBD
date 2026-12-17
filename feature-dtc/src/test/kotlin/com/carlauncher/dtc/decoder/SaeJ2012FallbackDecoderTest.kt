package com.carlauncher.dtc.decoder

import com.carlauncher.contracts.dtc.DtcCodeOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SaeJ2012FallbackDecoderTest {

    @Test
    fun `decodes standard and manufacturer codes across P, C, B, U domains`() {
        val p1 = SaeJ2012FallbackDecoder.decode("p1352")
        assertEquals("P1352", p1.code)
        assertEquals(DtcCodeOrigin.FALLBACK_DECODED, p1.origin)
        assertTrue(p1.system.contains("Tren Motriz"))
        assertTrue(p1.titleEs.contains("fabricante"))
        assertTrue(p1.titleEs.length <= 60)

        val c0 = SaeJ2012FallbackDecoder.decode("C0120")
        assertEquals("C0120", c0.code)
        assertTrue(c0.system.contains("Chasis"))
        assertTrue(c0.titleEs.contains("SAE/ISO"))
        assertTrue(c0.titleEs.length <= 60)

        val b0 = SaeJ2012FallbackDecoder.decode("B0015")
        assertEquals("B0015", b0.code)
        assertTrue(b0.system.contains("Carrocería"))
        assertTrue(b0.titleEs.length <= 60)

        val u1 = SaeJ2012FallbackDecoder.decode("U1105")
        assertEquals("U1105", u1.code)
        assertTrue(u1.system.contains("Red de Comunicación"))
        assertTrue(u1.titleEs.length <= 60)
    }

    @Test
    fun `gracefully handles malformed code without throwing`() {
        val malformed = SaeJ2012FallbackDecoder.decode("XYZ??")
        assertEquals("XYZ??", malformed.code)
        assertEquals(DtcCodeOrigin.FALLBACK_DECODED, malformed.origin)
        assertTrue(malformed.titleEs.length <= 60)
    }
}
