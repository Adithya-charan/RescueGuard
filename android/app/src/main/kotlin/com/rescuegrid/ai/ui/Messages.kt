package com.rescuegrid.ai.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.Message
import com.rescuegrid.ai.data.SendResult
import com.rescuegrid.mesh.TextPayload

@Composable
fun MessagesScreen(model: RescueViewModel, onShowMap: () -> Unit) {
    val messages by model.messages.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(model.messagesTab) }

    val alerts = model.alerts(messages)
    val notices = model.notices(messages)
    val chat = Derived.community(messages)
    val mine = model.cases(messages).filter { it.message.row.own }

    val newestOfficial = (alerts.map { it.message.row.createdAt } + notices.map { it.message.row.createdAt }).maxOrNull() ?: 0
    val newestChat = chat.filter { !it.first.row.own }.maxOfOrNull { it.first.row.createdAt } ?: 0
    val unreadOfficial = (alerts.map { it.message } + notices.map { it.message })
        .count { !it.row.own && it.row.createdAt > settings.seenAlerts }
    val unreadChat = chat.count { !it.first.row.own && it.first.row.createdAt > settings.seenChat }

    // Looking at a tab marks what is in it as read.
    LaunchedEffect(tab, newestOfficial, newestChat) {
        model.messagesTab = tab
        if (tab == 0) model.repository.prefs.markSeen("seenAlerts", newestOfficial)
        if (tab == 1) model.repository.prefs.markSeen("seenChat", newestChat)
    }

    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            Box(Modifier.padding(horizontal = Space.l)) { ScreenTitle(stringResource(R.string.nav_messages)) }
            val titles = listOf(
                Triple(0, stringResource(R.string.official_alerts), unreadOfficial),
                Triple(1, stringResource(R.string.community), unreadChat),
                Triple(2, stringResource(R.string.my_requests), 0),
            )
            TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
                titles.forEach { (index, title, unread) ->
                    Tab(selected = tab == index, onClick = { tab = index }, modifier = Modifier.heightIn(min = 56.dp)) {
                        Row(
                            Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                title, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (unread > 0) { Spacer(Modifier.width(4.dp)); Badge { Text("$unread") } }
                        }
                    }
                }
            }
            when (tab) {
                0 -> LazyColumn(
                    Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.l),
                    verticalArrangement = Arrangement.spacedBy(Space.m),
                ) {
                    if (alerts.isEmpty() && notices.isEmpty()) {
                        item {
                            EmptyState(
                                R.drawable.ic_megaphone, stringResource(R.string.no_updates),
                                stringResource(R.string.no_alerts),
                            )
                        }
                    }
                    items(alerts, key = { it.message.id }) {
                        AlertCard(model, it, onShowMap = onShowMap)
                    }
                    items(notices, key = { it.message.id }) {
                        NoticeCard(model, it, onShowMap = onShowMap)
                    }
                }
                1 -> ChatPane(
                    model, messages, chat,
                    notice = stringResource(R.string.public_chat_note), noticeTone = Tone.WARNING,
                    placeholder = stringResource(R.string.write_message), emptyText = stringResource(R.string.no_chat),
                    onShowMap = onShowMap,
                ) { text, lat, lon, images -> model.repository.sendText(text, lat, lon, images) }
                else -> LazyColumn(
                    Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.l),
                    verticalArrangement = Arrangement.spacedBy(Space.m),
                ) {
                    if (mine.isEmpty()) {
                        item { EmptyState(R.drawable.ic_flag, stringResource(R.string.no_requests)) }
                    }
                    items(mine, key = { it.message.id }) {
                        RequestCard(model, it, Derived.acknowledgedBy(messages, it.message.id))
                    }
                }
            }
        }
    }
}

