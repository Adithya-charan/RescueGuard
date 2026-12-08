package com.rescuegrid.ai.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.content.ContextCompat
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.AreaPolygon
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.maps.Style
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Worldwide vector basemap built from OpenStreetMap, no key needed. */
const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

/** Worldwide elevation tiles (Terrain Tiles on AWS), used for hill shading. */
private const val DEM_TILES = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"

/** Cloud-free Sentinel-2 mosaic of 2016 (EOX, CC BY 4.0). A picture of the land, not of today. */
private const val MOSAIC_TILES = "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/{z}/{y}/{x}.jpg"

/** The latest daily MODIS picture from NASA GIBS: current but coarse, and clouds hide the ground. */
private const val DAILY_TILES = "https://gibs.earthdata.nasa.gov/wmts/epsg3857/best/" +
    "MODIS_Terra_CorrectedReflectance_TrueColor/default/default/GoogleMapsCompatible_Level9/{z}/{y}/{x}.jpg"

const val LAYER_EVENTS = "rg-events"
const val LAYER_PLACES = "rg-places"
const val LAYER_SOS = "rg-sos"
const val LAYER_AREAS = "rg-areas"
const val LAYER_HAZARD = "rg-hazard"
const val LAYER_REPORTS = "rg-reports"
const val LAYER_TEAMS = "rg-teams"
const val LAYER_ME = "rg-me"
const val LAYER_PICK = "rg-pick"
const val RASTER_MOSAIC = "rg-mosaic"
const val RASTER_DAILY = "rg-daily"
const val RASTER_RAIN = "rg-rain"
const val RASTER_WIND = "rg-wind"
const val RASTER_CLOUDS = "rg-clouds"

val TAPPABLE = arrayOf(
    LAYER_SOS, LAYER_REPORTS, LAYER_TEAMS, LAYER_EVENTS, LAYER_PLACES, LAYER_PICK,
    "$LAYER_AREAS-fill", "$LAYER_HAZARD-fill",
)

private val MARKER_ICONS = mapOf(
    "medical" to R.drawable.ic_medical, "shelter" to R.drawable.ic_shelter, "shield" to R.drawable.ic_shield,
    "people" to R.drawable.ic_people, "drop" to R.drawable.ic_drop, "fire" to R.drawable.ic_fire,
    "quake" to R.drawable.ic_quake, "slide" to R.drawable.ic_slide, "cloud" to R.drawable.ic_cloud,
    "globe" to R.drawable.ic_globe, "flag" to R.drawable.ic_flag,
)

/** Severity colours; grey means the source did not grade it. */
object MapColors {
    const val RED = "#D92D20"
    const val ORANGE = "#F79009"
    const val YELLOW = "#FAC515"
    const val GREEN = "#039855"
    const val GREY = "#667085"
    const val FLOOD = "#175CD3"
    const val ME = "#2563EB"
    const val PICK = "#111827"
    const val PLACE_HEALTH = "#0E7490"
    const val PLACE_SHELTER = "#166534"

    fun level(level: String) = when (level.uppercase()) {
        "RED", "DANGER" -> RED
        "ORANGE", "WARNING" -> ORANGE
        "YELLOW", "WATCH" -> YELLOW
        "GREEN" -> GREEN
        "INFO" -> FLOOD
        else -> GREY
    }
}

private fun iconBitmap(context: Context, id: Int, size: Int): Bitmap {
    val drawable = ContextCompat.getDrawable(context, id)!!.mutate()
    drawable.setTint(Color.WHITE)
    return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(it))
    }
}

