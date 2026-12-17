package com.carlauncher.dtc.data

import android.content.Context
import com.carlauncher.contracts.dtc.DtcCodeOrigin
import com.carlauncher.contracts.dtc.DtcSeverity
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Importador offline del catálogo DTC en JSON usando org.json nativo.
 */
@Singleton
class DtcJsonCatalogImporter @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun loadFromAssets(assetPath: String = DEFAULT_ASSET_PATH): List<DtcEntity> {
        val rawJson = context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        return parseJsonString(rawJson)
    }

    companion object {
        const val DEFAULT_ASSET_PATH = "dtc/dtc_catalog_es_latam_v1.json"

        fun parseJsonString(rawJson: String): List<DtcEntity> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return emptyList()

            val array: JSONArray = if (trimmed.startsWith("{")) {
                JSONObject(trimmed).getJSONArray("entries")
            } else {
                JSONArray(trimmed)
            }

            val entities = ArrayList<DtcEntity>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val code = obj.getString("code").trim().uppercase(Locale.ROOT)
                val originStr = obj.optString("origin", DtcCodeOrigin.CATALOG_GENERIC.name)
                    .trim()
                    .uppercase(Locale.ROOT)
                val severityStr = obj.optString("severity", DtcSeverity.MEDIUM.name)
                    .trim()
                    .uppercase(Locale.ROOT)

                entities += DtcEntity(
                    code = code,
                    origin = originStr,
                    system = obj.getString("system").trim(),
                    titleEs = obj.getString("title_es").trim(),
                    plainExplanation = obj.getString("plain_explanation").trim(),
                    symptomsPacked = DtcEntity.packList(obj.getJSONArray("symptoms").toStringList()),
                    probableCausesPacked = DtcEntity.packList(obj.getJSONArray("probable_causes").toStringList()),
                    severity = severityStr,
                    drivingAdvice = obj.getString("driving_advice").trim(),
                    firstChecksPacked = DtcEntity.packList(obj.getJSONArray("first_checks").toStringList()),
                    preClearNote = obj.getString("pre_clear_note").trim()
                )
            }
            return entities
        }

        private fun JSONArray.toStringList(): List<String> {
            val list = ArrayList<String>(length())
            for (i in 0 until length()) {
                val item = optString(i, "").trim()
                if (item.isNotEmpty()) {
                    list.add(item)
                }
            }
            return list
        }
    }
}
