package com.rescuegrid.mesh

import java.security.PrivateKey

enum class Role(val code: Int) {
    CITIZEN(0), RESCUER(1), OFFICER(2);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: throw CodecException("unknown role $code")
    }
}

/** [priority]: lower is sent first. [lifetimeSec]: default time-to-live for a new message of this type. */
enum class MsgType(val code: Int, val priority: Int, val lifetimeSec: Long) {
    SOS(1, 0, 30 * 60),
    ALERT(2, 1, 24 * 3600),
    RECEIPT(3, 1, 2 * 3600),
    STATUS(4, 2, 2 * 3600),
    FIELD_REPORT(5, 3, 30 * 60),
    BEACON(6, 4, 12 * 3600),
    TEXT(7, 5, 30 * 60);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: throw CodecException("unknown type $code")
    }
}

/** A responder credential signed by the incident authority. Verifiable with no network. */
class ResponderCert private constructor(
    val role: Role,
    val name: String,
    val incident: String,
    val signPub: ByteArray,
    val encPub: ByteArray,
    val notBefore: Long,
    val notAfter: Long,
    private val body: ByteArray,
    private val signature: ByteArray,
) {
    val encoded: ByteArray get() = Writer().bytes16(body).bytes8(signature).done()

    fun isValid(authorityPub: ByteArray, nowSec: Long, incidentId: String?): Boolean =
        nowSec in notBefore..notAfter &&
            (incident == ANY_INCIDENT || incidentId == null || incident == incidentId) &&
            Crypto.verify(authorityPub, body, signature)

    companion object {
        const val ANY_INCIDENT = "*"

        fun decode(bytes: ByteArray): ResponderCert {
            val outer = Reader(bytes)
            val body = outer.bytes16()
            val signature = outer.bytes8()
            outer.end()
            val r = Reader(body)
            if (r.u8() != 1) throw CodecException("unknown certificate version")
            val role = Role.of(r.u8())
            val name = r.str8()
            val incident = r.str8()
            val signPub = r.bytes16()
            val encPub = r.bytes16()
            val notBefore = r.u64()
            val notAfter = r.u64()
            r.end()
            return ResponderCert(role, name, incident, signPub, encPub, notBefore, notAfter, body, signature)
        }

        fun issue(
            authority: PrivateKey, role: Role, name: String, incident: String,
            signPub: ByteArray, encPub: ByteArray, notBefore: Long, notAfter: Long,
        ): ResponderCert {
            val body = Writer().u8(1).u8(role.code).str8(name).str8(incident)
                .bytes16(signPub).bytes16(encPub).u64(notBefore).u64(notAfter).done()
            return ResponderCert(role, name, incident, signPub, encPub, notBefore, notAfter, body, Crypto.sign(authority, body))
        }
    }
}

/**
 * Immutable, origin-signed message. Relays forward the exact bytes; the only mutable value
 * (remaining hops) travels outside the envelope.
 */
