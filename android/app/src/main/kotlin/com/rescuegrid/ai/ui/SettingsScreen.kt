package com.rescuegrid.ai.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.rescuegrid.ai.BuildConfig
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.Contact
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.mesh.Role
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionStatus

/** Profile for citizens; "More" for the responder portals, with their tools first. */
@Composable
fun SettingsScreen(model: RescueViewModel, role: Role, nav: NavHostController) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val radio by model.radio.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf(false) }

    Screen(stringResource(if (role == Role.CITIZEN) R.string.nav_profile else R.string.nav_more)) {
        if (role != Role.CITIZEN) {
            val cert = model.repository.identity.activeCert()
            if (cert != null) {
                Panel(tone = Tone.INFO) {
                    Text(cert.name, style = MaterialTheme.typography.titleMedium)
                    Muted(stringResource(if (role == Role.OFFICER) R.string.command_centre else R.string.rescue_team))
                }
            }
            SettingsGroup(stringResource(R.string.team_tools)) {
                if (role == Role.RESCUER) {
                    SettingsRow(R.drawable.ic_flag, stringResource(R.string.missions), onClick = { nav.open(Routes.MISSIONS) })
                    SettingsRow(R.drawable.ic_megaphone, stringResource(R.string.nav_broadcast), onClick = { nav.open(Routes.NOTICES) })
                    SettingsRow(R.drawable.ic_camera, stringResource(R.string.report_damage), onClick = { nav.open(Routes.DAMAGE) })
                    SettingsRow(R.drawable.ic_medical, stringResource(R.string.community_sos), onClick = { nav.open(Routes.COMMUNITY_SOS) })
                } else {
                    SettingsRow(R.drawable.ic_people, stringResource(R.string.teams_and_missions), onClick = { nav.open(Routes.TEAMS) })
                    SettingsRow(R.drawable.ic_chat, stringResource(R.string.team_chat), onClick = { nav.open(Routes.TEAM) })
                    SettingsRow(R.drawable.ic_camera, stringResource(R.string.damage_reports), onClick = { nav.open(Routes.REPORTS) })
                    SettingsRow(R.drawable.ic_stats, stringResource(R.string.analytics), onClick = { nav.open(Routes.ANALYTICS) })
                }
                SettingsRow(R.drawable.ic_box, stringResource(R.string.supplies), onClick = { nav.open(Routes.SUPPLIES) })
                SettingsRow(R.drawable.ic_cloud, stringResource(R.string.forecast), onClick = { nav.open(Routes.WEATHER) })
                SettingsRow(R.drawable.ic_shelter, stringResource(R.string.shelters), onClick = { nav.open(Routes.SHELTERS) })
                SettingsRow(R.drawable.ic_globe, stringResource(R.string.world_events), divider = false, onClick = { nav.open(Routes.EVENTS) })
            }
        } else {
            SettingsGroup(stringResource(R.string.personal)) {
                SettingsRow(
                    R.drawable.ic_people, stringResource(R.string.my_details),
                    settings.name.ifBlank { stringResource(R.string.not_set) }, onClick = { nav.open(Routes.DETAILS) },
                )
                SettingsRow(
                    R.drawable.ic_medical, stringResource(R.string.emergency_contacts),
                    settings.contacts.joinToString { it.name.ifBlank { it.phone } }.ifBlank { stringResource(R.string.not_set) },
                    divider = false, onClick = { nav.open(Routes.CONTACTS) },
                )
            }
        }

        LanguageAndLook(model)

        SettingsGroup(stringResource(R.string.connectivity)) {
            SettingsRow(
                R.drawable.ic_bluetooth, stringResource(R.string.mesh_channel),
                stringResource(if (radio.running) R.string.on else R.string.off), onClick = { nav.open(Routes.MESH) },
            )
            SwitchRow(
                R.drawable.ic_mesh, stringResource(R.string.relay_title), settings.relayForOthers,
                { model.repository.prefs.setRelayForOthers(it); if (it) model.repository.syncSoon() },
                subtitle = stringResource(R.string.relay_body),
            )
            SettingsRow(
                R.drawable.ic_cloud, stringResource(R.string.connectivity_sync),
                stringResource(R.string.last_sync, ago(settings.lastSync)), onClick = { nav.open(Routes.SYNC) },
            )
            SettingsRow(R.drawable.ic_layers, stringResource(R.string.offline_maps), onClick = { nav.open(Routes.OFFLINE_MAPS) })
            SwitchRow(
                R.drawable.ic_megaphone, stringResource(R.string.notifications), settings.notifications,
                { model.repository.prefs.setNotifications(it) }, divider = false,
            )
        }

        SettingsGroup {
            SettingsRow(R.drawable.ic_lock, stringResource(R.string.privacy_security), onClick = { nav.open(Routes.PRIVACY) })
            SettingsRow(R.drawable.ic_help, stringResource(R.string.about), divider = false, onClick = { nav.open(Routes.ABOUT) })
        }

        if (role == Role.CITIZEN) {
            SettingsGroup(stringResource(R.string.staff_portals)) {
                SettingsRow(R.drawable.ic_shield, stringResource(R.string.rescue_team), onClick = { model.openPortal(Role.RESCUER) })
                SettingsRow(
                    R.drawable.ic_monitor, stringResource(R.string.command_centre), divider = false,
                    onClick = { model.openPortal(Role.OFFICER) },
                )
            }
        } else {
            SecondaryButton(stringResource(R.string.lock_and_leave), onClick = { model.leavePortal() }, icon = R.drawable.ic_lock)
            if (role == Role.RESCUER && model.repository.identity.activeCert()?.role == Role.OFFICER) {
                SecondaryButton(stringResource(R.string.command_centre), onClick = { model.openPortal(Role.OFFICER) }, icon = R.drawable.ic_monitor)
            }
            TextButton(onClick = { confirmRemove = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.remove_credential), color = LocalStatus.current.danger)
            }
        }
        Muted(stringResource(R.string.not_dispatch))
    }

    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.remove_credential),
            body = stringResource(R.string.remove_credential_body),
            confirm = stringResource(R.string.remove),
            onConfirm = { confirmRemove = false; model.launch { model.repository.signOut(); model.leavePortal() } },
            onDismiss = { confirmRemove = false },
        )
    }
}

