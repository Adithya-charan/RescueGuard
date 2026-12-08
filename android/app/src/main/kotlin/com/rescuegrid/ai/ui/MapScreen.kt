package com.rescuegrid.ai.ui

import android.content.Context
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.GeoResult
import com.rescuegrid.ai.data.RiskLevel
import com.rescuegrid.ai.data.inForce
import com.rescuegrid.mesh.Role
import com.rescuegrid.mesh.SosPayload
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

private const val REGION_ZOOM = 9.0
private const val STALE_MS = 3600_000L

/** A MapView whose lifecycle follows the screen it is on. */
@Composable
private fun rememberMapView(): MapView {
    val context = LocalContext.current
    val view = remember { MapView(context).apply { onCreate(Bundle()) } }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, view) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.onPause()
            view.onStop()
            view.onDestroy()
        }
    }
    return view
}

private class Layers(
    val sos: Boolean = true,
    val alerts: Boolean = true,
    val warnings: Boolean = true,
    val events: Boolean = true,
    val reports: Boolean = true,
    val teams: Boolean = true,
    val places: Boolean = true,
    val mosaic: Boolean = false,
    val daily: Boolean = false,
    val rain: Boolean = false,
    val wind: Boolean = false,
    val clouds: Boolean = false,
) {
    private fun flags() = booleanArrayOf(sos, alerts, warnings, events, reports, teams, places, mosaic, daily, rain, wind, clouds)

    fun toggled(index: Int): Layers = of(flags().also { it[index] = !it[index] })

    fun encode(): String = flags().joinToString("") { if (it) "1" else "0" }

    companion object {
        private fun of(f: BooleanArray) = Layers(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11])
        fun decode(code: String) = if (code.length != 12) Layers() else of(BooleanArray(12) { code[it] == '1' })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(model: RescueViewModel, role: Role, nav: NavHostController) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val view = rememberMapView()
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<MapTag?>(null) }
    var showLayers by remember { mutableStateOf(false) }
    var showRisk by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<GeoResult>?>(null) }
    var layerCode by rememberSaveable { mutableStateOf(Layers().encode()) }
    val layers = Layers.decode(layerCode)
    var tilted by rememberSaveable { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var pickedSearch by remember { mutableStateOf<Spot?>(null) }

    val messages by model.messages.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    val warnings by model.warnings.collectAsStateWithLifecycle()
    val outlines by model.outlines.collectAsStateWithLifecycle()
    val places by model.places.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    val focus by model.focus.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val responder = role != Role.CITIZEN
    val (risk, riskUpdated) = currentRisk(model)

    fun moveTo(spot: Spot, zoom: Double) {
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(spot.lat, spot.lon), zoom), 900)
    }

    fun loadStyle(target: MapLibreMap) {
        loadFailed = false
        target.setStyle(Style.Builder().fromUri(STYLE_URL)) { loaded ->
            decorate(loaded, context) { model.repository.api.weatherTiles(it) }
            loadFailed = false
            style = loaded
        }
    }

    LaunchedEffect(Unit) {
        model.loadEvents()
        model.loadWarnings()
        model.restorePlaces()
    }

    LaunchedEffect(view) {
        view.addOnDidFailLoadingMapListener { loadFailed = true }
        view.getMapAsync { ready ->
            map = ready
            // The credits are written out at the bottom of this screen, where these would cover them.
            ready.uiSettings.isLogoEnabled = false
            ready.uiSettings.isAttributionEnabled = false
            ready.uiSettings.isCompassEnabled = false
            // Start where the map was left, else around this person, else the whole world.
            val start = model.focus.value ?: model.mapCamera ?: model.myLocation.value?.copy(zoom = REGION_ZOOM)
            ready.cameraPosition = CameraPosition.Builder()
                .target(LatLng(start?.lat ?: 20.0, start?.lon ?: 30.0))
                .zoom(start?.zoom ?: 1.2)
                .build()
            loadStyle(ready)
            ready.addOnCameraIdleListener {
                val camera = ready.cameraPosition
                camera.target?.let { model.mapCamera = Spot(it.latitude, it.longitude, zoom = camera.zoom) }
            }
            ready.addOnMapClickListener { point ->
                focusManager.clearFocus()
                results = null
                val tag = ready.queryRenderedFeatures(ready.projection.toScreenLocation(point), *TAPPABLE)
                    .firstNotNullOfOrNull { MapTag.read(it) }
                picked = tag
                tag != null
            }
        }
    }

    // First look at the map: the person's own region, if the app may already know where they are.
    LaunchedEffect(map) {
        if (map == null || model.mapCamera != null || model.focus.value != null) return@LaunchedEffect
        if (hasLocationPermission(context)) model.locate()?.let { moveTo(it, REGION_ZOOM) }
    }

    LaunchedEffect(map, focus) {
        val target = focus
        if (map != null && target != null) {
            moveTo(target, target.zoom)
            pickedSearch = target
            // The search box must not go on naming the place that was looked at before.
            query = ""
            results = null
            model.focusOn(null)
        }
    }

    // ---------------------------------------------------------------- data on the map

    val eventsAway = stringResource(R.string.feed_report)
    LaunchedEffect(style, events.value) {
        style?.setFeatures(
            LAYER_EVENTS,
            events.value?.events.orEmpty().map {
                MapTag(
                    "${it.type}: ${it.title}",
                    listOf(eventsAway, it.country, it.level, it.time.orEmpty().take(16), it.source)
                        .filter(String::isNotBlank).joinToString(" · "),
                    it.lat, it.lon, "event", it.id, it.url,
                ).point(MapColors.level(it.level), eventIcon(it.type))
            },
        )
    }

    val officialWarning = stringResource(R.string.official_warning)
    LaunchedEffect(style, outlines, events.value, warnings.value, layers.events, layers.warnings) {
        val loaded = style ?: return@LaunchedEffect
        val features = buildList {
            if (layers.events) events.value?.events.orEmpty().forEach { event ->
                val outline = outlines[event.id] ?: return@forEach
                val tag = MapTag(
                    "${event.type}: ${event.title}", "${event.source} · ${event.time.orEmpty().take(16)}",
                    event.lat, event.lon, "event", event.id, event.url,
                )
                outline.polygons.forEach { polygon ->
                    val color = when {
                        polygon.kind == "forecast" -> MapColors.GREY
                        event.type.startsWith("Flood") -> MapColors.FLOOD
                        else -> MapColors.level(polygon.level.ifBlank { event.level })
                    }
                    add(tag.area(polygon, color))
                }
            }
            if (layers.warnings) {
                val now = System.currentTimeMillis()
                warnings.value?.warnings.orEmpty().filter { it.inForce(now) }.forEach { warning ->
                    val outline = outlines["warning-${warning.id}"] ?: return@forEach
                    val tag = MapTag(
                        "${warning.event}: ${warning.area}", "$officialWarning · ${warning.sender}",
                        warning.lat, warning.lon, "warning", warning.id,
                    )
                    outline.polygons.forEach { add(tag.area(it, MapColors.level(warning.color))) }
                }
            }
        }
        loaded.setFeatures(LAYER_HAZARD, features)
    }

    val unconfirmedPlace = stringResource(R.string.places_note)
    LaunchedEffect(style, places.value) {
        style?.setFeatures(
            LAYER_PLACES,
            places.value?.places.orEmpty().map {
                val (color, icon) = when (it.kind) {
                    "hospital", "clinic" -> MapColors.PLACE_HEALTH to "medical"
                    "police" -> MapColors.FLOOD to "shield"
                    "fire_station" -> MapColors.RED to "fire"
                    else -> MapColors.PLACE_SHELTER to "shelter"
                }
                val kind = it.kind.replace('_', ' ')
                MapTag(it.name.ifBlank { kind }, "$kind · OpenStreetMap. $unconfirmedPlace", it.lat, it.lon, "place", it.id, it.phone)
                    .point(color, icon)
            },
        )
    }

    LaunchedEffect(style, messages) {
        val loaded = style ?: return@LaunchedEffect
        loaded.setFeatures(
            LAYER_AREAS,
            model.alerts(messages)
                .filter { it.inForce && it.alert.lat != null && it.alert.lon != null }
                .map {
                    MapTag(it.alert.title, it.alert.body, it.alert.lat!!, it.alert.lon!!, "alert", it.alert.alertId)
                        .circle((it.alert.radiusKm ?: 1.0).coerceIn(0.1, 500.0), MapColors.level(it.alert.level))
                },
        )
        // Citizens see only their own requests; responders see those addressed to them or public.
        loaded.setFeatures(
            LAYER_SOS,
            model.cases(messages)
                .filter { !it.closed && !it.message.expired() && (responder || it.message.row.own) }
                .mapNotNull { case ->
                    val sos = case.message.body(SosPayload.serializer()) ?: return@mapNotNull null
                    val lat = sos.lat ?: return@mapNotNull null
                    val lon = sos.lon ?: return@mapNotNull null
                    val state = case.status?.status?.let { word(context, MISSION_STATES, it) }.orEmpty()
                    MapTag(
                        "SOS · ${word(context, SOS_CATEGORIES, sos.category)} · ${sos.people}",
                        listOf(sos.landmark, sos.note, state, relative(case.message.row.createdAt * 1000))
                            .filter(String::isNotBlank).joinToString(" · "),
                        lat, lon, "sos", case.message.id,
                    ).point(if (case.status == null) MapColors.RED else MapColors.ORANGE, "medical")
                },
        )
        loaded.setFeatures(
            LAYER_REPORTS,
            Derived.reports(messages)
                .filter { responder || it.message.row.own }
                .filter { it.report.category != REPORT_STOCK && it.report.category != REPORT_REQUEST }
                .mapNotNull { item ->
                    val lat = item.report.lat ?: return@mapNotNull null
                    val lon = item.report.lon ?: return@mapNotNull null
                    val color = when (item.state) {
                        "VERIFIED" -> MapColors.RED
                        "NOT_CONFIRMED" -> MapColors.GREY
                        else -> MapColors.ORANGE
                    }
                    val icon = when (item.report.category) {
                        "FLOODED" -> "drop"
                        REPORT_SHELTER -> "shelter"
                        else -> "flag"
                    }
                    val state = item.state?.let { word(context, MISSION_STATES, it) }
                        ?: context.getString(R.string.unverified_report)
                    MapTag(
                        word(context, REPORT_KINDS, item.report.category),
                        listOf(item.report.note, state, item.message.row.verifiedName.orEmpty())
                            .filter(String::isNotBlank).joinToString(" · "),
                        lat, lon, "report", item.message.id,
                    ).point(color, icon)
                },
        )
        // A team appears only where one of its members chose to share a position in team chat.
        loaded.setFeatures(
            LAYER_TEAMS,
            if (!responder) emptyList() else Derived.team(messages)
                .filter { it.second.lat != null && it.second.lon != null }
                .groupBy { it.first.row.senderKeyId }
                .map { (_, shared) -> shared.maxBy { it.first.row.createdAt } }
                .map { (message, text) ->
                    MapTag(
                        message.row.verifiedName ?: text.from,
                        relative(message.row.createdAt * 1000), text.lat!!, text.lon!!, "team", message.id,
                    ).point(MapColors.FLOOD, "people")
                },
        )
    }

    val youAreHere = stringResource(R.string.you_are_here)
    val selectedPlace = stringResource(R.string.selected_place)
    LaunchedEffect(style, me, pickedSearch) {
        style?.setFeatures(
            LAYER_ME,
            listOfNotNull(me?.let {
                MapTag(youAreHere, "±${it.accuracyM?.toInt() ?: "?"} m · ${relative(it.time ?: 0)}", it.lat, it.lon, "pick")
                    .point(MapColors.ME)
            }),
        )
        style?.setFeatures(
            LAYER_PICK,
            listOfNotNull(pickedSearch?.let {
                MapTag(it.label.ifBlank { selectedPlace }, coordinates(it.lat, it.lon), it.lat, it.lon, "pick").point(MapColors.PICK)
            }),
        )
    }

    LaunchedEffect(style, layerCode) {
        val loaded = style ?: return@LaunchedEffect
        loaded.show(LAYER_SOS, layers.sos)
        loaded.show(LAYER_AREAS, layers.alerts)
        loaded.show(LAYER_EVENTS, layers.events)
        loaded.show(LAYER_REPORTS, layers.reports)
        loaded.show(LAYER_TEAMS, layers.teams)
        loaded.show(LAYER_PLACES, layers.places)
        loaded.show(RASTER_MOSAIC, layers.mosaic)
        loaded.show(RASTER_DAILY, layers.daily)
        loaded.show(RASTER_RAIN, layers.rain)
        loaded.show(RASTER_WIND, layers.wind)
        loaded.show(RASTER_CLOUDS, layers.clouds)
    }

    // ---------------------------------------------------------------- actions

    fun setTilt(on: Boolean) {
        val ready = map ?: return
        tilted = on
        // Tilting the whole globe looks broken, so only come closer when a place has been chosen.
        if (ready.cameraPosition.zoom < 4) {
            note = context.getString(R.string.zoom_in_first)
            return
        }
        ready.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder(ready.cameraPosition)
                    .tilt(if (on) 60.0 else 0.0)
                    .zoom(if (on && ready.cameraPosition.zoom < 14.5) 15.5 else ready.cameraPosition.zoom)
                    .build(),
            ),
            700,
        )
    }

    fun resetNorth() {
        val ready = map ?: return
        tilted = false
        ready.animateCamera(
            CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(ready.cameraPosition).bearing(0.0).tilt(0.0).build()),
            500,
        )
    }

    val locate = rememberLocationAccess { granted ->
        if (granted) model.launch {
            val spot = model.locate()
            if (spot != null) moveTo(spot, 13.0) else note = context.getString(R.string.location_not_found)
        } else note = context.getString(R.string.location_denied)
    }

    fun runSearch() {
        focusManager.clearFocus()
        val text = query.trim()
        if (text.length < 2) return
        model.launch {
            val found = model.search(text)
            results = found
            if (found.isEmpty()) note = context.getString(R.string.search_nothing)
        }
    }

    fun placesAround(spot: Spot) {
        layerCode = if (layers.places) layerCode else layers.toggled(6).encode()
        model.loadPlaces(spot)
        moveTo(spot, 13.0)
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())

        // ------------------------------------------------------------ top: search, risk, problems
        Column(
            Modifier.align(Alignment.TopCenter).widthIn(max = 560.dp).padding(Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            Surface(shape = CircleShape, shadowElevation = 3.dp) {
                TextField(
                    query, { query = it.take(80); results = null }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_place), maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = ""; results = null; pickedSearch = null }) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dismiss))
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            results?.takeIf { it.isNotEmpty() }?.let { list ->
                Surface(shape = MaterialTheme.shapes.large, shadowElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth()) {
                        list.forEach { result ->
                            val label = listOf(result.name, result.state, result.country)
                                .filter(String::isNotBlank).joinToString(", ")
                            Text(
                                label,
                                Modifier.fillMaxWidth().clickable {
                                    val spot = Spot(result.lat, result.lon, label)
                                    results = null
                                    query = label
                                    pickedSearch = spot
                                    moveTo(spot, 11.0)
                                }.heightIn(min = 48.dp).padding(Space.m),
                            )
                        }
                    }
                }
            }
            if (results == null) RiskPill(risk.level) { showRisk = true }
            if (loadFailed) Banner(
                stringResource(R.string.map_load_failed), Tone.WARNING,
                action = stringResource(R.string.try_again), onAction = { map?.let { loadStyle(it) } },
            )
            val problem = events.problem ?: warnings.problem
            if (problem != null) {
                val saved = maxOf(events.fetchedAt, warnings.fetchedAt)
                val age = if (saved > 0 && System.currentTimeMillis() - saved > STALE_MS) {
                    " · " + stringResource(R.string.data_saved, ago(saved))
                } else ""
                Banner(
                    problemText(problem) + age, Tone.WARNING,
                    action = stringResource(R.string.try_again), onAction = { model.loadEvents(); model.loadWarnings() },
                )
            }
            places.problem?.let { Banner("${stringResource(R.string.shelters)}: ${problemText(it)}", Tone.WARNING) }
            if (places.loading) Banner(stringResource(R.string.places_loading))
            note?.let { text -> Banner(text, onDismiss = { note = null }) }
        }

        // ------------------------------------------------------------ right: map controls
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = Space.s, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            val layersLabel = stringResource(R.string.map_layers)
            MapButton(layersLabel, onClick = { showLayers = true }) { AppIcon(R.drawable.ic_layers) }
            val tiltLabel = stringResource(if (tilted) R.string.flat_2d else R.string.tilt_3d)
            MapButton(tiltLabel, onClick = { setTilt(!tilted) }) {
                Text(if (tilted) "2D" else "3D", style = MaterialTheme.typography.labelLarge)
            }
            MapButton(stringResource(R.string.reset_north), onClick = { resetNorth() }) { AppIcon(R.drawable.ic_compass) }
            MapButton(stringResource(R.string.my_location), onClick = locate) { Icon(Icons.Filled.LocationOn, null) }
        }

        // ------------------------------------------------------------ bottom: what is on screen, and credits
        Column(Modifier.align(Alignment.BottomStart).padding(end = 72.dp)) {
            val imageryNote = listOfNotNull(
                stringResource(R.string.mosaic_note).takeIf { layers.mosaic },
                stringResource(R.string.daily_note).takeIf { layers.daily },
                stringResource(R.string.weather_note).takeIf { layers.rain || layers.wind || layers.clouds },
            )
            imageryNote.forEach { MapCaption(it) }
            MapCaption(
                "© OpenStreetMap contributors · © OpenMapTiles · OpenFreeMap · Terrain Tiles (AWS)" +
                    (if (layers.mosaic) " · Sentinel-2 cloudless 2016 by EOX, CC BY 4.0 (modified Copernicus Sentinel data)" else "") +
                    (if (layers.daily) " · NASA GIBS" else "") +
                    (if (layers.rain || layers.wind || layers.clouds) " · © OpenWeather" else ""),
            )
        }
    }

    if (showRisk) {
        ModalBottomSheet(onDismissRequest = { showRisk = false }) {
            Column(Modifier.padding(Space.l)) {
                RiskCard(risk, riskUpdated, onShareLocation = if (me == null) locate else null)
                Spacer(Modifier.size(Space.xl))
            }
        }
    }

    if (showLayers) {
        ModalBottomSheet(onDismissRequest = { showLayers = false }) {
            LayerSheet(
                layers, responder,
                onToggle = { layerCode = layers.toggled(it).encode() },
                onPlaces = {
                    val camera = map?.cameraPosition
                    val target = camera?.target
                    if (target == null || camera.zoom < 9) {
                        note = context.getString(R.string.zoom_in_first)
                    } else placesAround(Spot(target.latitude, target.longitude))
                    showLayers = false
                },
                onSaveOffline = {
                    val ready = map
                    if (ready == null || ready.cameraPosition.zoom < 10) note = context.getString(R.string.zoom_in_first)
                    else downloadVisibleArea(context, ready) { note = it }
                    showLayers = false
                },
            )
        }
    }

    picked?.let { tag ->
        ModalBottomSheet(onDismissRequest = { picked = null }) {
            DetailSheet(
                model, role, nav, tag, settings.language,
                onPlaces = { picked = null; placesAround(it) },
                onClose = { picked = null },
            )
        }
    }
}

