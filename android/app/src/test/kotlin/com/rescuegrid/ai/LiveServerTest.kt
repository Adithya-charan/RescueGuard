package com.rescuegrid.ai

import com.rescuegrid.ai.data.Api
import com.rescuegrid.ai.data.DeviceSigner
import com.rescuegrid.ai.data.DisasterResponse
import com.rescuegrid.ai.data.GeocodeResponse
import com.rescuegrid.ai.data.PlacesResponse
import com.rescuegrid.ai.data.RiverResponse
import com.rescuegrid.ai.data.WeatherResponse
import com.rescuegrid.ai.data.b64
import com.rescuegrid.ai.data.unb64
import com.rescuegrid.mesh.AlertPayload
import com.rescuegrid.mesh.Crypto
import com.rescuegrid.mesh.Envelope
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.PayloadCodec
import com.rescuegrid.mesh.Policy
import com.rescuegrid.mesh.ReceiptRules
import com.rescuegrid.mesh.Receipts
import com.rescuegrid.mesh.ResponderCert
import com.rescuegrid.mesh.Role
import com.rescuegrid.mesh.SosPayload
import com.rescuegrid.mesh.Verdict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The app's real HTTP client against a real running server. Skipped unless RG_LIVE_URL is set;
 * `scripts/e2e.ps1` starts a server on a throwaway database schema and runs it.
 */
class LiveServerTest {
    private class Device : DeviceSigner {
        val sign = Crypto.generateKeyPair()
        val enc = Crypto.generateKeyPair()
        var cert: ResponderCert? = null
        override val signPublic: ByteArray get() = sign.public.encoded
        override val encPublic: ByteArray get() = enc.public.encoded
        override fun sign(data: ByteArray) = Crypto.sign(sign.private, data)
        override fun certBytes() = cert?.encoded

        fun message(type: MsgType, payload: ByteArray, encryptFor: List<ByteArray> = emptyList()) = Envelope.create(
            type, payload, sign.private, signPublic, now(), cert = cert, encryptFor = encryptFor,
        )
    }

    private val url = System.getenv("RG_LIVE_URL").orEmpty()

    private fun api(device: Device) = Api({ url }, device)

    private suspend fun pullAll(device: Device): List<Envelope> {
        val found = mutableListOf<Envelope>()
        var cursor = 0L
        do {
            val page = api(device).pull(cursor)
            page.envelopes.forEach { found += Envelope.decode(it.unb64()) }
            cursor = page.cursor
        } while (page.more)
        return found
    }

    private suspend fun enrol(device: Device, role: Role, code: String, authority: ByteArray) {
        val response = api(device).enroll(role.name, "E2E ${role.name.lowercase()}", code)
        val cert = ResponderCert.decode(response.cert.unb64())
        assertTrue("certificate signed by the authority built into the app", cert.isValid(authority, now(), null))
        assertArrayEquals(device.signPublic, cert.signPub)
        device.cert = cert
    }

