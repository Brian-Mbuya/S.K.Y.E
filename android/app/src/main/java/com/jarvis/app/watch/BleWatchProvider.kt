package com.jarvis.app.watch

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.jarvis.app.brain.Intervention
import java.util.ArrayDeque
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/**
 * Jarvis on the wrist, for real (2026-09-22): the phone talks to the Oraimo
 * Watch 5 Max directly over BLE, in the watch's own MoYoung language
 * ([Moyoung]) — the protocol Jarvis proved against the hardware from the
 * desktop. It reads the watch's battery and heart rate, and pushes Jarvis's
 * own commands back: buzz the wrist, ask for a heart rate, send a nudge.
 *
 * 2026-09-23, after testing against the watch from the Dell:
 *  - the link runs at MTU 23, so every packet longer than 20 bytes is written
 *    as fragments (it used to go as one write, which the stack cuts at 20
 *    bytes — every nudge longer than a few words arrived broken); a bigger MTU
 *    is asked for and used when the watch grants it;
 *  - a write while the link is down is kept (the last few) and sent on
 *    reconnect, instead of dropped;
 *  - the watch's buttons — find-my-phone, the music screen's play/next/prev —
 *    arrive on [events] for [WatchBridge] to turn into Jarvis actions, and
 *    replies are reassembled across notifications.
 *
 * BLE is callback-driven and finicky, so this keeps a tiny serial op-queue
 * (one GATT operation in flight at a time) and caches the latest readings for
 * [state]. Everything is guarded: no adapter, no permission, no watch chosen
 * means it simply reports "not connected" and never throws.
 */
class BleWatchProvider(private val appContext: Context, private val store: com.jarvis.app.sensors.SensorStore) : WatchProvider {
    override val label: String = "Oraimo Watch 5 Max — Bluetooth"

    private val _live = MutableStateFlow(WatchState(name = "Oraimo Watch 5 Max"))
    val live = _live.asStateFlow()

    private val _events = MutableSharedFlow<Moyoung.Reply>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The watch's buttons and requests, as they happen. */
    val events: SharedFlow<Moyoung.Reply> = _events.asSharedFlow()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var wanted = false
    @Volatile private var connected = false
    @Volatile private var ready = false
    @Volatile private var battery: Int? = null
    @Volatile private var heartRate: Int? = null
    @Volatile private var heartRateAt: Long? = null
    @Volatile private var lastSeenAt: Long? = null
    @Volatile private var chunk = Moyoung.DEFAULT_CHUNK

    private val ops = ArrayDeque<() -> Unit>()
    @Volatile private var opInFlight = false

    /** Packets written while the link was down, sent when it is back (newest few only). */
    private val waiting = ArrayDeque<ByteArray>()
    private val reassembler = Moyoung.Reassembler()

    private fun hasBlePermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(): BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.takeIf { it.isEnabled }

    /** Whether a watch has been chosen and the phone may talk to it. */
    fun configured(): Boolean = hasBlePermission() && store.watchMacBlocking() != null

