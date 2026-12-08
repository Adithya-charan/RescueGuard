package com.rescuegrid.mesh

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Big-endian, length-prefixed binary encoding. The Python backend mirrors this exactly. */
class CodecException(message: String) : Exception(message)

class Writer {
    private val out = ByteArrayOutputStream()
    fun u8(v: Int): Writer = apply { require(v in 0..0xFF); out.write(v) }
    fun u16(v: Int): Writer = apply { require(v in 0..0xFFFF); out.write(v ushr 8); out.write(v and 0xFF) }
    fun u32(v: Long): Writer = apply { out.write(ByteBuffer.allocate(4).putInt(v.toInt()).array()) }
    fun u64(v: Long): Writer = apply { out.write(ByteBuffer.allocate(8).putLong(v).array()) }
    fun raw(b: ByteArray): Writer = apply { out.write(b) }
    fun bytes8(b: ByteArray): Writer = apply { require(b.size <= 0xFF); u8(b.size); raw(b) }
    fun bytes16(b: ByteArray): Writer = apply { require(b.size <= 0xFFFF); u16(b.size); raw(b) }
    fun str8(s: String): Writer = bytes8(s.toByteArray(Charsets.UTF_8))
    fun done(): ByteArray = out.toByteArray()
}

class Reader(private val data: ByteArray) {
    var pos = 0
        private set
    val remaining: Int get() = data.size - pos

    private fun need(n: Int) {
        if (n < 0 || remaining < n) throw CodecException("truncated input")
    }

    fun u8(): Int { need(1); return data[pos++].toInt() and 0xFF }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Long { need(4); val v = ByteBuffer.wrap(data, pos, 4).int; pos += 4; return v.toLong() and 0xFFFFFFFFL }
    fun u64(): Long { need(8); val v = ByteBuffer.wrap(data, pos, 8).long; pos += 8; return v }
    fun raw(n: Int): ByteArray { need(n); return data.copyOfRange(pos, pos + n).also { pos += n } }
    fun bytes8(): ByteArray = raw(u8())
    fun bytes16(): ByteArray = raw(u16())
    fun str8(): String = String(bytes8(), Charsets.UTF_8)
    fun rest(): ByteArray = raw(remaining)
    fun end() { if (remaining != 0) throw CodecException("unexpected trailing bytes") }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "odd hex length" }
    return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
