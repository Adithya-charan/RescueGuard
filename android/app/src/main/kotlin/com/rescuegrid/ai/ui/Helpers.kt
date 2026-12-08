package com.rescuegrid.ai.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.rescuegrid.ai.mesh.MeshPermissions
import com.rescuegrid.ai.mesh.MeshService
import java.util.Locale

fun hasLocationPermission(context: Context) =
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

/** Asks for location only at the moment a feature needs it, then runs [onResult]. */
@Composable
fun rememberLocationAccess(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        callback(results.values.any { it })
    }
    return remember(launcher) {
        {
            if (hasLocationPermission(context)) callback(true)
            else launcher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
    }
}

class MeshControl(val problem: String?, val turnOn: () -> Unit, val turnOff: () -> Unit)

/** Walks the user through whatever still blocks the mesh: permission, Bluetooth, then start. */
@Composable
fun rememberMeshControl(): MeshControl {
    val context = LocalContext.current
    var problem by remember { mutableStateOf<String?>(null) }

    fun tryStart() {
        problem = MeshPermissions.blocker(context)
        if (problem == null) {
            problem = runCatching { MeshService.start(context) }.exceptionOrNull()
                ?.let { "Android did not allow the mesh to start. Open the app and try again." }
        }
    }

    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) tryStart() else problem = MeshPermissions.blocker(context)
    }

    @SuppressLint("MissingPermission")
    fun askBluetoothOrStart() {
        val blocker = MeshPermissions.blocker(context)
        if (blocker == "Turn Bluetooth on.") enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        else tryStart()
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (MeshPermissions.granted(context)) askBluetoothOrStart()
        else problem = "Without the “Nearby devices” permission phones cannot find each other. " +
            "You can allow it in the system app settings."
    }

    return MeshControl(
        problem = problem,
        turnOn = {
            if (MeshPermissions.granted(context)) askBluetoothOrStart()
            else permissions.launch(MeshPermissions.toRequest().toTypedArray())
        },
        turnOff = { MeshService.stop(context); problem = null },
    )
}

fun openDialer(context: Context, number: String = "") {
    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}"))) }
}

/** Hands a destination to whatever map or navigation app the phone has. */
fun openInMapsApp(context: Context, lat: Double, lon: Double, label: String) {
    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(label)})")
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
}

fun openWeb(context: Context, url: String) {
    if (url.startsWith("https://")) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        )
    }
}

/** The speech engine starts on first use, so a long list of alerts does not start one per card. */
private class Speaker(private val context: Context) {
    private var engine: TextToSpeech? = null
    private var ready = false
    private var waiting: Pair<String, String>? = null

    fun speak(text: String, language: String) {
        waiting = text to language
        if (engine == null) {
            engine = TextToSpeech(context.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                flush()
            }
        } else flush()
    }

    private fun flush() {
        val voice = engine ?: return
        val (text, language) = waiting ?: return
        if (!ready) return
        waiting = null
        val result = voice.setLanguage(Locale.forLanguageTag(language))
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            voice.setLanguage(Locale.ENGLISH)
        }
        voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, "alert")
    }

    fun close() {
        engine?.shutdown()
        engine = null
    }
}

/** Reads text with the phone's own speech engine; offline if its voice for the language is installed. */
@Composable
fun rememberSpeaker(language: String): (String) -> Unit {
    val context = LocalContext.current
    val speaker = remember { Speaker(context) }
    DisposableEffect(speaker) { onDispose { speaker.close() } }
    return { text -> speaker.speak(text, language) }
}
