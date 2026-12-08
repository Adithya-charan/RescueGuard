package com.rescuegrid.ai.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.GeoResult
import com.rescuegrid.ai.data.inForce
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun clock(epochSeconds: Long) = SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(epochSeconds * 1000))

/** Choose a place anywhere in the world: by name, or where this phone is. */
@Composable
fun PlacePicker(model: RescueViewModel, onPick: (Spot) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<GeoResult>>(emptyList()) }
    var note by remember { mutableStateOf<String?>(null) }
    val here = stringResource(R.string.my_location)
    val context = LocalContext.current
    val locate = rememberLocationAccess { granted ->
        if (granted) model.launch {
            val spot = model.locate()
            if (spot != null) onPick(spot.copy(label = here)) else note = context.getString(R.string.location_not_found)
        } else note = context.getString(R.string.location_denied)
    }
    Field(query, { query = it.take(80) }, stringResource(R.string.search_place))
    Wrap {
        TextButton(
            enabled = query.trim().length >= 2,
            onClick = {
                note = null
                model.launch {
                    results = model.search(query.trim())
                    if (results.isEmpty()) note = context.getString(R.string.search_nothing)
                }
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.search_place)) }
        TextButton(onClick = locate, modifier = Modifier.heightIn(min = 48.dp)) { Text(here) }
    }
    results.forEach { r ->
        val label = listOf(r.name, r.state, r.country).filter(String::isNotBlank).joinToString(", ")
        TextButton(
            onClick = { results = emptyList(); query = ""; onPick(Spot(r.lat, r.lon, label)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(label) }
    }
    note?.let { Muted(it) }
}

/** Loading, trouble and age of a downloaded answer. */
@Composable
private fun <T> Freshness(state: Loaded<T>) {
    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.problem?.let { Banner(problemText(it), Tone.WARNING) }
    if (state.value != null && state.fetchedAt > 0) Muted(stringResource(R.string.data_saved, ago(state.fetchedAt)))
}

private fun readable(code: String) = code.replace('_', ' ').lowercase()

@Composable
fun WeatherScreen(model: RescueViewModel, onBack: () -> Unit) {
    val weather by model.weather.collectAsStateWithLifecycle()
    val river by model.river.collectAsStateWithLifecycle()
    val spot by model.weatherSpot.collectAsStateWithLifecycle()
    val warnings by model.warnings.collectAsStateWithLifecycle()
    val me by model.myLocation.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.loadWarnings() }

    Screen(stringResource(R.string.forecast), onBack) {
        // Official warnings first: they are not the same thing as the forecasts further down.
        SectionTitle(stringResource(R.string.official_warnings_india))
        Freshness(warnings)
        warnings.value?.sources?.filterValues { it != "OK" }?.forEach { (name, code) ->
            Muted(stringResource(R.string.source_unavailable, name, readable(code)))
        }
        val now = System.currentTimeMillis()
        val near = warnings.value?.warnings.orEmpty()
            .filter { it.inForce(now) }
            .sortedBy { w -> (spot ?: me)?.let { distanceKm(it.lat, it.lon, w.lat, w.lon) } ?: 0.0 }
        if (warnings.value != null && near.isEmpty()) Muted(stringResource(R.string.no_official_warnings))
        near.take(5).forEach { w ->
            Panel(tone = if (w.color == "red") Tone.DANGER else Tone.WARNING) {
                Text("${w.event} · ${w.severity}", style = MaterialTheme.typography.titleSmall)
                Text(w.area, style = MaterialTheme.typography.bodyMedium)
                Text(w.message, style = MaterialTheme.typography.bodyMedium, maxLines = 5)
                val from = (spot ?: me)?.let { " · " + stringResource(R.string.from_you, distanceKm(it.lat, it.lon, w.lat, w.lon).toInt()) }
                Muted("${w.sender}${from.orEmpty()}")
            }
        }

        SectionTitle(stringResource(R.string.weather))
        PlacePicker(model) { model.loadWeather(it) }
        val chosen = spot ?: run {
            Muted(stringResource(R.string.choose_place))
            return@Screen
        }
        Text(chosen.label.ifBlank { coordinates(chosen.lat, chosen.lon) }, style = MaterialTheme.typography.titleMedium)

        Freshness(weather)
        weather.value?.openweather?.let { w ->
            Panel {
                StatusPill(stringResource(R.string.observation), Tone.INFO)
                Text("${w.observed.tempC.roundToInt()} °C · ${w.observed.text}", style = MaterialTheme.typography.titleMedium)
                Muted(stringResource(R.string.humidity_wind, w.observed.humidity, "${w.observed.windMs}"))
                w.observed.rain1hMm?.let { Muted(stringResource(R.string.rain_hour, "$it")) }
                Muted("${clock(w.observed.time)} · ${w.place}")
            }
            Panel {
                StatusPill(stringResource(R.string.prediction), Tone.NEUTRAL)
                Text(stringResource(R.string.rain_next_day, "${w.rainNext24hMm}"), style = MaterialTheme.typography.titleSmall)
                w.forecast.take(8).forEach {
                    Muted("${clock(it.time)}  ${it.tempC.roundToInt()} °C  ${it.rainMm} mm  ${it.windMs} m/s  ${it.text}")
                }
                Muted("${w.source} · ${w.fetchedAt.replace('T', ' ').take(16)}")
            }
        }
        weather.value?.sources?.filterValues { it != "OK" }?.forEach { (name, code) ->
            Muted(stringResource(R.string.source_unavailable, name, readable(code)))
        }

        Freshness(river)
        river.value?.let { r ->
            Panel {
                StatusPill(stringResource(R.string.prediction), Tone.NEUTRAL)
                Text(stringResource(R.string.river_flow), style = MaterialTheme.typography.titleSmall)
                if (r.dischargeM3s.all { it == null }) Muted(stringResource(R.string.no_river))
                else r.dates.zip(r.dischargeM3s).forEach { (date, value) ->
                    Muted("$date   ${value?.let { "%.1f".format(it) } ?: "—"}")
                }
                Muted(r.note)
                Muted(r.source)
            }
        }
        Muted(stringResource(R.string.not_a_warning))
    }
}