@Composable
private fun LanguageAndLook(model: RescueViewModel) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val activity = LocalContext.current as android.app.Activity
    SettingsGroup(stringResource(R.string.language_accessibility)) {
        Column(Modifier.padding(horizontal = Space.l, vertical = Space.s)) {
            Text(stringResource(R.string.choose_language), style = MaterialTheme.typography.titleSmall)
            LanguagePicker(settings.language) {
                if (it != settings.language) {
                    model.repository.prefs.setLanguage(it)
                    activity.recreate()
                }
            }
            Text(stringResource(R.string.appearance), style = MaterialTheme.typography.titleSmall)
            Choices(
                listOf(
                    "system" to stringResource(R.string.theme_system),
                    "light" to stringResource(R.string.theme_light),
                    "dark" to stringResource(R.string.theme_dark),
                ),
                settings.appearance, { model.repository.prefs.setAppearance(it) },
            )
            Muted(stringResource(R.string.accessibility_note))
        }
    }
}

@Composable
fun DetailsScreen(model: RescueViewModel, onBack: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf(settings.name) }
    var phone by rememberSaveable { mutableStateOf(settings.phone) }
    Screen(stringResource(R.string.my_details), onBack) {
        Field(name, { name = it.take(60) }, stringResource(R.string.your_name))
        Field(
            phone, { phone = it.take(20) }, stringResource(R.string.your_phone),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        )
        Muted(stringResource(R.string.guest_note))
        PrimaryButton(
            stringResource(R.string.save),
            onClick = { model.repository.prefs.setProfile(name.trim(), phone.trim()); onBack() },
        )
    }
}

@Composable
fun ContactsScreen(model: RescueViewModel, onBack: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    Screen(stringResource(R.string.emergency_contacts), onBack) {
        Muted(stringResource(R.string.contacts_note))
        settings.contacts.forEachIndexed { index, contact ->
            Panel {
                Text(contact.name.ifBlank { contact.phone }, style = MaterialTheme.typography.titleSmall)
                Muted(contact.phone)
                Wrap {
                    TextButton(onClick = { openDialer(context, contact.phone) }) { Text(stringResource(R.string.call)) }
                    TextButton(onClick = {
                        model.repository.prefs.setContacts(settings.contacts.filterIndexed { i, _ -> i != index })
                    }) { Text(stringResource(R.string.remove)) }
                }
            }
        }
        if (settings.contacts.size < 10) {
            Field(name, { name = it.take(40) }, stringResource(R.string.contact_name))
            Field(
                phone, { phone = it.take(20) }, stringResource(R.string.contact_phone),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            )
            PrimaryButton(
                stringResource(R.string.add_contact),
                enabled = phone.trim().length >= 3,
                onClick = {
                    model.repository.prefs.setContacts(settings.contacts + Contact(name.trim(), phone.trim()))
                    name = ""
                    phone = ""
                },
            )
        }
    }
}

