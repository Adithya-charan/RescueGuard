package com.rescuegrid.ai.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.ActiveAlert
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.Notice
import com.rescuegrid.ai.data.Risk
import com.rescuegrid.ai.data.RiskAssessment
import com.rescuegrid.ai.data.RiskLevel
import com.rescuegrid.ai.data.SendResult
import com.rescuegrid.mesh.SosPayload

// ---------------------------------------------------------------------- risk status (shared with the map)

/** The personal risk for the last known position, from alerts held here and public feeds. */
@Composable
fun currentRisk(model: RescueViewModel): Pair<Risk, Long> {
    val messages by model.messages.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    val warnings by model.warnings.collectAsStateWithLifecycle()
    val outlines by model.outlines.collectAsStateWithLifecycle()
    val updated = maxOf(settings.lastSync, events.fetchedAt, warnings.fetchedAt)
    val warningsHere = remember(me, warnings, outlines) { me?.let { model.warningsAt(it.lat, it.lon) }.orEmpty() }
    val eventsHere = remember(me, events, outlines) { me?.let { model.eventsAt(it.lat, it.lon) }.orEmpty() }
    val risk = RiskAssessment.assess(
        me?.lat, me?.lon, model.alerts(messages), events.value?.events.orEmpty(), updated, System.currentTimeMillis(),
        warningsHere, eventsHere,
    )
    return risk to updated
}

@Composable
fun RiskCard(risk: Risk, updatedMs: Long, onShareLocation: (() -> Unit)?, modifier: Modifier = Modifier) {
    val (headline, tone) = when (risk.level) {
        RiskLevel.UNDER_WARNING -> R.string.risk_warning to Tone.DANGER
        RiskLevel.MAY_BE_AFFECTED -> R.string.risk_possible to Tone.WARNING
        RiskLevel.NO_KNOWN_ALERT -> R.string.risk_none to Tone.INFO
        RiskLevel.UNAVAILABLE -> R.string.risk_unavailable to Tone.NEUTRAL
    }
    Panel(modifier, tone = tone) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIcon(
                if (risk.level == RiskLevel.UNAVAILABLE) R.drawable.ic_help else R.drawable.ic_shield,
                modifier = Modifier.size(24.dp), tint = tone.colors().second,
            )
            Spacer(Modifier.width(Space.m))
            Text(stringResource(headline), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        risk.alert?.let {
            Text("${levelName(it.alert.level)} · ${it.alert.title}", style = MaterialTheme.typography.titleSmall)
            Muted("${stringResource(R.string.verified_official)} · ${agoSec(it.message.row.createdAt)}")
        }
        risk.event?.let {
            Text("${it.type}: ${it.title}", style = MaterialTheme.typography.titleSmall)
            Muted(stringResource(R.string.away_source, risk.distanceKm?.toInt() ?: 0, it.source))
        }
        risk.warning?.let {
            Text("${it.event} · ${it.area}", style = MaterialTheme.typography.titleSmall)
            Muted(listOf(it.source, it.sender, it.severity).filter(String::isNotBlank).joinToString(" · "))
        }
        if (risk.level == RiskLevel.NO_KNOWN_ALERT) Muted(stringResource(R.string.risk_not_safe))
        Muted(stringResource(R.string.updated_ago, ago(updatedMs)))
        if (onShareLocation != null) {
            TextButton(onClick = onShareLocation) { Text(stringResource(R.string.use_my_location)) }
        }
    }
}

// ---------------------------------------------------------------------- home

