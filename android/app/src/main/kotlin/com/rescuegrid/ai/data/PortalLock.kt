package com.rescuegrid.ai.data

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The PIN that reopens a responder portal without internet. It only guards a credential the server
 * already issued to this phone; it never creates access. Stored as salt + PBKDF2 hash, which the
 * caller additionally encrypts with a Keystore key.
 */
object PortalPin {
    private const val SALT_BYTES = 16
    private const val ITERATIONS = 60_000
    private const val FREE_ATTEMPTS = 5
    private const val MAX_WAIT_MS = 15 * 60_000L

    fun valid(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }

    fun create(pin: String): ByteArray {
        require(valid(pin)) { "PIN must be 4 to 8 digits" }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        return salt + hash(pin, salt)
    }

    fun matches(pin: String, stored: ByteArray): Boolean {
        if (stored.size <= SALT_BYTES || !valid(pin)) return false
        val salt = stored.copyOfRange(0, SALT_BYTES)
        return MessageDigest.isEqual(hash(pin, salt), stored.copyOfRange(SALT_BYTES, stored.size))
    }

    /** How long to refuse further attempts after this many failures in a row. */
    fun waitMs(failures: Int): Long =
        if (failures < FREE_ATTEMPTS) 0
        else (60_000L shl (failures - FREE_ATTEMPTS).coerceAtMost(10)).coerceAtMost(MAX_WAIT_MS)

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256))
            .encoded
}

sealed class Unlock {
    data object Ok : Unlock()
    data object WrongPin : Unlock()
    data class Wait(val untilMs: Long) : Unlock()
    data object NoPin : Unlock()
}
