package com.rescuegrid.mesh

import java.util.concurrent.ConcurrentHashMap

/** A radio connection to one neighbouring node. The Android BLE layer and the tests implement this. */
interface Link {
    val id: String

    /** Largest frame the radio accepts right now (negotiated ATT MTU minus 3). */
    val maxFrame: Int

    /** Suspends until the radio confirms the frame was handed over; false means the link failed. */
    suspend fun send(frame: ByteArray): Boolean

    fun close()
}

class StoredMessage(
    val id: String,
    val envelope: ByteArray,
    val type: MsgType,
    val senderKeyId: String,
    /** Further transmissions allowed from this node. 0 means keep, but do not relay. */
    val hopsLeft: Int,
    val receivedAt: Long,
    val expiresAt: Long,
    val own: Boolean,
)

interface MeshStore {
    /** Durably saves the message. Returns false if the id was already known. */
    suspend fun insert(message: StoredMessage): Boolean

    suspend fun get(id: String): StoredMessage?

    /** True for live messages and for expired ids still remembered so they are not fetched again. */
    suspend fun knows(id: String): Boolean

    suspend fun live(nowSec: Long): List<StoredMessage>

    /** Forgets other people's messages that expired before [beforeSec]. */
    suspend fun purge(beforeSec: Long)
}

class MemoryStore : MeshStore {
    private val rows = ConcurrentHashMap<String, StoredMessage>()

    override suspend fun insert(message: StoredMessage) = rows.putIfAbsent(message.id, message) == null
    override suspend fun get(id: String) = rows[id]
    override suspend fun knows(id: String) = rows.containsKey(id)
    override suspend fun live(nowSec: Long) = rows.values.filter { it.expiresAt >= nowSec }.sortedBy { it.receivedAt }
    override suspend fun purge(beforeSec: Long) {
        rows.values.removeAll { !it.own && it.expiresAt < beforeSec }
    }

    val size: Int get() = rows.size
}
