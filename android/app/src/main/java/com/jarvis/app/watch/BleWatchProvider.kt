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
    @Volatile private var offWristAt: Long? = null
    @Volatile private var linkLostAt: Long? = null
    /** Health Connect's step count and when the phone read it, for the FEE1 comparison. */
    @Volatile private var healthSteps: Pair<Int, Long>? = null

    /** Today's steps as the watch itself counted them (its hourly log), and when it said so. */
    @Volatile private var watchSteps: Pair<Int, Long>? = null

    /** Today's pulse, five minutes apart (288 readings, 0 where none). */
    private val pulseToday = IntArray(4 * Moyoung.PULSE_SLOTS)
    @Volatile private var pulseDay: java.time.LocalDate? = null

    private fun onPulseLog(log: Moyoung.Reply.PulseLog) {
        val today = java.time.LocalDate.now()
        synchronized(pulseToday) {
            if (pulseDay != today) {
                pulseToday.fill(0)
                pulseDay = today
            }
            log.bpm.copyInto(pulseToday, log.quarter * Moyoung.PULSE_SLOTS)
        }
        // The newest reading is the pulse now, at the minute it was taken.
        Moyoung.latestPulse(log)?.let { (minute, bpm) ->
            val at = today.atStartOfDay(java.time.ZoneId.systemDefault()).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
            if (heartRateAt == null || at > heartRateAt!!) {
                heartRate = bpm
                heartRateAt = at
            }
        }
        mark()
    }

    private fun sameDay(ms: Long): Boolean = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate() == java.time.LocalDate.now()

    /** Today's pulse readings so far (only the taken ones), oldest first, as (minute of the day, bpm). */
    fun pulseLog(): List<Pair<Int, Int>> =
        synchronized(pulseToday) {
            if (pulseDay != java.time.LocalDate.now()) emptyList()
            else pulseToday.withIndex().filter { it.value in 30..230 }.map { it.index * Moyoung.PULSE_STEP_MIN to it.value }
        }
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

    // --- the link, kept (2026-09-23 night) ------------------------------------------------
    //
    // "It's not connecting to the watch when the oraimo app says it's connected." The phone's
    // own readings said Bluetooth went off at 21:21 and back at 22:38. Android drops a GATT
    // client without a callback when the adapter goes down, so `gatt` stayed set, and every
    // start() after that returned "already connecting" — for ever: "Linking to oraimo Watch 5
    // Max_761B…". Now: the adapter's on/off is watched; an attempt that has not connected in
    // time is torn down and retried; the watch is dialled through the device object the system
    // is already connected to (oraimo's link — the right address type, and immediate) before
    // the address alone; a direct connect first, then a background one; and every step is
    // logged for the brain snapshot, so the next time it fails the Dell can say why.

    @Volatile private var attemptAt = 0L
    @Volatile private var attempts = 0

    /** When the phone last dialled the watch, for the watchdog (a link being made is not down); null if never. */
    val dialledAt: Long?
        get() = attemptAt.takeIf { it > 0 }
    @Volatile private var autoMode = false
    private val journal = ArrayDeque<String>()
    private val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ENGLISH)

    /** The last few link events, newest last — for the brain snapshot. */
    fun journal(): List<String> = synchronized(journal) { journal.toList() }

    private fun note(line: String) {
        Log.i(TAG, line)
        synchronized(journal) {
            journal.addLast("${clock.format(java.util.Date())} $line")
            while (journal.size > 30) journal.removeFirst()
        }
    }

    init {
        // Bluetooth off drops the link silently; on again is the moment to redial.
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(c: Context, i: android.content.Intent) {
                        when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                                note("bluetooth off — dropping the link")
                                teardown()
                            }
                            BluetoothAdapter.STATE_ON -> {
                                note("bluetooth on — redialling")
                                attempts = LinkPolicy.attemptsAfter(LinkPolicy.AdapterChange.ON, attempts)
                                if (wanted || store.watchMacBlocking() != null) start()
                            }
                        }
                    }
                },
                android.content.IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun teardown() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        connected = false
        ready = false
        synchronized(this) {
            ops.clear()
            opInFlight = false
        }
        publish()
    }

    /**
     * Connect to the chosen watch and keep the link alive; a no-op with no watch
     * or permission. When to dial, how, and when to give up on an attempt are
     * [LinkPolicy]'s — pinned on the JVM; this only does what it says.
     */
    /**
     * One caller at a time (2026-09-29): app start, the link service, [state] and the watchdog
     * all call this, and two of them dialling in the same instant opened two GATT links — the
     * second handle overwrote the first, which leaked, connected, and doubled every event.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        val permission = hasBlePermission()
        val mac = if (permission) store.watchMacBlocking() else null // never connect until he chooses a watch
        if (mac != null) wanted = true
        val mgr = manager()
        val adapter = mgr?.adapter?.takeIf { it.isEnabled }
        // The device the system is already talking to (the oraimo app's link) carries the right
        // address type and connects at once; the bare address is the fallback.
        val shared =
            if (mac != null && mgr != null && adapter != null && !connected) {
                runCatching { mgr.getConnectedDevices(BluetoothProfile.GATT) }.getOrNull().orEmpty().firstOrNull { it.address.equals(mac, ignoreCase = true) }
            } else null
        val now = System.currentTimeMillis()
        val step =
            LinkPolicy.next(
                LinkPolicy.Facts(
                    permission = permission, watchChosen = mac != null, bluetoothOn = adapter != null, handleOpen = gatt != null,
                    connected = connected, attemptAt = attemptAt, backgroundMode = autoMode, attempts = attempts,
                    sharedLink = shared != null, nowMs = now,
                ),
            )
        val dial = step as? LinkPolicy.Step.Dial ?: return
        if (dial.teardownFirst) {
            note("no link after ${(now - attemptAt) / 1000}s (${if (autoMode) "background" else "direct"}) — retrying")
            teardown()
        }
        val device = shared ?: runCatching { adapter!!.getRemoteDevice(mac) }.getOrNull() ?: return
        autoMode = dial.background
        attempts++
        attemptAt = now
        sharedLink = shared != null
        note("dialling ${if (shared != null) "via the shared link" else "by address"}, ${if (autoMode) "background" else "direct"} (try $attempts)")
        gatt = runCatching { device.connectGatt(appContext, autoMode, callback, BluetoothDevice.TRANSPORT_LE) }
            .onFailure { note("connectGatt refused: ${it.message}") }
            .getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        wanted = false
        teardown()
    }

    /**
     * The watchdog's recovery for a link that stayed down: drop whatever handle
     * is left, forget the misses, dial fresh. Bounded by the watchdog, not here.
     */
    fun relink() {
        // The watchdog may have read its facts a moment before the first dial of a start-up: a link that is
        // up, or was dialled seconds ago, is left alone (2026-10-08: torn down 0.1 s after it connected).
        if (connected || (attemptAt > 0 && System.currentTimeMillis() - attemptAt < RELINK_GRACE_MS)) {
            note("watchdog: the link is up or being made — left alone")
            return
        }
        note("watchdog: relinking")
        teardown()
        attempts = 0
        start()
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
        // rate) with the Health Connect snapshot (steps, sleep). Each reading keeps
        // the time it was measured: the snapshot's own `at` is when the phone read
        // Health Connect, which says nothing about the watch (2026-09-24).
        if (gatt == null && runCatching { store.watchMac.first() }.getOrNull() != null) start()
        val snap = runCatching { store.healthSnapshot.first() }.getOrNull()
        snap?.steps?.let { healthSteps = it to snap.at }
        val hr =
            com.jarvis.app.brain.WatchFusion.latest(
                heartRate?.let { bpm -> heartRateAt?.let { com.jarvis.app.brain.WatchFusion.Sample(bpm, it, "ble") } },
                snap?.heartRate?.let { bpm -> snap.heartRateAt?.let { com.jarvis.app.brain.WatchFusion.Sample(bpm, it, "health") } },
            )
        return WatchState(
            connected = connected && ready,
            name = "Oraimo Watch 5 Max",
            batteryPct = battery,
            lastSeenAt = lastSeenAt,
            // The watch's own count when it has spoken today, else Health Connect's.
            stepsToday = listOfNotNull(watchSteps?.takeIf { sameDay(it.second) }?.first, snap?.steps?.takeIf { sameDay(snap.at) }).maxOrNull() ?: snap?.steps,
            heartRate = hr?.bpm,
            heartRateAt = hr?.at,
            heartRateSource = hr?.source,
            offWristAt = offWristAt,
            linkLostAt = linkLostAt,
            bluetoothOn = adapter() != null,
            healthReadAt = snap?.at,
        )
    }

    /** Whether the BLE link itself is up (not only Health Connect data). */
    val linked: Boolean
        get() = connected && ready

    /** What the Watch 5 Max's buttons can honestly do for Jarvis ([WatchControls.SUPPORTED]). */
    override fun supports(action: WatchAction): Boolean = action in WatchControls.SUPPORTED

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

    /** The watch's quiet hours: Jarvis's, or off. */
    fun setQuietHours(on: Boolean) =
        send(if (on) Moyoung.doNotDisturb(com.jarvis.app.sensors.LocalJarvis.QUIET_FROM, com.jarvis.app.sensors.LocalJarvis.QUIET_UNTIL) else Moyoung.doNotDisturb(java.time.LocalTime.MIDNIGHT, java.time.LocalTime.MIDNIGHT))

    fun setSedentary(on: Boolean) = send(Moyoung.sedentaryReminder(on))

    fun setRaiseToWake(on: Boolean) = send(Moyoung.quickView(on))

    /** Buzz the wrist — "find my watch". The tangible proof Jarvis owns it. */
    override suspend fun vibrate() {
        buzz()
    }

    fun buzz() = send(Moyoung.findWatch())

    // --- the custom face's picture over the link (proven from the Dell, 2026-09-29) ----------------
    //
    // The protocol is Moyoung's "custom face" section. The watch drives the transfer: it says its
    // packet size, asks for each packet by number, and ends with its CRC, which must match ours.

    /** A file on its way: its bytes, the watch's packet size, how many packets went, and the verdict. */
    private class FileSend(val fileId: Int, val data: ByteArray, val done: kotlinx.coroutines.CompletableDeferred<String>) {
        @Volatile var packet = Moyoung.DEFAULT_PACKET
        @Volatile var sent = 0
    }

    @Volatile private var fileSend: FileSend? = null
    @Volatile private var layoutAsk: kotlinx.coroutines.CompletableDeferred<Moyoung.Reply.Layout>? = null
    @Volatile private var faceAsk: kotlinx.coroutines.CompletableDeferred<Int>? = null

    /** The custom face's layout (its sizes, the clock's place), asked of the watch; null without an answer. */
    suspend fun faceLayout(): Moyoung.Reply.Layout? {
        if (!linked) return null
        val ask = kotlinx.coroutines.CompletableDeferred<Moyoung.Reply.Layout>()
        layoutAsk = ask
        send(Moyoung.layoutQuery())
        return kotlinx.coroutines.withTimeoutOrNull(ASK_TIMEOUT_MS) { ask.await() }.also { layoutAsk = null }
    }

    /** The face the watch is showing; null without an answer. */
    suspend fun currentFace(): Int? {
        if (!linked) return null
        val ask = kotlinx.coroutines.CompletableDeferred<Int>()
        faceAsk = ask
        send(Moyoung.faceQuery())
        return kotlinx.coroutines.withTimeoutOrNull(ASK_TIMEOUT_MS) { ask.await() }.also { faceAsk = null }
    }

    /**
     * Put [data] on the watch as its custom face's picture ([Moyoung.faceFile]: the background, then
     * the thumbnail), then show that face if the watch is on another. Returns what happened, in
     * words, for Settings and the link log. "Done…" only when the watch's CRC matched ours.
     */
    suspend fun sendFace(data: ByteArray): String {
        if (!linked) return "The watch isn't linked right now."
        val job = FileSend(Moyoung.FILE_USER_FACE, data, kotlinx.coroutines.CompletableDeferred())
        synchronized(this) {
            if (fileSend != null) return "A face is already on its way."
            fileSend = job
        }
        note("face: %d bytes, crc %04x — start".format(data.size, Moyoung.crc16(data)))
        val verdict =
            try {
                send(Moyoung.fileStart(job.fileId, data.size))
                kotlinx.coroutines.withTimeoutOrNull(FILE_TIMEOUT_MS) { job.done.await() }
            } finally {
                // Cancelled or not, the link is never left holding everything else back.
                synchronized(this) { fileSend = null }
                releaseHeld()
            }
        val said = verdict ?: "No answer from the watch (${job.sent} packets asked for) — try again near it."
        note("face: $said")
        if (verdict != null && verdict.startsWith("Done")) {
            val showing = currentFace()
            if (showing != null && showing != Moyoung.FACE_CUSTOM) {
                send(Moyoung.pickFace(Moyoung.FACE_CUSTOM))
                note("face: the watch showed face $showing — switched to the custom face (${Moyoung.FACE_CUSTOM})")
            }
        }
        return said
    }

    /** One chunk the watch asked for, on FEE6. */
    @SuppressLint("MissingPermission")
    private fun writeFile(piece: ByteArray) {
        val g = gatt
        val c = g?.getService(Moyoung.SERVICE)?.getCharacteristic(Moyoung.FILE_DATA)
        if (g == null || c == null) {
            opDone()
            return
        }
        val ok =
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, piece, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    c.value = piece
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    g.writeCharacteristic(c)
                }
            }
        if (!ok) opDone()
    }

    /** The watch's side of a face: its packet size, a packet asked for, the end, its layout, its face. True when it was one. */
    private fun onFileReply(reply: Moyoung.Reply): Boolean {
        val job = fileSend
        when (reply) {
            is Moyoung.Reply.PacketLength -> {
                if (job != null && reply.bytes > 0) {
                    job.packet = reply.bytes
                    note("face: the watch takes ${reply.bytes}-byte packets")
                }
                return true
            }
            is Moyoung.Reply.FileRequest -> {
                if (job == null || job.fileId != reply.fileId) return true
                val piece = Moyoung.fileChunk(job.data, reply.chunk, job.packet) ?: return true
                job.sent++
                // A packet is bigger than one write (10 240 bytes on his watch): in link-sized pieces, in order.
                for (fragment in Moyoung.fragments(piece, chunk)) enqueue { writeFile(fragment) }
                return true
            }
            is Moyoung.Reply.FileDone -> {
                if (job != null && job.fileId == reply.fileId) {
                    // An end before a single packet was asked for is a refusal, not a finish (2026-09-29: the
                    // watch answered FF FF 00 01 in 40 ms to a file without its thumbnail — the wrong size).
                    val ours = Moyoung.crc16(job.data)
                    val ok = job.sent > 0 && ours == reply.checksum
                    send(Moyoung.fileAck(reply.fileId, ok))
                    job.done.complete(
                        when {
                            job.sent == 0 -> "The watch refused it (code %04x) before asking for any of it — the size it wants has changed.".format(reply.checksum)
                            ok -> "Done — the face is on your watch (%d packets, checksum %04x).".format(job.sent, ours)
                            else -> "The watch got it garbled (its checksum %04x, ours %04x) — try again.".format(reply.checksum, ours)
                        },
                    )
                }
                return true
            }
            is Moyoung.Reply.Layout -> {
                layoutAsk?.complete(reply)
                return true
            }
            is Moyoung.Reply.Face -> {
                faceAsk?.complete(reply.index)
                return true
            }
            else -> return false
        }
    }

    /** When Jarvis last asked the watch for a reading ([com.jarvis.app.brain.WatchSampling] spaces the asks). */
    @Volatile var lastHrRequestAt: Long? = null
        private set

    @Volatile private var lastHealthSyncAt: Long? = null

    /** Ask the watch for its own sleep, step and pulse records ([Moyoung.healthQueries]), at most hourly. */
    fun syncHealth() {
        val now = System.currentTimeMillis()
        if (lastHealthSyncAt?.let { now - it < HEALTH_SYNC_MS } == true) return
        lastHealthSyncAt = now
        for (p in Moyoung.healthQueries()) send(p)
    }

    /** Ask the watch to measure heart rate now; the reply lands via [callback]. */
    fun requestHeartRate() {
        // A shared link that has carried nothing for a while: its data switch may be off after all — write it once.
        val g = gatt
        val quiet = lastDataInAt?.let { System.currentTimeMillis() - it > QUIET_LINK_MS } ?: true
        if (g != null && sharedLink && connected && ready && quiet) enqueue { enableNotifyNow(g, Moyoung.SERVICE, Moyoung.DATA_IN, 1) }
        syncHealth()
        lastHrRequestAt = System.currentTimeMillis()
        send(Moyoung.triggerHeartRate())
        gatt?.let { if (connected && ready) readSteps(it) }
    }

    /**
     * Evidence for the step layout (§13): FEE1 read raw on connect and beside
     * each pulse request, noted with the candidate parse and Health Connect's
     * count. A read changes nothing on the watch; nothing here reaches the context.
     */
    @SuppressLint("MissingPermission")
    private fun readSteps(g: BluetoothGatt) {
        enqueue {
            val c = g.getService(Moyoung.SERVICE)?.getCharacteristic(Moyoung.STEPS)
            if (c == null || !runCatching { g.readCharacteristic(c) }.getOrDefault(false)) opDone()
        }
    }

    /** When the watch last answered its step counter, and when the link last became ready. */
    @Volatile private var stepsAnsweredAt = 0L
    @Volatile private var readyAt = 0L
    @Volatile private var huskRelinkAt = 0L

    /**
     * Read the watch's live step counter (FEE1): a read, nothing written; each worker tick while linked. A link that says
     * "connected" but has not answered the counter for [STEPS_STALE_MS] is a husk (2026-10-19: the watch read as linked
     * all day, its pulse came in, and not one of its steps was counted until the app restarted and dialled again), so it
     * is dialled again, at most once per [STEPS_STALE_MS]. The same for a link connected but never ready.
     */
    fun refreshSteps(now: Long = System.currentTimeMillis()) {
        val g = gatt ?: return
        if (!connected) return
        if (now - huskRelinkAt > STEPS_STALE_MS && WatchHusk.stale(ready, readyAt, stepsAnsweredAt, attemptAt, now, STEPS_STALE_MS)) {
            huskRelinkAt = now
            note("the link has not answered the step counter since ${if (stepsAnsweredAt > 0) clockOf(stepsAnsweredAt) else "it was made"}: dialling again")
            teardown()
            attempts = 0
            start()
            return
        }
        if (ready) readSteps(g)
    }

    private fun clockOf(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0).toString()

    private fun noteSteps(raw: ByteArray) {
        val frame = Moyoung.stepsCandidate(raw)
        // Its layout held on his watch (2026-10-09: 8,340 steps · 6,922 m · 484 kcal, 0.83 m a step): it is the
        // watch's count for today, kept as a sample so the day's hours can be read from it.
        frame?.takeIf { it.steps in 0..150_000 && (it.distanceM == null || it.distanceM <= it.steps * 3) }?.let { f ->
            val now = System.currentTimeMillis()
            stepsAnsweredAt = now
            watchSteps = maxOf(f.steps, watchSteps?.takeIf { sameDay(it.second) }?.first ?: 0) to now
            runCatching { com.jarvis.app.sensors.BodyLog.watchSample(appContext, now, f.steps.toLong()) }
        }
        // java.time, not [clock]: this runs on the Bluetooth thread, and SimpleDateFormat is not thread-safe.
        val health = healthSteps?.let { (n, at) -> "health connect $n (${java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0)})" } ?: "health connect —"
        note("fee1 ${Moyoung.hex(raw)} → if steps/m/kcal: ${frame?.let { "${it.steps} / ${it.distanceM ?: "?"} / ${it.kcal ?: "?"}" } ?: "too short"} · $health")
    }

    // --- GATT plumbing ---------------------------------------------------------------------

    /** Packets that waited out a face transfer: the status line, a notification. */
    private val held = ArrayDeque<ByteArray>()

    /** The face's own traffic: the file, its acks, the layout and face queries, the face pick. */
    private fun faceTraffic(packet: ByteArray): Boolean =
        packet.size > 4 && (packet[4].toInt() and 0xFF) in setOf(Moyoung.FILE_USER_FACE, Moyoung.CMD_FACE_LAYOUT, Moyoung.CMD_QUERY_FACE, Moyoung.CMD_DISPLAY_FACE)

    /** After a face: what waited goes out, in order. */
    @Synchronized
    private fun releaseHeld() {
        val pending = held.toList()
        held.clear()
        for (p in pending) send(p)
    }

    /** Queue one packet: its fragments go out in order, one GATT write each; kept for later if the link is down. */
    @Synchronized
    private fun send(packet: ByteArray) {
        // Nothing else between a face's packets — oraimo's SDK never interleaves either.
        if (fileSend != null && !faceTraffic(packet)) {
            held.addLast(packet)
            while (held.size > MAX_WAITING) held.removeFirst()
            return
        }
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

    @Volatile private var discoveryAsked = false

    /**
     * Joined through the oraimo app's own link (2026-10-08, measured on his phone): the watch's switches are
     * already on — its replies arrive whether Jarvis writes them or not — while writing them again sat
     * unanswered behind the oraimo app's traffic and left every later request "busy". On such a link Jarvis
     * only registers locally; if nothing at all arrives for [QUIET_LINK_MS] it writes the data switch once.
     */
    @Volatile private var sharedLink = false
    @Volatile private var lastDataInAt: Long? = null

    @SuppressLint("MissingPermission")
    private fun discoverOnce(g: BluetoothGatt) {
        if (discoveryAsked) return
        discoveryAsked = true
        runCatching { g.discoverServices() }
    }

    /** Whether [g] is the link Jarvis holds now, not a torn-down one answering late. */
    private fun live(g: BluetoothGatt): Boolean = synchronized(this) { g === gatt }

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
        watchdog.postDelayed({
            if (opInFlight && opTicket == ticket) {
                opTimeouts++
                opDone()
            }
        }, OP_TIMEOUT_MS)
        runCatching { op() }.onFailure { opDone() }
    }

    @Synchronized
    private fun opDone() {
        opInFlight = false
        next()
    }

    @Volatile private var opTicket = 0L
    @Volatile private var opTimeouts = 0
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
                // A handle that is no longer ours (torn down, or a second dial's leftover): close it, never let it touch the live one.
                // Checked under start()'s lock, so a callback racing the dial waits for its handle to be stored.
                if (synchronized(this@BleWatchProvider) { g !== gatt }) {
                    note("stale link ${if (newState == BluetoothProfile.STATE_CONNECTED) "connected" else "closed"} — dropped")
                    runCatching { g.disconnect() }
                    runCatching { g.close() }
                    return
                }
                note("state ${if (newState == BluetoothProfile.STATE_CONNECTED) "connected" else if (newState == BluetoothProfile.STATE_DISCONNECTED) "disconnected" else newState.toString()} (status $status)")
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected = true
                    ready = false
                    attempts = 0
                    linkLostAt = null
                    mark()
                    // A bigger MTU means fewer fragments; the watch may say no (it
                    // ran at 23 from the Dell) and discovery follows either way.
                    discoveryAsked = false
                    if (runCatching { g.requestMtu(REQUESTED_MTU) }.getOrDefault(false) != true) discoverOnce(g)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    // A drop with Bluetooth still on is what walking away from the phone
                    // looks like (WatchFusion.phoneLeftBehind); an adapter going down is not.
                    if (connected && adapter() != null) linkLostAt = System.currentTimeMillis()
                    connected = false
                    ready = false
                    publish()
                    runCatching { g.close() }
                    gatt = null
                    synchronized(this@BleWatchProvider) {
                        ops.clear()
                        opInFlight = false
                    }
                    // Reconnect after a pause that grows with each miss (5 s … 60 s), so a
                    // watch that refuses a second link can't spin us in a loop.
                    if (wanted) {
                        val wait = LinkPolicy.redialDelayMs(attempts)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (wanted && gatt == null) start() }, wait)
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                // Every callback below answers for one handle: a torn-down link's late answers must not
                // discover services, mark the link ready, or move the live link's queue (2026-10-08: a relink
                // at start-up left the old handle's "mtu 247" re-running discovery on a closed link).
                if (!live(g)) return
                if (status == BluetoothGatt.GATT_SUCCESS) chunk = (mtu - 3).coerceIn(Moyoung.DEFAULT_CHUNK, 244)
                Log.i(TAG, "mtu $mtu (status $status), writing ${chunk}-byte fragments")
                // Once per link: the oraimo app shares this link, and its own MTU exchange is reported here
                // too — rediscovering on it reset the link mid-queue and every write and read timed out (2026-10-08).
                discoverOnce(g)
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (!live(g)) return
                if (ready) return // the channels are already set up on this link
                note("services ${if (g.getService(Moyoung.SERVICE) != null) "found" else "MISSING the watch service"} (status $status)")
                // Read-only discovery (§17 step 3): what the watch exposes, JieLi's RCSP channel
                // included. Nothing is written to it — the face transfer needs its auth first.
                runCatching { note("gatt: " + WatchDiscovery.describe(g.services.map { it.uuid })) }
                // Enable the channels the watch pushes on, then read the battery.
                enableNotify(g, Moyoung.SERVICE, Moyoung.DATA_IN)
                enableNotify(g, Moyoung.HEART_RATE_SERVICE, Moyoung.HEART_RATE_MEASUREMENT)
                enableNotify(g, Moyoung.BATTERY_SERVICE, Moyoung.BATTERY_LEVEL)
                enqueue {
                    val c = g.getService(Moyoung.BATTERY_SERVICE)?.getCharacteristic(Moyoung.BATTERY_LEVEL)
                    if (c == null || !runCatching { g.readCharacteristic(c) }.getOrDefault(false)) opDone()
                }
                readSteps(g)
                ready = true
                readyAt = System.currentTimeMillis()
                flushWaiting()
                syncHealth()
                // Said once the queue has run through: proof the link carries traffic, not only "connected".
                enqueue {
                    note("link ready · battery ${battery ?: "?"}% · ${opTimeouts} op(s) timed out")
                    opDone()
                }
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                if (!live(g)) return
                read(c.uuid, c.value ?: ByteArray(0), status)
            }

            override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                if (!live(g)) return
                read(c.uuid, value, status)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                if (!live(g)) return
                handle(c.uuid, c.value ?: return)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                if (!live(g)) return
                handle(c.uuid, value)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                if (!live(g)) return
                if (status != BluetoothGatt.GATT_SUCCESS) note("notify on ${d.characteristic.uuid.toString().substring(4, 8)} refused (status $status)")
                opDone()
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                if (!live(g)) return
                opDone()
            }
        }

    private fun read(uuid: java.util.UUID, value: ByteArray, status: Int) {
        val ok = status == BluetoothGatt.GATT_SUCCESS
        when (uuid) {
            Moyoung.BATTERY_LEVEL -> {
                if (ok) Moyoung.batteryLevel(value)?.let { battery = it }
                mark()
            }
            Moyoung.STEPS -> if (ok) noteSteps(value) else note("fee1 read refused (status $status)")
        }
        opDone()
    }

    private fun handle(uuid: java.util.UUID, value: ByteArray) {
        when (uuid) {
            Moyoung.DATA_IN -> {
                lastDataInAt = System.currentTimeMillis()
                for (packet in synchronized(reassembler) { reassembler.push(value) }) {
                    when (val reply = Moyoung.parse(packet)) {
                        is Moyoung.Reply.HeartRate ->
                            when {
                                reply.bpm != null -> setHr(reply.bpm)
                                // "Not worn" is evidence too: the last pulse no longer describes him.
                                reply.notWorn -> {
                                    offWristAt = System.currentTimeMillis()
                                    mark()
                                }
                            }
                        // The oraimo app's sync, overheard: today's pulse log and steps by hour (2026-10-08).
                        is Moyoung.Reply.PulseLog -> if (reply.today) {
                            onPulseLog(reply)
                            runCatching { com.jarvis.app.sensors.BodyLog.putPulse(appContext, java.time.LocalDate.now(), reply.quarter, reply.bpm) }
                        }
                        is Moyoung.Reply.HourlySteps -> {
                            // Kept by day (2026-10-09): the oraimo app's sync passes once; a restart must not lose it.
                            val day = java.time.LocalDate.now().minusDays((Moyoung.STEPS_TODAY - reply.day).toLong())
                            runCatching { com.jarvis.app.sensors.BodyLog.putWatchSteps(appContext, day, reply.steps) }
                            if (reply.day == Moyoung.STEPS_TODAY) {
                                watchSteps = reply.total to System.currentTimeMillis()
                                note("steps today ${reply.total} (from the watch)")
                                mark()
                            }
                        }
                        is Moyoung.Reply.Sleep -> {
                            // Logged whole as well: the layout is Gadgetbridge's reading until his watch's own night confirms it.
                            Log.i(TAG, "watch sleep night-${reply.nightsAgo} ${reply.phases}")
                            val wakeDay = java.time.LocalDate.now().minusDays(reply.nightsAgo.toLong())
                            com.jarvis.app.brain.BodySense.watchNight(reply.phases, wakeDay)?.let { night ->
                                runCatching { com.jarvis.app.sensors.BodyLog.putNight(appContext, "watch", night) }
                                note("slept ${night.minutes} min (from the watch)")
                            }
                            mark()
                        }
                        is Moyoung.Reply.FileRequest, is Moyoung.Reply.FileDone, is Moyoung.Reply.PacketLength,
                        is Moyoung.Reply.Layout, is Moyoung.Reply.Face,
                        -> onFileReply(reply)
                        // What Jarvis does not parse yet is logged whole: the protocol grows from these lines.
                        is Moyoung.Reply.Unknown -> {
                            mark()
                            Log.i(TAG, "watch reply 0x%02x %s".format(reply.cmd, Moyoung.hex(reply.payload)))
                            note("watch 0x%02x (%d bytes)".format(reply.cmd, reply.payload.size))
                        }
                        null -> Unit
                        else -> {
                            mark()
                            Log.i(TAG, "watch: $reply")
                            _events.tryEmit(reply)
                        }
                    }
                }
            }
            Moyoung.HEART_RATE_MEASUREMENT -> Moyoung.heartRateMeasurement(value)?.let { setHr(it) }
            Moyoung.BATTERY_LEVEL -> Moyoung.batteryLevel(value)?.let { battery = it; mark() }
        }
    }

    private fun setHr(bpm: Int) {
        // A heart rate of 1 came through on 23 Sep: a reading outside a living range is not one.
        if (bpm !in 30..230) return
        heartRate = bpm
        heartRateAt = System.currentTimeMillis()
        runCatching { com.jarvis.app.sensors.BodyLog.pulseSample(appContext, heartRateAt!!, bpm) }
        mark()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableNotify(g: BluetoothGatt, service: java.util.UUID, char: java.util.UUID) {
        enqueue { enableNotifyNow(g, service, char, 0) }
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifyNow(g: BluetoothGatt, service: java.util.UUID, char: java.util.UUID, tries: Int) {
        run {
            if (!live(g)) {
                opDone()
                return
            }
            val c = g.getService(service)?.getCharacteristic(char)
            if (c == null) {
                opDone()
                return
            }
            g.setCharacteristicNotification(c, true)
            if (sharedLink && tries == 0) {
                opDone()
                return
            }
            val cccd = c.getDescriptor(Moyoung.CCCD)
            if (cccd == null) {
                opDone()
            } else {
                val ok =
                    if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        run {
                            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            g.writeDescriptor(cccd)
                        }
                    }
                if (!ok) {
                    // The link is shared with the oraimo app: a busy stack is asked again, a little later.
                    if (tries < 3) {
                        watchdog.postDelayed({ enableNotifyNow(g, service, char, tries + 1) }, 400L)
                    } else {
                        note("notify on ${char.toString().substring(4, 8)} not written")
                        opDone()
                    }
                }
            }
        }
    }

    companion object {
        /** How often the watch is asked for its records. */
        const val HEALTH_SYNC_MS = 60 * 60_000L

        /** How long a shared link may carry nothing before Jarvis turns its data switch on itself. */
        const val QUIET_LINK_MS = 15 * 60_000L
        private const val TAG = "jarvis.watch.ble"
        private const val REQUESTED_MTU = 247
        private const val MAX_WAITING = 8
        private const val OP_TIMEOUT_MS = 3_000L

        /** A linked watch that has not answered its step counter this long is dialled again. */
        const val STEPS_STALE_MS = 40 * 60_000L
        private const val RELINK_GRACE_MS = 60_000L
        private const val FILE_TIMEOUT_MS = 180_000L

        /** How long a query (the face's layout, the face showing) waits for its answer. */
        private const val ASK_TIMEOUT_MS = 5_000L
    }
}
