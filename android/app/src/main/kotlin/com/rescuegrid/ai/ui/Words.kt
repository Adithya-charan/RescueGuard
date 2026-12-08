package com.rescuegrid.ai.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.rescuegrid.ai.R

/** Wire codes shown as words in the chosen language. Unknown codes are shown as they are. */

val SOS_CATEGORIES = listOf(
    "TRAPPED" to R.string.cat_trapped,
    "MEDICAL" to R.string.cat_medical,
    "INJURED" to R.string.cat_injured,
    "FOOD_WATER" to R.string.cat_food,
    "TRANSPORT" to R.string.cat_transport,
    "OTHER" to R.string.cat_other,
)

val MISSION_STATES = listOf(
    "ASSIGNED" to R.string.state_assigned,
    "ACCEPTED" to R.string.state_accepted,
    "EN_ROUTE" to R.string.state_en_route,
    "ON_SCENE" to R.string.state_on_scene,
    "RESOLVED" to R.string.state_resolved,
    "CANCELLED" to R.string.state_cancelled,
    "VERIFIED" to R.string.state_verified,
    "NOT_CONFIRMED" to R.string.state_not_confirmed,
    "FULFILLED" to R.string.state_fulfilled,
)

val REPORT_KINDS = listOf(
    "FLOODED" to R.string.report_flooded_road,
    "BLOCKED_ROAD" to R.string.report_blocked_road,
    "BRIDGE" to R.string.report_bridge,
    "DAMAGE" to R.string.report_building,
    "PERSON_AT_RISK" to R.string.report_person,
    "SAFE_AREA" to R.string.report_safe_area,
    "OTHER" to R.string.cat_other,
)

/** Report categories that describe supplies rather than damage. */
const val REPORT_STOCK = "STOCK"
const val REPORT_REQUEST = "RESOURCE_REQUEST"
const val REPORT_SHELTER = "SHELTER"

val NOTICE_KINDS = listOf(
    "GENERAL" to R.string.notice_general,
    "ETA" to R.string.notice_eta,
    "LOCATION" to R.string.notice_location,
    "SUPPLY" to R.string.notice_supply,
    "MEDICAL" to R.string.notice_medical,
    "DURATION" to R.string.notice_duration,
    "EVACUATION" to R.string.notice_evacuation,
)

val ALERT_LEVELS = listOf(
    "INFO" to R.string.level_info,
    "WATCH" to R.string.level_watch,
    "WARNING" to R.string.level_warning,
    "DANGER" to R.string.level_danger,
)

@Composable
private fun word(table: List<Pair<String, Int>>, code: String): String =
    table.firstOrNull { it.first == code }?.let { stringResource(it.second) } ?: code.replace('_', ' ')

/** The same lookup for code that is not drawing (effects, exports). */
fun word(context: android.content.Context, table: List<Pair<String, Int>>, code: String): String =
    table.firstOrNull { it.first == code }?.let { context.getString(it.second) } ?: code.replace('_', ' ')

@Composable fun categoryName(code: String) = word(SOS_CATEGORIES, code)
@Composable fun stateName(code: String) = word(MISSION_STATES, code)
@Composable fun reportName(code: String) = when (code) {
    REPORT_STOCK -> stringResource(R.string.stock)
    REPORT_REQUEST -> stringResource(R.string.resource_request)
    REPORT_SHELTER -> stringResource(R.string.shelter_occupancy)
    else -> word(REPORT_KINDS, code)
}
@Composable fun noticeName(code: String) = word(NOTICE_KINDS, code.ifBlank { "GENERAL" })
@Composable fun levelName(code: String) = word(ALERT_LEVELS, code)

@Composable
fun options(table: List<Pair<String, Int>>): List<Pair<String, String>> =
    table.map { (code, id) -> code to stringResource(id) }

fun levelTone(level: String) = when (level) {
    "DANGER" -> Tone.DANGER
    "WARNING", "WATCH" -> Tone.WARNING
    else -> Tone.INFO
}

@Composable
fun problemText(problem: Problem): String = stringResource(
    when (problem) {
        Problem.OFFLINE -> R.string.offline
        Problem.SOURCE_DOWN -> R.string.problem_source
        Problem.SERVER_ERROR -> R.string.problem_server
        Problem.UNREACHABLE -> R.string.problem_unreachable
    },
)
