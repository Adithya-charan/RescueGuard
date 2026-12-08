package com.rescuegrid.mesh

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Message contents. JSON inside the signed (and optionally encrypted) envelope.
 * Fields are only ever added, with defaults: older phones ignore what they do not know.
 * Photos ("img") are base64 low-resolution previews, because a whole payload is at most 4 KB.
 */

@Serializable
data class SosPayload(
    val category: String,
    val people: Int = 1,
    val note: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Double? = null,
    val fixTime: Long? = null,
    val landmark: String = "",
    val name: String = "",
    val phone: String = "",
    /** Raised by [reporter] for somebody who cannot raise it themselves. */
    val onBehalf: Boolean = false,
    val reporter: String = "",
)

object Channels {
    /** Open messages between people nearby. */
    const val COMMUNITY = ""
    /** Responders only; always encrypted to their keys. */
    const val TEAM = "TEAM"
    /** Notices to everyone. Only trustworthy when signed with a responder credential. */
    const val BROADCAST = "BROADCAST"
}

@Serializable
data class TextPayload(
    val text: String,
    val from: String = "",
    val channel: String = "",
    /** For notices: GENERAL, ETA, LOCATION, SUPPLY, MEDICAL, DURATION or EVACUATION. */
    val kind: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val img: String = "",
    /** For notices: the same [ref] with a higher [revision] replaces an earlier one. */
    val ref: String = "",
    val revision: Int = 0,
    val cancelled: Boolean = false,
)

@Serializable
data class AlertPayload(
    val alertId: String,
    val revision: Int,
    val cancelled: Boolean = false,
    val title: String,
    val body: String,
    /** INFO, WATCH, WARNING or DANGER. */
    val level: String = "INFO",
    val area: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val radiusKm: Double? = null,
    val kind: String = "",
    val img: String = "",
)

/** Mission progress from a responder, or a cancellation from the person who raised the SOS. */
@Serializable
data class StatusPayload(
    val ref: String,
    val status: String,
    val note: String = "",
    val etaMinMinutes: Int? = null,
    val etaMaxMinutes: Int? = null,
    /** With status ASSIGNED: the team asked to take it. */
    val assignee: String = "",
    /** With status RESOLVED: how many people were actually brought to safety. */
    val rescued: Int? = null,
)

@Serializable
data class ReportPayload(
    val category: String,
    val note: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val img: String = "",
    /** People affected, items available, or shelter occupancy, depending on [category]. */
    val people: Int? = null,
    val capacity: Int? = null,
)

/** kind is DESTINATION (intended recipient has it) or CLOUD (control-room server stored it). */
@Serializable
data class ReceiptPayload(val ref: String, val kind: String)

@Serializable
data class BeaconPayload(val team: String, val status: String = "AVAILABLE")

object Receipts {
    const val DESTINATION = "DESTINATION"
    const val CLOUD = "CLOUD"
}

object PayloadCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray =
        json.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)

    /** Returns null for malformed content instead of throwing: payloads are untrusted input. */
    fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray?): T? =
        bytes?.let { runCatching { json.decodeFromString(serializer, it.toString(Charsets.UTF_8)) }.getOrNull() }
}