/** Where messages are in the journey from this phone to the control room, and the server address. */
@Composable
fun SyncScreen(model: RescueViewModel, nav: NavHostController, onBack: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val online by model.online.collectAsStateWithLifecycle()
    val sync by model.syncState.collectAsStateWithLifecycle()
    val messages by model.messages.collectAsStateWithLifecycle()
    val peers by model.peers.collectAsStateWithLifecycle()
    var server by rememberSaveable { mutableStateOf(settings.apiBaseUrl) }
    var note by remember { mutableStateOf<String?>(null) }
    var good by remember { mutableStateOf(false) }
    val checking = stringResource(R.string.checking)
    val answered = stringResource(R.string.server_answered)
    val noAnswer = stringResource(R.string.server_no_answer)
    val now = System.currentTimeMillis() / 1000

    Screen(stringResource(R.string.connectivity_sync), onBack) {
        Wrap {
            StatusPill(stringResource(if (online) R.string.online else R.string.offline), if (online) Tone.SAFE else Tone.WARNING)
            val linked = peers.map { it.nodeId ?: it.linkId }.distinct().size
            StatusPill(stringResource(R.string.mesh_peers, linked), if (linked > 0) Tone.SAFE else Tone.NEUTRAL)
        }
        StatGrid(
            listOf(
                Triple(
                    "${Derived.waitingUpload(messages, settings.relayForOthers, now)}",
                    stringResource(R.string.waiting_upload), Tone.WARNING,
                ),
                Triple("${Derived.carried(messages)}", stringResource(R.string.carried_for_others), Tone.INFO),
            ),
        )
        Muted(stringResource(R.string.last_sync, ago(settings.lastSync)))
        if (sync.isNotBlank()) Muted(sync)
        PrimaryButton(stringResource(R.string.sync_now), onClick = { model.repository.syncSoon() }, icon = R.drawable.ic_cloud)
        SecondaryButton(stringResource(R.string.mesh_channel), onClick = { nav.open(Routes.MESH) }, icon = R.drawable.ic_bluetooth)

        SectionTitle(stringResource(R.string.server_address))
        Field(
            server, { server = it.trim().take(200) }, stringResource(R.string.server_address),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        val local = server.contains("127.0.0.1") || server.contains("localhost")
        if (local) Banner(stringResource(R.string.localhost_warning), Tone.WARNING)
        Muted(stringResource(R.string.server_help))
        SecondaryButton(stringResource(R.string.save_and_test), onClick = {
            model.repository.prefs.setApiBaseUrl(server)
            note = checking
            good = false
            model.launch {
                val result = runCatching { model.repository.api.health() }
                good = result.getOrNull()?.contains("\"database\":\"OK\"") == true
                note = result.fold({ answered }, { "$noAnswer ${it.message?.take(120).orEmpty()}" })
                if (good) model.repository.syncSoon()
            }
        })
        note?.let { Banner(it, if (good) Tone.SAFE else Tone.INFO) }
    }
}

private class Region(val region: OfflineRegion, val name: String, val megabytes: Long, val complete: Boolean)

@Composable
fun OfflineMapsScreen(onBack: () -> Unit, onShowMap: () -> Unit) {
    val context = LocalContext.current
    var regions by remember { mutableStateOf<List<Region>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<Region?>(null) }

    DisposableEffect(reload) {
        var active = true
        OfflineManager.getInstance(context).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                if (!active) return
                val found = mutableListOf<Region>()
                val all = offlineRegions.orEmpty()
                if (all.isEmpty()) regions = emptyList()
                all.forEach { region ->
                    region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                        override fun onStatus(status: OfflineRegionStatus?) {
                            found.add(
                                Region(
                                    region, String(region.metadata),
                                    (status?.completedResourceSize ?: 0) / (1024 * 1024), status?.isComplete == true,
                                ),
                            )
                            if (active && found.size == all.size) regions = found.sortedBy { it.name }
                        }

                        override fun onError(error: String?) {
                            problem = error
                        }
                    })
                }
            }

            override fun onError(error: String) {
                problem = error
            }
        })
        onDispose { active = false }
    }

    Screen(stringResource(R.string.offline_maps), onBack) {
        Muted(stringResource(R.string.offline_maps_help))
        problem?.let { Banner(it, Tone.DANGER) }
        if (regions?.isEmpty() == true) EmptyState(R.drawable.ic_layers, stringResource(R.string.no_offline_maps))
        regions?.forEach { item ->
            Panel {
                Text(item.name, style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Muted(
                        "${item.megabytes} MB · " + stringResource(if (item.complete) R.string.complete else R.string.incomplete),
                        Modifier.weight(1f),
                    )
                    TextButton(onClick = { remove = item }) { Text(stringResource(R.string.remove)) }
                }
            }
        }
        PrimaryButton(stringResource(R.string.open_map), onClick = onShowMap, icon = R.drawable.ic_route)
    }

    remove?.let { item ->
        ConfirmDialog(
            title = stringResource(R.string.remove),
            body = stringResource(R.string.remove_map_body, item.name),
            confirm = stringResource(R.string.remove),
            onConfirm = {
                remove = null
                item.region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() {
                        reload++
                    }

                    override fun onError(error: String) {
                        problem = error
                    }
                })
            },
            onDismiss = { remove = null },
        )
    }
}