private val PLACE_KINDS = listOf(
    "all" to R.string.all_kinds, "hospital" to R.string.kind_hospital, "clinic" to R.string.kind_clinic,
    "shelter" to R.string.kind_shelter, "assembly_point" to R.string.kind_assembly, "police" to R.string.kind_police,
    "fire_station" to R.string.kind_fire,
)

@Composable
fun SheltersScreen(model: RescueViewModel, onBack: () -> Unit, onShowMap: () -> Unit) {
    val context = LocalContext.current
    val places by model.places.collectAsStateWithLifecycle()
    var origin by remember { mutableStateOf<Spot?>(null) }
    var kind by rememberSaveable { mutableStateOf("all") }

    // Show the last saved area immediately, even offline.
    LaunchedEffect(Unit) { model.restorePlaces() }

    Screen(stringResource(R.string.shelters), onBack) {
        PlacePicker(model) { origin = it; model.loadPlaces(it) }
        Freshness(places)
        places.value?.let { Muted("${it.note} ${it.source}") }
        Choices(PLACE_KINDS.map { (code, label) -> code to stringResource(label) }, kind, { kind = it })
        val from = origin
        val shown = places.value?.places.orEmpty()
            .filter { kind == "all" || it.kind == kind }
            .sortedBy { from?.let { o -> distanceKm(o.lat, o.lon, it.lat, it.lon) } ?: 0.0 }
        if (places.value != null && shown.isEmpty()) Muted(stringResource(R.string.nothing_mapped))
        shown.take(60).forEach { place ->
            val title = place.name.ifBlank { place.kind.replace('_', ' ').replaceFirstChar(Char::uppercase) }
            Panel {
                Text(title, style = MaterialTheme.typography.titleSmall)
                val distance = from?.let {
                    " · " + stringResource(R.string.straight_line, "%.1f".format(distanceKm(it.lat, it.lon, place.lat, place.lon)))
                }
                Muted(place.kind.replace('_', ' ') + distance.orEmpty())
                Wrap {
                    TextButton(onClick = { model.focusOn(Spot(place.lat, place.lon, title, zoom = 15.0)); onShowMap() }) {
                        Text(stringResource(R.string.nav_map))
                    }
                    TextButton(onClick = { openInMapsApp(context, place.lat, place.lon, title) }) {
                        Text(stringResource(R.string.open_directions))
                    }
                    if (place.phone.isNotBlank()) {
                        TextButton(onClick = { openDialer(context, place.phone) }) { Text(place.phone) }
                    }
                }
            }
        }
    }
}

@Composable
fun EventsScreen(model: RescueViewModel, onBack: () -> Unit, onShowMap: () -> Unit) {
    val context = LocalContext.current
    val events by model.events.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf("*") }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { model.loadEvents() }

    Screen(stringResource(R.string.world_events), onBack) {
        Freshness(events)
        SecondaryButton(stringResource(R.string.refresh), onClick = { model.loadEvents() })
        val all = events.value?.events.orEmpty()
        val types = listOf("*" to stringResource(R.string.all_kinds)) + all.map { it.type }.distinct().sorted().map { it to it }
        Choices(types, filter, { filter = it })
        Field(query, { query = it.take(60) }, stringResource(R.string.filter_events))
        events.value?.sources?.filterValues { it != "OK" }?.forEach { (name, code) ->
            Muted(stringResource(R.string.source_unavailable, name, readable(code)))
        }
        val shown = all.filter { filter == "*" || it.type == filter }
            .filter { query.isBlank() || "${it.title} ${it.country}".contains(query.trim(), ignoreCase = true) }
        if (events.value != null) Muted(stringResource(R.string.event_count, shown.size))
        shown.take(80).forEach { event ->
            Panel {
                Text("${event.type}: ${event.title}", style = MaterialTheme.typography.titleSmall)
                Muted(
                    listOf(event.country, event.level, event.time.orEmpty().replace('T', ' ').take(16), event.source)
                        .filter(String::isNotBlank).joinToString(" · "),
                )
                Wrap {
                    // A disaster covers a region, so show the coast and towns around it.
                    TextButton(onClick = {
                        model.loadOutline(event)
                        model.focusOn(Spot(event.lat, event.lon, event.title, zoom = 5.0))
                        onShowMap()
                    }) { Text(stringResource(R.string.nav_map)) }
                    if (event.url.isNotBlank()) {
                        TextButton(onClick = { openWeb(context, event.url) }) { Text(stringResource(R.string.source_page)) }
                    }
                }
            }
        }
    }
}
