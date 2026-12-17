package com.carlauncher.system.oem

import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.OemAppSlot
import java.util.Locale

/**
 * Catálogo offline de paquetes OEM de Head Units automotrices chinas:
 * FYT/UIS7862, Topway TS10/TS18, Allwinner/NWD/XYAuto, HCT/Microntek/Rockchip/Jancar.
 */
object OemPackageCatalog {

    val OEM_VENDOR_PREFIXES = listOf(
        "com.syu.",
        "com.fyt.",
        "com.ts.",
        "com.tw.",
        "com.qf.",
        "com.forfan.",
        "com.nwd.",
        "com.xyauto.",
        "com.allwinner.",
        "com.microntek.",
        "com.hct.",
        "com.jancar."
    )

    private val KNOWN_SLOT_PACKAGES: Map<OemAppSlot, List<String>> = mapOf(
        OemAppSlot.RADIO_FM to listOf(
            "com.syu.radio",
            "com.fyt.radio",
            "com.ts.radio",
            "com.tw.radio",
            "com.qf.radio",
            "com.forfan.radio",
            "com.nwd.radio",
            "com.xyauto.radio",
            "com.allwinner.radio",
            "com.microntek.radio",
            "com.hct.radio",
            "com.jancar.radio",
            "com.android.fmradio"
        ),
        OemAppSlot.DSP_EQUALIZER to listOf(
            "com.syu.eq",
            "com.syu.dsp",
            "com.fyt.dsp",
            "com.ts.eq",
            "com.ts.dsp",
            "com.tw.eq",
            "com.qf.eq",
            "com.forfan.eq",
            "com.nwd.eq",
            "com.xyauto.eq",
            "com.xyauto.dsp",
            "com.microntek.amphetamine",
            "com.microntek.eq",
            "com.hct.eq",
            "com.jancar.eq",
            "com.android.musicfx"
        ),
        OemAppSlot.OEM_BLUETOOTH_PHONE to listOf(
            "com.syu.bt",
            "com.fyt.bt",
            "com.ts.bt",
            "com.tw.bt",
            "com.qf.bt",
            "com.forfan.bt",
            "com.nwd.bt",
            "com.xyauto.bt",
            "com.allwinner.bt",
            "com.microntek.bluetooth",
            "com.hct.bluetooth",
            "com.jancar.bt"
        ),
        OemAppSlot.CANBUS_CAR_SETTINGS to listOf(
            "com.syu.carinfo",
            "com.syu.settings",
            "com.syu.canbus",
            "com.fyt.carinfo",
            "com.ts.MainUI",
            "com.ts.carinfo",
            "com.tw.carinfo",
            "com.qf.carsettings",
            "com.forfan.carsettings",
            "com.nwd.carinfo",
            "com.xyauto.settings",
            "com.xyauto.carsettings",
            "com.allwinner.carsettings",
            "com.microntek.carsettings",
            "com.microntek.controlinfo",
            "com.hct.carsettings",
            "com.jancar.settings"
        ),
        OemAppSlot.PREFERRED_NAVIGATION to listOf(
            "com.google.android.apps.maps",
            "com.waze",
            "net.osmand.plus",
            "net.osmand",
            "com.here.app.maps",
            "com.sygic.aura",
            "app.organicmaps"
        ),
        OemAppSlot.PREFERRED_MUSIC to listOf(
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "in.krosbits.musicolet",
            "com.maxmpz.audioplayer",
            "org.videolan.vlc",
            "com.syu.music",
            "com.ts.music",
            "com.microntek.music",
            "com.jancar.music"
        )
    )

    private val SLOT_KEYWORDS: Map<OemAppSlot, List<String>> = mapOf(
        OemAppSlot.RADIO_FM to listOf("radio", "fmradio", "tuner"),
        OemAppSlot.DSP_EQUALIZER to listOf("dsp", "equalizer", "ecualizador", "amplifier", "soundeffect", ".eq"),
        OemAppSlot.OEM_BLUETOOTH_PHONE to listOf("btphone", "bluetooth", "btcall", "dialer", "teléfono", "telefono", ".bt"),
        OemAppSlot.CANBUS_CAR_SETTINGS to listOf("canbus", "carinfo", "carsetting", "vehiclesetting", "ajustes del auto", "factory"),
        OemAppSlot.PREFERRED_NAVIGATION to listOf("maps", "waze", "nav", "gps"),
        OemAppSlot.PREFERRED_MUSIC to listOf("spotify", "music", "música", "musica", "audio", "player")
    )

    fun isVendorOemPackage(packageName: String): Boolean {
        val lower = packageName.lowercase(Locale.ROOT)
        return OEM_VENDOR_PREFIXES.any { lower.startsWith(it) }
    }

    fun isSuggestedOemApp(packageName: String, label: String, isSystemApp: Boolean): Boolean {
        if (isVendorOemPackage(packageName)) return true
        if (KNOWN_SLOT_PACKAGES.values.any { list -> list.any { it.equals(packageName, ignoreCase = true) } }) {
            return true
        }
        if (!isSystemApp) return false
        val combined = "${packageName.lowercase(Locale.ROOT)} ${label.lowercase(Locale.ROOT)}"
        val systemOemHints = listOf("radio", "dsp", "equalizer", "canbus", "carinfo", "btphone", "swlearning")
        return systemOemHints.any { combined.contains(it) }
    }

    fun suggestMappings(installedApps: List<InstalledAppInfo>): Map<OemAppSlot, InstalledAppInfo?> {
        val byPkg = installedApps.associateBy { it.packageName.lowercase(Locale.ROOT) }
        val result = mutableMapOf<OemAppSlot, InstalledAppInfo?>()

        for (slot in OemAppSlot.entries) {
            val exactCandidates = KNOWN_SLOT_PACKAGES[slot].orEmpty()
            var match: InstalledAppInfo? = exactCandidates.firstNotNullOfOrNull { candidate ->
                byPkg[candidate.lowercase(Locale.ROOT)]
            }

            if (match == null) {
                val keywords = SLOT_KEYWORDS[slot].orEmpty()
                val requireSystemOrVendor = slot != OemAppSlot.PREFERRED_NAVIGATION && slot != OemAppSlot.PREFERRED_MUSIC
                match = installedApps.firstOrNull { app ->
                    val eligible = !requireSystemOrVendor || app.isSystemApp || isVendorOemPackage(app.packageName)
                    if (!eligible) return@firstOrNull false
                    val haystack = "${app.packageName.lowercase(Locale.ROOT)} ${app.label.lowercase(Locale.ROOT)}"
                    keywords.any { kw -> haystack.contains(kw) }
                }
            }
            result[slot] = match
        }
        return result
    }
}
