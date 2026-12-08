package com.rescuegrid.ai.data

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What is known about danger at one place. There is deliberately no "safe" outcome: having no alert
 * is not the same as having no danger.
 */
enum class RiskLevel {
    /** Inside the area of an official warning or danger alert. */
    UNDER_WARNING,
    /** Inside an advisory area, or near a serious event reported by a public feed. */
    MAY_BE_AFFECTED,
    /** Position known, information recent, nothing found there. */
    NO_KNOWN_ALERT,
    /** No position, or no recent information to compare it with. */
    UNAVAILABLE,
}

data class Risk(
    val level: RiskLevel,
    /** The alert behind the level, if one is. */
    val alert: ActiveAlert? = null,
    /** The public-feed event behind the level, if one is, and its distance. */
    val event: DisasterEvent? = null,
    val distanceKm: Double? = null,
    /** The official area warning that covers the position, if one does. */
    val warning: Warning? = null,
)

object RiskAssessment {
    /** Information older than this no longer supports saying "nothing known here". */
    const val FRESH_MS = 6 * 3600_000L

    private const val DEFAULT_ALERT_RADIUS_KM = 1.0

    fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
        return 2 * 6371.0 * asin(min(1.0, sqrt(a)))
    }

    /** How near a feed event has to be before it is worth mentioning. A rough screen, not a footprint. */
    private fun reachKm(event: DisasterEvent): Double? = when {
        event.level != "RED" && event.level != "ORANGE" -> null
        event.type.startsWith("Earthquake") -> 150.0
        event.type.startsWith("Cyclone") || event.type.startsWith("Severe Storm") -> 300.0
        else -> 100.0
    }

    fun assess(
        lat: Double?,
        lon: Double?,
        alerts: List<ActiveAlert>,
        events: List<DisasterEvent>,
        lastInformationMs: Long,
        nowMs: Long,
        /** Official warnings whose published area contains the position. */
        warningsHere: List<Warning> = emptyList(),
        /** Public-feed events whose published outline contains the position. */
        eventsHere: List<DisasterEvent> = emptyList(),
    ): Risk {
        if (lat == null || lon == null) return Risk(RiskLevel.UNAVAILABLE)

        val covering = alerts.filter { it.inForce }.mapNotNull { item ->
            val aLat = item.alert.lat ?: return@mapNotNull null
            val aLon = item.alert.lon ?: return@mapNotNull null
            val distance = distanceKm(lat, lon, aLat, aLon)
            if (distance <= (item.alert.radiusKm ?: DEFAULT_ALERT_RADIUS_KM)) item to distance else null
        }
        covering.firstOrNull { it.first.alert.level == "DANGER" || it.first.alert.level == "WARNING" }
            ?.let { (item, d) -> return Risk(RiskLevel.UNDER_WARNING, item, distanceKm = d) }
        val official = warningsHere.filter { it.inForce(nowMs) }
        official.firstOrNull { it.color == "red" || it.color == "orange" }
            ?.let { return Risk(RiskLevel.UNDER_WARNING, warning = it) }
        covering.firstOrNull()?.let { (item, d) -> return Risk(RiskLevel.MAY_BE_AFFECTED, item, distanceKm = d) }
        official.firstOrNull()?.let { return Risk(RiskLevel.MAY_BE_AFFECTED, warning = it) }
        eventsHere.firstOrNull()?.let {
            return Risk(RiskLevel.MAY_BE_AFFECTED, event = it, distanceKm = distanceKm(lat, lon, it.lat, it.lon))
        }

        events.mapNotNull { event ->
            val reach = reachKm(event) ?: return@mapNotNull null
            val distance = distanceKm(lat, lon, event.lat, event.lon)
            if (distance <= reach) event to distance else null
        }.minByOrNull { it.second }
            ?.let { (event, d) -> return Risk(RiskLevel.MAY_BE_AFFECTED, event = event, distanceKm = d) }

        return if (lastInformationMs > 0 && nowMs - lastInformationMs <= FRESH_MS) Risk(RiskLevel.NO_KNOWN_ALERT)
        else Risk(RiskLevel.UNAVAILABLE)
    }
}
