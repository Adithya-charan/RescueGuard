package com.rescuegrid.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.FieldReport
import com.rescuegrid.ai.data.SendResult
import com.rescuegrid.ai.data.SosCase
import com.rescuegrid.mesh.ReportPayload
import com.rescuegrid.mesh.Role
import com.rescuegrid.mesh.SosPayload
import com.rescuegrid.mesh.StatusPayload
import com.rescuegrid.mesh.TextPayload

private fun nowSec() = System.currentTimeMillis() / 1000

/** Medical need and people who are trapped or injured come before everything else. */
private fun urgent(case: SosCase): Boolean =
    case.message.body(SosPayload.serializer())?.category in setOf("TRAPPED", "MEDICAL", "INJURED")

/** Not yet accepted first, then the urgent kinds, then the newest. A fixed rule, not a prediction. */
fun triage(cases: List<SosCase>): List<SosCase> = cases.sortedWith(
    compareBy<SosCase> { it.closed }
        .thenBy { it.status != null && it.status.status != "ASSIGNED" }
        .thenBy { !urgent(it) }
        .thenByDescending { it.message.row.createdAt },
)

/** Runs a send and reports what happened in the user's own words. */
@Composable
private fun rememberOutcome(): Pair<String?, (RescueViewModel, suspend () -> SendResult) -> Unit> {
    var outcome by remember { mutableStateOf<String?>(null) }
    val saved = stringResource(R.string.saved_will_travel)
    return outcome to { model, block ->
        outcome = null
        model.send({ result ->
            outcome = when (result) {
                is SendResult.Saved -> saved.also { model.repository.syncSoon() }
                is SendResult.Failed -> result.reason
                SendResult.NeedsPublicConsent -> null
            }
        }, block)
    }
}

// ---------------------------------------------------------------------- rescue team home

