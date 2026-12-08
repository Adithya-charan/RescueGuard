package com.rescuegrid.ai.ui

import android.annotation.SuppressLint
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rescuegrid.ai.RescueApp
import com.rescuegrid.ai.data.ActiveAlert
import com.rescuegrid.ai.data.ApiException
import com.rescuegrid.ai.data.Derived
import com.rescuegrid.ai.data.DisasterEvent
import com.rescuegrid.ai.data.DisasterResponse
import com.rescuegrid.ai.data.GeoResult
import com.rescuegrid.ai.data.GeocodeResponse
import com.rescuegrid.ai.data.Message
import com.rescuegrid.ai.data.Notice
import com.rescuegrid.ai.data.Outline
import com.rescuegrid.ai.data.PlacesResponse
import com.rescuegrid.ai.data.RiverResponse
import com.rescuegrid.ai.data.SendResult
import com.rescuegrid.ai.data.Warning
import com.rescuegrid.ai.data.WarningsResponse
import com.rescuegrid.ai.data.WeatherResponse
import com.rescuegrid.ai.data.inForce
import com.rescuegrid.ai.mesh.BleTransport
import com.rescuegrid.mesh.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlin.coroutines.resume

data class Spot(
    val lat: Double,
    val lon: Double,
    val label: String = "",
    val accuracyM: Float? = null,
    val time: Long? = null,
    /** How close the map should come when asked to show this spot: street scale unless stated. */
    val zoom: Double = 11.0,
)

/** Why a data screen could not refresh. The screen words it in the chosen language. */
enum class Problem { OFFLINE, SOURCE_DOWN, SERVER_ERROR, UNREACHABLE }

/** What a data screen shows: the last good answer, when it was fetched, and any current problem. */
data class Loaded<T>(val value: T? = null, val fetchedAt: Long = 0, val loading: Boolean = false, val problem: Problem? = null)

private fun nowSec() = System.currentTimeMillis() / 1000

private const val OUTLINE_FRESH_MS = 30 * 60_000L
private const val WARNING_REACH_KM = 400.0

class RescueViewModel(app: Application) : AndroidViewModel(app) {
    private val rescue = app as RescueApp
    val repository = rescue.repository

    val settings = repository.prefs.settings
    val messages: StateFlow<List<Message>> =
        repository.messages.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val peers = repository.peers
    val radio = BleTransport.state
    val online = rescue.online
    val log = repository.log
    val syncState = repository.syncState

    /** The role this phone may act as: a stored preference alone never grants a responder view. */
    fun effectiveRole(view: String): Role {
        val cert = repository.identity.activeCert()?.role ?: Role.CITIZEN
        val wanted = Role.entries.firstOrNull { it.name == view } ?: Role.CITIZEN
        return if (wanted.code <= cert.code) wanted else cert
    }

    // ------------------------------------------------------------------ responder portals

    private val _portal = MutableStateFlow<Role?>(null)
    /** The portal whose sign-in screen is being asked for, if any. */
    val portal = _portal.asStateFlow()

    private val _unlocked = MutableStateFlow(false)
    /** Held in memory only: after the app restarts a portal asks for its PIN again. */
    val unlocked = _unlocked.asStateFlow()

    fun openPortal(role: Role) { _portal.value = role }

    fun enterPortal(role: Role) {
        val current = settings.value
        _unlocked.value = true
        if (!current.onboarded) repository.prefs.finishOnboarding(role.name, current.name, current.phone)
        else repository.prefs.setView(role.name)
        _portal.value = null
    }

    /** Back to the citizen app. The credential stays on the phone, behind the PIN. */
    fun leavePortal() {
        _unlocked.value = false
        _portal.value = null
        repository.prefs.setView(Role.CITIZEN.name)
    }

    // ------------------------------------------------------------------ derived views

    fun alerts(all: List<Message>) = Derived.alerts(all, nowSec())
    fun notices(all: List<Message>) = Derived.notices(all, nowSec())
    fun cases(all: List<Message>) = Derived.cases(all)

    /** The team name inside this phone's credential. */
    val teamName: String get() = repository.identity.activeCert()?.name.orEmpty()

    // ------------------------------------------------------------------ actions

    fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun send(onResult: (SendResult) -> Unit = {}, block: suspend () -> SendResult) = launch { onResult(block()) }