@Composable
fun HomeScreen(model: RescueViewModel, nav: NavHostController) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val radio by model.radio.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    val mesh = rememberMeshControl()
    val context = LocalContext.current
    var safeNote by remember { mutableStateOf<String?>(null) }
    var askSafe by remember { mutableStateOf(false) }
    val safeText = stringResource(R.string.safe_text)
    val safeSent = stringResource(R.string.safe_sent)

    val alerts = model.alerts(messages).filter { it.inForce }
    val notices = model.notices(messages).filter { it.inForce }
    val mine = model.cases(messages).filter { it.message.row.own && !it.closed && !it.message.expired() }
    val unread = (alerts.map { it.message.row.createdAt } + notices.map { it.message.row.createdAt })
        .count { it > settings.seenAlerts }

    val askLocation = rememberLocationAccess { granted -> if (granted) model.launch { model.locate() } }
    LaunchedEffect(Unit) {
        model.loadEvents()
        model.loadWarnings()
        // Only reads the position here if the permission was given before.
        if (hasLocationPermission(context)) model.locate()
    }

    fun openMessages(tab: Int) {
        model.messagesTab = tab
        nav.tab(Routes.MESSAGES)
    }

    Screen(
        title = stringResource(R.string.app_name),
        actions = {
            IconButton(onClick = { openMessages(0) }) {
                BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) {
                    Icon(Icons.Filled.Notifications, contentDescription = stringResource(R.string.official_alerts))
                }
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.LocationOn, contentDescription = null, tint = LocalStatus.current.muted)
            Spacer(Modifier.width(Space.xs))
            val place = me
            if (place != null) Muted(coordinates(place.lat, place.lon), Modifier.weight(1f))
            else {
                Muted(stringResource(R.string.location_not_shared), Modifier.weight(1f))
                TextButton(onClick = askLocation) { Text(stringResource(R.string.use_my_location)) }
            }
        }

        val (risk, updated) = currentRisk(model)
        RiskCard(risk, updated, onShareLocation = null)

        SosButton { nav.open(Routes.SOS) }
        Muted(stringResource(R.string.sos_hint), Modifier.fillMaxWidth(), TextAlign.Center)

        mine.forEach { case -> RequestCard(model, case, Derived.acknowledgedBy(messages, case.message.id)) }

        ActionGrid(
            listOf(
                Action(R.drawable.ic_flag, stringResource(R.string.rescue_status)) { openMessages(2) },
                Action(R.drawable.ic_chat, stringResource(R.string.nav_messages)) { openMessages(1) },
                Action(R.drawable.ic_drop, stringResource(R.string.food_and_water)) { nav.open(Routes.SUPPLIES) },
                Action(R.drawable.ic_shelter, stringResource(R.string.shelters)) { nav.open(Routes.SHELTERS) },
                Action(R.drawable.ic_cloud, stringResource(R.string.weather)) { nav.open(Routes.WEATHER) },
                Action(R.drawable.ic_globe, stringResource(R.string.world_events)) { nav.open(Routes.EVENTS) },
                Action(R.drawable.ic_route, stringResource(R.string.nav_map)) { nav.tab(Routes.MAP) },
                Action(R.drawable.ic_shield, stringResource(R.string.safe_button), Tone.SAFE) { askSafe = true },
            ),
        )
        safeNote?.let { Banner(it, Tone.INFO, onDismiss = { safeNote = null }) }

        if (!radio.running) {
            Panel {
                Text(stringResource(R.string.mesh_channel), style = MaterialTheme.typography.titleMedium)
                Muted(stringResource(R.string.mesh_explain))
                mesh.problem?.let { Banner(it, Tone.DANGER) }
                PrimaryButton(stringResource(R.string.turn_on_mesh), onClick = mesh.turnOn, icon = R.drawable.ic_bluetooth)
            }
        }

        SectionTitle(stringResource(R.string.official_updates), stringResource(R.string.see_all)) { openMessages(0) }
        val feed = (alerts.map { it.message.row.createdAt to (it as Any) } + notices.map { it.message.row.createdAt to (it as Any) })
            .sortedByDescending { it.first }.take(5)
        if (feed.isEmpty()) {
            EmptyState(
                R.drawable.ic_megaphone, stringResource(R.string.no_updates), stringResource(R.string.no_alerts),
            )
        }
        feed.forEach { (_, item) ->
            when (item) {
                is ActiveAlert -> AlertCard(model, item, compact = true) { nav.tab(Routes.MAP) }
                is Notice -> NoticeCard(model, item, compact = true) { nav.tab(Routes.MAP) }
            }
        }

        settings.contacts.forEach { contact ->
            SecondaryButton(
                stringResource(R.string.call_contact, contact.name.ifBlank { contact.phone }),
                onClick = { openDialer(context, contact.phone) },
            )
        }
        SecondaryButton(stringResource(R.string.emergency_call), onClick = { openDialer(context) })
        Muted(stringResource(R.string.not_dispatch))
    }

    if (askSafe) {
        ConfirmDialog(
            title = stringResource(R.string.safe_button),
            body = stringResource(R.string.safe_confirm),
            confirm = stringResource(R.string.send),
            onConfirm = {
                askSafe = false
                model.send({ safeNote = if (it is SendResult.Saved) safeSent else (it as? SendResult.Failed)?.reason }) {
                    model.repository.sendText(safeText)
                }
            },
            onDismiss = { askSafe = false },
        )
    }

    // Offered once. After that the switch on this screen and in Profile is the only way it changes.
    if (!settings.meshChosen && !settings.meshAsked && !radio.running) {
        AlertDialog(
            onDismissRequest = { model.repository.prefs.setMeshAsked() },
            title = { Text(stringResource(R.string.mesh_ask_title)) },
            text = { Text(stringResource(R.string.mesh_ask_body)) },
            confirmButton = {
                TextButton(onClick = { model.repository.prefs.setMeshAsked(); mesh.turnOn() }) {
                    Text(stringResource(R.string.turn_on))
                }
            },
            dismissButton = {
                TextButton(onClick = { model.repository.prefs.setMeshAsked() }) { Text(stringResource(R.string.not_now)) }
            },
        )
    }
}