@Composable
fun RescueHomeScreen(model: RescueViewModel, nav: NavHostController) {
    val context = LocalContext.current
    val messages by model.messages.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val online by model.online.collectAsStateWithLifecycle()
    val radio by model.radio.collectAsStateWithLifecycle()
    val peers by model.peers.collectAsStateWithLifecycle()
    val sync by model.syncState.collectAsStateWithLifecycle()
    val mesh = rememberMeshControl()
    var askShare by remember { mutableStateOf(false) }
    val (outcome, send) = rememberOutcome()
    val positionText = stringResource(R.string.position_update)
    val noLocation = stringResource(R.string.location_not_found)
    var failure by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        model.loadEvents()
        model.loadWarnings()
        if (hasLocationPermission(context)) model.locate()
    }

    val share = rememberLocationAccess { granted ->
        if (granted) model.launch {
            val spot = model.locate()
            if (spot == null) failure = noLocation
            else send(model) { model.repository.sendTeam(positionText, spot.lat, spot.lon) }
        } else failure = noLocation
    }

    val cases = model.cases(messages)
    val open = cases.filter { !it.closed && !it.message.expired() }
    val mine = open.filter { it.team == model.teamName || it.statusBy == model.teamName }
    val linked = peers.map { it.nodeId ?: it.linkId }.distinct().size

    Screen(stringResource(R.string.rescue_team)) {
        Muted(model.teamName)
        StatGrid(
            listOf(
                Triple("${open.count { it.status == null }}", stringResource(R.string.new_requests), Tone.DANGER),
                Triple("${mine.size}", stringResource(R.string.my_missions), Tone.INFO),
                Triple("$linked", stringResource(R.string.linked_phones), if (linked > 0) Tone.SAFE else Tone.NEUTRAL),
                Triple(
                    "${Derived.waitingUpload(messages, settings.relayForOthers, nowSec())}",
                    stringResource(R.string.waiting_upload), Tone.WARNING,
                ),
            ),
        )
        Panel(tone = if (online || linked > 0) null else Tone.WARNING) {
            Text(
                stringResource(
                    when {
                        online -> R.string.status_online
                        linked > 0 -> R.string.status_mesh_only
                        else -> R.string.status_offline
                    },
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            Muted(stringResource(R.string.last_sync, ago(settings.lastSync)))
            if (sync.isNotBlank()) Muted(sync)
            Wrap {
                TextButton(onClick = { model.repository.syncSoon() }) { Text(stringResource(R.string.sync_now)) }
                if (!radio.running) TextButton(onClick = mesh.turnOn) { Text(stringResource(R.string.turn_on_mesh)) }
                TextButton(onClick = { nav.open(Routes.MESH) }) { Text(stringResource(R.string.nearby_phones)) }
            }
            mesh.problem?.let { Banner(it, Tone.DANGER) }
        }

        SectionTitle(stringResource(R.string.quick_actions))
        ActionGrid(
            listOf(
                Action(R.drawable.ic_medical, stringResource(R.string.nav_requests), Tone.DANGER) { nav.tab(Routes.QUEUE) },
                Action(R.drawable.ic_flag, stringResource(R.string.missions)) { nav.open(Routes.MISSIONS) },
                Action(R.drawable.ic_megaphone, stringResource(R.string.nav_broadcast)) { nav.open(Routes.NOTICES) },
                Action(R.drawable.ic_camera, stringResource(R.string.report_damage)) { nav.open(Routes.DAMAGE) },
                Action(R.drawable.ic_people, stringResource(R.string.community_sos)) { nav.open(Routes.COMMUNITY_SOS) },
                Action(R.drawable.ic_box, stringResource(R.string.supplies)) { nav.open(Routes.SUPPLIES) },
                Action(R.drawable.ic_route, stringResource(R.string.share_position)) { askShare = true },
                Action(R.drawable.ic_chat, stringResource(R.string.team_chat)) { nav.tab(Routes.TEAM) },
            ),
        )
        failure?.let { Banner(it, Tone.WARNING, onDismiss = { failure = null }) }
        outcome?.let { Banner(it) }

        val alerts = model.alerts(messages).filter { it.inForce }
        SectionTitle(stringResource(R.string.alerts_in_force))
        if (alerts.isEmpty()) Muted(stringResource(R.string.no_alerts))
        alerts.take(3).forEach { AlertCard(model, it, compact = true) { nav.tab(Routes.MAP) } }
        SecondaryButton(stringResource(R.string.emergency_call), onClick = { openDialer(context) })
    }

    if (askShare) {
        ConfirmDialog(
            title = stringResource(R.string.share_position),
            body = stringResource(R.string.share_position_body),
            confirm = stringResource(R.string.share),
            onConfirm = { askShare = false; share() },
            onDismiss = { askShare = false },
        )
    }
}

// ---------------------------------------------------------------------- help requests

@Composable
fun QueueScreen(model: RescueViewModel, role: Role, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val sync by model.syncState.collectAsStateWithLifecycle()
    var showClosed by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("*") }
    val locate = rememberLocationAccess { granted -> if (granted) model.launch { model.locate() } }

    val cases = triage(
        model.cases(messages)
            .filter { showClosed || (!it.closed && !it.message.expired()) }
            .filter { filter == "*" || it.message.body(SosPayload.serializer())?.category == filter },
    )

    Screen(stringResource(R.string.help_requests)) {
        Muted(stringResource(R.string.triage_note))
        Wrap {
            TextButton(onClick = { model.repository.syncSoon() }) { Text(stringResource(R.string.sync_now)) }
            TextButton(onClick = locate) { Text(stringResource(R.string.update_my_position)) }
        }
        if (sync.isNotBlank()) Muted(sync)
        Choices(listOf("*" to stringResource(R.string.all_kinds)) + options(SOS_CATEGORIES), filter, { filter = it })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.show_closed), Modifier.weight(1f))
            Switch(showClosed, { showClosed = it })
        }
        if (cases.isEmpty()) {
            EmptyState(R.drawable.ic_medical, stringResource(R.string.no_open_requests), stringResource(R.string.keep_mesh_on))
        }
        cases.forEach { CaseCard(model, it, role, onShowMap) }
    }
}

