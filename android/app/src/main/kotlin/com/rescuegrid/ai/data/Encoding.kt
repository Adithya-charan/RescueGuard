package com.rescuegrid.ai.data

import java.util.Base64

fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)
fun String.unb64(): ByteArray = Base64.getDecoder().decode(this)

/** What the HTTP client needs from this device's keys; the app backs it with the Android Keystore. */
interface DeviceSigner {
    val signPublic: ByteArray
    val encPublic: ByteArray
    fun sign(data: ByteArray): ByteArray
    /** The current responder credential, or null for a citizen. */
    fun certBytes(): ByteArray?
}
