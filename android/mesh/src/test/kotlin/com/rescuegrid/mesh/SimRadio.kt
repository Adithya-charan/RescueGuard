package com.rescuegrid.mesh

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * SIMULATED radio for unit tests. It exercises the protocol (framing, loss, disconnects, topology);
 * it says nothing about how real Bluetooth hardware behaves.
 */
class SimRadio(var maxFrame: Int = 182, var latencyMs: Long = 0, var loss: Double = 0.0, var duplicate: Double = 0.0) {
    private val random = Random(42)

    inner class SimLink(override val id: String, private val to: TestNode, private val toLinkId: String) : Link {
        @Volatile var open = true
        override val maxFrame: Int get() = this@SimRadio.maxFrame

        override suspend fun send(frame: ByteArray): Boolean {
            check(frame.size <= maxFrame) { "frame ${frame.size} exceeds $maxFrame" }
            if (latencyMs > 0) delay(latencyMs)
            if (!open) return false
            if (random.nextDouble() >= loss) {
                to.node.onFrame(toLinkId, frame)
                if (random.nextDouble() < duplicate) to.node.onFrame(toLinkId, frame)
            }
            return true
        }

        override fun close() {
            open = false
        }
    }

    private val links = HashMap<Pair<TestNode, TestNode>, Pair<SimLink, SimLink>>()

    fun connect(a: TestNode, b: TestNode) {
        val ab = SimLink("${a.name}>${b.name}", b, "${b.name}>${a.name}")
        val ba = SimLink("${b.name}>${a.name}", a, "${a.name}>${b.name}")
        links[a to b] = ab to ba
        a.node.attach(ab)
        b.node.attach(ba)
    }

    fun disconnect(a: TestNode, b: TestNode) {
        val (ab, ba) = links.remove(a to b) ?: return
        ab.close()
        ba.close()
        a.node.detach(ab.id)
        b.node.detach(ba.id)
    }
}

/** Test authority and responder credentials generated fresh for each run. */
class TestAuthority(private val now: Long = System.currentTimeMillis() / 1000) {
    val keys = Crypto.generateKeyPair()
    val publicKey: ByteArray = keys.public.encoded

    fun identity(role: Role = Role.CITIZEN, name: String = ""): LocalIdentity {
        val sign = Crypto.generateKeyPair()
        val enc = Crypto.generateKeyPair()
        val cert = if (role == Role.CITIZEN) null else ResponderCert.issue(
            keys.private, role, name, ResponderCert.ANY_INCIDENT, sign.public.encoded, enc.public.encoded,
            now - 60, now + 7 * 24 * 3600,
        )
        return LocalIdentity(sign.private, sign.public.encoded, enc.private, enc.public.encoded, cert)
    }
}

class TestNode(
    val name: String,
    val authority: TestAuthority,
    val identity: LocalIdentity = authority.identity(),
    private val config: MeshConfig = FAST,
) : MeshListener {
    val store = MemoryStore()
    val messages = CopyOnWriteArrayList<Pair<Envelope, Verdict.Accepted>>()
    val custody = CopyOnWriteArrayList<String>()
    val log = CopyOnWriteArrayList<String>()
    @Volatile var node = newNode()

    private fun newNode() = MeshNode(store, Policy(authority.publicKey), { identity }, this, config)

    /** Simulates the app process dying: memory is lost, the store survives. */
    fun restart() {
        node.shutdown()
        node = newNode()
    }

    override suspend fun onMessage(env: Envelope, verdict: Verdict.Accepted, own: Boolean) {
        if (!own) messages.add(env to verdict)
    }

    override suspend fun onCustody(id: String, peerNodeId: String) {
        custody.add(id)
    }

    override fun onLog(line: String) {
        log.add(line)
    }

    fun received(id: String) = messages.count { it.first.id == id }
    fun has(id: String) = runBlocking { store.knows(id) }

    fun envelope(
        type: MsgType,
        payload: ByteArray,
        encryptFor: List<ByteArray> = emptyList(),
        maxHops: Int = 6,
        lifetimeSec: Long = type.lifetimeSec,
        createdAt: Long = System.currentTimeMillis() / 1000,
        recipientKeyId: ByteArray = Envelope.BROADCAST,
    ) = Envelope.create(
        type, payload, identity.signPrivate, identity.signPublic, createdAt, cert = identity.cert,
        encryptFor = encryptFor, maxHops = maxHops, lifetimeSec = lifetimeSec, recipientKeyId = recipientKeyId,
    )

    fun sos(note: String = "water rising", encryptFor: List<ByteArray> = emptyList(), maxHops: Int = 6) = envelope(
        MsgType.SOS,
        PayloadCodec.encode(SosPayload.serializer(), SosPayload("TRAPPED", 3, note, 16.5, 80.6)),
        encryptFor, maxHops,
    )

    fun text(body: String) = envelope(MsgType.TEXT, PayloadCodec.encode(TextPayload.serializer(), TextPayload(body)))

    fun publish(env: Envelope): Verdict = runBlocking { node.publish(env) }

    companion object {
        val FAST = MeshConfig(ackTimeoutMs = 600, resyncIntervalMs = 400, reassemblyTimeoutMs = 800)
    }
}

fun await(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) = runBlocking {
    val ok = withTimeoutOrNull(timeoutMs) {
        while (!condition()) delay(10)
        true
    }
    check(ok == true) { "timed out waiting for: $what" }
}
