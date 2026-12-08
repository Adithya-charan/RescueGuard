package com.rescuegrid.ai.data

import android.content.Context
import android.content.SharedPreferences
import com.rescuegrid.ai.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class Contact(val name: String, val phone: String)

data class Settings(
    val language: String,
    val onboarded: Boolean,
    val view: String,
    val name: String,
    val phone: String,
    val apiBaseUrl: String,
    val relayForOthers: Boolean,
    val meshWanted: Boolean,
    /** Whether the person has ever switched the mesh on or off themselves. */
    val meshChosen: Boolean,
    val meshAsked: Boolean,
    val lastSync: Long,
    val certVersion: Int,
    /** "system", "light" or "dark". */
    val appearance: String,
    val notifications: Boolean,
    /** Newest message time (seconds) already looked at, per Messages tab. */
    val seenAlerts: Long,
    val seenChat: Long,
    val seenTeam: Long,
    val contacts: List<Contact>,
)

class Prefs(context: Context) {
    private val store: SharedPreferences = context.getSharedPreferences("rescuegrid", Context.MODE_PRIVATE)
    private val flow = MutableStateFlow(read())
    val settings: StateFlow<Settings> = flow.asStateFlow()

    private fun read() = Settings(
        language = store.getString("language", "en")!!,
        onboarded = store.getBoolean("onboarded", false),
        view = store.getString("view", "CITIZEN")!!,
        name = store.getString("name", "")!!,
        phone = store.getString("phone", "")!!,
        apiBaseUrl = store.getString("api", BuildConfig.API_BASE_URL)!!,
        relayForOthers = store.getBoolean("relay", true),
        meshWanted = store.getBoolean("meshWanted", false),
        meshChosen = store.contains("meshWanted"),
        meshAsked = store.getBoolean("meshAsked", false),
        lastSync = store.getLong("lastSync", 0),
        certVersion = store.getInt("certVersion", 0),
        appearance = store.getString("appearance", "system")!!,
        notifications = store.getBoolean("notifications", true),
        seenAlerts = store.getLong("seenAlerts", 0),
        seenChat = store.getLong("seenChat", 0),
        seenTeam = store.getLong("seenTeam", 0),
        contacts = store.getString("contacts", null)
            ?.let { runCatching { Json.decodeFromString(ListSerializer(Contact.serializer()), it) }.getOrNull() }
            ?: emptyList(),
    )

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        store.edit().apply(block).apply()
        flow.value = read()
    }

    fun setLanguage(value: String) = edit { putString("language", value) }
    fun finishOnboarding(view: String, name: String, phone: String) =
        edit { putBoolean("onboarded", true); putString("view", view); putString("name", name); putString("phone", phone) }
    fun setView(value: String) = edit { putString("view", value) }
    fun setProfile(name: String, phone: String) = edit { putString("name", name); putString("phone", phone) }
    fun setApiBaseUrl(value: String) = edit { putString("api", value) }
    fun setRelayForOthers(value: Boolean) = edit { putBoolean("relay", value) }
    fun setMeshWanted(value: Boolean) = edit { putBoolean("meshWanted", value) }
    fun setMeshAsked() = edit { putBoolean("meshAsked", true) }
    fun setLastSync(value: Long) = edit { putLong("lastSync", value) }
    fun setAppearance(value: String) = edit { putString("appearance", value) }
    fun setNotifications(value: Boolean) = edit { putBoolean("notifications", value) }
    fun setContacts(value: List<Contact>) =
        edit { putString("contacts", Json.encodeToString(ListSerializer(Contact.serializer()), value.take(10))) }

    /** [key] is "seenAlerts", "seenChat" or "seenTeam". Only ever moves forward. */
    fun markSeen(key: String, newest: Long) {
        if (newest > store.getLong(key, 0)) edit { putLong(key, newest) }
    }

    var pullCursor: Long
        get() = store.getLong("cursor", 0)
        set(value) { store.edit().putLong("cursor", value).apply() }

    var ownCert: String?
        get() = store.getString("cert", null)
        set(value) = edit { putString("cert", value); putInt("certVersion", store.getInt("certVersion", 0) + 1) }

    var responderCerts: Set<String>
        get() = store.getStringSet("responders", emptySet())!!.toSet()
        set(value) { store.edit().putStringSet("responders", value).apply() }

    var wrappedEncPrivate: String?
        get() = store.getString("encPriv", null)
        set(value) { store.edit().putString("encPriv", value).apply() }

    var encPublic: String?
        get() = store.getString("encPub", null)
        set(value) { store.edit().putString("encPub", value).apply() }

    /** Keystore-encrypted PIN record, or null when no PIN is set. */
    var portalPin: String?
        get() = store.getString("portalPin", null)
        set(value) { store.edit().putString("portalPin", value).apply() }

    var pinFailures: Int
        get() = store.getInt("pinFailures", 0)
        set(value) { store.edit().putInt("pinFailures", value).apply() }

    var pinLockedUntil: Long
        get() = store.getLong("pinLockedUntil", 0)
        set(value) { store.edit().putLong("pinLockedUntil", value).apply() }

    /** Last successful answer from a data source, shown (with its age) when offline. */
    fun cache(key: String, body: String) {
        store.edit().putString("cache:$key", body).putLong("cacheAt:$key", System.currentTimeMillis()).apply()
    }

    fun cached(key: String): Pair<String, Long>? =
        store.getString("cache:$key", null)?.let { it to store.getLong("cacheAt:$key", 0) }
}
