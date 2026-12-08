package com.rescuegrid.ai.data

import com.rescuegrid.mesh.AlertPayload
import com.rescuegrid.mesh.Channels
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.ReceiptPayload
import com.rescuegrid.mesh.Receipts
import com.rescuegrid.mesh.ReportPayload
import com.rescuegrid.mesh.StatusPayload
import com.rescuegrid.mesh.TextPayload

/** Everything the screens show is computed here from the messages this phone actually holds. */

data class ActiveAlert(val message: Message, val alert: AlertPayload, val expired: Boolean) {
    val inForce get() = !expired && !alert.cancelled
}

/** A notice to everyone from a verified responder (not an official alert). */
data class Notice(val message: Message, val text: TextPayload, val expired: Boolean) {
    val inForce get() = !expired && !text.cancelled
    val key get() = text.ref.ifBlank { message.id }
}

data class SosCase(
    val message: Message,
    /** Latest trusted status update: ASSIGNED, ACCEPTED, EN_ROUTE, ON_SCENE, RESOLVED, CANCELLED or null. */
    val status: StatusPayload?,
    val statusBy: String?,
    val statusAt: Long?,
    /** Team named by the latest assignment or acceptance. */
    val team: String?,
    /** When a responder first took it on (seconds), for response times. */
    val acceptedAt: Long?,
) {
    val closed get() = status?.status == "RESOLVED" || status?.status == "CANCELLED"
}

data class FieldReport(val message: Message, val report: ReportPayload, val state: String?, val stateBy: String?)

/** How far a message of ours is known to have travelled. Each step needs a confirmation we hold. */
enum class Stage { CANCELLED, DELIVERED, SYNCED, RELAYED, PENDING, EXPIRED, REFUSED }

object Derived {
    fun stage(message: Message, nowSec: Long, cancelled: Boolean = false): Stage {
        val row = message.row
        return when {
            cancelled -> Stage.CANCELLED
            row.destinationAt != null -> Stage.DELIVERED
            row.cloudAt != null || ((row.uploadedAt ?: 0) > 0 && row.uploadNote == null) -> Stage.SYNCED
            row.uploadNote != null -> Stage.REFUSED
            message.expired(nowSec) -> Stage.EXPIRED
            message.relayCount > 0 -> Stage.RELAYED
            else -> Stage.PENDING
        }
    }

    fun alerts(all: List<Message>, nowSec: Long): List<ActiveAlert> =
        all.filter { it.type == MsgType.ALERT }
            .mapNotNull { m -> m.body(AlertPayload.serializer())?.let { ActiveAlert(m, it, m.expired(nowSec)) } }
            .groupBy { it.alert.alertId }
            .map { (_, revisions) -> revisions.maxWith(compareBy({ it.alert.revision }, { it.message.row.createdAt })) }
            .sortedByDescending { it.message.row.createdAt }

    fun notices(all: List<Message>, nowSec: Long): List<Notice> =
        all.filter { it.type == MsgType.TEXT && it.verified }
            .mapNotNull { m ->
                m.body(TextPayload.serializer())?.takeIf { it.channel == Channels.BROADCAST }
                    ?.let { Notice(m, it, m.expired(nowSec)) }
            }
            .groupBy { it.key }
            .map { (_, revisions) ->
                // Only whoever sent the original may replace it.
                val author = revisions.minBy { it.message.row.createdAt }.message.row.senderKeyId
                revisions.filter { it.message.row.senderKeyId == author }
                    .maxWith(compareBy({ it.text.revision }, { it.message.row.createdAt }))
            }
            .sortedByDescending { it.message.row.createdAt }

    /** Open chat. An unsigned "broadcast" is just chat: only a credential makes a notice. */
    fun community(all: List<Message>): List<Pair<Message, TextPayload>> =
        all.filter { it.type == MsgType.TEXT }
            .mapNotNull { m -> m.body(TextPayload.serializer())?.let { m to it } }
            .filter { (m, t) -> t.channel == Channels.COMMUNITY || (t.channel == Channels.BROADCAST && !m.verified) }
            .sortedBy { it.first.row.createdAt }

    /** Responder chat: encrypted, and from a verified responder (or this phone). */
    fun team(all: List<Message>): List<Pair<Message, TextPayload>> =
        all.filter { it.type == MsgType.TEXT && it.row.encrypted && (it.verified || it.row.own) }
            .mapNotNull { m -> m.body(TextPayload.serializer())?.let { m to it } }
            .filter { it.second.channel == Channels.TEAM }
            .sortedBy { it.first.row.createdAt }

    fun cases(all: List<Message>): List<SosCase> {
        val updates = all.filter { it.type == MsgType.STATUS && it.row.ref != null }.groupBy { it.row.ref }
        return all.filter { it.type == MsgType.SOS }.map { sos ->
            // Only verified responders, or the person who raised it, may change a request's status.
            val trusted = updates[sos.id].orEmpty()
                .filter { it.verified || it.row.senderKeyId == sos.row.senderKeyId }
                .sortedBy { it.row.createdAt }
                .mapNotNull { m -> m.body(StatusPayload.serializer())?.let { m to it } }
            val latest = trusted.lastOrNull()
            val team = trusted.lastOrNull { it.second.status == "ASSIGNED" || it.second.status == "ACCEPTED" }
                ?.let { (m, s) -> s.assignee.ifBlank { m.row.verifiedName.orEmpty() } }
            SosCase(
                sos, latest?.second, latest?.first?.row?.verifiedName, latest?.first?.row?.createdAt,
                team?.ifBlank { null },
                trusted.firstOrNull { it.first.verified && it.second.status != "ASSIGNED" && it.second.status != "CANCELLED" }
                    ?.first?.row?.createdAt,
            )
        }
    }

    fun reports(all: List<Message>): List<FieldReport> {
        val updates = all.filter { it.type == MsgType.STATUS && it.verified && it.row.ref != null }.groupBy { it.row.ref }
        return all.filter { it.type == MsgType.FIELD_REPORT }
            .mapNotNull { m ->
                val report = m.body(ReportPayload.serializer()) ?: return@mapNotNull null
                val latest = updates[m.id].orEmpty().maxByOrNull { it.row.createdAt }
                FieldReport(m, report, latest?.body(StatusPayload.serializer())?.status, latest?.row?.verifiedName)
            }
            .sortedByDescending { it.message.row.createdAt }
    }

    /** Names of the responder phones that signed that they received [id]. */
    fun acknowledgedBy(all: List<Message>, id: String): List<String> =
        all.asSequence()
            .filter { it.type == MsgType.RECEIPT && it.row.ref == id && it.row.role > 0 && !it.row.fromAuthority }
            .filter { it.body(ReceiptPayload.serializer())?.kind == Receipts.DESTINATION }
            .distinctBy { it.row.senderKeyId }
            .mapNotNull { it.row.verifiedName }
            .toList()

    /** Messages this phone still has to hand to the server. Mirrors MessageDao.pendingUpload. */
    fun waitingUpload(all: List<Message>, relayForOthers: Boolean, nowSec: Long): Int = all.count {
        it.row.uploadedAt == null && !it.expired(nowSec) && !it.row.fromAuthority && it.type != MsgType.BEACON &&
            (it.row.own || relayForOthers)
    }

    /** Other people's messages this phone has carried to the server. */
    fun carried(all: List<Message>): Int = all.count { !it.row.own && (it.row.uploadedAt ?: 0) > 0 }
}
