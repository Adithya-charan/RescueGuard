package com.rescuegrid.mesh

import java.util.zip.CRC32

/**
 * Link-level packets and fragmentation.
 *
 * A packet is `kind | body | crc32`. It is cut into frames that fit the negotiated BLE payload:
 * `0xF1 | transferId u16 | index u16 | count u16 | chunk`. The CRC only catches damage and
 * reassembly mistakes; authenticity comes from the envelope signature.
 */
object Frames {
    const val MAGIC = 0xF1
    const val HEADER = 7
    const val MIN_FRAME = 20 // default ATT MTU 23 minus 3 bytes of ATT overhead
    const val MAX_PACKET = 8 * 1024
    const val MAX_FRAGMENTS = 1024

    fun split(packet: ByteArray, transferId: Int, maxFrame: Int): List<ByteArray> {
        require(maxFrame >= MIN_FRAME) { "frame size below BLE minimum" }
        val data = packet + Writer().u32(crc(packet)).done()
        val chunk = maxFrame - HEADER
        val count = (data.size + chunk - 1) / chunk
        require(data.size <= MAX_PACKET && count <= MAX_FRAGMENTS) { "packet too large" }
        return List(count) { i ->
            Writer().u8(MAGIC).u16(transferId and 0xFFFF).u16(i).u16(count)
                .raw(data.copyOfRange(i * chunk, minOf(data.size, (i + 1) * chunk))).done()
        }
    }

    internal fun crc(data: ByteArray): Long = CRC32().apply { update(data) }.value
}

/** Per-link reassembly with hard bounds, so a bad peer cannot exhaust memory. */
class Reassembler(private val timeoutMs: Long = 15_000, private val maxTransfers: Int = 4) {
    private class Transfer(val count: Int, val startedAt: Long) {
        val parts = HashMap<Int, ByteArray>()
        var bytes = 0
    }

    private val transfers = LinkedHashMap<Int, Transfer>()

    /** Returns the packet (without CRC) once every fragment has arrived, otherwise null. */
    fun accept(frame: ByteArray, nowMs: Long): ByteArray? {
        transfers.entries.removeAll { nowMs - it.value.startedAt > timeoutMs }
        val r = Reader(frame)
        val transferId: Int
        val index: Int
        val count: Int
        val chunk: ByteArray
        try {
            if (r.u8() != Frames.MAGIC) return null
            transferId = r.u16()
            index = r.u16()
            count = r.u16()
            chunk = r.rest()
        } catch (_: CodecException) {
            return null
        }
        if (count < 1 || count > Frames.MAX_FRAGMENTS || index >= count || chunk.isEmpty()) return null

        var transfer = transfers[transferId]
        if (transfer == null || transfer.count != count) {
            if (transfers.size >= maxTransfers) transfers.remove(transfers.keys.first())
            transfer = Transfer(count, nowMs).also { transfers[transferId] = it }
        }
        if (transfer.parts.put(index, chunk) == null) transfer.bytes += chunk.size
        if (transfer.bytes > Frames.MAX_PACKET) {
            transfers.remove(transferId)
            return null
        }
        if (transfer.parts.size < transfer.count) return null

        transfers.remove(transferId)
        val out = Writer()
        for (i in 0 until count) out.raw(transfer.parts.getValue(i))
        val data = out.done()
        if (data.size < 5) return null
        val packet = data.copyOfRange(0, data.size - 4)
        val expected = Reader(data.copyOfRange(data.size - 4, data.size)).u32()
        return packet.takeIf { Frames.crc(it) == expected }
    }
}

/** Packets exchanged between two directly connected nodes. */
sealed class Packet {
    data class Hello(val protocol: Int, val nodeId: String) : Packet()
    data class Inventory(val ids: List<String>) : Packet()
    data class Want(val ids: List<String>) : Packet()
    class Data(val hopsLeft: Int, val envelope: ByteArray) : Packet()
    data class Ack(val id: String, val status: AckStatus) : Packet()

    fun encode(): ByteArray = when (this) {
        is Hello -> Writer().u8(1).u8(protocol).raw(nodeId.hexToBytes()).done()
        is Inventory -> idList(2, ids)
        is Want -> idList(3, ids)
        is Data -> Writer().u8(4).u8(hopsLeft).bytes16(envelope).done()
        is Ack -> Writer().u8(5).raw(id.hexToBytes()).u8(status.code).done()
    }

    companion object {
        const val NODE_ID_BYTES = 8
        const val MAX_IDS = 64

        private fun idList(kind: Int, ids: List<String>): ByteArray {
            require(ids.size <= MAX_IDS)
            val w = Writer().u8(kind).u8(ids.size)
            ids.forEach { w.raw(it.hexToBytes()) }
            return w.done()
        }

        fun decode(bytes: ByteArray): Packet? = runCatching {
            val r = Reader(bytes)
            val packet = when (r.u8()) {
                1 -> Hello(r.u8(), r.raw(NODE_ID_BYTES).toHex())
                2 -> Inventory(readIds(r))
                3 -> Want(readIds(r))
                4 -> Data(r.u8(), r.bytes16())
                5 -> Ack(r.raw(Envelope.ID_BYTES).toHex(), AckStatus.of(r.u8()))
                else -> return null
            }
            r.end()
            packet
        }.getOrNull()

        private fun readIds(r: Reader): List<String> {
            val n = r.u8()
            if (n > MAX_IDS) throw CodecException("too many ids")
            return List(n) { r.raw(Envelope.ID_BYTES).toHex() }
        }
    }
}

enum class AckStatus(val code: Int) {
    STORED(0), ALREADY_HAVE(1), REJECTED(2), BUSY(3);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: throw CodecException("bad ack")
    }
}
