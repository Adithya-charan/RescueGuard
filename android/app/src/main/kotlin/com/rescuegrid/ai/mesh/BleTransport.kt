package com.rescuegrid.ai.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import com.rescuegrid.mesh.Link
import com.rescuegrid.mesh.MeshNode
import com.rescuegrid.mesh.PeerInfo
import com.rescuegrid.mesh.hexToBytes
import com.rescuegrid.mesh.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class RadioState(
    val running: Boolean = false,
    val advertising: String = "Off",
    val scanning: String = "Off",
    val nearby: Int = 0,
    val connecting: Int = 0,
    val problem: String? = null,
)

/**
 * The Bluetooth LE radio under [MeshNode]. Every phone is both a GATT server (advertises) and a
 * client (scans and connects). One connection carries both directions: the central writes with
 * response, the peripheral sends indications, so each frame is confirmed by the link layer.
 *
 * All permission checks happen before [start]; callers must not start it without them.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val context: Context,
    private val node: MeshNode,
    private val log: (String) -> Unit,
) {
    companion object {
        // Project-owned UUIDs: RescueLink does not interoperate with or imitate other mesh apps.
        val SERVICE: UUID = UUID.fromString("5e1c0001-7a2b-4c3d-9e8f-52474149ab01")
        private val RX: UUID = UUID.fromString("5e1c0002-7a2b-4c3d-9e8f-52474149ab01")
        private val TX: UUID = UUID.fromString("5e1c0003-7a2b-4c3d-9e8f-52474149ab01")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MANUFACTURER_ID = 0xFFFF // reserved for testing
        private const val MAX_CLIENTS = 4
        private const val MAX_ATTRIBUTE = 512
        private const val WAIT_FOR_PEER_MS = 3_000L
        private const val FAST_LINK_MS = 30_000L
        private const val SETUP_TIMEOUT_MS = 15_000L
        private const val OP_TIMEOUT_MS = 8_000L

        private val _state = MutableStateFlow(RadioState())
        val state = _state.asStateFlow()
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val clients = ConcurrentHashMap<String, Client>()          // by address
    private val serverLinks = ConcurrentHashMap<String, ServerLink>()  // by address
    private val serverMtu = ConcurrentHashMap<String, Int>()
    private val firstSeen = HashMap<String, Long>()
    private val lastSeen = ConcurrentHashMap<String, Long>()
    private val retryAfter = ConcurrentHashMap<String, Long>()
    private val failures = ConcurrentHashMap<String, Int>()

    private var server: BluetoothGattServer? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null

    /** The platform shares one characteristic object, so notifications go out one at a time. */
    private val notifyLock = Mutex()
    private var pendingNotify: Pair<String, CompletableDeferred<Boolean>>? = null

    @Volatile private var running = false

    private fun now() = SystemClock.elapsedRealtime()

    fun start(): Boolean {
        if (running) return true
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            _state.value = RadioState(problem = "Bluetooth is off")
            return false
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        running = true
        _state.value = RadioState(running = true)
        openServer()
        advertise()
        scan()
        scope.launch {
            var ticks = 0
            while (isActive) {
                delay(5_000)
                val cutoff = now() - 30_000
                lastSeen.entries.removeAll { it.value < cutoff }
                refresh()
                // Some phones silently stop delivering results; restart scanning every 10 minutes.
                if (++ticks % 120 == 0) {
                    stopScan()
                    scan()
                }
            }
        }
        return true
    }

    fun stop() {
        if (!running) return
        running = false
        scope.cancel()
        runCatching { stopScan() }
        runCatching { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        clients.values.toList().forEach { it.close(retry = false) }
        serverLinks.keys.toList().forEach { dropServerLink(it) }
        runCatching { server?.close() }
        server = null
        clients.clear()
        firstSeen.clear()
        lastSeen.clear()
        _state.value = RadioState()
    }

    private fun refresh() = _state.update {
        it.copy(nearby = lastSeen.size, connecting = clients.values.count { c -> !c.ready })
    }

    /** Closes the extra connection when two phones ended up connected to each other twice. */
    fun onPeers(peers: List<PeerInfo>) {
        peers.filter { it.nodeId != null }.groupBy { it.nodeId!! }.forEach { (peerId, links) ->
            // The redundant link is the one whose central has the larger node id; that central closes it.
            if (links.size > 1 && node.nodeId > peerId) {
                links.filter { it.linkId.startsWith("c:") }.forEach { link ->
                    scope.launch { clients[link.linkId.removePrefix("c:")]?.leave() }
                }
            }
        }
    }

    // ------------------------------------------------------------------ advertise and scan

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            _state.update { it.copy(advertising = "On") }
        }

        override fun onStartFailure(errorCode: Int) {
            _state.update { it.copy(advertising = "Failed ($errorCode)", problem = "Other phones cannot find this one") }
            log("advertise failed $errorCode")
        }
    }

    private fun advertise() {
        val advertiser = manager.adapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            _state.update { it.copy(advertising = "Not supported on this phone") }
            return
        }
        val settings = AdvertiseSettings.Builder()
            // Phones must find each other quickly; this costs some battery while the mesh is on.
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // Only a service id and a random per-session node id are broadcast: no names, SOS or location.
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(SERVICE)).build()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(MANUFACTURER_ID, node.nodeId.hexToBytes())
            .build()
        advertiser.startAdvertising(settings, data, response, advertiseCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            scope.launch { consider(result) }
        }

        override fun onScanFailed(errorCode: Int) {
            _state.update { it.copy(scanning = "Failed ($errorCode)", problem = "Cannot search for nearby phones") }
            log("scan failed $errorCode")
        }
    }

    private fun scan() {
        val scanner = manager.adapter?.bluetoothLeScanner ?: run {
            _state.update { it.copy(scanning = "Not available") }
            return
        }
        // A service filter keeps results coming while the screen is off.
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        _state.update { it.copy(scanning = "On") }
    }

    private fun stopScan() {
        manager.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
    }

    /** Decides whether to open a connection to a phone we heard. */
    private fun consider(result: ScanResult) {
        if (!running) return
        val address = result.device.address
        val peerId = result.scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID)?.takeIf { it.size == 8 }?.toHex()
        val key = peerId ?: address
        val time = now()
        lastSeen[key] = time
        val seen = firstSeen.getOrPut(key) { time }

        if (clients.containsKey(address)) return
        if (peerId != null && node.linksTo(peerId).isNotEmpty()) return
        if (clients.size >= MAX_CLIENTS) return
        if ((retryAfter[address] ?: 0) > time) return
        // Both phones see each other: the smaller id connects first, the other waits in case that fails.
        val myTurn = peerId != null && node.nodeId < peerId
        if (!myTurn && time - seen < WAIT_FOR_PEER_MS) return

        val client = Client(result.device)
        clients[address] = client
        client.open()
        refresh()
    }

    // ------------------------------------------------------------------ central role

    private inner class Client(private val device: BluetoothDevice) : BluetoothGattCallback(), Link {
        override val id = "c:${device.address}"
        @Volatile private var mtu = 23
        override val maxFrame: Int get() = (mtu - 3).coerceIn(20, MAX_ATTRIBUTE)

        @Volatile var ready = false
            private set
        private var gatt: BluetoothGatt? = null
        private var rx: BluetoothGattCharacteristic? = null
        private var tx: BluetoothGattCharacteristic? = null
        private val opLock = Mutex() // GATT allows one outstanding operation per connection
        @Volatile private var pending: CompletableDeferred<Boolean>? = null
        private var closed = false
        private var discovering = false

        fun open() {
            gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE)
            scope.launch {
                delay(SETUP_TIMEOUT_MS)
                if (!ready && !closed) {
                    log("connection setup timed out")
                    close(retry = true)
                }
            }
        }

        override fun close() {
            scope.launch { close(retry = true) }
        }

        fun close(retry: Boolean) {
            if (closed) return
            closed = true
            ready = false
            pending?.complete(false)
            node.detach(id)
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            clients.remove(device.address, this)
            if (retry) {
                val count = (failures[device.address] ?: 0) + 1
                failures[device.address] = count
                retryAfter[device.address] = now() + minOf(30_000L, 1_000L shl minOf(count, 5))
            }
            refresh()
        }

        /** Unsubscribes first so the other side drops its half of this link too. */
        suspend fun leave() {
            val g = gatt ?: return close(retry = false)
            val descriptor = tx?.getDescriptor(CCCD)
            node.detach(id)
            if (descriptor != null) {
                operation { writeDescriptorCompat(g, descriptor, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) }
            }
            retryAfter[device.address] = now() + 60_000
            close(retry = false)
        }

        private suspend fun operation(start: () -> Boolean): Boolean = opLock.withLock {
            if (closed) return false
            val result = CompletableDeferred<Boolean>()
            pending = result
            if (!start()) return false
            withTimeoutOrNull(OP_TIMEOUT_MS) { result.await() } ?: false
        }

        override suspend fun send(frame: ByteArray): Boolean {
            val g = gatt ?: return false
            val characteristic = rx ?: return false
            return operation {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(characteristic, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        characteristic.value = frame
                        g.writeCharacteristic(characteristic)
                    }
                }
            }
        }

        private fun writeDescriptorCompat(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    d.value = value
                    g.writeDescriptor(d)
                }
            }

        private fun discover(g: BluetoothGatt) {
            if (discovering) return
            discovering = true
            if (!g.discoverServices()) close(retry = true)
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            scope.launch {
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    delay(300) // several vendors drop the first operation if issued immediately
                    // A short connection interval speeds up the setup and the first exchange of messages.
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    if (!g.requestMtu(517)) discover(g)
                    else {
                        delay(2_000)
                        discover(g) // fallback when onMtuChanged never arrives
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (status != BluetoothGatt.GATT_SUCCESS) log("disconnected, status $status")
                    close(retry = true)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) {
            scope.launch {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = value
                discover(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            scope.launch {
                val service = g.getService(SERVICE)
                rx = service?.getCharacteristic(RX)
                tx = service?.getCharacteristic(TX)
                val characteristic = tx
                val descriptor = characteristic?.getDescriptor(CCCD)
                if (status != BluetoothGatt.GATT_SUCCESS || rx == null || descriptor == null) {
                    return@launch close(retry = true)
                }
                g.setCharacteristicNotification(characteristic, true)
                val subscribed = operation {
                    writeDescriptorCompat(g, descriptor, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                }
                if (!subscribed) return@launch close(retry = true)
                ready = true
                failures.remove(device.address)
                node.attach(this@Client)
                refresh()
                // Back to the normal connection interval once the backlog is across, to save battery.
                delay(FAST_LINK_MS)
                if (!closed) g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pending?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            node.onFrame(id, value)
        }

        @Deprecated("Used before Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                c.value?.let { node.onFrame(id, it.copyOf()) }
            }
        }
    }

    // ------------------------------------------------------------------ peripheral role

    private inner class ServerLink(val device: BluetoothDevice) : Link {
        override val id = "s:${device.address}"
        override val maxFrame: Int get() = ((serverMtu[device.address] ?: 23) - 3).coerceIn(20, MAX_ATTRIBUTE)

        override suspend fun send(frame: ByteArray): Boolean = notifyLock.withLock {
            val gattServer = server ?: return false
            val characteristic = txCharacteristic ?: return false
            if (!serverLinks.containsKey(device.address)) return false
            val result = CompletableDeferred<Boolean>()
            pendingNotify = device.address to result
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gattServer.notifyCharacteristicChanged(device, characteristic, true, frame) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    characteristic.value = frame
                    gattServer.notifyCharacteristicChanged(device, characteristic, true)
                }
            }
            if (!started) return false
            withTimeoutOrNull(OP_TIMEOUT_MS) { result.await() } ?: false
        }

        override fun close() {
            scope.launch {
                dropServerLink(device.address)
                runCatching { server?.cancelConnection(device) }
            }
        }
    }

    private fun dropServerLink(address: String) {
        val link = serverLinks.remove(address) ?: return
        node.detach(link.id)
        pendingNotify?.takeIf { it.first == address }?.second?.complete(false)
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                dropServerLink(device.address)
                serverMtu.remove(device.address)
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            serverMtu[device.address] = mtu
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            // Frames always fit one write; long/prepared writes are refused rather than mis-assembled.
            val ok = characteristic.uuid == RX && !preparedWrite && offset == 0 && value != null
            if (ok) node.onFrame("s:${device.address}", value!!)
            if (responseNeeded) {
                val status = if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                server?.sendResponse(device, requestId, status, 0, null)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val ok = descriptor.uuid == CCCD && !preparedWrite && value != null
            // Attach before answering: the central starts writing as soon as it gets the response.
            if (ok) {
                if (value!!.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)) {
                    val link = ServerLink(device)
                    serverLinks[device.address] = link
                    node.attach(link)
                } else {
                    dropServerLink(device.address)
                }
            }
            if (responseNeeded) {
                val status = if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                server?.sendResponse(device, requestId, status, 0, null)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            pendingNotify?.takeIf { it.first == device.address }?.second?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    private fun openServer() {
        server = manager.openGattServer(context, serverCallback)
        val gattServer = server ?: run {
            _state.update { it.copy(problem = "Could not open the Bluetooth service") }
            return
        }
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(
            RX, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val tx = BluetoothGattCharacteristic(TX, BluetoothGattCharacteristic.PROPERTY_INDICATE, 0)
        tx.addDescriptor(
            BluetoothGattDescriptor(
                CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        service.addCharacteristic(rx)
        service.addCharacteristic(tx)
        txCharacteristic = tx
        if (!gattServer.addService(service)) Log.w("RescueLink", "addService returned false")
    }
}