/** Adds this app's relief, buildings, imagery and data layers on top of the basemap. */
fun decorate(style: Style, context: Context, weatherTiles: (String) -> String) {
    val firstSymbol = style.layers.firstOrNull { it is SymbolLayer }?.id
    fun addBelowLabels(layer: Layer) {
        if (firstSymbol != null) style.addLayerBelow(layer, firstSymbol) else style.addLayer(layer)
    }

    runCatching {
        val tiles = TileSet("2.2.0", DEM_TILES).apply {
            encoding = "terrarium"
            maxZoom = 14f
        }
        style.addSource(RasterDemSource("rg-dem", tiles, 256))
        addBelowLabels(
            HillshadeLayer("rg-hillshade", "rg-dem").withProperties(PropertyFactory.hillshadeExaggeration(0.35f)),
        )
    }

    // Imagery and weather pictures: added hidden, so nothing is downloaded until asked for.
    fun raster(id: String, url: String, maxZoom: Float, opacity: Float) = runCatching {
        style.addSource(RasterSource(id, TileSet("2.2.0", url).also { it.maxZoom = maxZoom }, 256))
        addBelowLabels(
            RasterLayer(id, id).withProperties(
                PropertyFactory.rasterOpacity(opacity),
                PropertyFactory.visibility(Property.NONE),
            ),
        )
    }
    raster(RASTER_MOSAIC, MOSAIC_TILES, 14f, 1f)
    raster(RASTER_DAILY, DAILY_TILES, 9f, 1f)
    raster(RASTER_CLOUDS, weatherTiles("clouds_new"), 9f, 0.8f)
    raster(RASTER_WIND, weatherTiles("wind_new"), 9f, 0.7f)
    raster(RASTER_RAIN, weatherTiles("precipitation_new"), 9f, 0.85f)

    // The basemap may already extrude buildings; only add our own when it does not.
    if (style.layers.none { it is FillExtrusionLayer } && style.getSource("openmaptiles") != null) {
        style.addLayer(
            FillExtrusionLayer("rg-buildings", "openmaptiles").apply {
                sourceLayer = "building"
                minZoom = 14f
                setProperties(
                    PropertyFactory.fillExtrusionColor(Color.parseColor("#C9C3BA")),
                    PropertyFactory.fillExtrusionHeight(Expression.get("render_height")),
                    PropertyFactory.fillExtrusionBase(Expression.get("render_min_height")),
                    PropertyFactory.fillExtrusionOpacity(0.85f),
                )
            },
        )
    }

    // Areas: published outlines, then circles an officer set.
    listOf(LAYER_HAZARD to 0.22f, LAYER_AREAS to 0.14f).forEach { (id, opacity) ->
        style.addSource(GeoJsonSource(id))
        val observed = Expression.neq(Expression.get("kind"), Expression.literal("forecast"))
        style.addLayer(
            FillLayer("$id-fill", id).withProperties(
                PropertyFactory.fillColor(Expression.get("color")),
                PropertyFactory.fillOpacity(opacity),
            ).withFilter(observed),
        )
        style.addLayer(
            LineLayer("$id-line", id).withProperties(
                PropertyFactory.lineColor(Expression.get("color")),
                PropertyFactory.lineWidth(2f),
            ).withFilter(observed),
        )
        style.addLayer(
            LineLayer("$id-forecast", id).withProperties(
                PropertyFactory.lineColor(Expression.get("color")),
                PropertyFactory.lineWidth(2f),
                PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
            ).withFilter(Expression.eq(Expression.get("kind"), Expression.literal("forecast"))),
        )
    }

    val size = (13 * context.resources.displayMetrics.density).toInt()
    MARKER_ICONS.forEach { (name, id) -> style.addImage(name, iconBitmap(context, id, size)) }

    listOf(
        LAYER_PLACES to 10f, LAYER_EVENTS to 11f, LAYER_REPORTS to 11f, LAYER_TEAMS to 11f,
        LAYER_SOS to 13f, LAYER_PICK to 9f, LAYER_ME to 8f,
    ).forEach { (id, radius) ->
        style.addSource(GeoJsonSource(id))
        style.addLayer(
            CircleLayer(id, id).withProperties(
                PropertyFactory.circleColor(Expression.get("color")),
                PropertyFactory.circleRadius(radius),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.5f),
            ),
        )
        style.addLayer(
            SymbolLayer("$id-icon", id).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }
}

fun Style.setFeatures(id: String, features: List<Feature>) {
    getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(features))
}

/** Shows or hides a layer together with its outline, dashes and icons. */
fun Style.show(id: String, visible: Boolean) {
    listOf(id, "$id-fill", "$id-line", "$id-forecast", "$id-icon").forEach {
        getLayer(it)?.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
    }
}

/** What a tap on a marker or area needs to describe it. */
class MapTag(
    val title: String,
    val detail: String = "",
    val lat: Double,
    val lon: Double,
    /** sos, report, team, event, warning, alert, place or pick. */
    val kind: String,
    /** Id of the event, warning, alert or message behind it. */
    val ref: String = "",
    val url: String = "",
) {
    fun write(feature: Feature, color: String, icon: String? = null) = feature.apply {
        addStringProperty("title", title)
        addStringProperty("detail", detail)
        addNumberProperty("lat", lat)
        addNumberProperty("lon", lon)
        addStringProperty("tag", kind)
        addStringProperty("ref", ref)
        addStringProperty("url", url)
        addStringProperty("color", color)
        if (icon != null) addStringProperty("icon", icon)
    }

    fun point(color: String, icon: String? = null): Feature = write(Feature.fromGeometry(Point.fromLngLat(lon, lat)), color, icon)

    /** A published polygon. [shape] is "forecast" for predictions, which are drawn as dashes only. */
    fun area(polygon: AreaPolygon, color: String, shape: String = polygon.kind): Feature {
        val rings = polygon.rings.map { ring -> ring.map { Point.fromLngLat(it[0], it[1]) } }
        return write(Feature.fromGeometry(Polygon.fromLngLats(rings)), color).apply { addStringProperty("kind", shape) }
    }

    /** A true circle on the globe around the alert centre, never a grid square. */
    fun circle(radiusKm: Double, color: String): Feature {
        val angular = radiusKm / 6371.0
        val lat1 = Math.toRadians(lat)
        val lon1 = Math.toRadians(lon)
        val ring = (0..72).map { step ->
            val bearing = Math.toRadians(step * 5.0)
            val lat2 = asin(sin(lat1) * cos(angular) + cos(lat1) * sin(angular) * cos(bearing))
            val lon2 = lon1 + atan2(sin(bearing) * sin(angular) * cos(lat1), cos(angular) - sin(lat1) * sin(lat2))
            Point.fromLngLat(Math.toDegrees(lon2), Math.toDegrees(lat2))
        }
        return write(Feature.fromGeometry(Polygon.fromLngLats(listOf(ring))), color).apply { addStringProperty("kind", "circle") }
    }

    companion object {
        fun read(feature: Feature): MapTag? {
            if (!feature.hasProperty("tag")) return null
            return MapTag(
                feature.getStringProperty("title"), feature.getStringProperty("detail"),
                feature.getNumberProperty("lat").toDouble(), feature.getNumberProperty("lon").toDouble(),
                feature.getStringProperty("tag"), feature.getStringProperty("ref"), feature.getStringProperty("url"),
            )
        }
    }
}

/** Icon for a feed's disaster type. */
fun eventIcon(type: String) = when {
    type.startsWith("Flood") -> "drop"
    type.startsWith("Earthquake") || type.startsWith("Tsunami") -> "quake"
    type.startsWith("Cyclone") || type.startsWith("Severe Storm") -> "cloud"
    type.startsWith("Wildfire") || type.startsWith("Volcano") -> "fire"
    type.startsWith("Landslide") -> "slide"
    else -> "globe"
}