/** One help request with everything a team needs, and the buttons that move it forward. */
@Composable
fun CaseCard(model: RescueViewModel, case: SosCase, role: Role, onShowMap: () -> Unit) {
    val context = LocalContext.current
    val messages by model.messages.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    val message = case.message
    val sos = message.body(SosPayload.serializer())
    var open by rememberSaveable(message.id) { mutableStateOf(false) }
    var eta by rememberSaveable(message.id) { mutableStateOf("") }
    var note by rememberSaveable(message.id) { mutableStateOf("") }
    var rescued by rememberSaveable(message.id) { mutableIntStateOf(sos?.people ?: 1) }
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) } // status, assignee
    var assignMenu by remember { mutableStateOf(false) }
    val (outcome, send) = rememberOutcome()

    if (sos == null) {
        Panel {
            Text(stringResource(R.string.sos_other_team), style = MaterialTheme.typography.titleSmall)
            Muted("${stringResource(R.string.relaying_cannot_read)} ${agoSec(message.row.createdAt)}")
        }
        return
    }
    val expired = message.expired()
    val state = case.status?.status
    val stateLabel = state?.let { stateName(it) } ?: stringResource(if (expired) R.string.expired else R.string.state_new)
    val tone = when {
        case.closed -> Tone.NEUTRAL
        state == null && !expired -> Tone.DANGER
        else -> Tone.WARNING
    }

    Panel(onClick = { open = !open }, tone = if (state == null && !expired && urgent(case)) Tone.DANGER else null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            AppIcon(if (sos.category == "FOOD_WATER") R.drawable.ic_drop else R.drawable.ic_medical)
            Text(
                "${categoryName(sos.category)} · ${stringResource(R.string.people_n, sos.people)}",
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
            )
        }
        Wrap {
            StatusPill(stateLabel, tone)
            case.team?.let { StatusPill(it, Tone.INFO) }
            if (sos.onBehalf) StatusPill(stringResource(R.string.reported_by, sos.reporter.ifBlank { "—" }), Tone.NEUTRAL)
        }
        val distance = if (me != null && sos.lat != null && sos.lon != null) {
            " · " + stringResource(R.string.straight_line, "%.1f".format(distanceKm(me!!.lat, me!!.lon, sos.lat!!, sos.lon!!)))
        } else ""
        Muted(agoSec(message.row.createdAt) + distance)
        if (sos.landmark.isNotBlank()) Text(sos.landmark)
        if (!open) {
            TextButton(onClick = { open = true }) { Text(stringResource(R.string.details_and_actions)) }
            return@Panel
        }

        if (sos.note.isNotBlank()) Text(sos.note)
        if (sos.lat != null && sos.lon != null) {
            Muted("${coordinates(sos.lat!!, sos.lon!!)} (±${(sos.accuracyM ?: 0.0).toInt()} m)")
            sos.fixTime?.let { Muted(stringResource(R.string.position_taken, agoSec(it))) }
        } else Muted(stringResource(R.string.no_position))
        if (sos.name.isNotBlank() || sos.phone.isNotBlank()) {
            Muted("${sos.name} ${sos.phone} (${stringResource(R.string.unverified)})")
        }
        Muted(stringResource(if (message.row.encrypted) R.string.sent_encrypted else R.string.sent_open))
        Muted(stringResource(R.string.hops_left, message.row.hopsLeft))
        case.status?.note?.takeIf { it.isNotBlank() }?.let { Muted("${case.statusBy.orEmpty()}: $it") }

        Wrap {
            if (sos.lat != null && sos.lon != null) {
                TextButton(onClick = {
                    model.focusOn(Spot(sos.lat!!, sos.lon!!, sos.landmark, zoom = 15.0)); onShowMap()
                }) { Text(stringResource(R.string.show_on_map)) }
                TextButton(onClick = { openInMapsApp(context, sos.lat!!, sos.lon!!, sos.category) }) {
                    Text(stringResource(R.string.open_directions))
                }
            }
            if (sos.phone.isNotBlank()) {
                TextButton(onClick = { openDialer(context, sos.phone) }) { Text(stringResource(R.string.call)) }
            }
        }
        Muted(stringResource(R.string.directions_note))
        if (case.closed) {
            case.status?.rescued?.let { Muted(stringResource(R.string.rescued_n, it)) }
            return@Panel
        }

        if (role == Role.OFFICER) {
            val teams = model.repository.knownResponders().filter { it.role == Role.RESCUER }.map { it.name }.distinct()
            Box {
                SecondaryButton(stringResource(R.string.assign_team), onClick = { assignMenu = true }, enabled = teams.isNotEmpty())
                DropdownMenu(assignMenu, onDismissRequest = { assignMenu = false }) {
                    teams.forEach { team ->
                        DropdownMenuItem(text = { Text(team) }, onClick = { assignMenu = false; confirm = "ASSIGNED" to team })
                    }
                }
            }
            if (teams.isEmpty()) Muted(stringResource(R.string.no_teams))
        }
        Field(note, { note = it.take(200) }, stringResource(R.string.update_note), singleLine = false)
        Field(
            eta, { eta = it.filter(Char::isDigit).take(3) }, stringResource(R.string.eta_minutes),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        PrimaryButton(stringResource(R.string.accept), onClick = { confirm = "ACCEPTED" to "" })
        Wrap {
            TextButton(onClick = { confirm = "EN_ROUTE" to "" }) { Text(stringResource(R.string.state_en_route)) }
            TextButton(onClick = { confirm = "ON_SCENE" to "" }) { Text(stringResource(R.string.state_on_scene)) }
        }
        Stepper(rescued, { rescued = it }, stringResource(R.string.people_rescued), 0..99)
        SecondaryButton(stringResource(R.string.mark_rescued), onClick = { confirm = "RESOLVED" to "" }, icon = R.drawable.ic_shield)
        outcome?.let { Banner(it) }
        val acks = Derived.acknowledgedBy(messages, message.id)
        if (acks.isNotEmpty()) Muted(stringResource(R.string.acknowledged_by, acks.joinToString()))
    }

    confirm?.let { (code, assignee) ->
        val label = stateName(code)
        ConfirmDialog(
            title = label,
            body = stringResource(R.string.confirm_status, label + if (assignee.isNotBlank()) " · $assignee" else ""),
            confirm = stringResource(R.string.send),
            onConfirm = {
                confirm = null
                val minutes = eta.toIntOrNull().takeIf { code == "ACCEPTED" || code == "EN_ROUTE" }
                send(model) {
                    model.repository.sendStatus(
                        StatusPayload(
                            message.id, code, note.trim(), minutes, minutes?.let { m -> m + m / 2 },
                            assignee = assignee, rescued = rescued.takeIf { code == "RESOLVED" },
                        ),
                    )
                }
            },
            onDismiss = { confirm = null },
        )
    }
}

