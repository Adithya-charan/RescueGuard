package com.rescuegrid.ai.data

import com.rescuegrid.mesh.Crypto
import com.rescuegrid.mesh.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable data class PushRequest(val envelopes: List<String>)
@Serializable data class PushResult(val id: String? = null, val status: String, val reason: String = "", val receipt: String? = null)
@Serializable data class PushResponse(val results: List<PushResult>)
@Serializable data class PullResponse(val envelopes: List<String>, val cursor: Long, val more: Boolean = false, val latest: Long? = null)
@Serializable data class EnrollRequest(val role: String, val name: String, val signPub: String, val encPub: String, val code: String)
@Serializable data class EnrollResponse(val cert: String, val role: String, val expiresAt: Long)
@Serializable data class RespondersResponse(val certs: List<String>)

@Serializable data class Observed(val time: Long, val tempC: Double, val humidity: Int, val windMs: Double, val rain1hMm: Double? = null, val text: String = "")
@Serializable data class ForecastStep(val time: Long, val tempC: Double, val rainMm: Double, val windMs: Double, val text: String = "")
@Serializable data class OpenWeather(val place: String = "", val observed: Observed, val forecast: List<ForecastStep>, val rainNext24hMm: Double, val source: String, val fetchedAt: String)
@Serializable data class WeatherResponse(val openweather: OpenWeather? = null, val sources: Map<String, String> = emptyMap())
@Serializable data class RiverResponse(val dates: List<String> = emptyList(), val dischargeM3s: List<Double?> = emptyList(), val source: String = "", val note: String = "", val fetchedAt: String = "")
@Serializable data class DisasterEvent(val id: String, val source: String, val type: String, val title: String, val country: String = "", val lat: Double, val lon: Double, val level: String = "", val time: String? = null, val url: String = "", val episode: String = "")
@Serializable data class DisasterResponse(val events: List<DisasterEvent> = emptyList(), val sources: Map<String, String> = emptyMap(), val fetchedAt: String = "")
@Serializable data class Place(val id: String, val kind: String, val name: String = "", val phone: String = "", val lat: Double, val lon: Double)
@Serializable data class PlacesResponse(val places: List<Place> = emptyList(), val source: String = "", val note: String = "", val fetchedAt: String = "")
@Serializable data class GeoResult(val name: String, val state: String = "", val country: String = "", val lat: Double, val lon: Double)
@Serializable data class GeocodeResponse(val results: List<GeoResult> = emptyList())

class ApiException(val code: Int, message: String) : IOException(message)

/** This phone, or an address that only exists on a private network (home or command-post Wi-Fi, VPN). */
fun isPrivateHost(host: String): Boolean {
    if (host == "localhost" || host == "::1" || host.endsWith(".local")) return true
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4 || parts.any { it !in 0..255 }) return false
    val (a, b) = parts
    return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
        (a == 100 && b in 64..127) // carrier-grade NAT range, also used by Tailscale
}

/** HTTPS client. Sync calls are signed with the device key; certificates add the responder role. */
class Api(private val baseUrl: () -> String, private val identity: DeviceSigner) {
    // A null where a default exists (a source with no link, say) takes the default instead of failing.
    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    /** The server's host and port, for messages that say where we tried. */
    fun host(): String = baseUrl().trim().toHttpUrlOrNull()?.let { "${it.host}:${it.port}" } ?: "an invalid address"

    private fun url(path: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val base = baseUrl().trim().trimEnd('/')
        val builder = "$base$path".toHttpUrlOrNull()?.newBuilder() ?: throw IOException("Server address is not valid")
        query.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        val url = builder.build()
        if (!url.isHttps && !isPrivateHost(url.host)) {
            throw IOException("Plain http only works with a server on your own network. Use an https:// address.")
        }
        return url
    }

    private suspend fun call(
        path: String, query: Map<String, String> = emptyMap(), body: String? = null, signed: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val target = url(path, query)
        val method = if (body == null) "GET" else "POST"
        val bytes = body?.toByteArray() ?: ByteArray(0)
        val request = Request.Builder().url(target)
        if (body != null) request.post(bytes.toRequestBody("application/json".toMediaType()))
        if (signed) {
            val timestamp = System.currentTimeMillis() / 1000
            val fullPath = target.encodedPath + (target.encodedQuery?.let { "?$it" } ?: "")
            val message = "$method\n$fullPath\n$timestamp\n${Crypto.sha256(bytes).toHex()}"
            request.header("X-Device-Key", identity.signPublic.b64())
            request.header("X-Timestamp", timestamp.toString())
            request.header("X-Signature", identity.sign(message.toByteArray()).b64())
            identity.certBytes()?.let { request.header("X-Device-Cert", it.b64()) }
        }
        http.newCall(request.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { text.substringAfter("\"detail\":").trim('}', '"') }.getOrDefault("")
                throw ApiException(response.code, detail.take(160).ifBlank { "Server error ${response.code}" })
            }
            text
        }
    }

    suspend fun push(envelopes: List<ByteArray>): PushResponse = json.decodeFromString(
        PushResponse.serializer(),
        call("/v1/sync/push", body = json.encodeToString(PushRequest.serializer(), PushRequest(envelopes.map { it.b64() })), signed = true),
    )

    suspend fun pull(cursor: Long): PullResponse = json.decodeFromString(
        PullResponse.serializer(),
        call("/v1/sync/pull", mapOf("cursor" to "$cursor", "limit" to "100"), signed = true),
    )

    suspend fun enroll(role: String, name: String, code: String): EnrollResponse {
        val body = EnrollRequest(role, name, identity.signPublic.b64(), identity.encPublic.b64(), code)
        return json.decodeFromString(
            EnrollResponse.serializer(),
            call("/v1/enroll", body = json.encodeToString(EnrollRequest.serializer(), body), signed = true),
        )
    }

    suspend fun responders(): RespondersResponse = json.decodeFromString(RespondersResponse.serializer(), call("/v1/responders"))

    suspend fun health(): String = call("/v1/health")

    suspend fun weather(lat: Double, lon: Double): String = call("/v1/weather", mapOf("lat" to "$lat", "lon" to "$lon"))
    suspend fun river(lat: Double, lon: Double): String = call("/v1/river", mapOf("lat" to "$lat", "lon" to "$lon"))
    suspend fun disasters(): String = call("/v1/disasters")
    suspend fun disasterOutline(event: String, episode: String): String =
        call("/v1/disasters/geometry", mapOf("event" to event, "episode" to episode))
    suspend fun warnings(): String = call("/v1/warnings")
    suspend fun warningOutline(id: String): String = call("/v1/warnings/geometry", mapOf("id" to id))

    /** Tile address template for a weather layer; the weather key stays on the server. */
    fun weatherTiles(layer: String): String = "${baseUrl().trim().trimEnd('/')}/v1/tiles/$layer/{z}/{x}/{y}.png"
    suspend fun places(lat: Double, lon: Double, radius: Int): String =
        call("/v1/places", mapOf("lat" to "$lat", "lon" to "$lon", "radius" to "$radius"))
    suspend fun geocode(query: String): String = call("/v1/geocode", mapOf("q" to query))
}
