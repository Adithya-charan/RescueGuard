package com.rescuegrid.mesh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.PrivateKey
import java.util.concurrent.ConcurrentHashMap

class LocalIdentity(
    val signPrivate: PrivateKey,
    val signPublic: ByteArray,
    val encPrivate: PrivateKey,
    val encPublic: ByteArray,
    val cert: ResponderCert? = null,
) {
    val keyId: ByteArray get() = Crypto.keyId(signPublic)
}

data class PeerInfo(
    val linkId: String,
    val nodeId: String?,
    val maxFrame: Int,
    val connectedAtMs: Long,
    val lastHeardMs: Long,
    val sent: Int,
    val received: Int,
)

interface MeshListener {
    /** A message this node had not seen before; it is already persisted. */
    suspend fun onMessage(env: Envelope, verdict: Verdict.Accepted, own: Boolean) {}

    /** A directly connected node confirmed it has durably stored [id]. Not a delivery to the recipient. */
    suspend fun onCustody(id: String, peerNodeId: String) {}

    fun onPeers(peers: List<PeerInfo>) {}
    fun onLog(line: String) {}
}

data class MeshConfig(
    val ackTimeoutMs: Long = 20_000,
    val maxSendAttempts: Int = 3,
    val resyncIntervalMs: Long = 30_000,
    val perPeerPerMinute: Int = 120,
    val maxLivePerSender: Int = 40,
    val maxLiveTotal: Int = 600,
    val reassemblyTimeoutMs: Long = 15_000,
    val tombstoneGraceSec: Long = 24 * 3600,
)

