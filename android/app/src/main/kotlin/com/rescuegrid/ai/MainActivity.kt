package com.rescuegrid.ai

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rescuegrid.ai.mesh.MeshPermissions
import com.rescuegrid.ai.mesh.MeshService
import com.rescuegrid.ai.ui.AppRoot
import com.rescuegrid.ai.ui.RescueTheme
import com.rescuegrid.ai.ui.RescueViewModel
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val model: RescueViewModel by viewModels()

    /** The chosen language applies to this screen even if the phone is set to something else. */
    override fun attachBaseContext(newBase: Context) {
        val language = newBase.getSharedPreferences("rescuegrid", Context.MODE_PRIVATE).getString("language", "en")!!
        val config = Configuration(newBase.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            RescueTheme(settings.appearance) { AppRoot(model) }
        }
    }

    override fun onStart() {
        super.onStart()
        // Resume a mesh the user switched on earlier (after a reboot or if the system stopped it). When
        // the permissions are already granted and the user never switched it off, start it as well.
        val settings = repository.prefs.settings.value
        val wanted = settings.meshWanted || (settings.onboarded && !settings.meshChosen)
        if (wanted && MeshPermissions.blocker(this) == null) {
            runCatching { MeshService.start(this) }
        }
    }
}
