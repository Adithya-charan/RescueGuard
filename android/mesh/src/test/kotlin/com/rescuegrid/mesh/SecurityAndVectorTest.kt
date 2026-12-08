package com.rescuegrid.mesh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.Base64
import kotlin.random.Random

class SecurityAndVectorTest {
    private val now = System.currentTimeMillis() / 1000
    private val authority = TestAuthority(now)
    private val policy = Policy(authority.publicKey)

    private fun sample(identity: LocalIdentity = authority.identity()) = Envelope.create(
        MsgType.TEXT, PayloadCodec.encode(TextPayload.serializer(), TextPayload("hello")),
        identity.signPrivate, identity.signPublic, now, cert = identity.cert,
    )

    @Test
    fun encodingRoundTripsWithoutChangingTheId() {
        val env = sample()
        val copy = Envelope.decode(env.encode())
        assertEquals(env.id, copy.id)
        assertTrue(copy.signatureValid())
        assertEquals(env.expiresAt, copy.expiresAt)
    }

    @Test
    fun anyFlippedByteIsRejected() {
        val bytes = sample().encode()
        for (i in bytes.indices) {
            val tampered = bytes.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            val verdict = runCatching { policy.check(Envelope.decode(tampered), now) }.getOrNull()
            assertTrue("byte $i accepted after tampering", verdict == null || verdict is Verdict.Rejected)
        }
    }

    @Test
    fun aCertificateFromAnotherAuthorityGrantsNothing() {
        val impostor = TestAuthority(now).identity(Role.OFFICER, "Fake officer")
        val verdict = policy.check(sample(impostor), now) as Verdict.Accepted
        assertEquals(Role.CITIZEN, verdict.role)
        assertNull(verdict.verifiedName)
    }

    @Test
    fun aStolenCertificateDoesNotWorkWithAnotherKey() {
        val officer = authority.identity(Role.OFFICER, "Officer")
        val thief = authority.identity()
        val env = Envelope.create(
            MsgType.ALERT, ByteArray(2), thief.signPrivate, thief.signPublic, now, cert = officer.cert,
        )
        assertTrue(policy.check(env, now) is Verdict.Rejected)
    }

    @Test
    fun onlyNamedRecipientsCanDecrypt() {
        val one = authority.identity(Role.RESCUER, "one")
        val two = authority.identity(Role.RESCUER, "two")
        val other = authority.identity()
        val sealed = Crypto.seal("secret".toByteArray(), listOf(one.encPublic, two.encPublic), "aad".toByteArray())
        assertEquals("secret", Crypto.open(sealed, one.encPrivate, one.encPublic, "aad".toByteArray())?.decodeToString())
        assertEquals("secret", Crypto.open(sealed, two.encPrivate, two.encPublic, "aad".toByteArray())?.decodeToString())
        assertNull(Crypto.open(sealed, other.encPrivate, other.encPublic, "aad".toByteArray()))
        assertNull(Crypto.open(sealed, one.encPrivate, one.encPublic, "other-aad".toByteArray()))
    }

    @Test
    fun garbageFramesAndPacketsNeverThrow() {
        val random = Random(7)
        val reassembler = Reassembler()
        repeat(20_000) {
            val junk = random.nextBytes(random.nextInt(0, 64))
            if (junk.isNotEmpty() && it % 2 == 0) junk[0] = Frames.MAGIC.toByte()
            reassembler.accept(junk, it.toLong())?.let { packet -> Packet.decode(packet) }
            Packet.decode(junk)
        }
    }

    @Test
    fun outOfOrderFragmentsReassemble() {
        val packet = Random(3).nextBytes(900)
        val frames = Frames.split(packet, 5, 60).shuffled(Random(9))
        val reassembler = Reassembler()
        val result = frames.mapNotNull { reassembler.accept(it, 0) }.single()
        assertTrue(result.contentEquals(packet))
    }

    /** Writes fixed examples that the Python backend must parse, verify and decrypt identically. */
    @Test
    fun writeInteropVectors() {
        val out = System.getProperty("vectors.out") ?: return
        val b64 = Base64.getEncoder()
        val officer = authority.identity(Role.OFFICER, "Vector officer")
        val citizen = authority.identity()
        val sos = Envelope.create(
            MsgType.SOS, """{"category":"MEDICAL","people":2}""".toByteArray(), citizen.signPrivate, citizen.signPublic,
            now, encryptFor = listOf(officer.encPublic), recipientKeyId = Crypto.keyId(officer.signPublic),
        )
        val json = buildJsonObject {
            put("now", now)
            put("authorityPublic", b64.encodeToString(authority.publicKey))
            put("officerCert", b64.encodeToString(officer.cert!!.encoded))
            put("officerEncPrivate", b64.encodeToString(officer.encPrivate.encoded))
            put("officerEncPublic", b64.encodeToString(officer.encPublic))
            put("sosEnvelope", b64.encodeToString(sos.encode()))
            put("sosId", sos.id)
            put("sosPlaintext", """{"category":"MEDICAL","people":2}""")
        }
        File(out).apply { parentFile.mkdirs() }.writeText(json.toString())
    }

    /** Verifies a certificate, receipt and sealed box produced by the Python side. */
    @Test
    fun acceptsVectorsProducedByTheBackend() {
        val stream = javaClass.getResourceAsStream("/python_vectors.json")
        Assume.assumeNotNull(stream)
        val json = Json.parseToJsonElement(stream!!.readBytes().decodeToString()).jsonObject
        fun bytes(name: String) = Base64.getDecoder().decode(json.getValue(name).jsonPrimitive.content)
        val then = json.getValue("now").jsonPrimitive.long
        val authorityPublic = bytes("authorityPublic")

        val cert = ResponderCert.decode(bytes("rescuerCert"))
        assertTrue(cert.isValid(authorityPublic, then, "global"))
        assertEquals(Role.RESCUER, cert.role)

        val receipt = Envelope.decode(bytes("cloudReceipt"))
        val verdict = Policy(authorityPublic).check(receipt, then) as Verdict.Accepted
        assertNotNull(ReceiptRules.trusted(receipt, verdict))

        val opened = Crypto.open(
            bytes("sealed"), Crypto.privateKey(bytes("recipientPrivate")), bytes("recipientPublic"), bytes("aad"),
        )
        assertEquals("from-python", opened?.decodeToString())
    }
}
