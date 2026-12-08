package com.rescuegrid.ai.ui

import android.app.Activity
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rescuegrid.ai.R
import com.rescuegrid.mesh.Role

object Routes {
    const val HOME = "home"
    const val MAP = "map"
    const val MESSAGES = "messages"
    const val PROFILE = "profile"
    const val SOS = "sos"
    const val WEATHER = "weather"
    const val SHELTERS = "shelters"
    const val EVENTS = "events"
    const val MESH = "mesh"
    const val SYNC = "settings/sync"
    const val CONTACTS = "settings/contacts"
    const val DETAILS = "settings/details"
    const val OFFLINE_MAPS = "settings/offline-maps"
    const val PRIVACY = "settings/privacy"
    const val ABOUT = "settings/about"

    const val RESCUE_HOME = "rescue"
    const val QUEUE = "queue"
    const val TEAM = "team"
    const val MORE = "more"
    const val MISSIONS = "missions"
    const val NOTICES = "notices"
    const val NOTICE_COMPOSE = "notices/new"
    const val DAMAGE = "damage"
    const val COMMUNITY_SOS = "community-sos"
    const val SUPPLIES = "supplies"

    const val COMMAND = "command"
    const val ALERT_COMPOSE = "alerts/new"
    const val TEAMS = "teams"
    const val ANALYTICS = "analytics"
    const val REPORTS = "reports"
}

private class Destination(val route: String, val label: String, val vector: ImageVector? = null, val drawable: Int? = null)

@Composable
private fun DestinationIcon(d: Destination) {
    if (d.vector != null) Icon(d.vector, contentDescription = null)
    else Icon(painterResource(d.drawable!!), contentDescription = null)
}

/** Moves between the top-level tabs without piling up copies of them. */
fun NavHostController.tab(route: String, roots: Set<String> = TAB_ROOTS) {
    // Close detail screens first. Saving them with their tab would bring them straight back,
    // so that tapping Home on the SOS screen appeared to do nothing.
    while (currentDestination?.route !in roots && popBackStack()) Unit
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** The screens that sit directly behind a tab. Every other route is a detail screen opened from one of them. */
private val TAB_ROOTS = setOf(
    Routes.HOME, Routes.MAP, Routes.MESSAGES, Routes.PROFILE,
    Routes.RESCUE_HOME, Routes.QUEUE, Routes.TEAM, Routes.MORE, Routes.COMMAND, Routes.NOTICES,
)

fun NavHostController.open(route: String) {
    if (route in TAB_ROOTS) tab(route) else navigate(route) { launchSingleTop = true }
}

@Composable
fun AppRoot(model: RescueViewModel) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val portal by model.portal.collectAsStateWithLifecycle()
    val unlocked by model.unlocked.collectAsStateWithLifecycle()
    val activity = LocalContext.current as Activity
    val role = model.effectiveRole(settings.view)
    // A portal opens only after its sign-in screen: when asked for, or again after the app restarts.
    val gate = portal ?: role.takeIf { it != Role.CITIZEN && !unlocked }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            gate != null -> PortalSignIn(model, gate)
            !settings.onboarded -> Onboarding(model, onLanguageChanged = { activity.recreate() })
            // A change of role or credential rebuilds the navigation so no screen of the old role stays open.
            else -> key(role, settings.certVersion) { Shell(model, role) }
        }
    }
}

