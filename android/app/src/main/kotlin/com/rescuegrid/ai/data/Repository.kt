package com.rescuegrid.ai.data

import com.rescuegrid.mesh.AlertPayload
import com.rescuegrid.mesh.BeaconPayload
import com.rescuegrid.mesh.Channels
import com.rescuegrid.mesh.Crypto
import com.rescuegrid.mesh.Envelope
import com.rescuegrid.mesh.Gateway
import com.rescuegrid.mesh.UploadQueue
import com.rescuegrid.mesh.UploadResult
import com.rescuegrid.mesh.Waiting
import com.rescuegrid.mesh.MeshListener
import com.rescuegrid.mesh.MeshNode
import com.rescuegrid.mesh.MeshStore
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.PayloadCodec
import com.rescuegrid.mesh.PeerInfo
import com.rescuegrid.mesh.Policy
import com.rescuegrid.mesh.ReceiptPayload
import com.rescuegrid.mesh.ReceiptRules
import com.rescuegrid.mesh.Receipts
import com.rescuegrid.mesh.ReportPayload
import com.rescuegrid.mesh.ResponderCert
import com.rescuegrid.mesh.Role
import com.rescuegrid.mesh.SosPayload
import com.rescuegrid.mesh.StatusPayload
import com.rescuegrid.mesh.StoredMessage
import com.rescuegrid.mesh.TextPayload
import com.rescuegrid.mesh.Verdict
import com.rescuegrid.mesh.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.util.concurrent.ConcurrentHashMap

/** A stored message with its payload opened (null when this phone is not allowed to read it). */
data class Message(val row: MessageRow, val content: ByteArray?) {
    val id get() = row.id
    val type: MsgType get() = MsgType.of(row.type)
    val verified get() = row.role > 0
    fun <T> body(serializer: KSerializer<T>): T? = PayloadCodec.decode(serializer, content)
    fun expired(nowSec: Long = System.currentTimeMillis() / 1000) = row.expiresAt < nowSec
    val relayCount get() = if (row.custodyPeers.isEmpty()) 0 else row.custodyPeers.split(',').size
}

sealed class SendResult {
    data class Saved(val id: String) : SendResult()
    /** No verified responder key is known; sending would be readable by anyone relaying it. */
    data object NeedsPublicConsent : SendResult()
    data class Failed(val reason: String) : SendResult()
}

