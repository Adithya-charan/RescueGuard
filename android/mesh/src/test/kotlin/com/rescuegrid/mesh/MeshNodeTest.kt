package com.rescuegrid.mesh

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Multi-node protocol behaviour over a SIMULATED radio. Not a hardware test. */
class MeshNodeTest {
    private val authority = TestAuthority()
    private val nodes = mutableListOf<TestNode>()

    private fun node(name: String, role: Role = Role.CITIZEN, config: MeshConfig = TestNode.FAST) =
        TestNode(name, authority, authority.identity(role, name), config).also { nodes.add(it) }

    @After
    fun tearDown() = nodes.forEach { it.node.shutdown() }

    /** Lets any stray retransmissions happen before asserting "exactly once". */
    private fun settle() = Thread.sleep(900)

    @Test
    fun directSosArrivesOnceAndSenderGetsCustodyAck() {
        val radio = SimRadio()
        val a = node("A")
        val b = node("B")
        radio.connect(a, b)
        val sos = a.sos()
        assertTrue(a.publish(sos) is Verdict.Accepted)
        await("B receives") { b.received(sos.id) == 1 }
        await("A gets custody ack") { sos.id in a.custody }
        settle()
        assertEquals(1, b.received(sos.id))
        assertEquals(0, a.received(sos.id))
    }

    @Test
    fun relaysAcrossThreeNodesWithoutADirectLink() {
        val radio = SimRadio()
        val a = node("A")
        val b = node("B")
        val c = node("C")
        radio.connect(a, b)
        radio.connect(b, c)
        val sos = a.sos()
        a.publish(sos)
        await("C receives the same id") { c.received(sos.id) == 1 }
        assertTrue(c.messages.single { it.first.id == sos.id }.first.signatureValid())
    }

    @Test
    fun storeAndForwardSurvivesRelayRestart() {
        val radio = SimRadio()
        val a = node("A")
        val b = node("B")
        val c = node("C")
        radio.connect(a, b)
        val sos = a.sos()
        a.publish(sos)
        await("relay holds it") { b.has(sos.id) }
        radio.disconnect(a, b)
        b.restart() // process death on the relay
        radio.connect(b, c)
        await("C receives after the restart") { c.received(sos.id) == 1 }
    }

    @Test
    fun largeMessageSurvivesTheSmallestBleMtu() {
        val radio = SimRadio(maxFrame = Frames.MIN_FRAME)
        val a = node("A", config = MeshConfig(ackTimeoutMs = 5_000, resyncIntervalMs = 20_000))
        val b = node("B", config = MeshConfig(ackTimeoutMs = 5_000, resyncIntervalMs = 20_000))
        radio.connect(a, b)
        val text = a.text("x".repeat(3500))
        a.publish(text)
        await("fragmented message arrives") { b.received(text.id) == 1 }
        val body = PayloadCodec.decode(TextPayload.serializer(), b.messages.single().first.payload)
        assertEquals(3500, body?.text?.length)
    }

    @Test
    fun fullyConnectedTriangleNeverDuplicates() {
        val radio = SimRadio()
        val a = node("A")
        val b = node("B")
        val c = node("C")
        radio.connect(a, b)
        radio.connect(b, c)
        radio.connect(c, a)
        val ids = (1..10).map { i -> a.text("m$i").also { a.publish(it) }.id }
        await("everyone has everything") { ids.all { b.received(it) == 1 && c.received(it) == 1 } }
        settle()
        assertEquals(10, b.messages.size)
        assertEquals(10, c.messages.size)
        assertEquals(0, a.messages.size)
    }

    @Test
    fun disconnectInTheMiddleOfATransferThenReconnectDeliversOnce() {
        val radio = SimRadio(maxFrame = Frames.MIN_FRAME, latencyMs = 3)
        val a = node("A", config = MeshConfig(ackTimeoutMs = 8_000, resyncIntervalMs = 20_000))
        val b = node("B", config = MeshConfig(ackTimeoutMs = 8_000, resyncIntervalMs = 20_000))
        radio.connect(a, b)
        val text = a.text("y".repeat(1500))
        a.publish(text)
        Thread.sleep(150)
        radio.disconnect(a, b)
        assertEquals(0, b.received(text.id))
        radio.latencyMs = 0
        radio.connect(a, b)
        await("delivered after reconnect") { b.received(text.id) == 1 }
        settle()
        assertEquals(1, b.received(text.id))
    }

    @Test
    fun recoversFromLostAndDuplicatedFrames() {
        val radio = SimRadio(maxFrame = 182, loss = 0.15, duplicate = 0.10)
        val a = node("A")
        val b = node("B")
        val c = node("C")
        radio.connect(a, b)
        radio.connect(b, c)
        val ids = (1..8).map { i -> a.sos("n$i").also { a.publish(it) }.id }
        await("all arrive despite loss", 40_000) { ids.all { c.received(it) == 1 } }
        settle()
        assertTrue(ids.all { b.received(it) == 1 && c.received(it) == 1 })
    }

