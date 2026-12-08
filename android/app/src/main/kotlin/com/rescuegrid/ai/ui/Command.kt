package com.rescuegrid.ai.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.Analytics
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.RiskAssessment
import com.rescuegrid.ai.data.SendResult
import com.rescuegrid.ai.data.inForce
import com.rescuegrid.mesh.AlertPayload
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.Role
import com.rescuegrid.mesh.SosPayload
import java.util.UUID

/** An alert area with nothing heard from inside it for this long is worth a look. */
private const val QUIET_SEC = 3 * 3600L

private fun nowSec() = System.currentTimeMillis() / 1000

// ---------------------------------------------------------------------- dashboard

/** Tablet: figures beside the live map. Phone: figures, with the map one tap away. */
@Composable
fun CommandScreen(model: RescueViewModel, nav: NavHostController) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 720.dp) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.width(360.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Space.m),
                    verticalArrangement = Arrangement.spacedBy(Space.m),
                ) { Dashboard(model, nav, showMapButton = false) }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) { MapScreen(model, Role.OFFICER, nav) }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l),
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) { Dashboard(model, nav, showMapButton = true) }
        }
    }
}

@Composable
private fun Dashboard(model: RescueViewModel, nav: NavHostController, showMapButton: Boolean) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val online by model.online.collectAsStateWithLifecycle()
    val peers by model.peers.collectAsStateWithLifecycle()
    val sync by model.syncState.collectAsStateWithLifecycle()
    val warnings by model.warnings.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.loadEvents(); model.loadWarnings() }

    val alerts = model.alerts(messages).filter { it.inForce }
    val cases = model.cases(messages)
    val open = cases.filter { !it.closed && !it.message.expired() }
    val reports = Derived.reports(messages)
    val shelters = latestShelters(reports)
    val teams = model.repository.knownResponders().filter { it.role == Role.RESCUER }.map { it.name }.distinct()
    val busy = open.mapNotNull { it.team }.toSet()
    val people = open.sumOf { it.message.body(SosPayload.serializer())?.people ?: 0 }
    val rescued = cases.sumOf { it.status?.rescued ?: 0 }
    val inside = shelters.sumOf { it.report.people ?: 0 }
    val room = shelters.sumOf { it.report.capacity ?: 0 }

    ScreenTitle(stringResource(R.string.command_centre))
    Muted(
        stringResource(R.string.figures_note) + " " + stringResource(R.string.last_sync, ago(settings.lastSync)),
    )
    Wrap {
        StatusPill(stringResource(if (online) R.string.online else R.string.offline), if (online) Tone.SAFE else Tone.WARNING)
        StatusPill(
            stringResource(R.string.mesh_peers, peers.map { it.nodeId ?: it.linkId }.distinct().size), Tone.NEUTRAL,
        )
        TextButton(onClick = { model.repository.syncSoon() }) { Text(stringResource(R.string.sync_now)) }
    }
    if (sync.isNotBlank()) Muted(sync)

    StatGrid(
        listOf(
            Triple("${alerts.size}", stringResource(R.string.alerts_in_force), if (alerts.isEmpty()) Tone.NEUTRAL else Tone.WARNING),
            Triple("${open.count { it.status == null }}", stringResource(R.string.pending_sos), Tone.DANGER),
            Triple("${open.count { it.status != null }}", stringResource(R.string.active_missions), Tone.INFO),
            Triple("${teams.count { it !in busy }} / ${teams.size}", stringResource(R.string.teams_free), Tone.NEUTRAL),
            Triple("$people", stringResource(R.string.people_waiting), Tone.WARNING),
            Triple("$rescued", stringResource(R.string.people_rescued), Tone.SAFE),
            Triple(
                if (shelters.isEmpty()) "—" else "$inside / ${if (room > 0) room else "?"}",
                stringResource(R.string.shelter_occupancy), Tone.NEUTRAL,
            ),
            Triple(
                "${reports.count { it.state == null && it.report.category !in setOf(REPORT_STOCK, REPORT_REQUEST, REPORT_SHELTER) }}",
                stringResource(R.string.reports_to_verify), Tone.WARNING,
            ),
        ),
    )
    Muted(stringResource(R.string.unaccounted_note))

    EmergencyButton(
        stringResource(R.string.new_official_alert),
        onClick = { model.editingAlert = null; nav.open(Routes.ALERT_COMPOSE) }, icon = R.drawable.ic_megaphone,
    )
    ActionGrid(
        buildList {
            add(Action(R.drawable.ic_medical, stringResource(R.string.nav_requests)) { nav.tab(Routes.QUEUE) })
            add(Action(R.drawable.ic_people, stringResource(R.string.teams_and_missions)) { nav.open(Routes.TEAMS) })
            add(Action(R.drawable.ic_megaphone, stringResource(R.string.nav_broadcast)) { nav.tab(Routes.NOTICES) })
            add(Action(R.drawable.ic_camera, stringResource(R.string.damage_reports)) { nav.open(Routes.REPORTS) })
            add(Action(R.drawable.ic_box, stringResource(R.string.supplies)) { nav.open(Routes.SUPPLIES) })
            add(Action(R.drawable.ic_cloud, stringResource(R.string.forecast)) { nav.open(Routes.WEATHER) })
            add(Action(R.drawable.ic_stats, stringResource(R.string.analytics)) { nav.open(Routes.ANALYTICS) })
            if (showMapButton) add(Action(R.drawable.ic_route, stringResource(R.string.nav_map)) { nav.tab(Routes.MAP) })
        },
    )

    // Silence is information: an area under alert from which nothing at all has arrived.
    val quiet = alerts.filter { item ->
        val lat = item.alert.lat ?: return@filter false
        val lon = item.alert.lon ?: return@filter false
        val radius = item.alert.radiusKm ?: 1.0
        val since = nowSec() - QUIET_SEC
        val heard = open.any { case ->
            val sos = case.message.body(SosPayload.serializer())
            case.message.row.createdAt >= since && sos?.lat != null && sos.lon != null &&
                RiskAssessment.distanceKm(lat, lon, sos.lat!!, sos.lon!!) <= radius
        } || reports.any {
            it.message.row.createdAt >= since && it.report.lat != null && it.report.lon != null &&
                RiskAssessment.distanceKm(lat, lon, it.report.lat!!, it.report.lon!!) <= radius
        }
        !heard && item.message.row.createdAt < since
    }
    SectionTitle(stringResource(R.string.quiet_areas))
    Muted(stringResource(R.string.quiet_areas_note))
    if (quiet.isEmpty()) Muted(stringResource(R.string.none_now))
    quiet.forEach { item ->
        Panel(tone = Tone.WARNING, onClick = {
            model.focusOn(Spot(item.alert.lat!!, item.alert.lon!!, item.alert.title))
            nav.tab(Routes.MAP)
        }) {
            Text(item.alert.area.ifBlank { item.alert.title }, style = MaterialTheme.typography.titleSmall)
            Muted(stringResource(R.string.nothing_heard))
        }
    }

    SectionTitle(stringResource(R.string.public_data))
    val now = System.currentTimeMillis()
    Muted(
        stringResource(
            R.string.official_count, warnings.value?.warnings.orEmpty().count { it.inForce(now) }, ago(warnings.fetchedAt),
        ),
    )
    Muted(stringResource(R.string.feed_count, events.value?.events?.size ?: 0, ago(events.fetchedAt)))
    TextButton(onClick = { nav.open(Routes.EVENTS) }) { Text(stringResource(R.string.world_events)) }
}

