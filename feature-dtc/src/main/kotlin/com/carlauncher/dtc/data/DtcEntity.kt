package com.carlauncher.dtc.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.carlauncher.contracts.dtc.DtcCodeOrigin
import com.carlauncher.contracts.dtc.DtcEntry
import com.carlauncher.contracts.dtc.DtcSeverity

@Entity(
    tableName = "dtc_entries",
    indices = [
        Index(value = ["system"]),
        Index(value = ["title_es"])
    ]
)
data class DtcEntity(
    @PrimaryKey
    @ColumnInfo(name = "code")
    val code: String,

    @ColumnInfo(name = "origin")
    val origin: String,

    @ColumnInfo(name = "system")
    val system: String,

    @ColumnInfo(name = "title_es")
    val titleEs: String,

    @ColumnInfo(name = "plain_explanation")
    val plainExplanation: String,

    @ColumnInfo(name = "symptoms_packed")
    val symptomsPacked: String,

    @ColumnInfo(name = "probable_causes_packed")
    val probableCausesPacked: String,

    @ColumnInfo(name = "severity")
    val severity: String,

    @ColumnInfo(name = "driving_advice")
    val drivingAdvice: String,

    @ColumnInfo(name = "first_checks_packed")
    val firstChecksPacked: String,

    @ColumnInfo(name = "pre_clear_note")
    val preClearNote: String
) {
    fun toDomain(): DtcEntry = DtcEntry(
        code = code,
        origin = runCatching { DtcCodeOrigin.valueOf(origin) }
            .getOrDefault(DtcCodeOrigin.CATALOG_GENERIC),
        system = system,
        titleEs = titleEs,
        plainExplanation = plainExplanation,
        symptoms = unpackList(symptomsPacked),
        probableCauses = unpackList(probableCausesPacked),
        severity = runCatching { DtcSeverity.valueOf(severity) }
            .getOrDefault(DtcSeverity.MEDIUM),
        drivingAdvice = drivingAdvice,
        firstChecks = unpackList(firstChecksPacked),
        preClearNote = preClearNote
    )

    companion object {
        const val UNIT_SEPARATOR = "\u001F"

        fun packList(items: List<String>): String =
            items.map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(UNIT_SEPARATOR)

        fun unpackList(packed: String): List<String> =
            if (packed.isBlank()) {
                emptyList()
            } else {
                packed.split(UNIT_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
            }
    }
}
