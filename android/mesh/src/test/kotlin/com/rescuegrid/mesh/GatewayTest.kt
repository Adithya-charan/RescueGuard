package com.rescuegrid.mesh

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Offline sender -> relay -> gateway with internet -> receipt back to the sender, over the SIMULATED
 * radio with a stand-in server. The same path against the real server is in the app's live test.
 */
class GatewayTest {
    private val authority = TestAuthority()
    private val radio = SimRadio()
    private val nodes = mutableListOf<TestNode>()

    private fun node(name: String) = TestNode(name, authority).also { nodes.add(it) }

    @After
    fun stop() = nodes.forEach { it.node.shutdown() }

    /** Signs receipts the way the backend does, and remembers what it was given. */
    private inner class StandInServer {
        val stored = ConcurrentHashMap<String, ByteArray>()
        var down = false
        var calls = 0

        fun push(envelopes: List<ByteArray>): List<UploadResult> {
            calls++
            if (down) throw IOException("no route to server")
            return envelopes.map { bytes ->
                val env = Envelope.decode(bytes)
                val now = System.currentTimeMillis() / 1000
                val receipt = Envelope.create(
                    MsgType.RECEIPT,
                    PayloadCodec.encode(ReceiptPayload.serializer(), ReceiptPayload(env.id, Receipts.CLOUD)),
                    authority.keys.private, authority.publicKey, now,
                )
                val status = if (stored.putIfAbsent(env.id, bytes) == null) "STORED" else "DUPLICATE"
                UploadResult(status, receipt = receipt.encode())
            }
        }
    }

    private inner class Queue(private val owner: TestNode, var relayForOthers: Boolean = true) : UploadQueue {
        val answered = ConcurrentHashMap<String, String>()

        override suspend fun waiting(limit: Int) = owner.store.live(System.currentTimeMillis() / 1000)
            .filter { !answered.containsKey(it.id) && it.type != MsgType.RECEIPT && it.type != MsgType.BEACON }
            .filter { it.own || relayForOthers }
            .take(limit)
            .map { Waiting(it.id, it.envelope) }

        override suspend fun answered(id: String, refusal: String?) {
            answered[id] = refusal ?: ""
        }
    }

    private fun gateway(owner: TestNode, queue: Queue, server: StandInServer) =
        Gateway({ owner.node }, queue) { server.push(it) }

    private fun cloudReceiptFor(at: TestNode, id: String) = at.messages.any { (env, verdict) ->
        ReceiptRules.trusted(env, verdict)?.let { it.ref == id && it.kind == Receipts.CLOUD } == true
    }

    @Test
    fun offlineSosReachesTheServerThroughAnotherPhoneAndTheReceiptComesBack() = runBlocking {
        val sender = node("sender")
        val relay = node("relay")
        val online = node("gateway")
        radio.connect(sender, relay)
        radio.connect(relay, online)
        val server = StandInServer()
        val queue = Queue(online)

        val sos = sender.sos()
        sender.publish(sos)
        await("the gateway holds the SOS") { online.has(sos.id) }

        assertEquals(1, gateway(online, queue, server).upload())
        assertTrue(server.stored.containsKey(sos.id))
        await("the server's receipt travels two hops back") { cloudReceiptFor(sender, sos.id) }
    }

    @Test
    fun aFailedUploadStaysQueuedAndIsSentLaterOnlyOnce() = runBlocking {
        val sender = node("sender")
        val online = node("gateway")
        radio.connect(sender, online)
        val server = StandInServer().apply { down = true }
        val queue = Queue(online)
        val gateway = gateway(online, queue, server)

        val sos = sender.sos()
        sender.publish(sos)
        await("the gateway holds the SOS") { online.has(sos.id) }

        try {
            gateway.upload()
            fail("a dead server must not look like success")
        } catch (expected: IOException) {
        }
        assertTrue(queue.answered.isEmpty())
        assertTrue(!cloudReceiptFor(sender, sos.id))

        server.down = false
        assertEquals(1, gateway.upload())
        assertEquals(0, gateway.upload())
        assertEquals(1, server.stored.size)
    }

    @Test
    fun withCarryingSwitchedOffOtherPeoplesMessagesAreNotUploaded() = runBlocking {
        val sender = node("sender")
        val online = node("gateway")
        radio.connect(sender, online)
        val server = StandInServer()
        val queue = Queue(online, relayForOthers = false)

        val theirs = sender.sos()
        sender.publish(theirs)
        val mine = online.text("my own message")
        online.publish(mine)
        await("the gateway holds both") { online.has(theirs.id) }

        gateway(online, queue, server).upload()
        assertEquals(setOf(mine.id), server.stored.keys.toSet())

        queue.relayForOthers = true
        gateway(online, queue, server).upload()
        assertTrue(server.stored.containsKey(theirs.id))
    }

    @Test
    fun twoGatewaysCarryingTheSameMessageStoreItOnce() = runBlocking {
        val sender = node("sender")
        val first = node("first")
        val second = node("second")
        radio.connect(sender, first)
        radio.connect(sender, second)
        val server = StandInServer()

        val sos = sender.sos()
        sender.publish(sos)
        await("both hold it") { first.has(sos.id) && second.has(sos.id) }

        gateway(first, Queue(first), server).upload()
        gateway(second, Queue(second), server).upload()
        assertEquals(1, server.stored.count { it.key == sos.id })
    }
}
