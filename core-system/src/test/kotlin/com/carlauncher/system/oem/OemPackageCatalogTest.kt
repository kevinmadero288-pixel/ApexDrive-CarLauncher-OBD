package com.carlauncher.system.oem

import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.OemAppSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OemPackageCatalogTest {

    @Test
    fun `detects FYT and Topway OEM packages accurately`() {
        val apps = listOf(
            InstalledAppInfo("com.syu.radio", "Radio FM", isSystemApp = true, isSuggestedOemApp = true),
            InstalledAppInfo("com.syu.eq", "DSP", isSystemApp = true, isSuggestedOemApp = true),
            InstalledAppInfo("com.ts.bt", "Bluetooth", isSystemApp = true, isSuggestedOemApp = true),
            InstalledAppInfo("com.forfan.carsettings", "Car Info", isSystemApp = true, isSuggestedOemApp = true),
            InstalledAppInfo("com.waze", "Waze", isSystemApp = false, isSuggestedOemApp = true),
            InstalledAppInfo("com.spotify.music", "Spotify", isSystemApp = false, isSuggestedOemApp = true)
        )

        val suggested = OemPackageCatalog.suggestMappings(apps)
        assertEquals("com.syu.radio", suggested[OemAppSlot.RADIO_FM]?.packageName)
        assertEquals("com.syu.eq", suggested[OemAppSlot.DSP_EQUALIZER]?.packageName)
        assertEquals("com.ts.bt", suggested[OemAppSlot.OEM_BLUETOOTH_PHONE]?.packageName)
        assertEquals("com.forfan.carsettings", suggested[OemAppSlot.CANBUS_CAR_SETTINGS]?.packageName)
        assertEquals("com.waze", suggested[OemAppSlot.PREFERRED_NAVIGATION]?.packageName)
        assertEquals("com.spotify.music", suggested[OemAppSlot.PREFERRED_MUSIC]?.packageName)
        assertTrue(OemPackageCatalog.isVendorOemPackage("com.xyauto.settings"))
        assertTrue(OemPackageCatalog.isVendorOemPackage("com.microntek.radio"))
    }
}