    @Test
    fun hopLimitStopsFurtherRelaying() {
        val radio = SimRadio()
        val line = listOf("A", "B", "C", "D").map { node(it) }
        line.zipWithNext { x, y -> radio.connect(x, y) }
        val sos = line[0].sos(maxHops = 2)
        line[0].publish(sos)
        await("two hops reach C") { line[2].received(sos.id) == 1 }
        settle()
        assertEquals(0, line[3].received(sos.id))
    }

    @Test
    fun expiredMessagesAreRefused() {
        val a = node("A")
        val old = a.envelope(MsgType.SOS, ByteArray(4), createdAt = System.currentTimeMillis() / 1000 - 7200)
        val verdict = a.publish(old)
        assertEquals("expired", (verdict as Verdict.Rejected).reason)
        assertEquals(0, a.store.size)
    }

    @Test
    fun alertsNeedAnOfficerCredential() {
        val radio = SimRadio()
        val citizen = node("citizen")
        val rescuer = node("rescuer", Role.RESCUER)
        val officer = node("officer", Role.OFFICER)
        val payload = PayloadCodec.encode(AlertPayload.serializer(), AlertPayload("a1", 1, title = "Evacuate", body = "Go"))
        assertTrue(citizen.publish(citizen.envelope(MsgType.ALERT, payload)) is Verdict.Rejected)
        assertTrue(rescuer.publish(rescuer.envelope(MsgType.ALERT, payload)) is Verdict.Rejected)

        radio.connect(officer, citizen)
        val alert = officer.envelope(MsgType.ALERT, payload)
        assertTrue(officer.publish(alert) is Verdict.Accepted)
        await("citizen receives the signed alert") { citizen.received(alert.id) == 1 }
        assertEquals(Role.OFFICER, citizen.messages.single().second.role)
        assertEquals("officer", citizen.messages.single().second.verifiedName)
    }

    @Test
    fun encryptedSosIsOpaqueToTheRelayAndReceiptTravelsBack() {
        val radio = SimRadio()
        val citizen = node("citizen")
        val relay = node("relay")
        val rescuer = node("rescuer", Role.RESCUER)
        radio.connect(citizen, relay)
        radio.connect(relay, rescuer)

        val sos = citizen.sos("grandmother cannot walk", encryptFor = listOf(rescuer.identity.encPublic))
        citizen.publish(sos)
        await("rescuer receives") { rescuer.received(sos.id) == 1 }

        val atRelay = relay.messages.single { it.first.id == sos.id }.first
        assertNull(atRelay.readPayload(relay.identity.encPrivate, relay.identity.encPublic))
        assertTrue(!atRelay.encode().toString(Charsets.ISO_8859_1).contains("grandmother"))

        val atRescuer = rescuer.messages.single { it.first.id == sos.id }.first
        val opened = atRescuer.readPayload(rescuer.identity.encPrivate, rescuer.identity.encPublic)
        assertEquals("grandmother cannot walk", PayloadCodec.decode(SosPayload.serializer(), opened)?.note)

        await("destination receipt returns to the citizen") {
            citizen.messages.any { (env, verdict) -> ReceiptRules.trusted(env, verdict)?.ref == sos.id }
        }
        val receipt = citizen.messages.firstNotNullOf { (env, verdict) -> ReceiptRules.trusted(env, verdict) }
        assertEquals(Receipts.DESTINATION, receipt.kind)
    }

    @Test
    fun anUnverifiedNodeCannotForgeADestinationReceipt() {
        val impostor = node("impostor")
        val payload = PayloadCodec.encode(ReceiptPayload.serializer(), ReceiptPayload("00".repeat(16), Receipts.DESTINATION))
        val env = impostor.envelope(MsgType.RECEIPT, payload)
        val verdict = Policy(authority.publicKey).check(env, System.currentTimeMillis() / 1000) as Verdict.Accepted
        assertNull(ReceiptRules.trusted(env, verdict))
    }

    @Test
    fun urgentMessagesAreSentBeforeQueuedChat() {
        val radio = SimRadio()
        val a = node("A")
        val b = node("B")
        repeat(12) { a.publish(a.text("chat $it")) }
        val sos = a.sos()
        a.publish(sos)
        radio.connect(a, b)
        await("all delivered") { b.messages.size == 13 }
        assertEquals(sos.id, b.messages.first().first.id)
    }

    @Test
    fun aFloodingSenderIsCappedByQuota() {
        val radio = SimRadio()
        val flooder = node("flooder")
        val victim = node("victim", config = TestNode.FAST.copy(maxLivePerSender = 5))
        radio.connect(flooder, victim)
        repeat(20) { flooder.publish(flooder.text("spam $it")) }
        settle()
        settle()
        assertEquals(5, victim.messages.size)
        assertNotNull(victim.log.firstOrNull { it.contains("quota") })
    }
}
