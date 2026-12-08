package com.rescuegrid.ai.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** An official warning for an area (currently India's NDMA SACHET feed). */
@Serializable
data class Warning(
    val id: String,
    val source: String = "",
    val sender: String = "",
    val event: String = "",
    val severity: String = "",
    /** red, orange or yellow, as the issuing authority classed it. */
    val color: String = "",
    val area: String = "",
    val message: String = "",
    val language: String = "",
    val start: String = "",
    val end: String = "",
    val lat: Double,
    val lon: Double,
)

@Serializable
data class WarningsResponse(
    val warnings: List<Warning> = emptyList(),
    val sources: Map<String, String> = emptyMap(),
    val fetchedAt: String = "",
)

/** One published polygon. [rings] holds the outer ring first, then holes, as [lon, lat] pairs. */
class AreaPolygon(val kind: String, val level: String, val label: String, val rings: List<List<DoubleArray>>) {
    fun contains(lat: Double, lon: Double): Boolean {
        val outer = rings.firstOrNull() ?: return false
        return inRing(outer, lat, lon) && rings.drop(1).none { inRing(it, lat, lon) }
    }

    private fun inRing(ring: List<DoubleArray>, lat: Double, lon: Double): Boolean {
        var inside = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val (xi, yi) = ring[i]
            val (xj, yj) = ring[j]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }
}

/** The outline of one event or warning, with the authority's own words where they were published. */
class Outline(
    val source: String,
    val fetchedAt: String,
    val headline: String,
    val instruction: String,
    val polygons: List<AreaPolygon>,
) {
    fun contains(lat: Double, lon: Double) = polygons.any { it.kind != "forecast" && it.contains(lat, lon) }

    companion object {
        /** Returns null for anything that is not the server's outline format. */
        fun parse(body: String): Outline? = runCatching {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject
            val polygons = mutableListOf<AreaPolygon>()
            root.getValue("features").jsonArray.forEach { element ->
                val feature = element.jsonObject
                val properties = feature["properties"]?.jsonObject
                val geometry = feature.getValue("geometry").jsonObject
                val coordinates = geometry.getValue("coordinates").jsonArray
                val parts: List<JsonElement> = when (geometry.text("type")) {
                    "Polygon" -> listOf(coordinates)
                    "MultiPolygon" -> coordinates
                    else -> emptyList()
                }
                parts.forEach { part ->
                    val rings = (part as JsonArray).map { ring ->
                        ring.jsonArray.map { point ->
                            val pair = point.jsonArray
                            doubleArrayOf(pair[0].jsonPrimitive.doubleOrNull!!, pair[1].jsonPrimitive.doubleOrNull!!)
                        }
                    }
                    polygons.add(
                        AreaPolygon(
                            properties?.text("kind").orEmpty(), properties?.text("level").orEmpty(),
                            properties?.text("label").orEmpty(), rings,
                        ),
                    )
                }
            }
            Outline(root.text("source"), root.text("fetchedAt"), root.text("headline"), root.text("instruction"), polygons)
        }.getOrNull()

        private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
    }
}

/** True while the warning's own end time has not passed (or it states none). */
fun Warning.inForce(nowMs: Long): Boolean {
    if (end.isBlank()) return true
    val until = runCatching { java.time.OffsetDateTime.parse(end).toInstant().toEpochMilli() }.getOrNull()
    return until == null || until > nowMs
}