// ---------------------------------------------------------------------- official alerts

@Composable
fun AlertComposer(model: RescueViewModel, onBack: () -> Unit) {
    val editing = remember { model.editingAlert }
    val old = editing?.alert
    var title by rememberSaveable { mutableStateOf(old?.title ?: "") }
    var body by rememberSaveable { mutableStateOf(old?.body ?: "") }
    var level by rememberSaveable { mutableStateOf(old?.level ?: "WARNING") }
    var evacuation by rememberSaveable { mutableStateOf(old?.kind == "EVACUATION") }
    var area by rememberSaveable { mutableStateOf(old?.area ?: "") }
    var place by remember { mutableStateOf(old?.lat?.let { Spot(it, old.lon ?: 0.0) }) }
    var radius by rememberSaveable { mutableStateOf(old?.radiusKm?.toString() ?: "2") }
    var hours by rememberSaveable { mutableIntStateOf(12) }
    var photo by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirm by remember { mutableStateOf<Boolean?>(null) } // true: cancel the alert
    var failure by remember { mutableStateOf<String?>(null) }
    val photos = rememberPhotoSource { photo = it }
    val notSent = stringResource(R.string.not_sent)

    fun publish(cancelled: Boolean) {
        val alert = AlertPayload(
            alertId = old?.alertId ?: UUID.randomUUID().toString().take(12),
            revision = (old?.revision ?: 0) + 1, cancelled = cancelled,
            title = title.trim(), body = body.trim(), level = level, area = area.trim(),
            lat = place?.lat, lon = place?.lon, radiusKm = radius.toDoubleOrNull()?.takeIf { place != null },
            kind = if (evacuation) "EVACUATION" else "",
            img = if (photo.isEmpty()) old?.img.orEmpty() else "",
        )
        model.send({ result ->
            if (result is SendResult.Saved) {
                model.repository.syncSoon()
                onBack()
            } else failure = (result as? SendResult.Failed)?.reason ?: notSent
        }) { model.repository.sendAlert(alert, hours, photo) }
    }

    Screen(
        if (old == null) stringResource(R.string.new_official_alert) else stringResource(R.string.update_alert, old.revision + 1),
        onBack,
    ) {
        Choices(options(ALERT_LEVELS), level, { level = it })
        Choices(
            listOf(false to stringResource(R.string.alert_general), true to stringResource(R.string.evacuation_order)),
            evacuation, { evacuation = it },
        )
        if (evacuation) Banner(stringResource(R.string.evacuation_note), Tone.WARNING)
        Field(title, { title = it.take(80) }, stringResource(R.string.alert_title))
        Field(body, { body = it.take(600) }, stringResource(R.string.alert_body), singleLine = false, minLines = 3)
        Field(area, { area = it.take(120) }, stringResource(R.string.area_name))
        Panel {
            Text(stringResource(R.string.affected_centre), style = MaterialTheme.typography.titleSmall)
            Muted(place?.let { "${coordinates(it.lat, it.lon)} ${it.label}" } ?: stringResource(R.string.not_set))
            PlacePicker(model) { place = it }
            Field(
                radius, { radius = it.filter { c -> c.isDigit() || c == '.' }.take(6) }, stringResource(R.string.radius_km),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            Muted(stringResource(R.string.circle_note))
        }
        Panel {
            Wrap {
                TextButton(onClick = photos.camera) { Text(stringResource(R.string.take_photo)) }
                TextButton(onClick = photos.gallery) { Text(stringResource(R.string.choose_photo)) }
                if (photo.isNotEmpty()) TextButton(onClick = { photo = emptyList() }) { Text(stringResource(R.string.remove_photo)) }
            }
            PhotoPreview(photo.firstOrNull() ?: old?.img.orEmpty())
        }
        Stepper(hours, { hours = it }, stringResource(R.string.valid_hours), 1..72)
        failure?.let { Banner(it, Tone.DANGER) }
        EmergencyButton(
            stringResource(R.string.review_and_send), onClick = { confirm = false },
            enabled = title.isNotBlank() && body.isNotBlank(),
        )
        if (old != null && !old.cancelled) {
            SecondaryButton(stringResource(R.string.cancel_alert), onClick = { confirm = true })
        }
    }

    confirm?.let { cancelling ->
        ConfirmDialog(
            title = if (cancelling) stringResource(R.string.cancel_alert)
            else stringResource(R.string.issue_alert, levelName(level)),
            body = "$title\n\n$body\n\n${stringResource(R.string.signed_alert)}",
            confirm = stringResource(R.string.send),
            onConfirm = { confirm = null; publish(cancelling) },
            onDismiss = { confirm = null },
        )
    }
}

// ---------------------------------------------------------------------- teams

@Composable
fun TeamsScreen(model: RescueViewModel, onBack: () -> Unit, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val teams = model.repository.knownResponders().filter { it.role == Role.RESCUER }.distinctBy { it.name }
    val cases = model.cases(messages)
    val shared = Derived.team(messages).filter { it.second.lat != null && it.second.lon != null && !it.first.row.own }

    Screen(stringResource(R.string.teams_and_missions), onBack) {
        Muted(stringResource(R.string.teams_note))
        if (teams.isEmpty()) EmptyState(R.drawable.ic_people, stringResource(R.string.no_teams), stringResource(R.string.add_team_help))
        teams.forEach { team ->
            val active = cases.filter { !it.closed && it.team == team.name }
            val last = shared.filter { it.first.row.verifiedName == team.name }.maxByOrNull { it.first.row.createdAt }
            Panel {
                Text(team.name, style = MaterialTheme.typography.titleMedium)
                Muted(stringResource(R.string.valid_until, android.text.format.DateFormat.getDateFormat(LocalContext.current)
                    .format(java.util.Date(team.notAfter * 1000))))
                Muted(stringResource(R.string.active_n, active.size, cases.sumOf { c -> if (c.team == team.name) c.status?.rescued ?: 0 else 0 }))
                if (last != null) {
                    TextButton(onClick = {
                        model.focusOn(Spot(last.second.lat!!, last.second.lon!!, team.name, zoom = 14.0))
                        onShowMap()
                    }) { Text(stringResource(R.string.last_shared_position, agoSec(last.first.row.createdAt))) }
                } else Muted(stringResource(R.string.no_shared_position))
            }
        }

        val unassigned = triage(cases.filter { !it.closed && !it.message.expired() && it.team == null })
        SectionTitle(stringResource(R.string.unassigned_requests, unassigned.size))
        unassigned.forEach { CaseCard(model, it, Role.OFFICER, onShowMap) }
    }
}

// ---------------------------------------------------------------------- analytics

@Composable
fun AnalyticsScreen(model: RescueViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val messages by model.messages.collectAsStateWithLifecycle()
    val cases = model.cases(messages)
    val summary = Analytics.summarise(cases, Derived.reports(messages))
    val alertCount = messages.count { it.type == MsgType.ALERT }

    Screen(stringResource(R.string.analytics), onBack) {
        Banner(stringResource(R.string.analytics_scope), Tone.INFO)
        StatGrid(
            listOf(
                Triple("${cases.size}", stringResource(R.string.requests_total), Tone.NEUTRAL),
                Triple("${cases.count { it.status?.status == "RESOLVED" }}", stringResource(R.string.state_resolved), Tone.SAFE),
                Triple("${summary.rescued}", stringResource(R.string.people_rescued), Tone.SAFE),
                Triple(
                    summary.medianResponseSec?.let { stringResource(R.string.minutes_n, (it / 60).toInt()) } ?: "—",
                    stringResource(R.string.median_response), Tone.INFO,
                ),
                Triple("$alertCount", stringResource(R.string.alert_messages), Tone.NEUTRAL),
                Triple("${Derived.reports(messages).size}", stringResource(R.string.reports_total), Tone.NEUTRAL),
            ),
        )
        SectionTitle(stringResource(R.string.by_need))
        if (summary.byCategory.isEmpty()) Muted(stringResource(R.string.none_received))
        summary.byCategory.forEach { (code, count) -> Bar(categoryName(code), count, cases.size) }
        SectionTitle(stringResource(R.string.by_state))
        summary.byState.forEach { (code, count) ->
            Bar(if (code.isBlank()) stringResource(R.string.state_new) else stateName(code), count, cases.size)
        }
        PrimaryButton(
            stringResource(R.string.export_report), enabled = cases.isNotEmpty(),
            onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/csv")
                    .putExtra(Intent.EXTRA_SUBJECT, "RescueGrid requests")
                    .putExtra(Intent.EXTRA_TEXT, Analytics.csv(cases))
                runCatching { context.startActivity(Intent.createChooser(send, null)) }
            },
        )
        Muted(stringResource(R.string.export_note))
    }
}

/** A labelled bar: the number is always written, the bar only helps the eye. */
@Composable
private fun Bar(label: String, count: Int, total: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("$count", style = MaterialTheme.typography.titleSmall)
        }
        androidx.compose.material3.LinearProgressIndicator(
            progress = { if (total == 0) 0f else count.toFloat() / total },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
