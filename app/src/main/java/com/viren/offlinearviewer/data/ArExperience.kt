package com.viren.offlinearviewer.data

import android.content.Context
import android.net.Uri
import org.json.JSONObject

data class ArExperience(
    val id: String,
    val title: String,
    val qrCode: String,
    val imageAsset: String,
    val videoAsset: String,
    val loop: Boolean = true,
    /**
     * Optional real-world width in meters for fixed, measured prints.
     * Leave null so ARCore auto-estimates the actual size of any printed or on-screen target.
     */
    val physicalWidthMeters: Float? = null,
    val transparentSideBySide: Boolean = false
)

class ExperienceRegistry(val experiences: List<ArExperience>) {

    private val byId: Map<String, ArExperience> =
        experiences.associateBy { it.id.lowercase() }

    private val byQr: Map<String, ArExperience> =
        experiences.associateBy { it.qrCode.trim().lowercase() }

    fun findById(id: String): ArExperience? = byId[id.trim().lowercase()]

    fun findByQrValue(rawValue: String): ArExperience? {
        val cleaned = rawValue.trim()
        if (cleaned.isEmpty()) return null

        // 1. Exact QR string match from experiences.json
        byQr[cleaned.lowercase()]?.let { return it }

        // 2. Direct experience ID match
        byId[cleaned.lowercase()]?.let { return it }

        // 3. Prefix convention: OFFLINE-AR:<id>
        if (cleaned.startsWith(QR_PREFIX, ignoreCase = true)) {
            val id = cleaned.substring(QR_PREFIX.length).trim()
            byId[id.lowercase()]?.let { return it }
        }

        // 4. Optional URI query parameter: ?id=<id>
        runCatching {
            val uri = Uri.parse(cleaned)
            uri.getQueryParameter("id")?.let { param ->
                byId[param.trim().lowercase()]?.let { return it }
            }
        }

        return null
    }

    companion object {
        private const val REGISTRY_ASSET = "experiences.json"
        private const val QR_PREFIX = "OFFLINE-AR:"

        fun loadFromAssets(context: Context): ExperienceRegistry {
            val jsonText = context.assets.open(REGISTRY_ASSET).bufferedReader().use { it.readText() }
            val root = JSONObject(jsonText)
            val array = root.getJSONArray("experiences")
            val list = ArrayList<ArExperience>(array.length())

            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.getString("id").trim()
                val title = obj.optString("title", id).trim()
                val qrCode = obj.optString("qrCode", "$QR_PREFIX$id").trim()
                val imageAsset = obj.getString("imageAsset").trim()
                val videoAsset = obj.getString("videoAsset").trim()
                val loop = obj.optBoolean("loop", true)
                val widthMeters = if (
                    obj.has("physicalWidthMeters") && !obj.isNull("physicalWidthMeters")
                ) {
                    val raw = obj.optDouble("physicalWidthMeters", Double.NaN)
                    if (raw.isFinite() && raw > 0.0) raw.toFloat() else null
                } else {
                    null
                }
                val transparentSideBySide = obj.optBoolean("transparentSideBySide", false)

                list.add(
                    ArExperience(
                        id = id,
                        title = title,
                        qrCode = qrCode,
                        imageAsset = imageAsset,
                        videoAsset = videoAsset,
                        loop = loop,
                        physicalWidthMeters = widthMeters,
                        transparentSideBySide = transparentSideBySide
                    )
                )
            }
            return ExperienceRegistry(list)
        }
    }
}