@Composable
private fun Shell(model: RescueViewModel, role: Role) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route

    val map = Destination(Routes.MAP, stringResource(R.string.nav_map), Icons.Filled.LocationOn)
    val tabs = when (role) {
        Role.CITIZEN -> listOf(
            Destination(Routes.HOME, stringResource(R.string.nav_home), Icons.Filled.Home),
            map,
            Destination(Routes.MESSAGES, stringResource(R.string.nav_messages), drawable = R.drawable.ic_chat),
            Destination(Routes.PROFILE, stringResource(R.string.nav_profile), Icons.Filled.Person),
        )
        Role.RESCUER -> listOf(
            Destination(Routes.RESCUE_HOME, stringResource(R.string.nav_home), Icons.Filled.Home),
            Destination(Routes.QUEUE, stringResource(R.string.nav_requests), drawable = R.drawable.ic_medical),
            map,
            Destination(Routes.TEAM, stringResource(R.string.nav_team), drawable = R.drawable.ic_chat),
            Destination(Routes.MORE, stringResource(R.string.nav_more), Icons.Filled.MoreVert),
        )
        Role.OFFICER -> listOf(
            Destination(Routes.COMMAND, stringResource(R.string.nav_dashboard), drawable = R.drawable.ic_monitor),
            map,
            Destination(Routes.QUEUE, stringResource(R.string.nav_requests), drawable = R.drawable.ic_medical),
            Destination(Routes.NOTICES, stringResource(R.string.nav_broadcast), drawable = R.drawable.ic_megaphone),
            Destination(Routes.MORE, stringResource(R.string.nav_more), Icons.Filled.MoreVert),
        )
    }
    // The wide command sidebar has room for everything that sits under "More" on a phone.
    val sidebarOnly = if (role != Role.OFFICER) emptyList() else listOf(
        Destination(Routes.TEAMS, stringResource(R.string.teams_and_missions), drawable = R.drawable.ic_people),
        Destination(Routes.TEAM, stringResource(R.string.team_chat), drawable = R.drawable.ic_chat),
        Destination(Routes.REPORTS, stringResource(R.string.damage_reports), drawable = R.drawable.ic_camera),
        Destination(Routes.SUPPLIES, stringResource(R.string.supplies), drawable = R.drawable.ic_box),
        Destination(Routes.ANALYTICS, stringResource(R.string.analytics), drawable = R.drawable.ic_stats),
        Destination(Routes.WEATHER, stringResource(R.string.forecast), drawable = R.drawable.ic_cloud),
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidebar = role == Role.OFFICER && maxWidth >= 840.dp
        val rail = !sidebar && maxWidth >= 600.dp
        var collapsed by rememberSaveable { mutableStateOf(false) }
        Scaffold(
            topBar = { StatusStrip(model, role, onClick = { nav.open(Routes.SYNC) }) },
            bottomBar = {
                if (!rail && !sidebar) NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    tabs.forEach { d ->
                        NavigationBarItem(
                            selected = current == d.route,
                            onClick = { nav.tab(d.route) },
                            icon = { DestinationIcon(d) },
                            label = { Text(d.label, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
            },
        ) { padding ->
            // Consuming the bar insets first means the keyboard adds only what the bars do not cover.
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (rail) NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                    tabs.forEach { d ->
                        NavigationRailItem(
                            selected = current == d.route,
                            onClick = { nav.tab(d.route) },
                            icon = { DestinationIcon(d) },
                            label = { Text(d.label, maxLines = 2) },
                        )
                    }
                }
                if (sidebar) Surface(Modifier.fillMaxHeight(), color = MaterialTheme.colorScheme.surface) {
                    Column(
                        Modifier.width(if (collapsed) 80.dp else 232.dp).verticalScroll(rememberScrollState())
                            .padding(Space.s),
                        verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        IconButton(onClick = { collapsed = !collapsed }) {
                            Icon(Icons.Filled.Menu, contentDescription = stringResource(R.string.toggle_sidebar))
                        }
                        (tabs.filter { it.route != Routes.MORE } + sidebarOnly +
                            Destination(Routes.MORE, stringResource(R.string.settings), Icons.Filled.MoreVert)).forEach { d ->
                            if (collapsed) {
                                IconButton(onClick = { nav.open(d.route) }, modifier = Modifier.fillMaxWidth()) {
                                    if (d.vector != null) Icon(d.vector, d.label)
                                    else Icon(painterResource(d.drawable!!), d.label)
                                }
                            } else {
                                NavigationDrawerItem(
                                    label = { Text(d.label) }, icon = { DestinationIcon(d) },
                                    selected = current == d.route, onClick = { nav.open(d.route) },
                                )
                            }
                        }
                    }
                }
                NavHost(
                    nav, startDestination = tabs.first().route, modifier = Modifier.weight(1f),
                    enterTransition = { fadeIn(tween(150)) }, exitTransition = { fadeOut(tween(90)) },
                    popEnterTransition = { fadeIn(tween(150)) }, popExitTransition = { fadeOut(tween(90)) },
                ) {
                    val back: () -> Unit = { nav.popBackStack() }
                    val showMap: () -> Unit = { nav.tab(Routes.MAP) }

                    composable(Routes.HOME) { HomeScreen(model, nav) }
                    composable(Routes.MAP) { MapScreen(model, role, nav) }
                    composable(Routes.MESSAGES) { MessagesScreen(model, onShowMap = showMap) }
                    composable(Routes.PROFILE) { SettingsScreen(model, role, nav) }
                    composable(Routes.SOS) { SosScreen(model, onBack = back) }
                    composable(Routes.WEATHER) { WeatherScreen(model, onBack = back) }
                    composable(Routes.SHELTERS) { SheltersScreen(model, onBack = back, onShowMap = showMap) }
                    composable(Routes.EVENTS) { EventsScreen(model, onBack = back, onShowMap = showMap) }
                    composable(Routes.MESH) { MeshScreen(model, onBack = back) }
                    composable(Routes.SYNC) { SyncScreen(model, nav, onBack = back) }
                    composable(Routes.CONTACTS) { ContactsScreen(model, onBack = back) }
                    composable(Routes.DETAILS) { DetailsScreen(model, onBack = back) }
                    composable(Routes.OFFLINE_MAPS) { OfflineMapsScreen(onBack = back, onShowMap = showMap) }
                    composable(Routes.PRIVACY) { PrivacyScreen(onBack = back) }
                    composable(Routes.ABOUT) { AboutScreen(model, onBack = back) }

                    composable(Routes.RESCUE_HOME) { RescueHomeScreen(model, nav) }
                    composable(Routes.QUEUE) { QueueScreen(model, role, onShowMap = showMap) }
                    composable(Routes.TEAM) { TeamScreen(model, onShowMap = showMap) }
                    composable(Routes.MORE) { SettingsScreen(model, role, nav) }
                    composable(Routes.MISSIONS) { MissionsScreen(model, role, onBack = back, onShowMap = showMap) }
                    composable(Routes.NOTICES) { NoticesScreen(model, role, nav, onShowMap = showMap) }
                    composable(Routes.NOTICE_COMPOSE) { NoticeComposer(model, onBack = back) }
                    composable(Routes.DAMAGE) { DamageReportScreen(model, onBack = back) }
                    composable(Routes.COMMUNITY_SOS) { SosScreen(model, onBack = back, onBehalf = true) }
                    composable(Routes.SUPPLIES) { SuppliesScreen(model, role, nav, onBack = back) }

                    composable(Routes.COMMAND) { CommandScreen(model, nav) }
                    composable(Routes.ALERT_COMPOSE) { AlertComposer(model, onBack = back) }
                    composable(Routes.TEAMS) { TeamsScreen(model, onBack = back, onShowMap = showMap) }
                    composable(Routes.ANALYTICS) { AnalyticsScreen(model, onBack = back) }
                    composable(Routes.REPORTS) { ReportsScreen(model, role, onBack = back, onShowMap = showMap) }
                }
            }
        }
    }
}

/** Always visible: which app this is, whether there is internet, and what the mesh is doing. */
@Composable
private fun StatusStrip(model: RescueViewModel, role: Role, onClick: () -> Unit) {
    val online by model.online.collectAsStateWithLifecycle()
    val radio by model.radio.collectAsStateWithLifecycle()
    val peers by model.peers.collectAsStateWithLifecycle()
    val linked = peers.map { it.nodeId ?: it.linkId }.distinct().size
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.statusBarsPadding()) {
            BoxWithConstraints {
                // Phones show the portal as an icon so that the two states and Lock always fit.
                val wide = maxWidth >= 600.dp
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = Space.l, end = Space.s),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (role != Role.CITIZEN) {
                        val title = stringResource(if (role == Role.OFFICER) R.string.command_centre else R.string.rescue_team)
                        if (wide) Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        else Icon(
                            painterResource(if (role == Role.OFFICER) R.drawable.ic_monitor else R.drawable.ic_shield),
                            contentDescription = title, tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    // Takes only what is left after Lock; the pills wrap rather than push it off screen.
                    Wrap(
                        Modifier.weight(1f)
                            .clickable(onClickLabel = stringResource(R.string.connectivity_sync), onClick = onClick)
                            .heightIn(min = 48.dp).padding(vertical = Space.s),
                        alignment = Alignment.End,
                    ) {
                        StatusPill(
                            stringResource(if (online) R.string.online else R.string.offline),
                            if (online) Tone.SAFE else Tone.WARNING,
                            icon = if (online) R.drawable.ic_cloud else null,
                        )
                        val (text, tone) = when {
                            !radio.running -> stringResource(R.string.mesh_off) to Tone.NEUTRAL
                            radio.problem != null -> stringResource(R.string.mesh_problem) to Tone.DANGER
                            linked == 0 -> stringResource(R.string.mesh_searching) to Tone.WARNING
                            else -> stringResource(R.string.mesh_peers, linked) to Tone.SAFE
                        }
                        StatusPill(text, tone, icon = R.drawable.ic_bluetooth)
                    }
                    if (role != Role.CITIZEN) {
                        IconButton(onClick = { model.leavePortal() }) {
                            Icon(painterResource(R.drawable.ic_lock), contentDescription = stringResource(R.string.lock))
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}