// ---------------------------------------------------------------------- missions

@Composable
fun MissionsScreen(model: RescueViewModel, role: Role, onBack: () -> Unit, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    var need by rememberSaveable { mutableStateOf("") }
    var quantity by rememberSaveable { mutableIntStateOf(1) }
    val (outcome, send) = rememberOutcome()

    val all = model.cases(messages)
    val missions = all.filter {
        if (role == Role.OFFICER) it.team != null else it.team == model.teamName || it.statusBy == model.teamName
    }
    val rescued = missions.sumOf { it.status?.rescued ?: 0 }

    Screen(stringResource(R.string.missions), onBack) {
        Muted(stringResource(R.string.missions_summary, missions.count { !it.closed }, rescued))
        if (missions.isEmpty()) EmptyState(R.drawable.ic_flag, stringResource(R.string.no_missions))
        listOf("ASSIGNED", "ACCEPTED", "EN_ROUTE", "ON_SCENE", "RESOLVED").forEach { state ->
            val group = missions.filter { it.status?.status == state }
            if (group.isNotEmpty()) {
                SectionTitle("${stateName(state)} (${group.size})")
                group.forEach { CaseCard(model, it, role, onShowMap) }
            }
        }

        SectionTitle(stringResource(R.string.request_resources))
        Field(need, { need = it.take(200) }, stringResource(R.string.what_needed), singleLine = false)
        Stepper(quantity, { quantity = it }, stringResource(R.string.quantity), 1..999)
        PrimaryButton(
            stringResource(R.string.send_request), enabled = need.isNotBlank(),
            onClick = {
                val spot = me
                send(model) {
                    model.repository.sendReport(ReportPayload(REPORT_REQUEST, need.trim(), spot?.lat, spot?.lon, people = quantity))
                }
                need = ""
            },
        )
        outcome?.let { Banner(it) }
    }
}

// ---------------------------------------------------------------------- team chat

@Composable
fun TeamScreen(model: RescueViewModel, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val entries = Derived.team(messages)
    val known = remember(messages.size) { model.repository.knownResponders().size }
    val newest = entries.filter { !it.first.row.own }.maxOfOrNull { it.first.row.createdAt } ?: 0

    LaunchedEffect(newest) { if (newest > settings.seenTeam) model.repository.prefs.markSeen("seenTeam", newest) }

    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            Box(Modifier.padding(horizontal = Space.l)) { ScreenTitle(stringResource(R.string.team_chat)) }
            ChatPane(
                model, messages, entries,
                notice = if (known == 0) stringResource(R.string.no_team_keys)
                else stringResource(R.string.team_encrypted, known),
                noticeTone = if (known == 0) Tone.WARNING else Tone.SAFE,
                placeholder = stringResource(R.string.write_message), emptyText = stringResource(R.string.no_team_chat),
                onShowMap = onShowMap,
            ) { text, lat, lon, images -> model.repository.sendTeam(text, lat, lon, images) }
        }
    }
}

