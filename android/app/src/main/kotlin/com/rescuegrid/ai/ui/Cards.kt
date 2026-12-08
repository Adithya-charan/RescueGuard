package com.rescuegrid.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.ActiveAlert
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.Message
import com.rescuegrid.ai.data.Notice
import com.rescuegrid.ai.data.SosCase
import com.rescuegrid.ai.data.Stage
import com.rescuegrid.mesh.SosPayload

private fun nowSec() = System.currentTimeMillis() / 1000

/** One word for how far a message got, in its tone. */
@Composable
fun StagePill(stage: Stage) {
    val (label, tone) = when (stage) {
        Stage.PENDING -> R.string.stage_pending to Tone.WARNING
        Stage.RELAYED -> R.string.stage_relayed to Tone.WARNING
        Stage.SYNCED -> R.string.stage_synced to Tone.INFO
        Stage.DELIVERED -> R.string.stage_delivered to Tone.SAFE
        Stage.EXPIRED -> R.string.expired to Tone.DANGER
        Stage.REFUSED -> R.string.stage_refused to Tone.DANGER
        Stage.CANCELLED -> R.string.cancelled to Tone.NEUTRAL
    }
    StatusPill(stringResource(label), tone)
}

/** Delivery is never assumed: each line corresponds to a confirmation this phone actually holds. */
@Composable
fun DeliveryLines(message: Message, acknowledgedBy: List<String> = emptyList(), cancelled: Boolean = false) {
    val row = message.row
    val status = LocalStatus.current
    val style = MaterialTheme.typography.bodyMedium
    if (cancelled) {
        Text(stringResource(R.string.status_cancelled), color = status.warning, style = style)
        return
    }
    if (acknowledgedBy.isNotEmpty()) {
        Text(stringResource(R.string.status_recipient, acknowledgedBy.joinToString()), color = status.safe, style = style)
    } else row.destinationAt?.let {
        Text(stringResource(R.string.status_recipient, row.destinationBy ?: ""), color = status.safe, style = style)
    }
    val onServer = row.cloudAt != null || ((row.uploadedAt ?: 0) > 0 && row.uploadNote == null)
    if (onServer) Text(stringResource(R.string.status_cloud), color = status.info, style = style)
    if (row.destinationAt == null && !onServer) {
        when {
            message.expired() -> Text(stringResource(R.string.status_expired), color = status.danger, style = style)
            message.relayCount > 0 ->
                Text(stringResource(R.string.status_relayed, message.relayCount), color = status.warning, style = style)
            else -> Text(stringResource(R.string.status_saved), color = status.warning, style = style)
        }
    }
    row.uploadNote?.let { Muted(stringResource(R.string.server_refused, it)) }
}

/** One of this person's own requests, with exactly how far it is known to have travelled. */
@Composable
fun RequestCard(model: RescueViewModel, case: SosCase, acknowledgedBy: List<String> = emptyList()) {
    val message = case.message
    val sos = message.body(SosPayload.serializer())
    var confirm by remember { mutableStateOf(false) }
    val cancelled = case.status?.status == "CANCELLED"
    val stage = Derived.stage(message, nowSec(), cancelled)
    Panel(tone = if (stage == Stage.DELIVERED) Tone.SAFE else if (cancelled) null else Tone.WARNING) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(
                "SOS · " + categoryName(sos?.category ?: "OTHER"),
                style = MaterialTheme.typography.titleMedium, modifier = androidx.compose.ui.Modifier.weight(1f),
            )
            StagePill(stage)
        }
        if (sos?.onBehalf == true) Muted(stringResource(R.string.on_behalf_of, sos.name.ifBlank { "—" }))
        Muted(agoSec(message.row.createdAt))
        DeliveryLines(message, acknowledgedBy, cancelled)
        case.status?.takeIf { !cancelled }?.let { update ->
            val eta = update.etaMinMinutes?.let { " · " + stringResource(R.string.eta_range, it, update.etaMaxMinutes ?: it) } ?: ""
            Text(
                stateName(update.status) + eta + (case.statusBy?.let { " — $it" } ?: ""),
                style = MaterialTheme.typography.titleSmall,
            )
            if (update.note.isNotBlank()) Muted(update.note)
        }
        if (!case.closed && !message.expired()) {
            TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.cancel_request)) }
        }
    }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.cancel_request),
            body = stringResource(R.string.cancel_confirm),
            confirm = stringResource(R.string.cancel_request),
            onConfirm = { confirm = false; model.launch { model.repository.cancelSos(message.id) } },
            onDismiss = { confirm = false },
        )
    }
}