/** A conversation: newest at the bottom, with a composer that stays above the keyboard. */
@Composable
fun ChatPane(
    model: RescueViewModel,
    all: List<Message>,
    entries: List<Pair<Message, TextPayload>>,
    notice: String,
    noticeTone: Tone,
    placeholder: String,
    emptyText: String,
    onShowMap: () -> Unit,
    send: suspend (String, Double?, Double?, List<String>) -> SendResult,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var photo by remember { mutableStateOf<List<String>>(emptyList()) }
    var place by remember { mutableStateOf<Spot?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attachMenu by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val photos = rememberPhotoSource { photo = it }
    val noLocation = stringResource(R.string.location_not_found)
    val locate = rememberLocationAccess { granted ->
        if (granted) model.launch {
            place = model.locate()
            if (place == null) failure = noLocation
        } else failure = noLocation
    }
    val latest = entries.takeLast(200).asReversed()

    LaunchedEffect(latest.firstOrNull()?.first?.id) { if (latest.isNotEmpty()) list.scrollToItem(0) }

    fun submit(text: String, lat: Double?, lon: Double?, images: List<String>, clear: Boolean) {
        sending = true
        failure = null
        model.send({ result ->
            sending = false
            when {
                result is SendResult.Saved -> if (clear) { draft = ""; photo = emptyList(); place = null }
                result is SendResult.Failed -> failure = result.reason
            }
        }) { send(text, lat, lon, images) }
    }

    Column(Modifier.fillMaxSize()) {
        Banner(notice, noticeTone, Modifier.padding(horizontal = Space.m, vertical = Space.xs))
        if (latest.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { EmptyState(R.drawable.ic_chat, emptyText) }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = list, reverseLayout = true,
                contentPadding = PaddingValues(horizontal = Space.m, vertical = Space.s),
                verticalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                items(latest, key = { it.first.id }) { (message, body) ->
                    Bubble(model, all, message, body, onShowMap) {
                        submit(body.text, body.lat, body.lon, listOf(body.img).filter(String::isNotEmpty), clear = false)
                    }
                }
            }
        }
        failure?.let { Banner(it, Tone.DANGER, Modifier.padding(horizontal = Space.m), onDismiss = { failure = null }) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = Space.s, vertical = Space.xs)) {
                if (photo.isNotEmpty() || place != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (photo.isNotEmpty()) {
                            PhotoPreview(photo.first(), Modifier.width(96.dp))
                            IconButton(onClick = { photo = emptyList() }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_photo))
                            }
                        }
                        place?.let {
                            Muted(coordinates(it.lat, it.lon), Modifier.weight(1f))
                            IconButton(onClick = { place = null }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_location))
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Box {
                        IconButton(onClick = { attachMenu = true }) {
                            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.attach_photo))
                        }
                        DropdownMenu(attachMenu, onDismissRequest = { attachMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.take_photo)) },
                                leadingIcon = { AppIcon(R.drawable.ic_camera) },
                                onClick = { attachMenu = false; photos.camera() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.choose_photo)) },
                                leadingIcon = { AppIcon(R.drawable.ic_image) },
                                onClick = { attachMenu = false; photos.gallery() },
                            )
                        }
                    }
                    IconButton(onClick = locate) {
                        Icon(
                            Icons.Filled.LocationOn, contentDescription = stringResource(R.string.attach_location),
                            tint = if (place != null) MaterialTheme.colorScheme.primary else LocalStatus.current.muted,
                        )
                    }
                    OutlinedTextField(
                        draft, { draft = it.take(300) }, placeholder = { Text(placeholder, maxLines = 1) },
                        modifier = Modifier.weight(1f), maxLines = 4, shape = MaterialTheme.shapes.extraLarge,
                    )
                    Spacer(Modifier.width(Space.xs))
                    FilledIconButton(
                        onClick = { submit(draft, place?.lat, place?.lon, photo, clear = true) },
                        enabled = !sending && (draft.isNotBlank() || photo.isNotEmpty() || place != null),
                        modifier = Modifier.size(52.dp),
                    ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send)) }
                }
            }
        }
    }
}

@Composable
private fun Bubble(
    model: RescueViewModel,
    all: List<Message>,
    message: Message,
    body: TextPayload,
    onShowMap: () -> Unit,
    onRetry: () -> Unit,
) {
    val own = message.row.own
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (own) Alignment.End else Alignment.Start) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = if (own) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            border = if (own) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Column(Modifier.padding(horizontal = Space.m, vertical = Space.s)) {
                if (!own) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val name = if (message.verified) message.row.verifiedName.orEmpty()
                        else "${body.from.ifBlank { "?" }} · ${stringResource(R.string.unverified)}"
                        Text(
                            name, style = MaterialTheme.typography.labelMedium,
                            color = if (message.verified) LocalStatus.current.info else LocalStatus.current.muted,
                        )
                        if (message.verified) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Filled.CheckCircle, contentDescription = stringResource(R.string.verified_field),
                                tint = LocalStatus.current.info, modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
                if (body.text.isNotBlank()) Text(body.text, style = MaterialTheme.typography.bodyLarge)
                PhotoPreview(body.img)
                if (body.lat != null && body.lon != null) {
                    TextButton(onClick = {
                        model.focusOn(Spot(body.lat!!, body.lon!!, body.text.take(40))); onShowMap()
                    }) {
                        Icon(painterResource(R.drawable.ic_route), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(coordinates(body.lat!!, body.lon!!))
                    }
                }
                Text(
                    clockTime(message.row.createdAt), style = MaterialTheme.typography.labelSmall,
                    color = LocalStatus.current.muted,
                )
            }
        }
        if (own) {
            val stage = Derived.stage(message, System.currentTimeMillis() / 1000)
            val names = Derived.acknowledgedBy(all, message.id)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                StagePill(if (names.isNotEmpty()) com.rescuegrid.ai.data.Stage.DELIVERED else stage)
                if (names.isNotEmpty()) Muted(names.joinToString())
                else if (message.relayCount > 0) Muted(stringResource(R.string.held_by, message.relayCount))
                if (stage == com.rescuegrid.ai.data.Stage.EXPIRED || stage == com.rescuegrid.ai.data.Stage.REFUSED) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.send_again)) }
                }
            }
        }
    }
}
