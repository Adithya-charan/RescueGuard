package com.rescuegrid.ai.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.rescuegrid.mesh.Crypto
import com.rescuegrid.mesh.LocalIdentity
import com.rescuegrid.mesh.ResponderCert
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * This device's keys. The signing key never leaves the Android Keystore. The encryption key is a
 * software key stored wrapped by a Keystore AES key (Keystore ECDH needs Android 12+).
 */
class Identity(private val prefs: Prefs) : DeviceSigner {
    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private val signPrivate: PrivateKey
    override val signPublic: ByteArray
    private val wrapKey: SecretKey
    private val encPrivate: PrivateKey
    override val encPublic: ByteArray

    init {
        if (!keyStore.containsAlias(SIGN)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(SIGN, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
            }.generateKeyPair()
        }
        signPrivate = keyStore.getKey(SIGN, null) as PrivateKey
        signPublic = keyStore.getCertificate(SIGN).publicKey.encoded

        if (!keyStore.containsAlias(WRAP)) {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(WRAP, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
        }
        wrapKey = keyStore.getKey(WRAP, null) as SecretKey

        val savedPrivate = prefs.wrappedEncPrivate
        val savedPublic = prefs.encPublic
        val restored = if (savedPrivate != null && savedPublic != null) {
            decrypt(savedPrivate.unb64())?.let { Crypto.privateKey(it) to savedPublic.unb64() }
        } else null
        if (restored != null) {
            encPrivate = restored.first
            encPublic = restored.second
        } else {
            val pair = Crypto.generateKeyPair()
            encPrivate = pair.private
            encPublic = pair.public.encoded
            prefs.wrappedEncPrivate = encrypt(pair.private.encoded).b64()
            prefs.encPublic = encPublic.b64()
        }
    }

    val keyId: ByteArray = Crypto.keyId(signPublic)

    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey) }
        return byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(plain)
    }

    fun decrypt(sealed: ByteArray): ByteArray? = runCatching {
        val ivSize = sealed[0].toInt()
        val iv = sealed.copyOfRange(1, 1 + ivSize)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(128, iv))
        cipher.doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
    }.getOrNull()

    override fun sign(data: ByteArray): ByteArray = Crypto.sign(signPrivate, data)

    override fun certBytes(): ByteArray? = activeCert()?.encoded

    /** The responder credential issued to this phone, if there is one. Validity is checked by users of it. */
    fun cert(): ResponderCert? =
        prefs.ownCert?.let { runCatching { ResponderCert.decode(it.unb64()) }.getOrNull() }
            ?.takeIf { it.signPub.contentEquals(signPublic) }

    fun activeCert(): ResponderCert? {
        val now = System.currentTimeMillis() / 1000
        return cert()?.takeIf { now in it.notBefore..it.notAfter }
    }

    fun local(): LocalIdentity = LocalIdentity(signPrivate, signPublic, encPrivate, encPublic, activeCert())

    private companion object {
        const val SIGN = "rescuegrid_sign_v1"
        const val WRAP = "rescuegrid_wrap_v1"
    }
}
