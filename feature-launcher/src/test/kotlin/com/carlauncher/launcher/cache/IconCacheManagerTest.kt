package com.carlauncher.launcher.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IconCacheManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `QA-06 buildCacheKey produces sanitized unique keys without hashCode collisions`() {
        // Dos strings clásicos con el mismo hashCode() en JVM: "Aa" y "BB"
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val key1 = IconCacheManager.buildCacheKey("com.oem.Aa", 72)
        val key2 = IconCacheManager.buildCacheKey("com.oem.BB", 72)
        assertNotEquals(key1, key2)
        assertEquals("com.oem.Aa_s72", key1)
        assertEquals("com.oem.BB_s72", key2)
    }

    @Test
    fun `QA-06 recreates diskDir via mkdirs after external cache deletion`() {
        val rootCache = tempFolder.newFolder("cache")
        val iconsDir = File(rootCache, "hmi_app_icons")
        val first = IconCacheManager.ensureDiskDirAndWriteBytes(iconsDir, "com.syu.radio_s72.png", byteArrayOf(1, 2, 3))
        assertTrue(first.exists())

        // Simular que clearOwnLauncherCache() borró todo el subdirectorio hmi_app_icons
        iconsDir.deleteRecursively()
        assertTrue(!iconsDir.exists())

        // QA-06: La siguiente escritura debe recrear iconsDir automáticamente sin lanzar excepción
        val second = IconCacheManager.ensureDiskDirAndWriteBytes(iconsDir, "com.ts.bt_s72.png", byteArrayOf(4, 5, 6))
        assertTrue(iconsDir.exists())
        assertTrue(second.exists())
        assertEquals(3L, second.length())
    }
}
