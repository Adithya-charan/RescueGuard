package com.rescuegrid.mesh

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Only standard primitives from the platform provider: ECDSA P-256 / SHA-256 for signatures, and
 * ECDH P-256 + HKDF-SHA256 (RFC 5869) + AES-256-GCM for encryption to named recipients.
 * Not independently audited.
 */
object Crypto {
    private val random = SecureRandom()
    private const val CURVE = "secp256r1"
    private const val MAX_RECIPIENTS = 16
    private val WRAP_INFO = "rescuelink-v1 wrap".toByteArray()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(CURVE), random) }.generateKeyPair()

    /** Parses an X.509 SubjectPublicKeyInfo and rejects anything that is not P-256. */
    fun publicKey(der: ByteArray): PublicKey {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        val bits = (key as ECPublicKey).params.order.bitLength()
        if (bits != 256) throw CodecException("public key is not P-256")
        return key
    }

    fun privateKey(pkcs8: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /** Short identifier for a public key (first 8 bytes of its SHA-256). */
    fun keyId(publicDer: ByteArray): ByteArray = sha256(publicDer).copyOf(8)

    fun sign(key: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data); sign() }

    fun verify(publicDer: ByteArray, data: ByteArray, signature: ByteArray): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey(publicDer)); update(data); verify(signature)
        }
    }.getOrDefault(false)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    /** HKDF-SHA256 for outputs of at most one hash block. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray =
        hmac(hmac(salt, ikm), info + 1.toByte())

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, input: ByteArray, aad: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(input)
        }

    fun aesEncrypt(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray) =
        gcm(Cipher.ENCRYPT_MODE, key, nonce, plain, aad)

    fun aesDecrypt(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray) =
        gcm(Cipher.DECRYPT_MODE, key, nonce, sealed, aad)

    private fun agree(mine: PrivateKey, theirs: ByteArray): ByteArray =
        KeyAgreement.getInstance("ECDH").run { init(mine); doPhase(publicKey(theirs), true); generateSecret() }

    /** Encrypts once, then wraps the content key for each recipient public key. */
    fun seal(plain: ByteArray, recipients: List<ByteArray>, aad: ByteArray): ByteArray {
        require(recipients.isNotEmpty() && recipients.size <= MAX_RECIPIENTS) { "1..$MAX_RECIPIENTS recipients" }
        val ephemeral = generateKeyPair()
        val ephPub = ephemeral.public.encoded
        val contentKey = randomBytes(32)
        val w = Writer().u8(1).bytes8(ephPub).u8(recipients.size)
        for (recipient in recipients) {
            // The wrap key is unique per (ephemeral, recipient), so a fixed nonce is never reused with it.
            val wrapKey = hkdf(agree(ephemeral.private, recipient), ephPub + recipient, WRAP_INFO)
            w.raw(keyId(recipient)).bytes8(aesEncrypt(wrapKey, ByteArray(12), contentKey, ephPub))
        }
        val nonce = randomBytes(12)
        w.raw(nonce).bytes16(aesEncrypt(contentKey, nonce, plain, aad))
        return w.done()
    }

    /** Returns null when this device is not a recipient or the data was altered. */
    fun open(sealed: ByteArray, mine: PrivateKey, myPublicDer: ByteArray, aad: ByteArray): ByteArray? = runCatching {
        val r = Reader(sealed)
        if (r.u8() != 1) return null
        val ephPub = r.bytes8()
        val count = r.u8()
        if (count > MAX_RECIPIENTS) return null
        val myId = keyId(myPublicDer)
        var wrapped: ByteArray? = null
        repeat(count) {
            val id = r.raw(8)
            val w = r.bytes8()
            if (id.contentEquals(myId)) wrapped = w
        }
        val nonce = r.raw(12)
        val body = r.bytes16()
        r.end()
        val box = wrapped ?: return null
        val wrapKey = hkdf(agree(mine, ephPub), ephPub + myPublicDer, WRAP_INFO)
        val contentKey = aesDecrypt(wrapKey, ByteArray(12), box, ephPub)
        aesDecrypt(contentKey, nonce, body, aad)
    }.getOrNull()
}