    // ------------------------------------------------------------------ location (only when asked)

    private val _myLocation = MutableStateFlow<Spot?>(null)
    val myLocation = _myLocation.asStateFlow()

    @SuppressLint("MissingPermission")
    suspend fun locate(): Spot? {
        val context = getApplication<Application>()
        val manager = context.getSystemService(LocationManager::class.java)
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val fresh: Location? = withTimeoutOrNull(20_000) {
            val provider = providers.firstOrNull() ?: return@withTimeoutOrNull null
            suspendCancellableCoroutine { continuation ->
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        val cancel = CancellationSignal()
                        continuation.invokeOnCancellation { cancel.cancel() }
                        manager.getCurrentLocation(provider, cancel, ContextCompat.getMainExecutor(context)) {
                            continuation.resume(it)
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        manager.requestSingleUpdate(provider, { continuation.resume(it) }, Looper.getMainLooper())
                    }
                } catch (e: SecurityException) {
                    continuation.resume(null)
                }
            }
        }
        val best = fresh ?: runCatching {
            providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
        }.getOrNull()
        return best?.let { Spot(it.latitude, it.longitude, "", it.accuracy, it.time) }
            ?.also {
                _myLocation.value = it
                // The warnings nearest the new position may not have their outlines yet.
                launch { loadOutlines() }
            }
    }

    // ------------------------------------------------------------------ map focus

    private val _focus = MutableStateFlow<Spot?>(null)
    val focus = _focus.asStateFlow()
    fun focusOn(spot: Spot?) { _focus.value = spot }

    // ------------------------------------------------------------------ global data

    private fun <T> loader(): MutableStateFlow<Loaded<T>> = MutableStateFlow(Loaded())

    private val _weather = loader<WeatherResponse>()
    val weather = _weather.asStateFlow()
    private val _river = loader<RiverResponse>()
    val river = _river.asStateFlow()
    private val _events = loader<DisasterResponse>()
    val events = _events.asStateFlow()
    private val _places = loader<PlacesResponse>()
    val places = _places.asStateFlow()
    private val _weatherSpot = MutableStateFlow<Spot?>(null)
    val weatherSpot = _weatherSpot.asStateFlow()

    private suspend fun <T> load(
        target: MutableStateFlow<Loaded<T>>, key: String, serializer: KSerializer<T>, fetch: suspend () -> String,
    ) {
        val saved = repository.prefs.cached(key)
        val cached = saved?.let { runCatching { repository.api.json.decodeFromString(serializer, it.first) }.getOrNull() }
        target.value = Loaded(cached, saved?.second ?: 0, loading = true)
        target.value = try {
            val body = fetch()
            val value = repository.api.json.decodeFromString(serializer, body)
            repository.prefs.cache(key, body)
            Loaded(value, System.currentTimeMillis())
        } catch (e: Exception) {
            val reason = when {
                !online.value -> Problem.OFFLINE
                e is ApiException && e.code == 502 -> Problem.SOURCE_DOWN
                e is ApiException -> Problem.SERVER_ERROR
                else -> Problem.UNREACHABLE
            }
            Loaded(cached, saved?.second ?: 0, problem = reason)
        }
    }

    private fun Double.rounded() = Math.round(this * 100) / 100.0

    fun loadWeather(spot: Spot) = launch {
        _weatherSpot.value = spot
        val key = "${spot.lat.rounded()},${spot.lon.rounded()}"
        launch { load(_weather, "wx:$key", WeatherResponse.serializer()) { repository.api.weather(spot.lat, spot.lon) } }
        launch { load(_river, "river:$key", RiverResponse.serializer()) { repository.api.river(spot.lat, spot.lon) } }
    }

    fun loadEvents() = launch {
        load(_events, "events", DisasterResponse.serializer()) { repository.api.disasters() }
        loadOutlines()
    }

    // ------------------------------------------------------------------ official warnings and published outlines

    private val _warnings = loader<WarningsResponse>()
    val warnings = _warnings.asStateFlow()
    private val _outlines = MutableStateFlow<Map<String, Outline>>(emptyMap())
    /** Published areas by event id or "warning-<id>". */
    val outlines = _outlines.asStateFlow()
    private val outlineFolder = File(app.filesDir, "outlines").apply { mkdirs() }
    private val outlineLock = Mutex()

    fun loadWarnings() = launch {
        load(_warnings, "warnings", WarningsResponse.serializer()) { repository.api.warnings() }
        loadOutlines()
    }

    /** Fetches one outline unless it is already held, keeping a copy for offline use. */
    private suspend fun outline(key: String, fetch: suspend () -> String) {
        if (key in _outlines.value) return
        val file = File(outlineFolder, key.filter { it.isLetterOrDigit() || it == '-' } + ".json")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < OUTLINE_FRESH_MS
        val fetched = if (fresh) null else runCatching { fetch() }.getOrNull()
        val parsed = withContext(Dispatchers.IO) {
            if (fetched != null) runCatching { file.writeText(fetched) }
            (fetched ?: runCatching { file.readText() }.getOrNull())?.let(Outline::parse)
        } ?: return
        _outlines.value = _outlines.value + (key to parsed)
    }

    /**
     * Outlines worth having without being asked: floods, cyclones and serious events from the feeds,
     * and the official warnings nearest this person. Others are fetched when the person taps them.
     */
    private suspend fun loadOutlines() = outlineLock.withLock {
        val here = _myLocation.value
        _events.value.value?.events.orEmpty()
            .filter { it.source == "GDACS" && it.episode.isNotBlank() }
            .filter { it.type == "Flood" || it.type == "Cyclone" || it.level == "RED" || it.level == "ORANGE" }
            .take(12)
            .forEach { event -> outline(event.id) { repository.api.disasterOutline(event.id, event.episode) } }
        val now = System.currentTimeMillis()
        _warnings.value.value?.warnings.orEmpty()
            .filter { it.inForce(now) }
            .sortedBy { w -> here?.let { distanceKm(it.lat, it.lon, w.lat, w.lon) } ?: 0.0 }
            .filter { w -> here == null || distanceKm(here.lat, here.lon, w.lat, w.lon) < WARNING_REACH_KM }
            .take(if (here == null) 8 else 20)
            .forEach { w -> outline("warning-${w.id}") { repository.api.warningOutline(w.id) } }
    }

    fun loadOutline(event: DisasterEvent) = launch {
        if (event.source == "GDACS" && event.episode.isNotBlank()) {
            outline(event.id) { repository.api.disasterOutline(event.id, event.episode) }
        }
    }

    fun loadOutline(warning: Warning) = launch {
        outline("warning-${warning.id}") { repository.api.warningOutline(warning.id) }
    }

    /** Warnings whose published area contains this position (only those whose outline is held). */
    fun warningsAt(lat: Double, lon: Double): List<Warning> {
        val held = _outlines.value
        return _warnings.value.value?.warnings.orEmpty()
            .filter { held["warning-${it.id}"]?.contains(lat, lon) == true }
    }

    fun eventsAt(lat: Double, lon: Double): List<DisasterEvent> {
        val held = _outlines.value
        return _events.value.value?.events.orEmpty().filter { held[it.id]?.contains(lat, lon) == true }
    }

    /** Where the map was left, so switching tabs does not lose the place. */
    var mapCamera: Spot? = null

    fun loadPlaces(spot: Spot) = launch {
        // One cache slot: the last area looked at stays available offline.
        load(_places, "places", PlacesResponse.serializer()) { repository.api.places(spot.lat, spot.lon, 5000) }
    }

    /** Shows the last downloaded directory without asking the network. */
    fun restorePlaces() {
        if (_places.value.value != null) return
        val (body, savedAt) = repository.prefs.cached("places") ?: return
        runCatching { repository.api.json.decodeFromString(PlacesResponse.serializer(), body) }
            .getOrNull()?.let { _places.value = Loaded(it, savedAt) }
    }

    /** The alert or notice being updated in the composer; null composes a new one. */
    var editingAlert: ActiveAlert? = null
    var editingNotice: Notice? = null

    /** Which Messages tab to show next time it opens (set by Home shortcuts). */
    var messagesTab = 0

    /** Preselects the SOS category when another screen opens the request form; used once. */
    var sosCategory: String? = null

    suspend fun search(query: String): List<GeoResult> = runCatching {
        repository.api.json.decodeFromString(GeocodeResponse.serializer(), repository.api.geocode(query)).results
    }.getOrDefault(emptyList())
}
