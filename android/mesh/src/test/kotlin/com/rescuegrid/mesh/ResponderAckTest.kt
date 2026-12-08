package com.rescuegrid.mesh

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test

/** Who answers with a delivery receipt, over the SIMULATED radio. */
class ResponderAckTest {
    private val authority = TestAuthority()
    private val radio = SimRadio()
    private val nodes = mutableListOf<TestNode>()

    private fun node(name: String, role: Role = Role.CITIZEN) =
        TestNode(name, authority, authority.identity(role, name)).also { nodes.add(it) }

    @After
    fun stop() = nodes.forEach { it.node.shutdown() }

    private fun text(from: TestNode, value: TextPayload, encryptFor: List<ByteArray> = emptyList()) =
        from.envelope(MsgType.TEXT, PayloadCodec.encode(TextPayload.serializer(), value), encryptFor)

    private fun ackedBy(at: TestNode, id: String, name: String) = at.messages.any { (env, verdict) ->
        verdict.verifiedName == name &&
            ReceiptRules.trusted(env, verdict)?.let { it.ref == id && it.kind == Receipts.DESTINATION } == true
    }

    @Test
    fun aTeamMessageIsAcknowledgedByTheTeamThatCanReadIt() {
        val sender = node("Team A", Role.RESCUER)
        val other = node("Team B", Role.RESCUER)
        radio.connect(sender, other)
        val message = text(sender, TextPayload("at the bridge", channel = Channels.TEAM), listOf(other.identity.encPublic))
        sender.publish(message)
        await("Team B's receipt comes back") { ackedBy(sender, message.id, "Team B") }
    }

    @Test
    fun noticesAreAcknowledgedByRespondersButNeverByCitizens() = runBlocking {
        val sender = node("Team A", Role.RESCUER)
        val responder = node("Team B", Role.RESCUER)
        val citizen = node("someone")
        radio.connect(sender, citizen)
        radio.connect(citizen, responder)
        val notice = text(sender, TextPayload("water at 5 pm", channel = Channels.BROADCAST, kind = "SUPPLY"))
        sender.publish(notice)
        await("the responder behind the citizen acknowledges") { ackedBy(sender, notice.id, "Team B") }

        val chat = text(sender, TextPayload("hello everyone"))
        sender.publish(chat)
        await("both hold the chat message") { responder.has(chat.id) && citizen.has(chat.id) }
        delay(800)
        assertFalse("open chat is not acknowledged", ackedBy(sender, chat.id, "Team B"))
        val citizenKey = Crypto.keyId(citizen.identity.signPublic).toHex()
        assertFalse(
            "a citizen phone sends no receipts",
            sender.messages.any { (env, _) -> env.type == MsgType.RECEIPT && env.senderKeyId == citizenKey },
        )
    }
}