/**
 * RescueLink node: neighbour sync by inventory exchange, store-and-forward, per-hop acknowledgement,
 * deduplication, expiry, hop limits and quotas. All state is confined to one dispatcher.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MeshNode(
    private val store: MeshStore,
    private val policy: Policy,
    private val identity: () -> LocalIdentity,
    private val listener: MeshListener,
    private val config: MeshConfig = MeshConfig(),
    private val clockSec: () -> Long = { System.currentTimeMillis() / 1000 },
    val nodeId: String = Crypto.randomBytes(Packet.NODE_ID_BYTES).toHex(),
) {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val sessions = ConcurrentHashMap<String, Session>()

    init {
        scope.launch {
            while (isActive) {
                runCatching { store.purge(clockSec() - config.tombstoneGraceSec) }
                delay(10 * 60_000L)
            }
        }
    }

    // ---------------------------------------------------------------- transport side

    fun attach(link: Link) {
        val session = Session(link)
        sessions.put(link.id, session)?.stop()
        session.start()
        publishPeers()
    }

    fun detach(linkId: String) {
        sessions.remove(linkId)?.stop()
        publishPeers()
    }

    /** Called by the transport for every frame, in arrival order. */
    fun onFrame(linkId: String, frame: ByteArray) {
        sessions[linkId]?.inbound?.trySend(frame.copyOf())
    }

    /** Other open links to the same neighbour, so the transport can close the extra one. */
    fun linksTo(peerNodeId: String): List<String> =
        sessions.values.filter { it.peerNodeId == peerNodeId }.map { it.link.id }

    fun peers(): List<PeerInfo> = sessions.values.map { it.info() }

    fun shutdown() {
        sessions.values.forEach { it.stop() }
        sessions.clear()
        scope.cancel()
        listener.onPeers(emptyList())
    }

    // ---------------------------------------------------------------- application side

    /** Stores a message created on this device and offers it to every neighbour. */
    suspend fun publish(env: Envelope): Verdict = withContext(dispatcher) {
        accept(env, hopsLeft = env.maxHops, own = true, from = null).first
    }

    /** Takes in a message that arrived by another path, such as an HTTPS sync. */
    suspend fun ingest(encoded: ByteArray): Verdict = withContext(dispatcher) {
        val env = runCatching { Envelope.decode(encoded) }.getOrNull()
            ?: return@withContext Verdict.Rejected("malformed")
        accept(env, hopsLeft = env.maxHops - 1, own = false, from = null).first
    }

    /** Returns the verdict and whether the message was new. */
    private suspend fun accept(env: Envelope, hopsLeft: Int, own: Boolean, from: Session?): Pair<Verdict, Boolean> {
        val now = clockSec()
        val verdict = policy.check(env, now)
        if (verdict !is Verdict.Accepted) return verdict to false
        val inserted = store.insert(
            StoredMessage(
                env.id, env.encode(), env.type, env.senderKeyId, hopsLeft.coerceAtLeast(0),
                receivedAt = now, expiresAt = env.expiresAt, own = own,
            ),
        )
        if (!inserted) return verdict to false

        runCatching { listener.onMessage(env, verdict, own) }
            .onFailure { listener.onLog("listener failed: ${it.message}") }
        if (hopsLeft > 0) {
            sessions.values.filter { it !== from && env.id !in it.peerHas }
                .forEach { it.send(Packet.Inventory(listOf(env.id))) }
        }
        if (!own) acknowledgeIfAddressedToUs(env)
        return verdict to true
    }

    /**
     * Responders (and direct-message recipients) answer with a signed destination receipt. Responders
     * also acknowledge team messages and notices, so a sender can see who really has them.
     * Citizen phones never send read receipts.
     */
    private suspend fun acknowledgeIfAddressedToUs(env: Envelope) {
        val me = identity()
        val responder = me.cert != null && me.cert.role != Role.CITIZEN
        val relevant = when (env.type) {
            MsgType.SOS, MsgType.FIELD_REPORT -> responder && env.readPayload(me.encPrivate, me.encPublic) != null
            MsgType.ALERT -> responder
            MsgType.TEXT -> env.recipientKeyId.contentEquals(me.keyId) || (responder && forResponders(env, me))
            else -> false
        }
        if (!relevant) return
        val now = clockSec()
        publish(
            Envelope.create(
                type = MsgType.RECEIPT,
                payload = PayloadCodec.encode(ReceiptPayload.serializer(), ReceiptPayload(env.id, Receipts.DESTINATION)),
                signPrivate = me.signPrivate,
                signPublic = me.signPublic,
                nowSec = now,
                incidentId = env.incidentId,
                cert = me.cert,
                recipientKeyId = Crypto.keyId(env.senderPub),
                lifetimeSec = maxOf(env.expiresAt - now, MsgType.RECEIPT.lifetimeSec),
                maxHops = env.maxHops,
            ),
        )
    }

    private fun forResponders(env: Envelope, me: LocalIdentity): Boolean {
        val plain = env.readPayload(me.encPrivate, me.encPublic) ?: return false
        val text = PayloadCodec.decode(TextPayload.serializer(), plain) ?: return false
        return (env.encrypted && text.channel == Channels.TEAM) || text.channel == Channels.BROADCAST
    }

    private fun publishPeers() = listener.onPeers(peers())

    // ---------------------------------------------------------------- one neighbour

    private class Pending(val priority: Int, val order: Long) {
        var attempts = 0
    }

    private class Outgoing(val packet: Packet.Data) {
        val written = CompletableDeferred<Unit>()
    }

    private inner class Session(val link: Link) {
        private val job = SupervisorJob()
        private val sessionScope = CoroutineScope(job + dispatcher)

        // Bounded: a peer that floods faster than we process loses frames, not our memory.
        val inbound = Channel<ByteArray>(4096)
        private val control = Channel<Packet>(Channel.UNLIMITED)
        private val data = Channel<Outgoing>(Channel.RENDEZVOUS)
        private val wake = Channel<Unit>(Channel.CONFLATED)

        /** Ids the neighbour is known to hold, so they are not offered back. */
        val peerHas: MutableSet<String> = HashSet()
        private val pending = HashMap<String, Pending>()
        private var order = 0L
        private var awaiting: Pair<String, CompletableDeferred<AckStatus>>? = null

        @Volatile var peerNodeId: String? = null
            private set
        private val connectedAt = System.currentTimeMillis()
        @Volatile private var lastHeard = connectedAt
        @Volatile private var sent = 0
        @Volatile private var received = 0

        private val reassembler = Reassembler(config.reassemblyTimeoutMs)
        private var tokens = config.perPeerPerMinute.toDouble()
        private var refilledAt = System.currentTimeMillis()
        private var transferId = 0

        fun info() = PeerInfo(link.id, peerNodeId, link.maxFrame, connectedAt, lastHeard, sent, received)

        fun start() {
            send(Packet.Hello(Envelope.VERSION, nodeId))
            sessionScope.launch { writeLoop() }
            sessionScope.launch { readLoop() }
            sessionScope.launch { pushLoop() }
            sessionScope.launch {
                // Repeating hello and inventory makes the link self-healing if a packet was lost.
                while (isActive) {
                    delay(config.resyncIntervalMs)
                    send(Packet.Hello(Envelope.VERSION, nodeId))
                    sendInventory()
                }
            }
        }

        fun stop() {
            job.cancel()
            inbound.close()
            control.close()
            data.close()
        }

        fun send(packet: Packet) {
            control.trySend(packet)
        }

        private fun fail(reason: String) {
            listener.onLog("link ${link.id} closed: $reason")
            if (sessions.remove(link.id, this)) {
                link.close()
                publishPeers()
            }
            stop()
        }

        private suspend fun sendInventory() {
            store.live(clockSec())
                .filter { it.hopsLeft > 0 }
                .sortedWith(compareBy({ it.type.priority }, { it.receivedAt }))
                .map { it.id }
                .chunked(Packet.MAX_IDS)
                .forEach { send(Packet.Inventory(it)) }
        }

        /** Control packets always go before data, so acknowledgements are never stuck behind a transfer. */
        private suspend fun writeLoop() {
            while (sessionScope.isActive) {
                var outgoing: Outgoing? = null
                val packet: Packet = control.tryReceive().getOrNull() ?: select {
                    control.onReceive { it }
                    data.onReceive { outgoing = it; it.packet }
                }
                val frames = runCatching { Frames.split(packet.encode(), transferId++, link.maxFrame) }.getOrNull()
                if (frames == null) {
                    listener.onLog("could not frame a packet for ${link.id}")
                } else {
                    for (frame in frames) {
                        val ok = runCatching { link.send(frame) }.getOrDefault(false)
                        if (!ok) return fail("radio send failed")
                    }
                }
                outgoing?.written?.complete(Unit)
            }
        }

        private suspend fun readLoop() {
            for (frame in inbound) {
                lastHeard = System.currentTimeMillis()
                val bytes = reassembler.accept(frame, lastHeard) ?: continue
                val packet = Packet.decode(bytes)
                if (packet == null) {
                    listener.onLog("ignored malformed packet from ${link.id}")
                    continue
                }
                runCatching { handle(packet) }.onFailure { listener.onLog("handling failed: ${it.message}") }
            }
        }

        private suspend fun handle(packet: Packet) {
            when (packet) {
                is Packet.Hello -> {
                    if (packet.protocol != Envelope.VERSION) return fail("protocol ${packet.protocol} not supported")
                    if (packet.nodeId == nodeId) return fail("connected to ourselves")
                    val first = peerNodeId == null
                    peerNodeId = packet.nodeId
                    if (first) {
                        publishPeers()
                        sendInventory()
                    }
                }

                is Packet.Inventory -> {
                    peerHas.addAll(packet.ids)
                    val missing = packet.ids.filter { !store.knows(it) }
                    if (missing.isNotEmpty()) send(Packet.Want(missing))
                }

                is Packet.Want -> {
                    val now = clockSec()
                    for (id in packet.ids) {
                        val message = store.get(id) ?: continue
                        if (message.expiresAt < now || message.hopsLeft <= 0) continue
                        peerHas.remove(id)
                        pending.getOrPut(id) { Pending(message.type.priority, order++) }
                    }
                    wake.trySend(Unit)
                }

                is Packet.Data -> receive(packet)

                is Packet.Ack -> awaiting?.let { (id, result) -> if (id == packet.id) result.complete(packet.status) }
            }
        }

        private fun takeToken(): Boolean {
            val now = System.currentTimeMillis()
            val perMs = config.perPeerPerMinute / 60_000.0
            tokens = minOf(config.perPeerPerMinute.toDouble(), tokens + (now - refilledAt) * perMs)
            refilledAt = now
            if (tokens < 1) return false
            tokens -= 1
            return true
        }

        private suspend fun receive(packet: Packet.Data) {
            val env = runCatching { Envelope.decode(packet.envelope) }.getOrNull()
                ?: return listener.onLog("ignored undecodable envelope from ${link.id}")
            val id = env.id
            peerHas.add(id)
            if (store.knows(id)) return send(Packet.Ack(id, AckStatus.ALREADY_HAVE))
            if (!takeToken()) return send(Packet.Ack(id, AckStatus.BUSY))

            val live = store.live(clockSec())
            val fromSender = live.count { it.senderKeyId == env.senderKeyId && !it.own }
            val urgent = env.type == MsgType.SOS || env.type == MsgType.ALERT
            val overQuota = fromSender >= config.maxLivePerSender ||
                live.size >= config.maxLiveTotal * (if (urgent) 2 else 1)
            if (overQuota) {
                listener.onLog("quota reached, refused ${env.type} from ${env.senderKeyId}")
                return send(Packet.Ack(id, AckStatus.REJECTED))
            }

            val hops = minOf(packet.hopsLeft, env.maxHops - 1)
            val (verdict, isNew) = try {
                accept(env, hops, own = false, from = this)
            } catch (e: Exception) {
                listener.onLog("could not store $id: ${e.message}")
                return send(Packet.Ack(id, AckStatus.BUSY))
            }
            when {
                verdict is Verdict.Rejected -> {
                    listener.onLog("refused ${env.type}: ${verdict.reason}")
                    send(Packet.Ack(id, AckStatus.REJECTED))
                }
                else -> {
                    if (isNew) received++
                    send(Packet.Ack(id, if (isNew) AckStatus.STORED else AckStatus.ALREADY_HAVE))
                    publishPeers()
                }
            }
        }

        /** Stop-and-wait per neighbour, most urgent first. */
        private suspend fun pushLoop() {
            while (sessionScope.isActive) {
                val next = pending.entries.minWithOrNull(compareBy({ it.value.priority }, { it.value.order }))
                if (next == null) {
                    wake.receive()
                    continue
                }
                val id = next.key
                val entry = next.value
                val message = store.get(id)
                if (message == null || message.expiresAt < clockSec() || message.hopsLeft <= 0) {
                    pending.remove(id)
                    continue
                }
                val ack = CompletableDeferred<AckStatus>()
                awaiting = id to ack
                val outgoing = Outgoing(Packet.Data(message.hopsLeft - 1, message.envelope))
                data.send(outgoing)
                outgoing.written.await()
                val status = withTimeoutOrNull(config.ackTimeoutMs) { ack.await() }
                awaiting = null
                when (status) {
                    AckStatus.STORED, AckStatus.ALREADY_HAVE -> {
                        pending.remove(id)
                        peerHas.add(id)
                        sent++
                        peerNodeId?.let { listener.onCustody(id, it) }
                        publishPeers()
                    }
                    AckStatus.REJECTED -> pending.remove(id)
                    AckStatus.BUSY, null -> {
                        entry.attempts++
                        if (entry.attempts >= config.maxSendAttempts) {
                            pending.remove(id) // the periodic inventory offers it again later
                        } else if (status == AckStatus.BUSY) {
                            delay(1_000L * entry.attempts)
                        }
                    }
                }
            }
        }
    }

    /** Waits for the node's coroutines; used by tests. */
    internal suspend fun join() {
        scope.coroutineContext[Job]?.children?.forEach { it.join() }
    }
}

/** Decides whether a receipt may change what the sender of the original is shown. */
object ReceiptRules {
    fun trusted(env: Envelope, verdict: Verdict.Accepted, originalRecipientKeyId: ByteArray? = null): ReceiptPayload? {
        if (env.type != MsgType.RECEIPT) return null
        val receipt = PayloadCodec.decode(ReceiptPayload.serializer(), env.payload) ?: return null
        val allowed = when (receipt.kind) {
            Receipts.CLOUD -> verdict.fromAuthority
            Receipts.DESTINATION -> verdict.role != Role.CITIZEN ||
                (originalRecipientKeyId != null && Crypto.keyId(env.senderPub).contentEquals(originalRecipientKeyId))
            else -> false
        }
        return receipt.takeIf { allowed }
    }
}
