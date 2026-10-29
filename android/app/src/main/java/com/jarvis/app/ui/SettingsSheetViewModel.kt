package com.jarvis.app.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.remote.ConnectionDiagnosis
import com.jarvis.app.data.remote.ConnectionReport
import com.jarvis.app.data.remote.ConsentIn
import com.jarvis.app.data.remote.JarvisApi
import com.jarvis.app.di.AppContainer
import com.jarvis.app.notifications.ReminderSyncWorker
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.JarvisNotificationListener
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.SensorWorker
import com.jarvis.app.sensors.Sensors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

data class SettingsSheetState(
    // signals
    val enabled: Map<Sensor, Boolean> = emptyMap(),
    val lastReading: BatteryReading? = null,
    val lastDrain: Double? = null,
    // places
    val places: Map<String, String> = emptyMap(),
    val currentSsid: String? = null,
    /** Networks seen in the last fortnight that are not named yet, newest first — declined ones too. */
    val recentNetworks: List<String> = emptyList(),
    val spots: List<NamedSpot> = emptyList(),
    /** The last fix the OS holds, for "name this spot". */
    val currentFix: Sensors.Fix? = null,
    // timetable
    val slots: List<CachedSlot> = emptyList(),
    val importing: Boolean = false,
    // quiet hours, as the Dell reports them
    val quietFrom: String = "23:00",
    val quietUntil: String = "07:00",
    // money
    val budgets: Budgets = Budgets(),
    // alarms
    val ringtone: String? = null,
    // the routine, and whether to nag
    val routine: Routine = Routine(),
    val nagsEnabled: Boolean = true,
    // what Jarvis has learned, and from how much
    val learned: List<String> = emptyList(),
    /** What Jarvis reads the moment as, and why, on what (pre-LLM hardening §10). */
    val thought: List<String> = emptyList(),
    /** The last day: why it spoke, why it held back, what it predicted, what came of it, what it changed. */
    val why: List<com.jarvis.app.brain.Explain.Entry> = emptyList(),
    val eventCount: Int = 0,
    // the week: the one just gone, and this one so far ([com.jarvis.app.brain.WeeklyReview])
    val lastWeek: List<String> = emptyList(),
    val lastWeekLabel: String = "",
    val weekAhead: List<String> = emptyList(),
    val thisWeek: List<String> = emptyList(),
    // the watch, behind its seam
    val watchLabel: String = "",
    // connection
    val baseUrl: String = "",
    val token: String = "",
    val report: ConnectionReport? = null,
    val checking: Boolean = false,
    val saved: Boolean = false,
    /** One line of feedback for whatever was last done here. */
    val note: String? = null,
    /** What the map calls where he stands, when it knows only the street: written into the name field for one tap. */
    val suggestedName: String? = null,
    // The status card (redesign v2): the Dell link from sync results, writes waiting, the P4's last read.
    val link: com.jarvis.app.data.sync.ConnectionStatus? = null,
    val linkCheckedAt: Long? = null,
    val p4Read: String = "",
)

/**
 * The settings sheet's state (v5): signals, places, the timetable, quiet
 * hours and the connection. Not a tab — nobody visits settings daily — and
 * nothing in it is a form the day depends on. Each group reads local state
 * first and tells the Dell when it can.
 */
class SettingsSheetViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SettingsSheetState())
    val state: StateFlow<SettingsSheetState> = _state

    init {
        Sensor.entries.forEach { sensor ->
            viewModelScope.launch {
                container.sensors.enabled(sensor).collect { on ->
                    _state.update { it.copy(enabled = it.enabled + (sensor to on)) }
                }
            }
        }
        viewModelScope.launch {
            container.sensors.lastReading.collect { r -> _state.update { it.copy(lastReading = r) } }
        }
        viewModelScope.launch {
            container.sensors.lastDrainPctPerHour.collect { d -> _state.update { it.copy(lastDrain = d) } }
        }
        viewModelScope.launch {
            container.sensors.places.collect { p -> _state.update { it.copy(places = p) } }
        }
        viewModelScope.launch {
            container.sensors.spots.collect { p -> _state.update { it.copy(spots = p) } }
        }
        viewModelScope.launch {
            container.sensors.budgets.collect { b -> _state.update { it.copy(budgets = b) } }
        }
        viewModelScope.launch {
            container.sensors.alarmRingtone.collect { r -> _state.update { it.copy(ringtone = r) } }
        }
        viewModelScope.launch {
            container.sensors.routine.collect { r -> _state.update { it.copy(routine = r) } }
        }
        viewModelScope.launch {
            container.sensors.nagsEnabled.collect { on -> _state.update { it.copy(nagsEnabled = on) } }
        }
        viewModelScope.launch {
            val baseUrl = container.settings.baseUrl.first()
            val token = container.settings.token.first()
            _state.update { it.copy(baseUrl = baseUrl, token = token) }
            reloadSlots()
            runCatching {
                val (api, auth) = api()
                val thresholds = api.learningStats(auth).thresholds
                _state.update { it.copy(quietFrom = thresholds.quietFrom, quietUntil = thresholds.quietUntil) }
            }
        }
    }

    private suspend fun api(): Pair<JarvisApi, String> {
        val token = container.settings.token.first()
        require(token.isNotBlank()) { "Set the Dell's address and token first." }
        return container.api(container.settings.baseUrl.first()) to "Bearer $token"
    }

    private fun describe(e: Exception): String =
        when ((e as? retrofit2.HttpException)?.code()) {
            401, 403 -> "Your token was rejected. Check it below."
            404 -> "That is no longer there."
            413 -> "That file is too big for a timetable."
            422 -> "The Dell could not read that as a PDF."
            else -> e.message ?: "Something went wrong."
        }

    // --- signals -------------------------------------------------------------------

    fun refreshNetwork(context: Context) {
        _state.update { it.copy(currentSsid = Sensors.currentSsid(context), currentFix = Sensors.lastLocation(context)) }
        viewModelScope.launch {
            val since = System.currentTimeMillis() - 14L * 86_400_000L
            val seen = runCatching { container.database.placeCandidateDao().seenSince(since) }.getOrDefault(emptyList()).map { it.ssid }
            _state.update { s -> s.copy(recentNetworks = seen.filter { it !in s.places && it != s.currentSsid }.take(6)) }
        }
    }

    /**
     * Turn a signal on or off. The consent row on the Dell is a formality
     * since ADR 0012, but it is still the row a revocation acts on; the phone
     * keeps its own toggle so the worker runs the same with the Dell away.
     */
    fun setSensor(context: Context, sensor: Sensor, on: Boolean) {
        viewModelScope.launch {
            val told =
                runCatching {
                        val (api, auth) = api()
                        api.putConsent(
                            auth,
                            ConsentIn(
                                source = sensor.source,
                                enabled = on,
                                purpose = sensor.detail,
                                packageAllowlist = if (sensor == Sensor.MESSAGES) JarvisNotificationListener.MESSAGING_PACKAGES.toList() else emptyList(),
                            ),
                        )
                        if (sensor == Sensor.SCREEN) {
                            api.putConsent(auth, ConsentIn(source = "app_usage", enabled = on, purpose = "minutes by category"))
                        }
                        true
                    }
                    .getOrDefault(false)
            container.sensors.setEnabled(sensor, on)
            val app = context.applicationContext
            var note = if (told) null else "Saved on the phone; the Dell will be told when it is reachable."
            if (sensor == Sensor.MPESA && on) note = note ?: "M-Pesa is read from its notifications from now on."
            if (container.sensors.anyEnabled()) {
                SensorWorker.schedulePeriodic(app)
                SensorWorker.enqueue(app)
            } else {
                SensorWorker.cancel(app)
            }
            _state.update { it.copy(note = note) }
        }
    }

    // --- places --------------------------------------------------------------------

    fun namePlace(context: Context, place: String) {
        val ssid = _state.value.currentSsid ?: return
        nameNetwork(context, ssid, place)
    }

    /**
     * Any network he has been on, as a place (2026-10-07: "I can't add a new place based on the
     * Wi-Fi" — only the network he stood on could be named, a named one could not be renamed, a
     * "Not a place" tap could never be undone, and church was not on the list). [place] is a kind
     * (HOME, CHURCH…) or his own name ("Mama's place"), kept as a category the way named spots are.
     */
    fun nameNetwork(context: Context, ssid: String, place: String) {
        val category = place.trim().takeIf { it.isNotEmpty() }?.let { if (it.uppercase() in KINDS) it.uppercase() else com.jarvis.app.brain.MapLinks.category(it) } ?: return
        viewModelScope.launch {
            container.sensors.setPlace(ssid, category)
            runCatching { container.database.placeCandidateDao().delete(ssid) }
            com.jarvis.app.brain.EventLog.record(container.database, com.jarvis.app.brain.EventType.PLACE_NAMED, category, mapOf("wifi" to true, "via" to "settings"))
            _state.update { s -> s.copy(recentNetworks = s.recentNetworks - ssid) }
            SensorWorker.enqueue(context.applicationContext)
        }
    }

    fun forgetPlace(ssid: String) {
        viewModelScope.launch { container.sensors.removePlace(ssid) }
    }

    /**
     * Name the spot the phone is at now. 150 m is a building and its yard — so
     * the fix has to be good to a building too (2026-09-23): a network fix good
     * to ±2.9 km once put LIBRARY and CAMPUS 2.5 km north of Chuka. A fresh fix
     * is asked for; a rough one is refused with the reason.
     */
    fun nameSpot(context: Context, place: String) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val cached = _state.value.currentFix
            val fix =
                cached?.takeIf { com.jarvis.app.brain.PlaceResolver.goodForSpot(it, now) }
                    ?: runCatching { Sensors.freshLocation(context) }.getOrNull()?.takeIf { com.jarvis.app.brain.PlaceResolver.goodForSpot(it, System.currentTimeMillis()) }
            if (fix == null) {
                val rough = cached?.accuracyM?.let { " (the last fix is good to ±${if (it >= 1000) "%.1f km".format(it / 1000.0) else "$it m"})" } ?: ""
                _state.update { it.copy(note = "Not saved — the phone can't place you to a building yet$rough. Step outside for a minute and try again.") }
                return@launch
            }
            _state.update { it.copy(currentFix = fix) }
            val label = "${place.lowercase().replace('_', ' ')} · ${"%.4f".format(fix.lat)}, ${"%.4f".format(fix.lon)}"
            container.sensors.addSpot(NamedSpot(label = label, lat = fix.lat, lon = fix.lon, radiusM = 150, place = place))
            SensorWorker.enqueue(context.applicationContext)
        }
    }

    /** A place he names himself where he stands ("Church", "Mum's place", "Rotaract hall"), 150 m round. */
    fun nameSpotAs(context: Context, name: String) {
        val clean = name.trim().take(40)
        if (clean.isBlank()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val fix =
                _state.value.currentFix?.takeIf { com.jarvis.app.brain.PlaceResolver.goodForSpot(it, now) }
                    ?: runCatching { Sensors.freshLocation(context) }.getOrNull()?.takeIf { com.jarvis.app.brain.PlaceResolver.goodForSpot(it, System.currentTimeMillis()) }
            if (fix == null) {
                _state.update { it.copy(note = "Not saved — the phone can't place you to a building yet. Step outside for a minute, or paste the place's Maps link instead.") }
                return@launch
            }
            container.sensors.addSpot(NamedSpot(label = clean, lat = fix.lat, lon = fix.lon, radiusM = 150, place = com.jarvis.app.brain.MapLinks.category(clean)))
            _state.update { it.copy(currentFix = fix, note = "Saved $clean.") }
            SensorWorker.enqueue(context.applicationContext)
        }
    }

    /**
     * Where he stands, named by the phone's map (2026-09-29: "opening google maps and pasting a link
     * is also friction"). A named place is saved at once, under its kind; a bare street is written
     * into the name field, and one tap on Save here keeps it.
     */
    fun nameFromMap(context: Context) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val fix =
                _state.value.currentFix?.takeIf { com.jarvis.app.brain.PlaceResolver.goodForSpot(it, now) }
                    ?: runCatching { Sensors.freshLocation(context) }.getOrNull()?.takeIf { com.jarvis.app.brain.PlaceResolver.goodForSpot(it, System.currentTimeMillis()) }
            if (fix == null) {
                _state.update { it.copy(note = "The phone can't place you to a building yet. Step outside for a minute and try again.") }
                return@launch
            }
            if (!com.jarvis.app.places.PlaceNamer.enabled(context)) {
                _state.update { it.copy(currentFix = fix, note = "Naming places from the map is off (below). Type a name instead.") }
                return@launch
            }
            val guess = com.jarvis.app.places.PlaceNamer.here(context, fix)
            if (guess == null) {
                _state.update { it.copy(currentFix = fix, note = "The map service didn't answer — offline? Type a name instead.") }
                return@launch
            }
            if (guess.confident) {
                val place = com.jarvis.app.brain.PlaceKinds.placeOf(guess)
                container.sensors.addSpot(NamedSpot(label = guess.label, lat = fix.lat, lon = fix.lon, radiusM = 150, place = place))
                _state.update { it.copy(currentFix = fix, suggestedName = null, note = "Saved ${guess.label}" + (guess.category?.let { c -> " as ${c.lowercase().replace('_', ' ')}" } ?: "") + ".") }
                SensorWorker.enqueue(context.applicationContext)
            } else {
                _state.update { it.copy(currentFix = fix, suggestedName = guess.label, note = "The map only knows the street here — check the name and tap Save here.") }
            }
        }
    }

    fun setMapNaming(context: Context, on: Boolean) {
        com.jarvis.app.places.PlaceNamer.setEnabled(context, on)
    }

    /** A place from a Google Maps link he pasted: the pin in it, or the one a short link leads to. */
    fun addPlaceFromLink(context: Context, link: String, name: String) {
        viewModelScope.launch {
            val found = com.jarvis.app.places.MapLinkResolver.resolve(link)
            if (found == null) {
                _state.update { it.copy(note = "No position in that link — share the place itself from Maps (Share → Skye) or paste its full link.") }
                return@launch
            }
            val label = name.trim().ifBlank { found.name ?: "Place" }.take(40)
            container.sensors.addSpot(NamedSpot(label = label, lat = found.lat, lon = found.lon, radiusM = 150, place = com.jarvis.app.brain.MapLinks.category(label)))
            _state.update { it.copy(note = "Saved $label.") }
            SensorWorker.enqueue(context.applicationContext)
        }
    }

    fun forgetSpot(label: String) {
        viewModelScope.launch { container.sensors.removeSpot(label) }
    }

    // --- timetable -----------------------------------------------------------------

    private suspend fun reloadSlots() {
        val slots = runCatching { container.database.academicDao().slots() }.getOrDefault(emptyList())
        _state.update { it.copy(slots = slots) }
    }

    /** The university's PDF, read on the Dell by geometry — no model, no typing. */
    fun importTimetable(context: Context, bytes: ByteArray, name: String) {
        if (_state.value.importing) return
        _state.update { it.copy(importing = true, note = null) }
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                val part = MultipartBody.Part.createFormData("file", name, bytes.toRequestBody("application/pdf".toMediaTypeOrNull()))
                val result = api.importTimetablePdf(auth, part)
                val note =
                    buildString {
                        when {
                            result.imported == 0 && result.alreadyThere == 0 ->
                                append("No classes found in $name — is it the timetable report?")
                            result.imported == 0 -> append("Nothing new: all ${result.alreadyThere} classes were already here.")
                            else -> append("Imported ${result.imported} classes")
                        }
                        if (result.unitsCreated.isNotEmpty()) append(" · added ${result.unitsCreated.joinToString(", ")}")
                        if (result.unparsed.isNotEmpty()) append(" · could not place: ${result.unparsed.take(3).joinToString("; ")}")
                    }
                // The worker refreshes the phone's copy; the list below reads it.
                ReminderSyncWorker.enqueue(context.applicationContext)
                _state.update { it.copy(importing = false, note = note) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(importing = false, note = describe(e)) }
            }
        }
    }

    fun deleteSlot(context: Context, id: String) {
        viewModelScope.launch {
            try {
                val (api, auth) = api()
                api.deleteSlot(auth, id)
                _state.update { it.copy(slots = it.slots.filterNot { it.id == id }, note = "Slot removed") }
                ReminderSyncWorker.enqueue(context.applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(note = describe(e)) }
            }
        }
    }

    /** The worker may have rewritten the cache since the sheet opened. */
    fun rereadSlots() {
        viewModelScope.launch { reloadSlots() }
    }

    /** The behaviour statistics, from the event store, the travel log and the workouts. */
    fun rereadLearned() {
        viewModelScope.launch {
            val db = container.database
            val now = System.currentTimeMillis()
            val events = runCatching { db.eventDao().since(now - 90L * 86_400_000L) }.getOrDefault(emptyList())
            val travel = runCatching { db.travelDao().recent() }.getOrDefault(emptyList())
            val workouts = runCatching { db.workoutDao().recent(60) }.getOrDefault(emptyList())
            val zone = java.time.ZoneId.systemDefault()
            // What he learned about his day, then what Jarvis learned about being heard.
            val slots = runCatching { db.academicDao().slots() }.getOrDefault(emptyList())
            val departures = com.jarvis.app.brain.Forecasts.departures(events) { row -> com.jarvis.app.brain.Forecasts.startOf(row, slots, zone) }
            val codes = slots.map { it.courseCode }.distinct()
            val records = codes.map { com.jarvis.app.brain.Forecasts.record(events, it) }
            val gym = com.jarvis.app.brain.Forecasts.routine(events, workouts, zone)
            // How each kind of forecast has fared against what happened.
            val accuracy =
                com.jarvis.app.brain.PredictionLedger.accuracy(events).map { a ->
                    "Predicted ${a.kind}: right ${a.right} of ${a.total}" + (a.meanErrorMinutes?.let { ", typically off by $it min" } ?: "")
                }
            // How his days relate — each said as an association, never a cause.
            val nights = runCatching { container.sensors.healthSnapshot.first()?.nights }.getOrNull().orEmpty()
            val ledger = if (container.sensors.isEnabled(Sensor.MPESA)) runCatching { db.ledgerDao().since(now - 120L * 86_400_000L) }.getOrDefault(emptyList()) else emptyList()
            val budgets = runCatching { container.sensors.budgets.first() }.getOrDefault(Budgets())
            val relations =
                com.jarvis.app.brain.Associations.find(
                    com.jarvis.app.brain.Associations.features(
                        nights, events, departures, zone, java.time.LocalDate.now(zone),
                        ledger = ledger, oneOffAbove = budgets.dailyKes * com.jarvis.app.sensors.Money.ONE_OFF_MULTIPLE,
                    ),
                ).map { it.statement }
            val learned =
                com.jarvis.app.brain.BehaviorAnalytics.summary(events, travel, workouts, zone) +
                    com.jarvis.app.brain.Forecasts.summary(departures, records, gym, com.jarvis.app.brain.Recurring.habit(events, zone)) +
                    com.jarvis.app.brain.ResponseModel.summary(com.jarvis.app.brain.ResponseModel.episodes(events, zone, now)) +
                    accuracy + relations
            val count = runCatching { db.eventDao().count() }.getOrDefault(0)
            // The week, from the same context the home screen reads.
            val ctx = runCatching { container.context.build(java.time.ZonedDateTime.now(zone)) }.getOrNull()
            val lastWeek = ctx?.lastWeek
            val span = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)
            val rows = runCatching { db.syncStateDao().all() }.getOrDefault(emptyList())
            val link =
                com.jarvis.app.data.sync.ConnectionStatus.from(
                    rows = rows,
                    domains = listOf(com.jarvis.app.data.local.SyncDomain.TASKS, com.jarvis.app.data.local.SyncDomain.OUTBOX),
                    hasLocalData = true,
                    pendingWrites = runCatching { container.outbox.pendingCount() }.getOrDefault(0),
                )
            val p4 =
                runCatching { db.reflectionDao().latest(1).firstOrNull() }.getOrNull()?.let { r ->
                    val at = runCatching { java.time.OffsetDateTime.parse(r.processedAt).atZoneSameInstant(zone) }.getOrNull()
                    "last read " + (at?.format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH)) ?: r.day) + " · " + r.model.substringAfterLast('/').substringBefore('-')
                }.orEmpty()
            _state.update {
                it.copy(
                    link = link,
                    linkCheckedAt = rows.maxOfOrNull { r -> r.lastAttemptAt }?.takeIf { t -> t > 0 },
                    p4Read = p4,
                    learned = learned,
                    eventCount = count,
                    thought = ctx?.let { c -> com.jarvis.app.brain.Explain.thought(c) }.orEmpty(),
                    why = com.jarvis.app.brain.Explain.trail(events.filter { e -> e.at >= now - 24L * 60 * 60_000L }, zone),
                    watchLabel = container.watch.label,
                    lastWeek = lastWeek?.let { w -> com.jarvis.app.brain.WeeklyReview.lines(w) }.orEmpty(),
                    lastWeekLabel = lastWeek?.let { w -> "${w.from.format(span)} – ${w.to.format(span)}" }.orEmpty(),
                    weekAhead = lastWeek?.ahead.orEmpty(),
                    thisWeek = ctx?.thisWeek?.let { w -> com.jarvis.app.brain.WeeklyReview.lines(w) }.orEmpty(),
                )
            }
        }
    }

    fun reportError(message: String) {
        _state.update { it.copy(note = message) }
    }

    // --- money and alarms ----------------------------------------------------------

    fun setBudgets(dailyKes: Double, weeklyKes: Double) {
        viewModelScope.launch { container.sensors.setBudgets(Budgets(dailyKes.coerceAtLeast(0.0), weeklyKes.coerceAtLeast(0.0))) }
    }

    fun setRingtone(uri: String?) {
        viewModelScope.launch { container.sensors.setAlarmRingtone(uri) }
    }

    fun setNags(on: Boolean) {
        viewModelScope.launch { container.sensors.setNagsEnabled(on) }
    }

    /** The routine as he stated it, kept on the phone; an empty one forgets it all. */
    fun saveRoutine(routine: Routine) {
        viewModelScope.launch {
            container.sensors.setRoutineJson(if (routine.enabled) routine.toJson() else "{}")
            _state.update { it.copy(note = if (routine.enabled) "Saved. The day is planned around your classes from what you stated." else "Forgotten. Nothing is assumed.") }
            com.jarvis.app.sensors.SensorWorker.enqueue(container.appContext)
        }
    }

    // --- connection ----------------------------------------------------------------

    fun onBaseUrlChange(value: String) {
        _state.update { it.copy(baseUrl = value, saved = false) }
    }

    fun onTokenChange(value: String) {
        _state.update { it.copy(token = value, saved = false) }
    }

    fun save() {
        viewModelScope.launch {
            val url = ConnectionDiagnosis.normalise(_state.value.baseUrl)
            container.settings.setBaseUrl(url)
            container.settings.setToken(_state.value.token.trim())
            _state.update { it.copy(baseUrl = url, saved = true) }
        }
    }

    /** Reach the server, then prove the token — /healthz is public and proves nothing. */
    fun checkConnection() {
        viewModelScope.launch {
            val url = ConnectionDiagnosis.normalise(_state.value.baseUrl)
            container.settings.setBaseUrl(url)
            _state.update { it.copy(baseUrl = url, checking = true, report = null) }
            val token = _state.value.token.trim()
            val report =
                try {
                    val api = container.api(url)
                    val health = api.health()
                    val tokenAccepted =
                        if (token.isBlank()) {
                            null
                        } else {
                            try {
                                api.selfState("Bearer $token")
                                true
                            } catch (e: retrofit2.HttpException) {
                                if (e.code() == 401 || e.code() == 403) false else null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                    ConnectionDiagnosis.success(health.version, tokenAccepted)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ConnectionDiagnosis.failure(url, e)
                }
            _state.update { it.copy(checking = false, report = report) }
        }
    }

    private companion object {
        val KINDS = com.jarvis.app.brain.World.PICKABLE.toSet()
    }
}