// ---------------------------------------------------------------------- broadcasting

@Composable
fun NoticesScreen(model: RescueViewModel, role: Role, nav: NavHostController, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val alerts = model.alerts(messages)
    val notices = model.notices(messages)

    Screen(stringResource(R.string.nav_broadcast)) {
        if (role == Role.OFFICER) {
            EmergencyButton(
                stringResource(R.string.new_official_alert),
                onClick = { model.editingAlert = null; nav.open(Routes.ALERT_COMPOSE) }, icon = R.drawable.ic_megaphone,
            )
        }
        PrimaryButton(
            stringResource(R.string.new_notice),
            onClick = { model.editingNotice = null; nav.open(Routes.NOTICE_COMPOSE) }, icon = R.drawable.ic_chat,
        )
        Muted(stringResource(R.string.ack_note))

        if (alerts.isNotEmpty()) SectionTitle(stringResource(R.string.official_alerts))
        alerts.forEach { item ->
            AlertCard(
                model, item,
                acknowledgedBy = Derived.acknowledgedBy(messages, item.message.id),
                onEdit = if (role == Role.OFFICER && !item.alert.cancelled) {
                    { model.editingAlert = item; nav.open(Routes.ALERT_COMPOSE) }
                } else null,
                onShowMap = onShowMap,
            )
        }
        SectionTitle(stringResource(R.string.field_notices))
        if (notices.isEmpty()) Muted(stringResource(R.string.no_updates))
        notices.forEach { notice ->
            NoticeCard(
                model, notice,
                acknowledgedBy = Derived.acknowledgedBy(messages, notice.message.id),
                onEdit = if (notice.message.row.own && notice.inForce) {
                    { model.editingNotice = notice; nav.open(Routes.NOTICE_COMPOSE) }
                } else null,
                onShowMap = onShowMap,
            )
        }
    }
}

@Composable
fun NoticeComposer(model: RescueViewModel, onBack: () -> Unit) {
    val editing = remember { model.editingNotice }
    val old = editing?.text
    var kind by rememberSaveable { mutableStateOf(old?.kind?.ifBlank { "GENERAL" } ?: "GENERAL") }
    var text by rememberSaveable { mutableStateOf(old?.text ?: "") }
    var hours by rememberSaveable { mutableIntStateOf(12) }
    var place by remember { mutableStateOf(old?.lat?.let { Spot(it, old.lon ?: 0.0) }) }
    var photo by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirm by remember { mutableStateOf<Boolean?>(null) } // true: cancel the notice
    var failure by remember { mutableStateOf<String?>(null) }
    val photos = rememberPhotoSource { photo = it }
    val templates = mapOf(
        "ETA" to stringResource(R.string.tmpl_eta),
        "LOCATION" to stringResource(R.string.tmpl_location),
        "SUPPLY" to stringResource(R.string.tmpl_supply),
        "MEDICAL" to stringResource(R.string.tmpl_medical),
        "DURATION" to stringResource(R.string.tmpl_duration),
        "EVACUATION" to stringResource(R.string.tmpl_evacuation),
    )
    val noLocation = stringResource(R.string.location_not_found)
    val locate = rememberLocationAccess { granted ->
        if (granted) model.launch {
            place = model.locate()
            if (place == null) failure = noLocation
        } else failure = noLocation
    }

    fun publish(cancelled: Boolean) {
        val notice = TextPayload(
            text = text.trim(), from = model.teamName, kind = kind, lat = place?.lat, lon = place?.lon,
            img = if (photo.isEmpty()) old?.img.orEmpty() else "",
            ref = editing?.key ?: "", revision = (old?.revision ?: 0) + 1, cancelled = cancelled,
        )
        model.send({ result ->
            if (result is SendResult.Saved) {
                model.repository.syncSoon()
                onBack()
            } else failure = (result as? SendResult.Failed)?.reason
        }) { model.repository.sendNotice(notice, hours, photo) }
    }

    Screen(stringResource(if (editing == null) R.string.new_notice else R.string.update_notice), onBack) {
        Choices(options(NOTICE_KINDS), kind, { kind = it })
        if (kind == "EVACUATION") Banner(stringResource(R.string.not_an_order), Tone.WARNING)
        templates[kind]?.let { template ->
            TextButton(onClick = { text = template }) { Text(stringResource(R.string.use_template)) }
        }
        Field(text, { text = it.take(300) }, stringResource(R.string.write_message), singleLine = false, minLines = 3)
        Panel {
            Muted(place?.let { coordinates(it.lat, it.lon) } ?: stringResource(R.string.location_not_attached))
            Wrap {
                TextButton(onClick = locate) { Text(stringResource(R.string.attach_location)) }
                if (place != null) TextButton(onClick = { place = null }) { Text(stringResource(R.string.remove_location)) }
                TextButton(onClick = photos.camera) { Text(stringResource(R.string.take_photo)) }
                TextButton(onClick = photos.gallery) { Text(stringResource(R.string.choose_photo)) }
            }
            PhotoPreview(photo.firstOrNull() ?: old?.img.orEmpty())
        }
        Stepper(hours, { hours = it }, stringResource(R.string.valid_hours), 1..72)
        failure?.let { Banner(it, Tone.DANGER) }
        PrimaryButton(stringResource(R.string.review_and_send), enabled = text.isNotBlank(), onClick = { confirm = false })
        if (editing != null) SecondaryButton(stringResource(R.string.cancel_notice), onClick = { confirm = true })
        Muted(stringResource(R.string.ack_note))
    }

    confirm?.let { cancelling ->
        ConfirmDialog(
            title = stringResource(if (cancelling) R.string.cancel_notice else R.string.review_and_send),
            body = "$text\n\n${stringResource(R.string.signed_notice)}",
            confirm = stringResource(R.string.send),
            onConfirm = { confirm = null; publish(cancelling) },
            onDismiss = { confirm = null },
        )
    }
}