    /** Connect to the chosen watch and keep the link alive; a no-op with no watch or permission. */
    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasBlePermission()) return
        val mac = store.watchMacBlocking() ?: return // never connect until he chooses a watch
        wanted = true
        if (gatt != null) return
        val device = runCatching { adapter()?.getRemoteDevice(mac) }.getOrNull() ?: return
        Log.i(TAG, "connecting to $mac")
        gatt = runCatching {
            device.connectGatt(appContext, true, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        wanted = false
        runCatching { gatt?.disconnect(); gatt?.close() }
        gatt = null
        connected = false
        ready = false
        publish()
    }

    enum class Outcome { CONNECTING, NO_BLUETOOTH, NO_PERMISSION, NOT_FOUND }

    data class PairResult(val outcome: Outcome, val name: String? = null)

    private fun manager(): BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private fun looksLikeWatch(name: String?): Boolean =
        name != null && (name.contains("oraimo", true) || name.contains("watch", true))

    /**
     * Find the watch and remember it. The oraimo app connects over BLE *without*
     * bonding, so the phone's paired list is empty and the watch does not
     * advertise while that link is up — a plain scan finds nothing. So we ask the
     * system for the already-*connected* GATT devices first (that is where the
     * oraimo link shows up), then bonded devices, then a scan as a last resort.
     */
    @SuppressLint("MissingPermission")
    suspend fun pair(): PairResult {
        if (!hasBlePermission()) return PairResult(Outcome.NO_PERMISSION)
        val mgr = manager()
        val adapter = mgr?.adapter?.takeIf { it.isEnabled } ?: return PairResult(Outcome.NO_BLUETOOTH)

        // 1) Already connected at the system level (this is the oraimo link). Only
        //    something that looks like the watch — never the earbuds that happen
        //    to be connected too.
        val connectedNow =
            runCatching { mgr.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull().orEmpty()
        connectedNow.firstOrNull { looksLikeWatch(it.name) }?.let {
            store.setWatchMac(it.address)
            start()
            return PairResult(Outcome.CONNECTING, it.name)
        }

        // 2) A bonded device by name (if it ever was classic-paired).
        runCatching { adapter.bondedDevices }.getOrNull().orEmpty().firstOrNull { looksLikeWatch(it.name) }?.let {
            store.setWatchMac(it.address)
            start()
            return PairResult(Outcome.CONNECTING, it.name)
        }

        // 3) A short scan (works only when nothing else holds the watch).
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull()
        val hit =
            scanner?.let {
                kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                    kotlinx.coroutines.suspendCancellableCoroutine<Pair<String, String?>?> { cont ->
                        val cb =
                            object : android.bluetooth.le.ScanCallback() {
                                override fun onScanResult(type: Int, result: android.bluetooth.le.ScanResult) {
                                    val name = result.scanRecord?.deviceName ?: result.device?.name
                                    if (looksLikeWatch(name) && cont.isActive) {
                                        runCatching { scanner.stopScan(this) }
                                        cont.resumeWith(Result.success(result.device.address to name))
                                    }
                                }
                            }
                        runCatching { scanner.startScan(cb) }
                        cont.invokeOnCancellation { runCatching { scanner.stopScan(cb) } }
                    }
                }
            }
        if (hit != null) {
            store.setWatchMac(hit.first)
            start()
            return PairResult(Outcome.CONNECTING, hit.second)
        }
        return PairResult(Outcome.NOT_FOUND)
    }

    /**
     * Link the watch without being asked (2026-09-23: "the watch … hasn't received
     * or notified me of anything even when linked" — the phone had never been
     * pointed at it; the link waited for a tap nobody knew to make). With the
     * Bluetooth grant and no watch chosen, the oraimo watch the phone is already
     * talking to (or has paired) is chosen and linked. No scan, no prompt: only
     * what the system already knows.
     */
    @SuppressLint("MissingPermission")
    fun autoLink(): Boolean {
        if (!hasBlePermission() || store.watchMacBlocking() != null) return false
        val mgr = manager() ?: return false
        val adapter = mgr.adapter?.takeIf { it.isEnabled } ?: return false
        val found =
            runCatching { mgr.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull().orEmpty().firstOrNull { looksLikeWatch(it.name) }
                ?: runCatching { adapter.bondedDevices }.getOrNull().orEmpty().firstOrNull { looksLikeWatch(it.name) }
                ?: return false
        Log.i(TAG, "auto-linking ${found.name}")
        kotlinx.coroutines.runBlocking { store.setWatchMac(found.address) }
        start()
        return true
    }

    /** Can the phone talk Bluetooth at all — the grant Jarvis needs to link. */
    fun canLink(): Boolean = hasBlePermission() && adapter() != null

    override suspend fun state(): WatchState {
        // Auto-connect once he has chosen a watch; merge live BLE (battery, heart
        // rate) with the Health Connect snapshot (steps, sleep) — the fusion.
        if (gatt == null && runCatching { store.watchMac.first() }.getOrNull() != null) start()
        val snap = runCatching { store.healthSnapshot.first() }.getOrNull()
        return WatchState(
            connected = connected || snap != null,
            name = "Oraimo Watch 5 Max",
            batteryPct = battery,
            lastSeenAt = listOfNotNull(lastSeenAt, snap?.at).maxOrNull(),
            stepsToday = snap?.steps,
            heartRate = heartRate ?: snap?.heartRate,
        )
    }

    /** Whether the BLE link itself is up (not only Health Connect data). */
    val linked: Boolean
        get() = connected && ready

    override fun supports(action: WatchAction): Boolean =
        action == WatchAction.FIND_PHONE || action == WatchAction.ACKNOWLEDGE || action == WatchAction.SNOOZE

    /** Push a Jarvis line to the wrist as a notification. */
    override suspend fun show(intervention: Intervention) {
        tell(intervention.title, intervention.body)
    }

    /** A notification on the wrist: [title] as who it is from, [body] as the message. */
    fun tell(title: String, body: String) = send(Moyoung.notification(title, body))

    /** The music screen as Jarvis's status line. */
    fun status(track: String, artist: String) {
        send(Moyoung.musicArtist(artist))
        send(Moyoung.musicTrack(track))
        send(Moyoung.musicState(true))
    }

    /** Buzz the wrist — "find my watch". The tangible proof Jarvis owns it. */
    override suspend fun vibrate() {
        buzz()
    }

    fun buzz() = send(Moyoung.findWatch())

    /** Ask the watch to measure heart rate now; the reply lands via [callback]. */
    fun requestHeartRate() = send(Moyoung.triggerHeartRate())

    // --- GATT plumbing ---------------------------------------------------------------------

    /** Queue one packet: its fragments go out in order, one GATT write each; kept for later if the link is down. */
    @Synchronized
    private fun send(packet: ByteArray) {
        if (!connected || !ready) {
            waiting.addLast(packet)
            while (waiting.size > MAX_WAITING) waiting.removeFirst()
            start()
            return
        }
        for (fragment in Moyoung.fragments(packet, chunk)) enqueue { writeNow(fragment) }
    }

    @SuppressLint("MissingPermission")
    private fun writeNow(fragment: ByteArray) {
        val g = gatt
        val c = g?.getService(Moyoung.SERVICE)?.getCharacteristic(Moyoung.DATA_OUT)
        if (g == null || c == null) {
            opDone()
            return
        }
        val ok =
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, fragment, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    c.value = fragment
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    g.writeCharacteristic(c)
                }
            }
        if (!ok) opDone()
    }

    @Synchronized
    private fun flushWaiting() {
        val pending = waiting.toList()
        waiting.clear()
        for (p in pending) for (fragment in Moyoung.fragments(p, chunk)) enqueue { writeNow(fragment) }
    }

    @Synchronized
    private fun enqueue(op: () -> Unit) {
        ops.add(op)
        if (!opInFlight) next()
    }

    @Synchronized
    private fun next() {
        val op = ops.poll()
        if (op == null) {
            opInFlight = false
            return
        }
        opInFlight = true
        val ticket = ++opTicket
        // A callback that never comes (a stack that skips onCharacteristicWrite for
        // write-without-response) must not stall every write behind it.
        watchdog.postDelayed({ if (opInFlight && opTicket == ticket) opDone() }, OP_TIMEOUT_MS)
        runCatching { op() }.onFailure { opDone() }
    }

    @Synchronized
    private fun opDone() {
        opInFlight = false
        next()
    }

    @Volatile private var opTicket = 0L
    private val watchdog = android.os.Handler(android.os.Looper.getMainLooper())

    private fun mark() {
        lastSeenAt = System.currentTimeMillis()
        publish()
    }

    private fun publish() {
        _live.value =
            WatchState(
                connected = connected,
                name = "Oraimo Watch 5 Max",
                batteryPct = battery,
                lastSeenAt = lastSeenAt,
                stepsToday = _live.value.stepsToday,
                heartRate = heartRate,
            )
    }

    private val callback =
        @SuppressLint("MissingPermission")
        object : android.bluetooth.BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected = true
                    ready = false
                    mark()
                    // A bigger MTU means fewer fragments; the watch may say no (it
                    // ran at 23 from the Dell) and discovery follows either way.
                    if (runCatching { g.requestMtu(REQUESTED_MTU) }.getOrDefault(false) != true) runCatching { g.discoverServices() }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected = false
                    ready = false
                    publish()
                    runCatching { g.close() }
                    gatt = null
                    synchronized(this@BleWatchProvider) {
                        ops.clear()
                        opInFlight = false
                    }
                    // Reconnect after a pause, so a watch that refuses a second link
                    // (the oraimo app may hold the only slot) can't spin us in a loop.
                    if (wanted) {
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (wanted && gatt == null) start() }, 5_000L)
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) chunk = (mtu - 3).coerceIn(Moyoung.DEFAULT_CHUNK, 244)
                Log.i(TAG, "mtu $mtu (status $status), writing ${chunk}-byte fragments")
                runCatching { g.discoverServices() }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                // Enable the channels the watch pushes on, then read the battery.
                enableNotify(g, Moyoung.SERVICE, Moyoung.DATA_IN)
                enableNotify(g, Moyoung.HEART_RATE_SERVICE, Moyoung.HEART_RATE_MEASUREMENT)
                enableNotify(g, Moyoung.BATTERY_SERVICE, Moyoung.BATTERY_LEVEL)
                enqueue {
                    val c = g.getService(Moyoung.BATTERY_SERVICE)?.getCharacteristic(Moyoung.BATTERY_LEVEL)
                    if (c == null) opDone() else g.readCharacteristic(c)
                }
                ready = true
                flushWaiting()
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                if (c.uuid == Moyoung.BATTERY_LEVEL) {
                    Moyoung.batteryLevel(c.value ?: ByteArray(0))?.let { battery = it }
                    mark()
                }
                opDone()
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                handle(c.uuid, c.value ?: return)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                handle(c.uuid, value)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                opDone()
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                opDone()
            }
        }

    private fun handle(uuid: java.util.UUID, value: ByteArray) {
        when (uuid) {
            Moyoung.DATA_IN ->
                for (packet in synchronized(reassembler) { reassembler.push(value) }) {
                    when (val reply = Moyoung.parse(packet)) {
                        is Moyoung.Reply.HeartRate -> reply.bpm?.let { setHr(it) }
                        is Moyoung.Reply.Unknown, null -> Unit
                        else -> {
                            mark()
                            Log.i(TAG, "watch: $reply")
                            _events.tryEmit(reply)
                        }
                    }
                }
            Moyoung.HEART_RATE_MEASUREMENT -> Moyoung.heartRateMeasurement(value)?.let { setHr(it) }
            Moyoung.BATTERY_LEVEL -> Moyoung.batteryLevel(value)?.let { battery = it; mark() }
        }
    }

    private fun setHr(bpm: Int) {
        heartRate = bpm
        heartRateAt = System.currentTimeMillis()
        mark()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableNotify(g: BluetoothGatt, service: java.util.UUID, char: java.util.UUID) {
        enqueue {
            val c = g.getService(service)?.getCharacteristic(char)
            if (c == null) {
                opDone()
                return@enqueue
            }
            g.setCharacteristicNotification(c, true)
            val cccd = c.getDescriptor(Moyoung.CCCD)
            if (cccd == null) {
                opDone()
            } else {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(cccd)
            }
        }
    }

    companion object {
        private const val TAG = "jarvis.watch.ble"
        private const val REQUESTED_MTU = 247
        private const val MAX_WAITING = 8
        private const val OP_TIMEOUT_MS = 1_500L
    }
}
