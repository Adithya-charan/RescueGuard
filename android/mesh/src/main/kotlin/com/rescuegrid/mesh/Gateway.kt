package com.rescuegrid.mesh

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the control-room server said about one uploaded envelope. */
class UploadResult(val status: String, val reason: String? = null, val receipt: ByteArray? = null)

/** An envelope waiting to go up. */
class Waiting(val id: String, val envelope: ByteArray)

/** The durable queue behind the gateway. On a phone this is the Room table. */
interface UploadQueue {
    /** Most urgent first. Applies the person's choice about carrying other people's messages. */
    suspend fun waiting(limit: Int): List<Waiting>

    /** The server has answered for good. [refusal] is set when it will never accept this message. */
    suspend fun answered(id: String, refusal: String?)
}

/**
 * Bluetooth-to-cloud gateway: whatever this node holds goes up when there is internet, and the
 * server's signed receipt is put back into the mesh so it can find its way to the sender.
 *
 * A failed request throws and leaves everything queued, so it is simply tried again later. Nothing
 * is marked as uploaded unless the server said so.
 */
class Gateway(
    private val node: () -> MeshNode,
    private val queue: UploadQueue,
    private val push: suspend (List<ByteArray>) -> List<UploadResult>,
) {
    private val lock = Mutex()

    /** Returns how many messages the server stored or already had. */
    suspend fun upload(batch: Int = 40, maxRounds: Int = 5): Int = lock.withLock {
        var stored = 0
        for (round in 0 until maxRounds) {
            val waiting = queue.waiting(batch)
            if (waiting.isEmpty()) break
            val results = push(waiting.map { it.envelope })
            var progressed = false
            waiting.zip(results).forEach { (message, result) ->
                when (result.status) {
                    "STORED", "DUPLICATE" -> {
                        queue.answered(message.id, null)
                        stored++
                        progressed = true
                    }
                    "REJECTED", "CONFLICT" -> {
                        queue.answered(message.id, result.reason ?: result.status.lowercase())
                        progressed = true
                    }
                    // Anything else is treated as temporary and stays queued.
                }
                // Signed by the authority; taking it in also offers it to every neighbour.
                result.receipt?.let { node().ingest(it) }
            }
            if (!progressed) break
        }
        stored
    }
}