// ---------------------------------------------------------------------- damage reporting

@Composable
fun DamageReportScreen(model: RescueViewModel, onBack: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    var kind by rememberSaveable { mutableStateOf(REPORT_KINDS.first().first) }
    var note by rememberSaveable { mutableStateOf("") }
    var people by rememberSaveable { mutableIntStateOf(0) }
    var photo by remember { mutableStateOf<List<String>>(emptyList()) }
    val photos = rememberPhotoSource { photo = it }
    val (outcome, send) = rememberOutcome()
    val locate = rememberLocationAccess { granted -> if (granted) model.launch { model.locate() } }
    LaunchedEffect(Unit) { locate() }

    Screen(stringResource(R.string.report_damage), onBack) {
        Choices(options(REPORT_KINDS), kind, { kind = it })
        Panel {
            Wrap {
                TextButton(onClick = photos.camera) { Text(stringResource(R.string.take_photo)) }
                TextButton(onClick = photos.gallery) { Text(stringResource(R.string.choose_photo)) }
                if (photo.isNotEmpty()) TextButton(onClick = { photo = emptyList() }) { Text(stringResource(R.string.remove_photo)) }
            }
            PhotoPreview(photo.firstOrNull().orEmpty())
            Muted(me?.let { "${coordinates(it.lat, it.lon)} (±${it.accuracyM?.toInt() ?: 0} m)" } ?: stringResource(R.string.location_unknown))
            TextButton(onClick = locate) { Text(stringResource(R.string.update_my_position)) }
        }
        Field(note, { note = it.take(240) }, stringResource(R.string.what_you_see), singleLine = false)
        Stepper(people, { people = it }, stringResource(R.string.people_affected), 0..999)
        Muted(stringResource(R.string.no_photo_ai))
        if (model.repository.knownResponders().isEmpty()) Banner(stringResource(R.string.report_open_note), Tone.WARNING)
        PrimaryButton(
            stringResource(R.string.submit_report), enabled = note.isNotBlank() || photo.isNotEmpty(),
            onClick = {
                val spot = me
                val payload = ReportPayload(kind, note.trim(), spot?.lat, spot?.lon, people = people.takeIf { it > 0 })
                send(model) { model.repository.sendReport(payload, photo) }
                note = ""
                photo = emptyList()
                people = 0
            },
        )
        outcome?.let { Banner(it) }

        val mine = Derived.reports(messages).filter { it.message.row.own && it.report.category !in SUPPLY_CATEGORIES }
        if (mine.isNotEmpty()) SectionTitle(stringResource(R.string.my_reports))
        mine.take(10).forEach { ReportCard(model, it, verify = false, onShowMap = null) }
    }
}

