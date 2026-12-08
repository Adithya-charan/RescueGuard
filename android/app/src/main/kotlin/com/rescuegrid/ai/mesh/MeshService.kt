package com.rescuegrid.ai.mesh

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rescuegrid.ai.MainActivity
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.Message
import com.rescuegrid.ai.data.Repository
import com.rescuegrid.ai.repository
import com.rescuegrid.mesh.AlertPayload
import com.rescuegrid.mesh.Channels
import com.rescuegrid.mesh.MsgType
import com.rescuegrid.mesh.SosPayload
import com.rescuegrid.mesh.StatusPayload
import com.rescuegrid.mesh.TextPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

object MeshPermissions {
    /** What the radio itself needs; without these the mesh cannot start. */
    fun required(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    /** What we ask for at once: the above plus notifications (optional). */
    fun toRequest(): List<String> =
        required() + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    fun granted(context: Context) = required().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /** Returns a sentence for the user when the mesh cannot work yet, or null when it can. */
    fun blocker(context: Context): String? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        return when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) || adapter == null ->
                "This phone has no Bluetooth LE, so it cannot join the mesh."
            !granted(context) -> "Allow “Nearby devices” so phones can find each other."
            !adapter.isEnabled -> "Turn Bluetooth on."
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !locationOn(context) ->
                "Turn Location on: this Android version needs it to search over Bluetooth."
            else -> null
        }
    }

    private fun locationOn(context: Context): Boolean {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
}

/** Foreground service that keeps the radio running, with a visible notification and a Stop action. */
class MeshService : Service() {
    private var transport: BleTransport? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var receiverRegistered = false

    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> transport?.stop()
                BluetoothAdapter.STATE_ON -> if (MeshPermissions.granted(context)) transport?.start()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repository = repository
        if (intent?.action == ACTION_STOP) {
            repository.prefs.setMeshWanted(false)
            stopSelf()
            return START_NOT_STICKY
        }
        // A restart by the system carries no intent: only resume if the user still wants the mesh.
        if (intent == null && !repository.prefs.settings.value.meshWanted) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!MeshPermissions.granted(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (e: RuntimeException) {
            repository.onLog("could not start in the foreground: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (transport == null) start(repository)
        return START_STICKY
    }

    private fun start(repository: Repository) {
        val radio = BleTransport(this, repository.node, repository::onLog)
        transport = radio
        repository.peerObserver = radio::onPeers
        ContextCompat.registerReceiver(
            this, bluetoothState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
        radio.start()
        scope.launch { repository.sendBeacon() }
    }

    override fun onDestroy() {
        repository.peerObserver = {}
        transport?.stop()
        transport = null
        if (receiverRegistered) unregisterReceiver(bluetoothState)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.mesh_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MeshService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.mesh_running))
            .setContentText(getString(R.string.mesh_disclaimer))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "mesh"
        private const val NOTIFICATION_ID = 4801
        private const val ACTION_STOP = "com.rescuegrid.ai.STOP_MESH"

        fun start(context: Context) {
            context.repository.prefs.setMeshWanted(true)
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }

        fun stop(context: Context) {
            context.repository.prefs.setMeshWanted(false)
            context.stopService(Intent(context, MeshService::class.java))
        }
    }
}

/** Phone notifications for new messages. A replayed message is never stored twice, so never re-notified. */
class Notifier(private val context: Context, private val repository: Repository) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel("urgent", context.getString(R.string.urgent_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        manager.createNotificationChannel(
            NotificationChannel("messages", context.getString(R.string.nav_messages), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    fun show(message: Message) {
        val settings = repository.prefs.settings.value
        if (!settings.notifications) return
        val words = localised(settings.language)
        val responder = repository.identity.activeCert() != null
        // Details of other people's emergencies appear only while a responder portal is the open view.
        val portalOpen = responder && settings.view != "CITIZEN"
        val (title, text, channel) = when (message.type) {
            MsgType.ALERT -> message.body(AlertPayload.serializer())?.let {
                Triple((if (it.cancelled) "${words.getString(R.string.cancelled)}: " else "") + it.title, it.body, "urgent")
            }
            MsgType.SOS -> if (!responder) null else message.body(SosPayload.serializer())?.let {
                Triple(
                    words.getString(R.string.new_help_request),
                    if (portalOpen) "${it.category.replace('_', ' ')} · ${it.people} · ${it.note}"
                    else words.getString(R.string.open_portal_to_read),
                    "urgent",
                )
            }
            MsgType.TEXT -> message.body(TextPayload.serializer())?.let {
                when {
                    it.channel == Channels.TEAM -> if (!portalOpen) null else
                        Triple(message.row.verifiedName ?: words.getString(R.string.team_chat), it.text, "messages")
                    it.channel == Channels.BROADCAST && message.verified ->
                        Triple(message.row.verifiedName.orEmpty(), it.text, "urgent")
                    else -> Triple(it.from.ifBlank { words.getString(R.string.nearby_message) }, it.text, "messages")
                }
            }
            MsgType.STATUS -> message.body(StatusPayload.serializer())?.takeIf { message.verified }?.let {
                Triple(words.getString(R.string.rescue_status), it.status.replace('_', ' ') + " " + it.note, "messages")
            }
            else -> null
        } ?: return
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, channel)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        // Silently does nothing if the user has not allowed notifications.
        runCatching { manager.notify(message.id.hashCode(), notification) }
    }

    /** Resources in the language chosen inside the app, which may differ from the phone's. */
    private fun localised(language: String): Context {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        return context.createConfigurationContext(config)
    }
}
