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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/**
 * Jarvis on the wrist, for real (2026-09-22): the phone talks to the Oraimo
 * Watch 5 Max directly over BLE, in the watch's own MoYoung language
 * ([Moyoung]) — the protocol Jarvis proved against the hardware from the
 * desktop. It reads the watch's battery and heart rate, and pushes Jarvis's
 * own commands back: buzz the wrist, ask for a heart rate, send a nudge.
 *
 * The Dell cracked the protocol; the phone carries it, because the phone is
 * the one always in range. This is L1+L2 of docs/JARVIS_ON_WATCH.md.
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

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var wanted = false
    @Volatile private var connected = false
    @Volatile private var battery: Int? = null
    @Volatile private var heartRate: Int? = null
    @Volatile private var heartRateAt: Long? = null
    @Volatile private var lastSeenAt: Long? = null

    private val ops = ArrayDeque<() -> Unit>()
    @Volatile private var opInFlight = false

    private fun hasBlePermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(): BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.takeIf { it.isEnabled }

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
            device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        wanted = false
        runCatching { gatt?.disconnect(); gatt?.close() }
        gatt = null
        connected = false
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

        // 1) Already connected at the system level (this is the oraimo link).
        val connectedNow =
            runCatching { mgr.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull().orEmpty()
        (connectedNow.firstOrNull { looksLikeWatch(it.name) } ?: connectedNow.firstOrNull())?.let {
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

    override fun supports(action: WatchAction): Boolean =
        action == WatchAction.FIND_PHONE || action == WatchAction.ACKNOWLEDGE

    /** Push a Jarvis line to the wrist as a notification. */
    @SuppressLint("MissingPermission")
    override suspend fun show(intervention: Intervention) {
        write(Moyoung.DATA_OUT, Moyoung.notification("${intervention.title} — ${intervention.body}"))
    }

    /** Buzz the wrist — "find my watch". The tangible proof Jarvis owns it. */
    @SuppressLint("MissingPermission")
    override suspend fun vibrate() {
        buzz()
    }

    fun buzz() = write(Moyoung.DATA_OUT, Moyoung.findWatch())

    /** Ask the watch to measure heart rate now; the reply lands via [callback]. */
    fun requestHeartRate() = write(Moyoung.DATA_OUT, Moyoung.triggerHeartRate())

    // --- GATT plumbing ---------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    private fun write(service: java.util.UUID = Moyoung.SERVICE, char: java.util.UUID, value: ByteArray) {
        if (!connected) {
            start()
            return
        }
        enqueue {
            val g = gatt
            val c = g?.getService(service)?.getCharacteristic(char)
            if (g == null || c == null) {
                opDone()
                return@enqueue
            }
            @Suppress("DEPRECATION")
            run {
                c.value = value
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                g.writeCharacteristic(c)
            }
        }
    }

    // convenience overload so callers pass just the characteristic on the MoYoung service
    private fun write(char: java.util.UUID, value: ByteArray) = write(Moyoung.SERVICE, char, value)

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
        runCatching { op() }.onFailure { opDone() }
    }

    @Synchronized
    private fun opDone() {
        opInFlight = false
        next()
    }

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
                    mark()
                    runCatching { g.discoverServices() }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected = false
                    publish()
                    runCatching { g.close() }
                    gatt = null
                    ops.clear()
                    opInFlight = false
                    // Reconnect after a pause, so a watch that refuses a second link
                    // (the oraimo app may hold the only slot) can't spin us in a loop.
                    if (wanted) {
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (wanted && gatt == null) start() }, 5_000L)
                    }
                }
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
                val value = c.value ?: return
                when (c.uuid) {
                    Moyoung.DATA_IN -> (Moyoung.parse(value) as? Moyoung.Reply.HeartRate)?.bpm?.let { setHr(it) }
                    Moyoung.HEART_RATE_MEASUREMENT -> Moyoung.heartRateMeasurement(value)?.let { setHr(it) }
                    Moyoung.BATTERY_LEVEL -> Moyoung.batteryLevel(value)?.let { battery = it; mark() }
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                opDone()
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                opDone()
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
    }
}