private val SUPPLY_CATEGORIES = setOf(REPORT_STOCK, REPORT_REQUEST, REPORT_SHELTER)

@Composable
private fun ReportCard(model: RescueViewModel, item: FieldReport, verify: Boolean, onShowMap: (() -> Unit)?) {
    val report = item.report
    val (outcome, send) = rememberOutcome()
    var confirm by remember { mutableStateOf<String?>(null) }
    Panel {
        Wrap {
            StatusPill(reportName(report.category), Tone.INFO)
            StatusPill(
                item.state?.let { stateName(it) } ?: stringResource(R.string.unverified_report),
                if (item.state == "VERIFIED") Tone.SAFE else Tone.WARNING,
            )
        }
        if (report.note.isNotBlank()) Text(report.note)
        report.people?.let { Muted(stringResource(R.string.people_n, it)) }
        PhotoPreview(report.img)
        Muted(
            listOf(item.message.row.verifiedName ?: stringResource(R.string.unverified), agoSec(item.message.row.createdAt))
                .joinToString(" · "),
        )
        item.stateBy?.let { Muted(it) }
        Wrap {
            if (onShowMap != null && report.lat != null && report.lon != null) {
                TextButton(onClick = { model.focusOn(Spot(report.lat!!, report.lon!!, zoom = 15.0)); onShowMap() }) {
                    Text(stringResource(R.string.show_on_map))
                }
            }
            if (verify && item.state == null) {
                TextButton(onClick = { confirm = "VERIFIED" }) { Text(stringResource(R.string.confirm_report)) }
                TextButton(onClick = { confirm = "NOT_CONFIRMED" }) { Text(stringResource(R.string.state_not_confirmed)) }
            }
        }
        outcome?.let { Banner(it) }
    }
    confirm?.let { code ->
        val label = stateName(code)
        ConfirmDialog(
            title = label,
            body = stringResource(R.string.confirm_status, label),
            confirm = stringResource(R.string.send),
            onConfirm = { confirm = null; send(model) { model.repository.sendStatus(StatusPayload(item.message.id, code)) } },
            onDismiss = { confirm = null },
        )
    }
}

@Composable
fun ReportsScreen(model: RescueViewModel, role: Role, onBack: () -> Unit, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    var onlyUnverified by rememberSaveable { mutableStateOf(false) }
    val reports = Derived.reports(messages)
        .filter { it.report.category !in SUPPLY_CATEGORIES }
        .filter { !onlyUnverified || it.state == null }

    Screen(stringResource(R.string.damage_reports), onBack) {
        Muted(stringResource(R.string.verify_note))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.only_unverified), Modifier.weight(1f))
            Switch(onlyUnverified, { onlyUnverified = it })
        }
        if (reports.isEmpty()) EmptyState(R.drawable.ic_camera, stringResource(R.string.no_reports))
        reports.forEach { ReportCard(model, it, verify = role != Role.CITIZEN, onShowMap = onShowMap) }
    }
}

// ---------------------------------------------------------------------- food, water, medical and shelter supplies