    @Test
    fun sosReceiptAlertAndPrivacyThroughTheRealServer() = runBlocking {
        assumeTrue("RG_LIVE_URL not set", url.isNotBlank())
        val authority = System.getenv("RG_AUTHORITY_PUBLIC").unb64()
        val policy = Policy(authority)
        val citizen = Device()
        val rescuer = Device()
        val officer = Device()
        val stranger = Device()

        assertTrue(api(citizen).health().contains("\"database\":\"OK\""))
        enrol(rescuer, Role.RESCUER, System.getenv("RG_RESCUER_CODE"), authority)
        enrol(officer, Role.OFFICER, System.getenv("RG_OFFICER_CODE"), authority)

        val responders = api(citizen).responders().certs.map { ResponderCert.decode(it.unb64()) }
        assertTrue(responders.any { it.encPub.contentEquals(rescuer.encPublic) })

        val sos = SosPayload("TRAPPED", 3, "end to end test", lat = 51.5072, lon = -0.1276, name = "Test")
        val request = citizen.message(
            MsgType.SOS, PayloadCodec.encode(SosPayload.serializer(), sos), responders.map { it.encPub },
        )
        val first = api(citizen).push(listOf(request.encode())).results.single()
        assertEquals(first.reason, "STORED", first.status)

        val receiptEnvelope = Envelope.decode(first.receipt!!.unb64())
        val verdict = policy.check(receiptEnvelope, now()) as Verdict.Accepted
        val receipt = ReceiptRules.trusted(receiptEnvelope, verdict)
        assertNotNull(receipt)
        assertEquals(request.id, receipt!!.ref)
        assertEquals(Receipts.CLOUD, receipt.kind)

        assertEquals("DUPLICATE", api(citizen).push(listOf(request.encode())).results.single().status)

        val seen = pullAll(rescuer).single { it.id == request.id }
        val opened = PayloadCodec.decode(SosPayload.serializer(), seen.readPayload(rescuer.enc.private, rescuer.encPublic))
        assertEquals(sos, opened)

        assertTrue("a stranger must not receive the SOS", pullAll(stranger).none { it.id == request.id })
        val own = pullAll(citizen)
        assertTrue(own.any { it.id == request.id })
        assertTrue(own.any { it.type == MsgType.RECEIPT })

        val alert = officer.message(
            MsgType.ALERT,
            PayloadCodec.encode(
                AlertPayload.serializer(),
                AlertPayload("e2e", 1, title = "Test alert", body = "Test only", level = "INFO"),
            ),
        )
        assertEquals("STORED", api(officer).push(listOf(alert.encode())).results.single().status)
        val delivered = pullAll(stranger).single { it.id == alert.id }
        assertEquals(Role.OFFICER, (policy.check(delivered, now()) as Verdict.Accepted).role)

        val forged = stranger.message(MsgType.ALERT, alert.payload)
        assertEquals("REJECTED", api(stranger).push(listOf(forged.encode())).results.single().status)
    }

    /** Public data for places far apart must decode with the classes the screens use. */
    @Test
    fun worldwideDataDecodes() = runBlocking {
        assumeTrue("RG_LIVE_URL not set", url.isNotBlank())
        val api = api(Device())
        val json = api.json

        listOf("London" to (51.51 to -0.13), "Nairobi" to (-1.29 to 36.82), "Vijayawada" to (16.51 to 80.62))
            .forEach { (name, point) ->
                val weather = json.decodeFromString(WeatherResponse.serializer(), api.weather(point.first, point.second))
                println("weather $name: ${weather.sources} ${weather.openweather?.observed?.tempC}")
                assertNotNull("weather for $name", weather.openweather)
                val river = json.decodeFromString(RiverResponse.serializer(), api.river(point.first, point.second))
                println("river $name: ${river.dischargeM3s.take(3)}")
                assertTrue(river.dates.isNotEmpty())
            }

        val events = json.decodeFromString(DisasterResponse.serializer(), api.disasters())
        println("disasters: ${events.events.size} ${events.sources}")
        assertEquals("every feed reports its status", 3, events.sources.size)
        // These are public third-party feeds. An outage must be reported as one, not as "no disasters".
        if (events.sources.values.any { it == "OK" }) assertTrue(events.events.isNotEmpty())
        else println("disaster feeds unreachable at test time: ${events.sources}")

        val tokyo = json.decodeFromString(GeocodeResponse.serializer(), api.geocode("Tokyo")).results
        println("geocode Tokyo: ${tokyo.firstOrNull()}")
        assertTrue(tokyo.isNotEmpty())

        val places = runCatching { api.places(35.6812, 139.7671, 1000) }.recoverCatching { api.places(35.6812, 139.7671, 1000) }
        places.onSuccess {
            val found = json.decodeFromString(PlacesResponse.serializer(), it)
            println("places Tokyo station: ${found.places.size}")
            assertTrue(found.places.isNotEmpty())
        }.onFailure { println("places unavailable (public Overpass service): ${it.message}") }
        Unit
    }

    private companion object {
        fun now() = System.currentTimeMillis() / 1000
    }
}
