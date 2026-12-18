package com.carlauncher.contracts.navigation

data class GpsLiveFix(
    val latitude: Double,
    val longitude: Double,
    val speedKmh: Int,
    val altitudeMeters: Int?,
    val bearingDegrees: Float?,
    val compassDirection: String,
    val hasFix: Boolean,
    val updatedAtMillis: Long,
    val rawSpeedKmh: Float = speedKmh.toFloat()
)

data class MexicoCityPoint(
    val name: String,
    val latitude: Double,
    val longitude: Double
)

data class MexicoStateRegion(
    val id: String,
    val name: String,
    val capital: String,
    val north: Double,
    val south: Double,
    val east: Double,
    val west: Double,
    val centerLat: Double,
    val centerLon: Double,
    val estimatedSizeMb: Int,
    val majorCities: List<MexicoCityPoint>
)

enum class StateDownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    DOWNLOADED,
    ERROR
}

data class MexicoStateMapInfo(
    val region: MexicoStateRegion,
    val status: StateDownloadStatus,
    val progressPercent: Int = 0,
    val downloadedTiles: Int = 0,
    val totalTiles: Int = 0
)