@Composable
fun AlertCard(
    model: RescueViewModel,
    item: ActiveAlert,
    compact: Boolean = false,
    acknowledgedBy: List<String> = emptyList(),
    onEdit: (() -> Unit)? = null,
    onShowMap: () -> Unit,
) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val speak = rememberSpeaker(settings.language)
    val alert = item.alert
    val source = stringResource(R.string.verified_official)
    val level = levelName(alert.level)
    Panel(tone = if (item.inForce) levelTone(alert.level) else null) {
        Wrap {
            StatusPill(level, if (item.inForce) levelTone(alert.level) else Tone.NEUTRAL)
            if (alert.kind == "EVACUATION") StatusPill(stringResource(R.string.evacuation_order), Tone.DANGER)
            if (alert.cancelled) StatusPill(stringResource(R.string.cancelled), Tone.NEUTRAL)
            else if (item.expired) StatusPill(stringResource(R.string.expired), Tone.NEUTRAL)
        }
        Text(alert.title, style = MaterialTheme.typography.titleMedium)
        Text(alert.body, maxLines = if (compact) 3 else Int.MAX_VALUE, style = MaterialTheme.typography.bodyLarge)
        if (alert.area.isNotBlank()) Muted(alert.area)
        if (!compact) PhotoPreview(alert.img)
        Muted("$source · ${item.message.row.verifiedName ?: ""} · ${agoSec(item.message.row.createdAt)} · r${alert.revision}")
        if (acknowledgedBy.isNotEmpty()) Muted(stringResource(R.string.acknowledged_by, acknowledgedBy.joinToString()))
        Wrap {
            TextButton(onClick = { speak("$level. ${alert.title}. ${alert.body}. ${alert.area}") }) {
                Text(stringResource(R.string.read_aloud))
            }
            if (alert.lat != null && alert.lon != null) {
                TextButton(onClick = { model.focusOn(Spot(alert.lat!!, alert.lon!!, alert.title)); onShowMap() }) {
                    Text(stringResource(R.string.show_on_map))
                }
            }
            onEdit?.let { TextButton(onClick = it) { Text(stringResource(R.string.update_or_cancel)) } }
        }
    }
}

/** A notice from a verified responder. It is labelled as a field update, never as an official order. */
@Composable
fun NoticeCard(
    model: RescueViewModel,
    notice: Notice,
    compact: Boolean = false,
    acknowledgedBy: List<String> = emptyList(),
    onEdit: (() -> Unit)? = null,
    onShowMap: () -> Unit,
) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val speak = rememberSpeaker(settings.language)
    val text = notice.text
    val row = notice.message.row
    val kind = noticeName(text.kind)
    Panel {
        Wrap {
            StatusPill(kind, if (text.kind == "EVACUATION") Tone.WARNING else Tone.INFO)
            if (text.cancelled) StatusPill(stringResource(R.string.cancelled), Tone.NEUTRAL)
            else if (notice.expired) StatusPill(stringResource(R.string.expired), Tone.NEUTRAL)
        }
        if (text.kind == "EVACUATION" && row.role < 2) {
            Text(
                stringResource(R.string.not_an_order), style = MaterialTheme.typography.titleSmall,
                color = LocalStatus.current.warning,
            )
        }
        Text(text.text, maxLines = if (compact) 4 else Int.MAX_VALUE, style = MaterialTheme.typography.bodyLarge)
        if (!compact) PhotoPreview(text.img)
        Muted(
            "${stringResource(R.string.verified_field)} · ${row.verifiedName.orEmpty()} · ${agoSec(row.createdAt)}",
        )
        if (row.own) DeliveryLines(notice.message, acknowledgedBy)
        else if (acknowledgedBy.isNotEmpty()) Muted(stringResource(R.string.acknowledged_by, acknowledgedBy.joinToString()))
        Wrap {
            TextButton(onClick = { speak("$kind. ${text.text}") }) { Text(stringResource(R.string.read_aloud)) }
            if (text.lat != null && text.lon != null) {
                TextButton(onClick = { model.focusOn(Spot(text.lat!!, text.lon!!, kind)); onShowMap() }) {
                    Text(stringResource(R.string.show_on_map))
                }
            }
            onEdit?.let { TextButton(onClick = it) { Text(stringResource(R.string.update_or_cancel)) } }
        }
    }
}