class Repository(
    private val db: RescueDb,
    val prefs: Prefs,
    val identity: Identity,
    val api: Api,
    authorityPublic: ByteArray?,
    private val scope: CoroutineScope,
) : MeshStore, MeshListener {

    val authorityConfigured = authorityPublic != null
    private val authority = authorityPublic
    private val policy = Policy(authorityPublic)
    private val dao = db.messages()
    private val ownPlaintext = ConcurrentHashMap<String, ByteArray>()

    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers = _peers.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log = _log.asStateFlow()
    private val _incoming = MutableSharedFlow<Message>(extraBufferCapacity = 32)
    val incoming = _incoming.asSharedFlow()
    private val _syncState = MutableStateFlow("")
    val syncState = _syncState.asStateFlow()

    /** Set by the radio layer so duplicate connections can be closed. */
    @Volatile var peerObserver: (List<PeerInfo>) -> Unit = {}

    /** Set by the app to schedule a background upload when something new is saved. */
    @Volatile var onNeedsSync: () -> Unit = {}

    val messages: Flow<List<Message>> =
        dao.observe().map { rows -> rows.map(::open) }.flowOn(Dispatchers.Default)

    // Declared after every field it can reach: the node starts a coroutine that calls this store at once.
    val node = MeshNode(this, policy, { identity.local() }, this)

    private fun open(row: MessageRow) = Message(row, row.content?.let(identity::decrypt))

    private fun now() = System.currentTimeMillis() / 1000

    // ------------------------------------------------------------------ MeshStore

    override suspend fun insert(message: StoredMessage): Boolean {
        val env = Envelope.decode(message.envelope)
        val verdict = policy.check(env, now()) as? Verdict.Accepted
        val local = identity.local()
        val plain = ownPlaintext.remove(env.id) ?: env.readPayload(local.encPrivate, local.encPublic)
        val ref = when (env.type) {
            MsgType.STATUS -> PayloadCodec.decode(StatusPayload.serializer(), plain)?.ref
            MsgType.RECEIPT -> PayloadCodec.decode(ReceiptPayload.serializer(), plain)?.ref
            else -> null
        }
        val row = MessageRow(
            id = message.id, envelope = message.envelope, type = env.type.code, senderKeyId = message.senderKeyId,
            recipientKeyId = env.recipientKeyId.toHex(), hopsLeft = message.hopsLeft, createdAt = env.createdAt,
            receivedAt = message.receivedAt, expiresAt = message.expiresAt, own = message.own,
            encrypted = env.encrypted, role = verdict?.role?.code ?: 0, verifiedName = verdict?.verifiedName,
            fromAuthority = verdict?.fromAuthority ?: false, content = plain?.let(identity::encrypt), ref = ref,
        )
        return dao.insert(row) != -1L
    }

    private fun MessageRow.stored() = StoredMessage(
        id, envelope, MsgType.of(type), senderKeyId, hopsLeft, receivedAt, expiresAt, own,
    )

    override suspend fun get(id: String) = dao.get(id)?.stored()
    override suspend fun knows(id: String) = dao.count(id) > 0
    override suspend fun live(nowSec: Long) = dao.live(nowSec).map { it.stored() }
    override suspend fun purge(beforeSec: Long) = dao.purge(beforeSec)

    // ------------------------------------------------------------------ MeshListener

    override suspend fun onMessage(env: Envelope, verdict: Verdict.Accepted, own: Boolean) {
        verdict.cert?.let(::remember)
        if (env.type == MsgType.RECEIPT) applyReceipt(env, verdict)
        if (!own) dao.get(env.id)?.let { _incoming.tryEmit(open(it)) }
        onNeedsSync()
    }

    private suspend fun applyReceipt(env: Envelope, verdict: Verdict.Accepted) {
        val ref = PayloadCodec.decode(ReceiptPayload.serializer(), env.payload)?.ref ?: return
        val original = dao.get(ref) ?: return
        val recipient = Envelope.decode(original.envelope).recipientKeyId.takeIf { id -> id.any { it != 0.toByte() } }
        val receipt = ReceiptRules.trusted(env, verdict, recipient) ?: return
        when (receipt.kind) {
            Receipts.DESTINATION -> dao.setDestination(ref, now(), verdict.verifiedName)
            Receipts.CLOUD -> dao.setCloud(ref, now())
        }
    }

    override suspend fun onCustody(id: String, peerNodeId: String) = dao.addCustody(id, peerNodeId)

    override fun onPeers(peers: List<PeerInfo>) {
        _peers.value = peers
        peerObserver(peers)
    }

    override fun onLog(line: String) {
        _log.update { (listOf(line) + it).take(60) }
    }

    // ------------------------------------------------------------------ responders

    private fun remember(cert: ResponderCert) {
        val encoded = cert.encoded.b64()
        val known = prefs.responderCerts
        if (encoded !in known) prefs.responderCerts = (known + encoded).toList().takeLast(32).toSet()
    }

    /** Verified, unexpired responder credentials this phone has seen, one per encryption key. */
    fun knownResponders(): List<ResponderCert> {
        val key = authority ?: return emptyList()
        return prefs.responderCerts
            .mapNotNull { runCatching { ResponderCert.decode(it.unb64()) }.getOrNull() }
            .filter { it.role != Role.CITIZEN && it.isValid(key, now(), null) }
            .sortedWith(compareByDescending<ResponderCert> { it.role.code }.thenByDescending { it.notAfter })
            .distinctBy { it.encPub.toHex() }
            .take(16)
    }

    // ------------------------------------------------------------------ sending

    private suspend fun <T> send(
        type: MsgType, serializer: KSerializer<T>, value: T, encryptFor: List<ByteArray> = emptyList(),
        recipient: ByteArray = Envelope.BROADCAST, lifetimeSec: Long = type.lifetimeSec,
    ): SendResult {
        val local = identity.local()
        val plain = PayloadCodec.encode(serializer, value)
        // Outside the responder portals a message must not carry the responder's name and authority,
        // so that whoever holds a locked phone cannot speak as the team.
        val asResponder = type == MsgType.BEACON || type == MsgType.ALERT || prefs.settings.value.view != "CITIZEN"
        val env = try {
            Envelope.create(
                type, plain, local.signPrivate, local.signPublic, now(),
                cert = local.cert.takeIf { asResponder },
                recipientKeyId = recipient, encryptFor = encryptFor, lifetimeSec = lifetimeSec,
            )
        } catch (e: IllegalArgumentException) {
            return SendResult.Failed(e.message ?: "Message too long")
        }
        ownPlaintext[env.id] = plain
        return when (val verdict = node.publish(env)) {
            is Verdict.Accepted -> SendResult.Saved(env.id)
            is Verdict.Rejected -> {
                ownPlaintext.remove(env.id)
                SendResult.Failed(verdict.reason)
            }
        }
    }

    /**
     * Encrypted to every verified responder this phone knows. With none known it is only sent after
     * explicit consent, and then without name or phone number: never a silent downgrade.
     */
    suspend fun sendSos(sos: SosPayload, publicAllowed: Boolean): SendResult {
        val recipients = knownResponders().map { it.encPub }
        if (recipients.isNotEmpty()) return send(MsgType.SOS, SosPayload.serializer(), sos, recipients)
        if (!publicAllowed) return SendResult.NeedsPublicConsent
        return send(MsgType.SOS, SosPayload.serializer(), sos.copy(name = "", phone = "", reporter = ""))
    }

    suspend fun cancelSos(id: String) = send(MsgType.STATUS, StatusPayload.serializer(), StatusPayload(id, "CANCELLED"))

    /**
     * A message may carry a photo preview in several sizes, largest first: the first that fits in one
     * envelope is sent. Without a photo [images] is empty and the message is sent as it is.
     */
    private suspend fun fitPhoto(images: List<String>, attempt: suspend (String) -> SendResult): SendResult {
        var result: SendResult = attempt(images.firstOrNull().orEmpty())
        var next = 1
        while (result is SendResult.Failed && result.reason.startsWith("payload too large") && next < images.size) {
            result = attempt(images[next++])
        }
        return result
    }

    /** Open to anyone nearby, like talking out loud. */
    suspend fun sendText(text: String, lat: Double? = null, lon: Double? = null, images: List<String> = emptyList()) =
        fitPhoto(images) { img ->
            send(
                MsgType.TEXT, TextPayload.serializer(),
                TextPayload(text.trim(), prefs.settings.value.name, lat = lat, lon = lon, img = img),
            )
        }

    /** Responders only. Refused, not sent in the open, when no responder key is known. */
    suspend fun sendTeam(text: String, lat: Double? = null, lon: Double? = null, images: List<String> = emptyList()): SendResult {
        val recipients = knownResponders().map { it.encPub }
        if (recipients.isEmpty()) return SendResult.Failed("No team keys known yet. Connect to the internet once.")
        return fitPhoto(images) { img ->
            send(
                MsgType.TEXT, TextPayload.serializer(),
                TextPayload(text.trim(), identity.activeCert()?.name.orEmpty(), Channels.TEAM, lat = lat, lon = lon, img = img),
                recipients, lifetimeSec = TEAM_LIFETIME_SEC,
            )
        }
    }

    /** A notice to everyone, signed with this responder's credential. */
    suspend fun sendNotice(notice: TextPayload, validHours: Int, images: List<String> = emptyList()): SendResult {
        if (identity.activeCert() == null) return SendResult.Failed("Notices need a responder credential.")
        return fitPhoto(images.ifEmpty { listOf(notice.img) }) { img ->
            send(
                MsgType.TEXT, TextPayload.serializer(), notice.copy(channel = Channels.BROADCAST, img = img),
                lifetimeSec = validHours.coerceIn(1, 72) * 3600L,
            )
        }
    }

    suspend fun sendReport(report: ReportPayload, images: List<String> = emptyList()): SendResult {
        val recipients = knownResponders().map { it.encPub }
        // Without any responder key the report is readable by anyone: leave the photo out then.
        val usable = if (recipients.isEmpty()) emptyList() else images
        return fitPhoto(usable) { img ->
            send(
                MsgType.FIELD_REPORT, ReportPayload.serializer(), report.copy(img = img), recipients,
                lifetimeSec = REPORT_LIFETIME_SEC,
            )
        }
    }

    suspend fun sendAlert(alert: AlertPayload, validHours: Int, images: List<String> = emptyList()) =
        fitPhoto(images.ifEmpty { listOf(alert.img) }) { img ->
            send(
                MsgType.ALERT, AlertPayload.serializer(), alert.copy(img = img),
                lifetimeSec = validHours.coerceIn(1, 72) * 3600L,
            )
        }

    suspend fun sendStatus(status: StatusPayload) = send(MsgType.STATUS, StatusPayload.serializer(), status)

    /** Lets citizens in range learn this responder's key so later SOS messages can be encrypted to it. */
    suspend fun sendBeacon() {
        val cert = identity.activeCert() ?: return
        val recent = dao.live(now()).any { it.own && it.type == MsgType.BEACON.code && now() - it.createdAt < 3600 }
        if (!recent) send(MsgType.BEACON, BeaconPayload.serializer(), BeaconPayload(cert.name))
    }

    // ------------------------------------------------------------------ cloud sync (gateway)

    private val syncLock = Mutex()

    private val gateway = Gateway(
        node = { node },
        queue = object : UploadQueue {
            override suspend fun waiting(limit: Int) =
                dao.pendingUpload(now(), prefs.settings.value.relayForOthers, limit).map { Waiting(it.id, it.envelope) }

            override suspend fun answered(id: String, refusal: String?) = dao.setUploaded(id, now(), refusal)
        },
        push = { envelopes ->
            api.push(envelopes).results.map { UploadResult(it.status, it.reason, it.receipt?.unb64()) }
        },
    )

    private fun explain(e: Exception): String = when (e) {
        is ApiException -> "Server refused: ${e.message}"
        else -> "Control-room server not reachable at ${api.host()}. Messages stay on this phone and the mesh."
    }

    /** Only the upload half: used the moment something new arrives while there is internet. */
    suspend fun upload(): Boolean = syncLock.withLock {
        try {
            if (gateway.upload() > 0) {
                prefs.setLastSync(System.currentTimeMillis())
                _syncState.value = "Up to date"
            }
            true
        } catch (e: Exception) {
            _syncState.value = explain(e)
            false
        }
    }

    /** Uploads what is waiting, then downloads updates. Safe to call repeatedly. */
    suspend fun sync(): Boolean = syncLock.withLock {
        try {
            _syncState.value = "Syncing…"
            gateway.upload()
            do {
                val page = api.pull(prefs.pullCursor)
                // A server whose database was reset numbers from the start again. Without this the phone
                // would keep asking past the end and never receive anything.
                val restarted = page.latest != null && page.latest < prefs.pullCursor
                page.envelopes.forEach { encoded ->
                    val bytes = encoded.unb64()
                    node.ingest(bytes)
                    // The server already has what it just sent us, so it is never uploaded back.
                    runCatching { Envelope.decode(bytes).id }.getOrNull()?.let { dao.markOnServer(it) }
                }
                prefs.pullCursor = if (restarted) 0 else page.cursor
            } while (restarted || page.more)
            api.responders().certs.forEach { encoded ->
                runCatching { ResponderCert.decode(encoded.unb64()) }.getOrNull()
                    ?.takeIf { cert -> authority != null && cert.isValid(authority, now(), null) }
                    ?.let(::remember)
            }
            prefs.setLastSync(System.currentTimeMillis())
            _syncState.value = "Up to date"
            true
        } catch (e: Exception) {
            _syncState.value = explain(e)
            false
        }
    }

    fun syncSoon() {
        scope.launch { sync() }
    }

    suspend fun enroll(role: Role, name: String, code: String): String {
        val response = api.enroll(role.name, name, code)
        val cert = ResponderCert.decode(response.cert.unb64())
        val key = authority ?: return "This build has no authority key, so credentials cannot be verified."
        if (!cert.isValid(key, now(), null) || !cert.signPub.contentEquals(identity.signPublic)) {
            return "The server's credential could not be verified."
        }
        prefs.ownCert = response.cert
        prefs.pullCursor = 0 // a new role may see messages that were filtered before
        sendBeacon()
        return ""
    }

    suspend fun signOut() {
        prefs.ownCert = null
        prefs.portalPin = null
        prefs.pinFailures = 0
        prefs.pinLockedUntil = 0
        prefs.pullCursor = 0
        prefs.setView("CITIZEN")
    }

    // ------------------------------------------------------------------ offline portal lock

    val hasPortalPin: Boolean get() = prefs.portalPin != null

    suspend fun setPortalPin(pin: String) = withContext(Dispatchers.Default) {
        prefs.portalPin = identity.encrypt(PortalPin.create(pin)).b64()
        prefs.pinFailures = 0
        prefs.pinLockedUntil = 0
    }

    suspend fun unlockPortal(pin: String): Unlock = withContext(Dispatchers.Default) {
        val stored = prefs.portalPin?.let { identity.decrypt(it.unb64()) } ?: return@withContext Unlock.NoPin
        val nowMs = System.currentTimeMillis()
        if (nowMs < prefs.pinLockedUntil) return@withContext Unlock.Wait(prefs.pinLockedUntil)
        if (PortalPin.matches(pin, stored)) {
            prefs.pinFailures = 0
            prefs.pinLockedUntil = 0
            Unlock.Ok
        } else {
            prefs.pinFailures = prefs.pinFailures + 1
            val wait = PortalPin.waitMs(prefs.pinFailures)
            if (wait > 0) {
                prefs.pinLockedUntil = nowMs + wait
                Unlock.Wait(prefs.pinLockedUntil)
            } else Unlock.WrongPin
        }
    }

    fun ownKeyId(): String = Crypto.keyId(identity.signPublic).toHex()

    private companion object {
        const val TEAM_LIFETIME_SEC = 6 * 3600L
        const val REPORT_LIFETIME_SEC = 12 * 3600L
    }
}