/** Large and always visible. It only opens the request screen, so a stray touch sends nothing. */
@Composable
private fun SosButton(onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val pulse by rememberInfiniteTransition(label = "sos").animateFloat(
        initialValue = 0.15f, targetValue = 0.6f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "ring",
    )
    val description = stringResource(R.string.sos_button)
    Surface(
        onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onClick() },
        shape = MaterialTheme.shapes.extraLarge,
        color = EmergencyRed,
        contentColor = Color.White,
        border = BorderStroke(6.dp, EmergencyRed.copy(alpha = pulse)),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(Space.l),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("SOS", fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.Black)
            Text(description, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
}

// ---------------------------------------------------------------------- SOS

/** [onBehalf]: a responder or neighbour raising a request for someone who cannot. */
@Composable
fun SosScreen(model: RescueViewModel, onBack: () -> Unit, onBehalf: Boolean = false) {
    val context = LocalContext.current
    val settings by model.settings.collectAsStateWithLifecycle()
    val messages by model.messages.collectAsStateWithLifecycle()
    var category by rememberSaveable { mutableStateOf(model.sosCategory ?: "TRAPPED") }
    LaunchedEffect(Unit) { model.sosCategory = null }
    var people by rememberSaveable { mutableIntStateOf(1) }
    var landmark by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var victim by rememberSaveable { mutableStateOf("") }
    var victimPhone by rememberSaveable { mutableStateOf("") }
    var attach by rememberSaveable { mutableStateOf(true) }
    var spot by remember { mutableStateOf<Spot?>(null) }
    var searching by remember { mutableStateOf(false) }
    var askPublic by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var sentId by rememberSaveable { mutableStateOf<String?>(null) }

    fun findLocation() {
        searching = true
        model.launch {
            spot = model.locate()
            searching = false
        }
    }

    val askLocation = rememberLocationAccess { granted -> if (granted) findLocation() else attach = false }
    LaunchedEffect(Unit) { if (attach && sentId == null) askLocation() }

    fun submit(publicAllowed: Boolean) {
        sending = true
        failure = null
        val place = spot.takeIf { attach }
        val payload = SosPayload(
            category = category, people = people, note = note.trim(),
            lat = place?.lat, lon = place?.lon, accuracyM = place?.accuracyM?.toDouble(),
            fixTime = place?.time?.let { it / 1000 }, landmark = landmark.trim(),
            name = if (onBehalf) victim.trim() else settings.name,
            phone = if (onBehalf) victimPhone.trim() else settings.phone,
            onBehalf = onBehalf,
            reporter = if (onBehalf) model.teamName.ifBlank { settings.name } else "",
        )
        model.send({ result ->
            sending = false
            when (result) {
                is SendResult.Saved -> { sentId = result.id; model.repository.syncSoon() }
                SendResult.NeedsPublicConsent -> askPublic = true
                is SendResult.Failed -> failure = result.reason
            }
        }) { model.repository.sendSos(payload, publicAllowed) }
    }

    Screen(stringResource(if (onBehalf) R.string.community_sos else R.string.sos_title), onBack) {
        val sent = sentId?.let { id -> model.cases(messages).firstOrNull { it.message.id == id } }
        if (sentId != null) {
            sent?.let { RequestCard(model, it, Derived.acknowledgedBy(messages, it.message.id)) }
            val radio by model.radio.collectAsStateWithLifecycle()
            val mesh = rememberMeshControl()
            if (!radio.running) {
                Panel(tone = Tone.WARNING) {
                    Muted(stringResource(R.string.mesh_explain))
                    mesh.problem?.let { Banner(it, Tone.DANGER) }
                    PrimaryButton(stringResource(R.string.turn_on_mesh), onClick = mesh.turnOn, icon = R.drawable.ic_bluetooth)
                }
            }
            Muted(stringResource(R.string.not_dispatch))
            SecondaryButton(stringResource(R.string.emergency_call), onClick = { openDialer(context) })
            if (onBehalf) PrimaryButton(stringResource(R.string.new_request), onClick = { sentId = null; note = ""; victim = ""; victimPhone = "" })
            return@Screen
        }

        if (onBehalf) Banner(stringResource(R.string.community_sos_note), Tone.INFO)
        EmergencyButton(
            stringResource(R.string.sos_send), onClick = { submit(false) }, enabled = !sending,
            icon = R.drawable.ic_medical,
        )
        failure?.let { Banner(it, Tone.DANGER) }

        SectionTitle(stringResource(R.string.sos_what))
        Choices(options(SOS_CATEGORIES), category, { category = it })
        Stepper(people, { people = it }, stringResource(R.string.people_count))

        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.attach_location), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(attach, { attach = it; if (it) askLocation() })
            }
            if (attach) {
                val found = spot
                when {
                    searching -> Muted(stringResource(R.string.location_searching))
                    found != null -> {
                        Muted(stringResource(R.string.location_ready, found.accuracyM?.toInt() ?: 0))
                        found.time?.let { Muted(ago(it)) }
                    }
                    else -> {
                        Muted(stringResource(R.string.location_unknown))
                        TextButton(onClick = askLocation) { Text(stringResource(R.string.try_again)) }
                    }
                }
            }
        }
        if (onBehalf) {
            Field(victim, { victim = it.take(60) }, stringResource(R.string.person_name))
            Field(victimPhone, { victimPhone = it.take(20) }, stringResource(R.string.person_phone))
        }
        Field(landmark, { landmark = it.take(120) }, stringResource(R.string.landmark), singleLine = false)
        Field(note, { note = it.take(240) }, stringResource(R.string.note), singleLine = false)
        EmergencyButton(stringResource(R.string.sos_send), onClick = { submit(false) }, enabled = !sending)
        Muted(stringResource(R.string.not_dispatch))
    }

    if (askPublic) {
        ConfirmDialog(
            title = stringResource(R.string.public_title),
            body = stringResource(R.string.public_body),
            confirm = stringResource(R.string.send_anyway),
            onConfirm = { askPublic = false; submit(true) },
            onDismiss = { askPublic = false },
        )
    }
}
