package com.rescuegrid.ai.ui

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.rescuegrid.ai.R
import java.text.DateFormat
import java.util.Date

/** "5 minutes ago", in the app's language; "never" when there is no time. */
@Composable
fun ago(epochMillis: Long): String =
    if (epochMillis <= 0) stringResource(R.string.never) else relative(epochMillis)

@Composable
fun agoSec(epochSeconds: Long): String = ago(epochSeconds * 1000)

/** For text built outside composition (map labels, exports, notifications). */
fun relative(epochMillis: Long): String =
    DateUtils.getRelativeTimeSpanString(epochMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

/** A clock time for chat bubbles; the date is added for anything older than today. */
fun clockTime(epochSeconds: Long): String {
    val millis = epochSeconds * 1000
    val format = if (DateUtils.isToday(millis)) DateFormat.getTimeInstance(DateFormat.SHORT)
    else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    return format.format(Date(millis))
}

fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val result = FloatArray(1)
    android.location.Location.distanceBetween(lat1, lon1, lat2, lon2, result)
    return result[0] / 1000.0
}

fun coordinates(lat: Double, lon: Double): String = "%.5f, %.5f".format(java.util.Locale.US, lat, lon)