@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    Screen(stringResource(R.string.privacy_security), onBack) {
        listOf(R.string.privacy_location, R.string.privacy_bluetooth, R.string.privacy_sos, R.string.privacy_services)
            .forEach { Panel { Text(stringResource(it), style = MaterialTheme.typography.bodyLarge) } }
        SecondaryButton(stringResource(R.string.open_app_settings), onClick = { openAppSettings(context) })
    }
}

@Composable
fun AboutScreen(model: RescueViewModel, onBack: () -> Unit) {
    Screen(stringResource(R.string.about), onBack) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
        Muted("${BuildConfig.VERSION_NAME} · prototype · INNOTHON 2026, Syntax Squad")
        Panel { Text(stringResource(R.string.not_dispatch)) }
        Muted(stringResource(R.string.data_sources))
        Muted(stringResource(R.string.translation_note))
        Muted(stringResource(R.string.phone_id, model.repository.ownKeyId()))
    }
}

/** The two normal states are translated; a failure keeps the radio's own wording for field testing. */
@Composable
private fun radioWord(state: String) = when (state) {
    "On" -> stringResource(R.string.on)
    "Off" -> stringResource(R.string.off)
    else -> state
}

/** What the radio is really doing, for the user and for field testing. */
@Composable
fun MeshScreen(model: RescueViewModel, onBack: () -> Unit) {
    val radio by model.radio.collectAsStateWithLifecycle()
    val peers by model.peers.collectAsStateWithLifecycle()
    val log by model.log.collectAsStateWithLifecycle()
    val messages by model.messages.collectAsStateWithLifecycle()
    val mesh = rememberMeshControl()
    val context = LocalContext.current

    Screen(stringResource(R.string.mesh_channel), onBack) {
        Muted(stringResource(R.string.mesh_explain))
        if (radio.running) SecondaryButton(stringResource(R.string.stop), onClick = mesh.turnOff)
        else PrimaryButton(stringResource(R.string.turn_on_mesh), onClick = mesh.turnOn, icon = R.drawable.ic_bluetooth)
        mesh.problem?.let {
            Banner(it, Tone.DANGER)
            SecondaryButton(stringResource(R.string.open_app_settings), onClick = { openAppSettings(context) })
        }

        val linked = peers.map { it.nodeId ?: it.linkId }.distinct().size
        val now = System.currentTimeMillis() / 1000
        StatGrid(
            listOf(
                Triple("${radio.nearby}", stringResource(R.string.heard_nearby), Tone.NEUTRAL),
                Triple("$linked", stringResource(R.string.linked_phones), if (linked > 0) Tone.SAFE else Tone.NEUTRAL),
                Triple("${messages.count { !it.expired(now) }}", stringResource(R.string.relayable), Tone.NEUTRAL),
                Triple(
                    "${messages.count { it.row.own && it.relayCount > 0 }}",
                    stringResource(R.string.mine_held_nearby), Tone.NEUTRAL,
                ),
            ),
        )
        Panel {
            Muted("ID: ${model.repository.node.nodeId}")
            Muted("${stringResource(R.string.visible_to_others)}: ${radioWord(radio.advertising)}")
            Muted("${stringResource(R.string.searching)}: ${radioWord(radio.scanning)}")
            radio.problem?.let { Banner(it, Tone.DANGER) }
        }
        if (peers.isEmpty()) Muted(stringResource(R.string.no_peers))
        peers.forEach {
            Panel {
                Text(it.nodeId ?: "…", style = MaterialTheme.typography.titleSmall)
                Muted("↑ ${it.sent} · ↓ ${it.received} · ${it.maxFrame} B · ${ago(it.lastHeardMs)}")
            }
        }
        SectionTitle(stringResource(R.string.radio_events))
        log.take(30).forEach { Muted(it) }
        Muted(stringResource(R.string.range_note))
    }
}
