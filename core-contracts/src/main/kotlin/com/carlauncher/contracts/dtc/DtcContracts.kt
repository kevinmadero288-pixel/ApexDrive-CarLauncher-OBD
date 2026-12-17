package com.carlauncher.contracts.dtc

enum class DtcSeverity {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL
}

enum class DtcCodeOrigin {
    CATALOG_GENERIC,
    CATALOG_MANUFACTURER,
    FALLBACK_DECODED
}

data class DtcEntry(
    val code: String,
    val origin: DtcCodeOrigin,
    val system: String,
    val titleEs: String,
    val plainExplanation: String,
    val symptoms: List<String>,
    val probableCauses: List<String>,
    val severity: DtcSeverity,
    val drivingAdvice: String,
    val firstChecks: List<String>,
    val preClearNote: String
)

interface DtcRepository {
    suspend fun resolveCode(code: String): DtcEntry
    suspend fun resolveBatch(codes: List<String>): Map<String, DtcEntry>
    suspend fun searchLocalCatalog(query: String, limit: Int = 25): List<DtcEntry>
    suspend fun getCatalogCount(): Int
}