@Composable
fun SuppliesScreen(model: RescueViewModel, role: Role, nav: NavHostController, onBack: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    val notices = model.notices(messages).filter { it.inForce && (it.text.kind == "SUPPLY" || it.text.kind == "MEDICAL") }
    val (outcome, send) = rememberOutcome()
    var item by rememberSaveable { mutableStateOf("") }
    var quantity by rememberSaveable { mutableIntStateOf(1) }
    var shelter by rememberSaveable { mutableStateOf("") }
    var occupancy by rememberSaveable { mutableStateOf("") }
    var capacity by rememberSaveable { mutableStateOf("") }
    val number = KeyboardOptions(keyboardType = KeyboardType.Number)

    Screen(stringResource(R.string.supplies), onBack) {
        SectionTitle(stringResource(R.string.distribution_points))
        if (notices.isEmpty()) Muted(stringResource(R.string.no_supply_notices))
        notices.forEach { NoticeCard(model, it, onShowMap = { nav.tab(Routes.MAP) }) }

        if (role == Role.CITIZEN) {
            EmergencyButton(
                stringResource(R.string.ask_food_water),
                onClick = { model.sosCategory = "FOOD_WATER"; nav.open(Routes.SOS) }, icon = R.drawable.ic_drop,
            )
            SecondaryButton(stringResource(R.string.shelters), onClick = { nav.open(Routes.SHELTERS) }, icon = R.drawable.ic_shelter)
            return@Screen
        }

        PrimaryButton(
            stringResource(R.string.announce_distribution),
            onClick = { model.editingNotice = null; nav.open(Routes.NOTICE_COMPOSE) }, icon = R.drawable.ic_megaphone,
        )

        SectionTitle(stringResource(R.string.stock_and_vehicles))
        Field(item, { item = it.take(200) }, stringResource(R.string.item_or_vehicle), singleLine = false)
        Stepper(quantity, { quantity = it }, stringResource(R.string.quantity), 1..999)
        Wrap {
            fun submit(category: String) {
                val spot = me
                val payload = ReportPayload(category, item.trim(), spot?.lat, spot?.lon, people = quantity)
                send(model) { model.repository.sendReport(payload) }
                item = ""
            }
            TextButton(enabled = item.isNotBlank(), onClick = { submit(REPORT_STOCK) }) { Text(stringResource(R.string.report_stock)) }
            TextButton(enabled = item.isNotBlank(), onClick = { submit(REPORT_REQUEST) }) { Text(stringResource(R.string.send_request)) }
        }

        SectionTitle(stringResource(R.string.shelter_occupancy))
        Field(shelter, { shelter = it.take(80) }, stringResource(R.string.shelter_name))
        Field(occupancy, { occupancy = it.filter(Char::isDigit).take(5) }, stringResource(R.string.people_inside), keyboardOptions = number)
        Field(capacity, { capacity = it.filter(Char::isDigit).take(5) }, stringResource(R.string.shelter_capacity), keyboardOptions = number)
        PrimaryButton(
            stringResource(R.string.submit_report), enabled = shelter.isNotBlank() && occupancy.isNotBlank(),
            onClick = {
                val spot = me
                val payload = ReportPayload(
                    REPORT_SHELTER, shelter.trim(), spot?.lat, spot?.lon,
                    people = occupancy.toIntOrNull(), capacity = capacity.toIntOrNull(),
                )
                send(model) { model.repository.sendReport(payload) }
                occupancy = ""
            },
        )
        outcome?.let { Banner(it) }

        val reports = Derived.reports(messages)
        val requests = reports.filter { it.report.category == REPORT_REQUEST }
        SectionTitle(stringResource(R.string.resource_requests))
        if (requests.isEmpty()) Muted(stringResource(R.string.none_received))
        requests.take(20).forEach { request ->
            Panel {
                Text("${request.report.people ?: ""} × ${request.report.note}", style = MaterialTheme.typography.titleSmall)
                Muted("${request.message.row.verifiedName.orEmpty()} · ${agoSec(request.message.row.createdAt)}")
                if (request.state == "FULFILLED") StatusPill(stateName("FULFILLED"), Tone.SAFE)
                else if (role == Role.OFFICER) {
                    TextButton(onClick = {
                        send(model) { model.repository.sendStatus(StatusPayload(request.message.id, "FULFILLED")) }
                    }) { Text(stringResource(R.string.mark_fulfilled)) }
                }
            }
        }
        val stock = reports.filter { it.report.category == REPORT_STOCK }
        SectionTitle(stringResource(R.string.reported_stock))
        if (stock.isEmpty()) Muted(stringResource(R.string.none_received))
        stock.take(20).forEach {
            Muted("${it.report.people ?: ""} × ${it.report.note} · ${it.message.row.verifiedName.orEmpty()} · ${agoSec(it.message.row.createdAt)}")
        }
        val shelters = latestShelters(reports)
        SectionTitle(stringResource(R.string.shelter_occupancy))
        if (shelters.isEmpty()) Muted(stringResource(R.string.none_received))
        shelters.forEach {
            Muted(
                "${it.report.note}: ${it.report.people ?: "?"} / ${it.report.capacity ?: "?"} · ${agoSec(it.message.row.createdAt)}",
            )
        }
    }
}

/** The newest occupancy report for each shelter name. */
fun latestShelters(reports: List<FieldReport>): List<FieldReport> =
    reports.filter { it.report.category == REPORT_SHELTER }
        .groupBy { it.report.note.trim().lowercase() }
        .map { (_, all) -> all.maxBy { it.message.row.createdAt } }
        .sortedBy { it.report.note }
