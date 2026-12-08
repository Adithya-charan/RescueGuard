package com.rescuegrid.ai

import com.rescuegrid.ai.data.Api
import com.rescuegrid.ai.data.DeviceSigner
import com.rescuegrid.ai.data.b64
import com.rescuegrid.ai.data.isPrivateHost
import com.rescuegrid.ai.data.unb64
import com.rescuegrid.mesh.Crypto
import com.rescuegrid.mesh.Envelope
import com.rescuegrid.mesh.Gateway
import com.rescuegrid.mesh.Link
import com.rescuegrid.mesh.LocalIdentity
import com.rescuegrid.mesh.MemoryStore
import com.rescuegrid.mesh.MeshListener
import com.rescuegrid.mesh.MeshNode
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.PayloadCodec
import com.rescuegrid.mesh.Policy
import com.rescuegrid.mesh.ReceiptRules
import com.rescuegrid.mesh.Receipts
import com.rescuegrid.mesh.ResponderCert
import com.rescuegrid.mesh.Role
import com.rescuegrid.mesh.SosPayload
import com.rescuegrid.mesh.UploadQueue
import com.rescuegrid.mesh.UploadResult
import com.rescuegrid.mesh.Verdict
import com.rescuegrid.mesh.Waiting
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Plain http is only ever allowed to addresses on this phone or a private network. */
class ServerAddressTest {
    @Test
    fun onlyPrivateAddressesMayUsePlainHttp() {
        listOf("127.0.0.1", "localhost", "10.0.2.2", "192.168.0.105", "172.20.1.4", "100.106.183.88", "pc.local")
            .forEach { assertTrue(it, isPrivateHost(it)) }
        listOf("8.8.8.8", "172.32.0.1", "192.169.0.1", "100.128.0.1", "example.com", "10.example.com", "300.1.1.1")
            .forEach { assertFalse(it, isPrivateHost(it)) }
    }
}

/**
 * An offline phone's SOS reaching the real server through another phone, and the server's receipt
 * coming back. The radio between the two nodes is in memory; the server and database are real.
 * Skipped unless RG_LIVE_URL is set (see scripts/e2e.ps1).
 */
class LiveGatewayTest {
    private class Keys : DeviceSigner {
        val sign = Crypto.generateKeyPair()
        val enc = Crypto.generateKeyPair()
        var cert: ResponderCert? = null
        override val signPublic: ByteArray get() = sign.public.encoded
        override val encPublic: ByteArray get() = enc.public.encoded
        override fun sign(data: ByteArray) = Crypto.sign(sign.private, data)
        override fun certBytes() = cert?.encoded
        fun local() = LocalIdentity(sign.private, signPublic, enc.private, encPublic, cert)
    }

    private class Phone(authority: ByteArray, val keys: Keys = Keys()) : MeshListener {
        val store = MemoryStore()
        val received = CopyOnWriteArrayList<Pair<Envelope, Verdict.Accepted>>()
        val node = MeshNode(store, Policy(authority), { keys.local() }, this)

        override suspend fun onMessage(env: Envelope, verdict: Verdict.Accepted, own: Boolean) {
            if (!own) received.add(env to verdict)
        }
    }

    private class Wire(override val id: String, private val to: () -> Phone, private val toId: String) : Link {
        override val maxFrame = 182
        @Volatile var open = true
        override suspend fun send(frame: ByteArray): Boolean {
            if (open) to().node.onFrame(toId, frame)
            return open
        }
        override fun close() {
            open = false
        }
    }

    private fun connect(a: Phone, b: Phone) {
        a.node.attach(Wire("a>b", { b }, "b>a"))
        b.node.attach(Wire("b>a", { a }, "a>b"))
    }

    private suspend fun await(what: String, condition: suspend () -> Boolean) = try {
        withTimeout(20_000) { while (!condition()) delay(50) }
    } catch (e: Exception) {
        throw AssertionError("timed out waiting for: $what")
    }

    private val url = System.getenv("RG_LIVE_URL").orEmpty()

    @Test
    fun anOfflinePhonesSosIsStoredAndAcknowledgedThroughAGateway() = runBlocking {
        assumeTrue("RG_LIVE_URL not set", url.isNotBlank())
        val authority = System.getenv("RG_AUTHORITY_PUBLIC").unb64()
        fun api(keys: Keys) = Api({ url }, keys)

        val rescuer = Keys()
        rescuer.cert = ResponderCert.decode(
            api(rescuer).enroll(Role.RESCUER.name, "E2E gateway rescuer", System.getenv("RG_RESCUER_CODE")).cert.unb64(),
        )

        val sender = Phone(authority) // never talks to the server
        val carrier = Phone(authority) // has internet
        connect(sender, carrier)

        val sos = Envelope.create(
            MsgType.SOS,
            PayloadCodec.encode(SosPayload.serializer(), SosPayload("MEDICAL", 2, "gateway test", 16.5062, 80.648)),
            sender.keys.sign.private, sender.keys.signPublic, System.currentTimeMillis() / 1000,
            encryptFor = listOf(rescuer.encPublic),
        )
        sender.node.publish(sos)
        await("the carrier receives the SOS over the link") { carrier.store.knows(sos.id) }

        val answered = ConcurrentHashMap<String, String>()
        val api = api(carrier.keys)
        val gateway = Gateway(
            node = { carrier.node },
            queue = object : UploadQueue {
                override suspend fun waiting(limit: Int) = carrier.store.live(System.currentTimeMillis() / 1000)
                    .filter { !answered.containsKey(it.id) && it.type != MsgType.RECEIPT && it.type != MsgType.BEACON }
                    .map { Waiting(it.id, it.envelope) }

                override suspend fun answered(id: String, refusal: String?) {
                    answered[id] = refusal ?: ""
                }
            },
            push = { list -> api.push(list).results.map { UploadResult(it.status, it.reason, it.receipt?.unb64()) } },
        )
        assertEquals("the server stores it", 1, gateway.upload())
        assertEquals("", answered[sos.id])

        await("the server's signed receipt reaches the offline sender") {
            sender.received.any { (env, verdict) ->
                ReceiptRules.trusted(env, verdict)?.let { it.ref == sos.id && it.kind == Receipts.CLOUD } == true
            }
        }

        // The responder, elsewhere, downloads and opens it; the carrier could not.
        val pulled = api(rescuer).pull(0).envelopes.map { Envelope.decode(it.unb64()) }.single { it.id == sos.id }
        val opened = PayloadCodec.decode(SosPayload.serializer(), pulled.readPayload(rescuer.enc.private, rescuer.encPublic))
        assertEquals("gateway test", opened?.note)
        assertTrue(pulled.readPayload(carrier.keys.enc.private, carrier.keys.encPublic) == null)

        // Sending it again changes nothing.
        assertEquals("DUPLICATE", api(sender.keys).push(listOf(sos.encode())).results.single().status)
        sender.node.shutdown()
        carrier.node.shutdown()
    }
}