class Envelope private constructor(
    val type: MsgType,
    val encrypted: Boolean,
    val msgId: ByteArray,
    val incidentId: String,
    val senderPub: ByteArray,
    val certBytes: ByteArray,
    val recipientKeyId: ByteArray,
    val createdAt: Long,
    val expiresAt: Long,
    val maxHops: Int,
    val payload: ByteArray,
    private val body: ByteArray,
    val signature: ByteArray,
) {
    /** Content identity used for deduplication and inventory exchange (hex, 32 chars). */
    val id: String = Crypto.sha256(body).copyOf(ID_BYTES).toHex()
    val senderKeyId: String get() = Crypto.keyId(senderPub).toHex()
    val isBroadcast: Boolean get() = recipientKeyId.all { it == 0.toByte() }

    fun signatureValid(): Boolean = Crypto.verify(senderPub, body, signature)

    fun encode(): ByteArray = Writer().raw(body).bytes8(signature).done()

    /** Plain payload bytes, or null if encrypted for somebody else. */
    fun readPayload(encPrivate: PrivateKey?, encPublic: ByteArray?): ByteArray? = when {
        !encrypted -> payload
        encPrivate == null || encPublic == null -> null
        else -> Crypto.open(payload, encPrivate, encPublic, aad(type, msgId, incidentId, senderPub))
    }

    companion object {
        const val VERSION = 1
        const val ID_BYTES = 16
        const val MAX_PAYLOAD = 4096
        const val MAX_ENCODED = 6000
        val BROADCAST = ByteArray(8)

        private fun aad(type: MsgType, msgId: ByteArray, incident: String, senderPub: ByteArray) =
            Writer().u8(type.code).raw(msgId).str8(incident).bytes8(senderPub).done()

        fun create(
            type: MsgType,
            payload: ByteArray,
            signPrivate: PrivateKey,
            signPublic: ByteArray,
            nowSec: Long,
            incidentId: String = "global",
            cert: ResponderCert? = null,
            recipientKeyId: ByteArray = BROADCAST,
            encryptFor: List<ByteArray> = emptyList(),
            lifetimeSec: Long = type.lifetimeSec,
            maxHops: Int = 6,
        ): Envelope {
            require(recipientKeyId.size == 8) { "recipient id must be 8 bytes" }
            val msgId = Crypto.randomBytes(16)
            val encrypted = encryptFor.isNotEmpty()
            val wire = if (encrypted) Crypto.seal(payload, encryptFor, aad(type, msgId, incidentId, signPublic)) else payload
            require(wire.size <= MAX_PAYLOAD) { "payload too large (${wire.size} bytes)" }
            val certBytes = cert?.encoded ?: ByteArray(0)
            val body = Writer().u8(VERSION).u8(type.code).u8(if (encrypted) 1 else 0).raw(msgId).str8(incidentId)
                .bytes8(signPublic).bytes16(certBytes).raw(recipientKeyId)
                .u64(nowSec).u64(nowSec + lifetimeSec).u8(maxHops).bytes16(wire).done()
            return Envelope(
                type, encrypted, msgId, incidentId, signPublic, certBytes, recipientKeyId,
                nowSec, nowSec + lifetimeSec, maxHops, wire, body, Crypto.sign(signPrivate, body),
            )
        }

        /** Parses structure only; call [Policy.check] before trusting anything in it. */
        fun decode(bytes: ByteArray): Envelope {
            if (bytes.size > MAX_ENCODED) throw CodecException("envelope too large")
            val r = Reader(bytes)
            if (r.u8() != VERSION) throw CodecException("unsupported protocol version")
            val type = MsgType.of(r.u8())
            val flags = r.u8()
            val msgId = r.raw(16)
            val incident = r.str8()
            val senderPub = r.bytes8()
            val certBytes = r.bytes16()
            val recipient = r.raw(8)
            val createdAt = r.u64()
            val expiresAt = r.u64()
            val maxHops = r.u8()
            val payload = r.bytes16()
            val bodyLength = r.pos
            val signature = r.bytes8()
            r.end()
            return Envelope(
                type, flags and 1 == 1, msgId, incident, senderPub, certBytes, recipient,
                createdAt, expiresAt, maxHops, payload, bytes.copyOfRange(0, bodyLength), signature,
            )
        }
    }
}

sealed class Verdict {
    data class Accepted(
        val role: Role,
        /** Name from a verified certificate; null for unverified senders. */
        val verifiedName: String?,
        val fromAuthority: Boolean,
        val clockSkewed: Boolean,
        val cert: ResponderCert?,
    ) : Verdict()

    data class Rejected(val reason: String) : Verdict()
}

/** Acceptance rules shared by every node; the backend enforces the same ones. */
class Policy(
    private val authorityPub: ByteArray?,
    private val maxLifetimeSec: Long = 72 * 3600,
    private val skewToleranceSec: Long = 10 * 60,
    private val absurdFutureSec: Long = 24 * 3600,
) {
    fun check(env: Envelope, nowSec: Long): Verdict {
        if (env.payload.size > Envelope.MAX_PAYLOAD) return Verdict.Rejected("payload too large")
        if (env.maxHops !in 1..10) return Verdict.Rejected("hop limit out of range")
        if (env.expiresAt <= env.createdAt || env.expiresAt - env.createdAt > maxLifetimeSec) {
            return Verdict.Rejected("invalid lifetime")
        }
        if (nowSec > env.expiresAt) return Verdict.Rejected("expired")
        if (env.createdAt > nowSec + absurdFutureSec) return Verdict.Rejected("timestamp too far in the future")
        if (!env.signatureValid()) return Verdict.Rejected("bad signature")

        val fromAuthority = authorityPub != null && env.senderPub.contentEquals(authorityPub)
        val cert = verifiedCert(env, nowSec)
        val role = if (fromAuthority) Role.OFFICER else cert?.role ?: Role.CITIZEN

        if (env.type == MsgType.ALERT && role != Role.OFFICER) return Verdict.Rejected("alerts require an officer credential")
        if (env.type == MsgType.BEACON && role == Role.CITIZEN) return Verdict.Rejected("beacons require a responder credential")

        return Verdict.Accepted(
            role = role,
            verifiedName = if (fromAuthority) "Control room" else cert?.name,
            fromAuthority = fromAuthority,
            clockSkewed = env.createdAt > nowSec + skewToleranceSec,
            cert = cert,
        )
    }

    private fun verifiedCert(env: Envelope, nowSec: Long): ResponderCert? {
        val authority = authorityPub ?: return null
        if (env.certBytes.isEmpty()) return null
        val cert = runCatching { ResponderCert.decode(env.certBytes) }.getOrNull() ?: return null
        val matchesSender = cert.signPub.contentEquals(env.senderPub)
        return cert.takeIf { matchesSender && it.isValid(authority, nowSec, env.incidentId) }
    }
}