@Composable
private fun MapButton(label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    SmallFloatingActionButton(
        onClick = onClick,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
    ) { content() }
}

@Composable
private fun MapCaption(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)).padding(horizontal = 6.dp),
    )
}

/** One line saying what is known about danger here; tap for the details. */
@Composable
private fun RiskPill(level: RiskLevel, onClick: () -> Unit) {
    val (text, tone) = when (level) {
        RiskLevel.UNDER_WARNING -> R.string.risk_warning to Tone.DANGER
        RiskLevel.MAY_BE_AFFECTED -> R.string.risk_possible to Tone.WARNING
        RiskLevel.NO_KNOWN_ALERT -> R.string.risk_none to Tone.INFO
        RiskLevel.UNAVAILABLE -> R.string.risk_unavailable to Tone.NEUTRAL
    }
    val (container, content) = tone.colors()
    Surface(shape = MaterialTheme.shapes.medium, color = container, shadowElevation = 2.dp, modifier = Modifier.clickable(onClick = onClick)) {
        Row(Modifier.heightIn(min = 40.dp).padding(horizontal = Space.m), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(R.drawable.ic_shield, modifier = Modifier.size(18.dp), tint = content)
            Spacer(Modifier.width(Space.s))
            Text(
                stringResource(text), style = MaterialTheme.typography.labelMedium, color = content,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LayerSheet(
    layers: Layers,
    responder: Boolean,
    onToggle: (Int) -> Unit,
    onPlaces: () -> Unit,
    onSaveOffline: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Text(stringResource(R.string.map_layers), style = MaterialTheme.typography.titleLarge)
        SettingsGroup(stringResource(R.string.group_emergency)) {
            SwitchRow(R.drawable.ic_medical, stringResource(R.string.layer_sos), layers.sos, { onToggle(0) })
            SwitchRow(R.drawable.ic_megaphone, stringResource(R.string.layer_alerts), layers.alerts, { onToggle(1) })
            if (responder) {
                SwitchRow(R.drawable.ic_flag, stringResource(R.string.damage_reports), layers.reports, { onToggle(4) })
                SwitchRow(R.drawable.ic_people, stringResource(R.string.layer_teams), layers.teams, { onToggle(5) },
                    subtitle = stringResource(R.string.layer_teams_note))
            }
            SwitchRow(R.drawable.ic_shelter, stringResource(R.string.shelters), layers.places, { onToggle(6) }, divider = false)
        }
        SecondaryButton(stringResource(R.string.find_places_here), onClick = onPlaces, icon = R.drawable.ic_shelter)
        SettingsGroup(stringResource(R.string.group_hazards)) {
            SwitchRow(R.drawable.ic_shield, stringResource(R.string.layer_warnings), layers.warnings, { onToggle(2) },
                subtitle = stringResource(R.string.layer_warnings_note))
            SwitchRow(R.drawable.ic_globe, stringResource(R.string.world_events), layers.events, { onToggle(3) }, divider = false)
        }
        SettingsGroup(stringResource(R.string.group_imagery)) {
            SwitchRow(R.drawable.ic_image, stringResource(R.string.layer_mosaic), layers.mosaic, { onToggle(7) },
                subtitle = stringResource(R.string.mosaic_note))
            SwitchRow(R.drawable.ic_globe, stringResource(R.string.layer_daily), layers.daily, { onToggle(8) },
                subtitle = stringResource(R.string.daily_note), divider = false)
        }
        SettingsGroup(stringResource(R.string.group_weather)) {
            SwitchRow(R.drawable.ic_drop, stringResource(R.string.layer_rain), layers.rain, { onToggle(9) })
            SwitchRow(R.drawable.ic_route, stringResource(R.string.layer_wind), layers.wind, { onToggle(10) })
            SwitchRow(R.drawable.ic_cloud, stringResource(R.string.layer_clouds), layers.clouds, { onToggle(11) }, divider = false)
        }
        SecondaryButton(stringResource(R.string.download_area), onClick = onSaveOffline, icon = R.drawable.ic_layers)
        SectionTitle(stringResource(R.string.legend_title))
        listOf(
            MapColors.RED to R.string.legend_red,
            MapColors.ORANGE to R.string.legend_orange,
            MapColors.YELLOW to R.string.legend_yellow,
            MapColors.GREEN to R.string.legend_green,
            MapColors.GREY to R.string.legend_grey,
            MapColors.FLOOD to R.string.legend_blue,
        ).forEach { (color, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).background(Color(android.graphics.Color.parseColor(color)), CircleShape))
                Spacer(Modifier.width(Space.s))
                Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Muted(stringResource(R.string.legend_dashed))
        Muted(stringResource(R.string.terrain_note))
        Spacer(Modifier.size(Space.xl))
    }
}

/** Everything known about the tapped marker, with its source, and what can be done from here. */
@Composable
private fun DetailSheet(
    model: RescueViewModel,
    role: Role,
    nav: NavHostController,
    tag: MapTag,
    language: String,
    onPlaces: (Spot) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val messages by model.messages.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    val warnings by model.warnings.collectAsStateWithLifecycle()
    val outlines by model.outlines.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    val speak = rememberSpeaker(language)

    val event = if (tag.kind == "event") events.value?.events?.firstOrNull { it.id == tag.ref } else null
    val warning = if (tag.kind == "warning") warnings.value?.warnings?.firstOrNull { it.id == tag.ref } else null
    val alert = if (tag.kind == "alert") model.alerts(messages).firstOrNull { it.alert.alertId == tag.ref } else null
    var areaAsked by remember(tag.ref) { mutableStateOf(false) }
    LaunchedEffect(tag.ref) { warning?.let { model.loadOutline(it) } }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Text(tag.title, style = MaterialTheme.typography.titleLarge)
        var spoken = tag.title
        when {
            warning != null -> {
                val outline = outlines["warning-${warning.id}"]
                Wrap {
                    StatusPill(stringResource(R.string.official_warning), levelTone(if (warning.color == "red") "DANGER" else "WARNING"))
                    if (warning.severity.isNotBlank()) StatusPill(warning.severity, Tone.NEUTRAL)
                }
                val words = outline?.headline?.ifBlank { null } ?: warning.message
                Text(words, style = MaterialTheme.typography.bodyLarge)
                spoken += ". $words"
                outline?.instruction?.ifBlank { null }?.let {
                    Text(stringResource(R.string.instructions), style = MaterialTheme.typography.titleSmall)
                    Text(it, style = MaterialTheme.typography.bodyLarge)
                    spoken += ". $it"
                }
                if (warning.end.isNotBlank()) Muted(stringResource(R.string.valid_until, warning.end.replace('T', ' ').take(16) + " IST"))
                Muted("${warning.source} · ${warning.sender}")
            }
            event != null -> {
                Wrap {
                    StatusPill(stringResource(R.string.feed_report), Tone.INFO)
                    if (event.level.isNotBlank()) StatusPill(event.level, levelTone(if (event.level == "RED") "DANGER" else "WARNING"))
                }
                Muted(listOf(event.country, event.time.orEmpty().replace('T', ' ').take(16)).filter(String::isNotBlank).joinToString(" · "))
                Muted(stringResource(R.string.source_named, event.source))
                Muted(stringResource(R.string.confidence_unknown))
                val outline = outlines[event.id]
                if (outline != null && outline.polygons.isEmpty()) Muted(stringResource(R.string.no_area))
                else if (outline == null && event.source == "GDACS") {
                    SecondaryButton(
                        stringResource(if (areaAsked) R.string.area_loading else R.string.show_area),
                        onClick = { areaAsked = true; model.loadOutline(event) },
                    )
                } else if (outline == null) Muted(stringResource(R.string.no_area))
                if (outline?.polygons?.any { it.kind == "forecast" } == true) Muted(stringResource(R.string.legend_dashed))
                if (outline?.polygons?.any { it.kind == "shaking" } == true) Muted(stringResource(R.string.shaking_note))
            }
            alert != null -> {
                Wrap {
                    StatusPill(stringResource(R.string.officer_alert), levelTone(alert.alert.level))
                    StatusPill(levelName(alert.alert.level), levelTone(alert.alert.level))
                }
                Text(alert.alert.body, style = MaterialTheme.typography.bodyLarge)
                spoken += ". ${alert.alert.body}"
                Muted("${alert.message.row.verifiedName.orEmpty()} · ${agoSec(alert.message.row.createdAt)}")
                Muted(stringResource(R.string.circle_note))
            }
            else -> if (tag.detail.isNotBlank()) Text(tag.detail, style = MaterialTheme.typography.bodyLarge)
        }
        me?.takeIf { tag.kind != "pick" }?.let {
            Muted(stringResource(R.string.from_you, distanceKm(it.lat, it.lon, tag.lat, tag.lon).toInt()))
        }

        Wrap {
            TextButton(onClick = { openInMapsApp(context, tag.lat, tag.lon, tag.title) }) {
                Text(stringResource(R.string.open_directions))
            }
            TextButton(onClick = { speak(spoken) }) { Text(stringResource(R.string.read_aloud)) }
            TextButton(onClick = { onClose(); model.loadWeather(Spot(tag.lat, tag.lon, tag.title)); nav.open(Routes.WEATHER) }) {
                Text(stringResource(R.string.weather_here))
            }
            if (tag.kind != "place") {
                TextButton(onClick = { onPlaces(me ?: Spot(tag.lat, tag.lon)) }) { Text(stringResource(R.string.nearby_help)) }
            }
            if (tag.kind == "sos" && role != Role.CITIZEN) {
                TextButton(onClick = { onClose(); nav.tab(Routes.QUEUE) }) { Text(stringResource(R.string.open_requests)) }
            }
            if (tag.kind == "place" && tag.url.isNotBlank()) {
                TextButton(onClick = { openDialer(context, tag.url) }) { Text(tag.url) }
            }
            if (tag.kind == "event" && tag.url.isNotBlank()) {
                TextButton(onClick = { openWeb(context, tag.url) }) { Text(stringResource(R.string.source_page)) }
            }
        }
        Text(stringResource(R.string.directions_note), style = MaterialTheme.typography.bodySmall, color = LocalStatus.current.muted)
        Spacer(Modifier.size(Space.xl))
    }
}

/**
 * Saves the tiles for what is on screen so this area still draws without internet. Zoom is capped to
 * keep the download modest and polite to the free tile service.
 */
private fun downloadVisibleArea(context: Context, map: MapLibreMap, report: (String) -> Unit) {
    val bounds = map.projection.visibleRegion.latLngBounds
    val zoom = map.cameraPosition.zoom
    val definition = OfflineTilePyramidRegionDefinition(
        STYLE_URL, bounds, zoom.coerceAtLeast(10.0), 15.0, context.resources.displayMetrics.density,
    )
    val manager = OfflineManager.getInstance(context)
    manager.setOfflineMapboxTileCountLimit(6000)
    report(context.getString(R.string.download_starting))
    val date = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date())
    manager.createOfflineRegion(
        definition,
        "${"%.3f, %.3f".format(bounds.center.latitude, bounds.center.longitude)} · $date".toByteArray(),
        object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(offlineRegion: OfflineRegion) {
                offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(status: OfflineRegionStatus) {
                        if (status.isComplete) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            report(context.getString(R.string.download_saved, (status.completedResourceSize / (1024 * 1024)).toInt()))
                        } else {
                            report(
                                context.getString(
                                    R.string.download_progress,
                                    status.completedResourceCount.toInt(), status.requiredResourceCount.toInt(),
                                ),
                            )
                        }
                    }

                    override fun onError(error: OfflineRegionError) {
                        report(context.getString(R.string.download_problem, error.reason))
                    }

                    override fun mapboxTileCountLimitExceeded(limit: Long) {
                        offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                        report(context.getString(R.string.download_too_big))
                    }
                })
                offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
            }

            override fun onError(error: String) {
                report(context.getString(R.string.download_problem, error))
            }
        },
    )
}
