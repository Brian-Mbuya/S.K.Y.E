package com.jarvis.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.health.connect.client.PermissionController
import com.jarvis.app.BuildConfig
import com.jarvis.app.JarvisApp
import com.jarvis.app.sensors.HealthConnect
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineForm
import com.jarvis.app.sensors.Sensor
import com.jarvis.app.sensors.SensorWorker
import com.jarvis.app.sensors.Sensors
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.watch.BleWatchProvider
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** The place categories the server's rules know. Closed list, by design. */
private val PLACES = com.jarvis.app.brain.World.PICKABLE

private val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/**
 * Everything behind the gear (v5): signals, places, the timetable, quiet
 * hours, the connection. A sheet, not a tab — nobody visits settings daily.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val context = LocalContext.current
    val vm: SettingsSheetViewModel =
        viewModel(factory = viewModelFactory { initializer { SettingsSheetViewModel(app.container) } })
    val state by vm.state.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var grantList by remember { mutableStateOf(grants(context)) }

    // Re-read the grants and the network whenever the sheet comes back from a
    // system dialog, and the slots after the worker has run an import.
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                grantList = grants(context)
                vm.refreshNetwork(context)
                vm.rereadSlots()
                vm.rereadLearned()
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        vm.refreshNetwork(context)
        vm.rereadLearned()
    }
    LaunchedEffect(state.importing) { if (!state.importing) vm.rereadSlots() }

    val backgroundLocation =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { grantList = grants(context) }
    val runtime =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            grantList = grants(context)
            if (Build.VERSION.SDK_INT >= 29 && result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
                backgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    val pickRingtone =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != android.app.Activity.RESULT_OK) return@rememberLauncherForActivityResult
            @Suppress("DEPRECATION")
            val uri = result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            vm.setRingtone(uri?.toString())
        }
    val pickPdf =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val read = runCatching { readUri(context, uri) }.getOrNull()
            if (read == null) vm.reportError("Could not read that file.") else vm.importTimetable(context, read.first, read.second)
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = JarvisColors.Surface,
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).width(34.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Surface3)) },
    ) {
        // Settings as tiles (redesign v2): a status card, then a tile per group; a tile opens its group's content on its
        // own screen with a back arrow. The groups below are unchanged; [Group] either records a tile or draws itself.
        val view = remember { SettingsView() }
        view.tiles.clear()
        androidx.compose.runtime.CompositionLocalProvider(LocalSettingsView provides view) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp)) {
            Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (view.selected != null) {
                    Text("‹", fontSize = 22.sp, color = JarvisColors.Accent, modifier = Modifier.clickable { view.selected = null }.padding(end = 10.dp))
                    Text(view.selected!!, fontSize = 13.sp, letterSpacing = 3.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.Text)
                } else {
                    Box(Modifier.size(9.dp).rotate(45f).background(JarvisColors.Accent))
                    Spacer(Modifier.width(12.dp))
                    Text("SETTINGS", fontSize = 18.sp, letterSpacing = 5.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.Text)
                }
            }
            if (view.selected == null) StatusCard(state) { view.selected = "CONNECTION" }
            // Everything folds to one line; a tap opens what he wants. Calm by default.
            val open = remember { mutableStateMapOf<String, Boolean>() }

            Tier("SET UP ONCE")
            // --- timetable -------------------------------------------------------------
            Group("TIMETABLE", "${state.slots.map { it.courseCode }.distinct().size} units · classes from EB1/CS/23", open = open["TIMETABLE"] == true, onToggle = { open["TIMETABLE"] = open["TIMETABLE"] != true }) {
                // No fixed week (2026-11-03): these rows are his units and their usual rooms; a class is on his day only
                // when the class group announces it.
                Text("Your units. A class is on your day only once EB1/CS/23 announces or confirms it.", fontSize = 12.5.sp, color = JarvisColors.TextFaint)
                if (state.slots.isEmpty()) {
                    Text("No classes yet. Import the portal's \"Scheduled Timetable Report\".", fontSize = 12.5.sp, color = JarvisColors.TextFaint)
                }
                state.slots.forEach { slot ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(DAYS.getOrElse(slot.weekday) { "?" }, Modifier.width(34.dp), fontSize = 12.sp, color = JarvisColors.TextFaint)
                        Text(slot.courseCode, Modifier.width(76.dp), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
                        Text(
                            listOfNotNull("${slot.startTime}–${slot.endTime}", slot.venue).joinToString(" · "),
                            Modifier.weight(1f),
                            fontSize = 13.sp,
                            fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
                            color = JarvisColors.TextFaint,
                        )
                        Text("✕", Modifier.clickable { vm.deleteSlot(context, slot.id) }.padding(4.dp), color = JarvisColors.TextFaint)
                    }
                    Hairline()
                }
                Box(
                    Modifier.fillMaxWidth().padding(top = 8.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (state.importing) JarvisColors.Surface3 else JarvisColors.Accent)
                        .clickable(enabled = !state.importing) { pickPdf.launch(arrayOf("application/pdf")) }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (state.importing) "Reading…" else "Import timetable PDF",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (state.importing) JarvisColors.TextFaint else JarvisColors.OnAccent,
                    )
                }
            }

            // --- the optional personal routine -----------------------------------
            Group(
                "HOW I LIVE",
                if (state.routine.enabled) "as you stated it" else "nothing stated — Skye assumes nothing",
                open = open["HOW I LIVE"] == true,
                onToggle = { open["HOW I LIVE"] = open["HOW I LIVE"] != true },
            ) {
                HowILive(state.routine, state.nagsEnabled, onSave = vm::saveRoutine, onNags = vm::setNags)
            }

            // --- money -----------------------------------------------------------------
            Group("MONEY", "KSh ${state.budgets.dailyKes.toInt()} a day · ${state.budgets.weeklyKes.toInt()} a week", open = open["MONEY"] == true, onToggle = { open["MONEY"] = open["MONEY"] != true }) {
                var daily by remember(state.budgets) { mutableStateOf(state.budgets.dailyKes.toInt().toString()) }
                var weekly by remember(state.budgets) { mutableStateOf(state.budgets.weeklyKes.toInt().toString()) }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = daily,
                        onValueChange = { daily = it.filter { c -> c.isDigit() } },
                        label = { Text("Per day, KSh") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = weekly,
                        onValueChange = { weekly = it.filter { c -> c.isDigit() } },
                        label = { Text("Per week, KSh") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmallButton("Save", accent = true) {
                        vm.setBudgets(daily.toDoubleOrNull() ?: 150.0, weekly.toDoubleOrNull() ?: 1000.0)
                    }
                    Text("Anything over ten days' budget at once is a one-off: named, not counted.", fontSize = 11.5.sp, lineHeight = 15.sp, color = JarvisColors.TextFaint)
                }
            }

            // --- alarms ----------------------------------------------------------------
            Group("ALARMS", (state.ringtone?.let { uri -> runCatching { RingtoneManager.getRingtone(context, Uri.parse(uri))?.getTitle(context) }.getOrNull() } ?: "the phone's alarm sound"), open = open["ALARMS"] == true, onToggle = { open["ALARMS"] = open["ALARMS"] != true }) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Reminder sound", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
                        Text(
                            state.ringtone?.let { uri -> runCatching { RingtoneManager.getRingtone(context, Uri.parse(uri))?.getTitle(context) }.getOrNull() ?: "Chosen" }
                                ?: "The phone's alarm sound",
                            fontSize = 12.5.sp,
                            color = JarvisColors.TextFaint,
                        )
                    }
                    SmallButton("Choose", accent = false) {
                        val intent =
                            Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_RINGTONE)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Reminder sound")
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, state.ringtone?.let { Uri.parse(it) })
                        pickRingtone.launch(intent)
                    }
                }
                Text(
                    "Rings over the lock screen at ¾ volume for 10 min, then snoozes itself, three times. Hold a reminder on the screen to remove it.",
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = JarvisColors.TextFaint,
                )
                AlarmChecks(app, grantList)
                // Class mode (2026-09-25): nothing rings in class; the wrist buzzes instead.
                var classMode by remember { mutableStateOf(com.jarvis.app.notifications.ClassMode.enabled(context)) }
                ToggleRow(
                    "Quiet places",
                    if (classMode) "In class, at church, the library or a hospital the phone goes to vibrate, reminders buzz the watch instead of ringing, and it switches back when you leave" else "Off — the phone rings in class and at church like anywhere else",
                    classMode,
                ) {
                    classMode = !classMode
                    com.jarvis.app.notifications.ClassMode.setEnabled(context, classMode)
                }
                // The one-week trial (2026-10-21): round 3's winners; off puts the old ways back.
                var trial by remember { mutableStateOf(com.jarvis.app.brain.Trial.on(context)) }
                ToggleRow(
                    "Trial week",
                    if (trial) "On: honest percentages and how long you stay for \"where next\", the unusual-day score, and nags that learn (sleep nags held unless they work)" else "Off: the old predictor and fixed nags",
                    trial,
                ) {
                    trial = !trial
                    com.jarvis.app.brain.Trial.set(context, trial)
                }
                // App control (2026-10-11): the phone's Accessibility switch is his; this row opens it.
                val hands = remember(grantList) { com.jarvis.app.control.HandsService.enabled(context) }
                ToggleRow(
                    "App control",
                    if (hands) "On: “go back”, “tap send”, “type …”, “scroll down”, “read the screen”, “reply to Kevin: …” (asked before sending)" else "Off: opens Accessibility; choose Skye and turn it on",
                    hands,
                ) {
                    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }

            // --- the voice (2026-10-19, Brian's pack, brief 02) -----------------------------------
            // Stripped for now (2026-10-22): no switch to show; the briefs are a sheet on HOME.
            if (!com.jarvis.app.speech.Voice.STRIPPED) {
                var speaks by remember { mutableStateOf(com.jarvis.app.speech.Voice.enabled(context)) }
                Group("VOICE", if (speaks) "on · the morning brief" else "off", open = open["VOICE"] == true, onToggle = { open["VOICE"] = open["VOICE"] != true }) {
                    VoiceSettings(app, speaks) { speaks = it }
                }
            }

            // --- places ----------------------------------------------------------------
            Group("PLACES", "${state.places.size} Wi-Fi · ${state.spots.size} spot${if (state.spots.size == 1) "" else "s"}", open = open["PLACES"] == true, onToggle = { open["PLACES"] = open["PLACES"] != true }) {
                state.places.forEach { (ssid, place) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(place.replace('_', ' '), Modifier.width(110.dp), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
                        Text(ssid, Modifier.weight(1f), fontSize = 13.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint)
                        Text("✕", Modifier.clickable { vm.forgetPlace(ssid) }.padding(4.dp), color = JarvisColors.TextFaint)
                    }
                    Hairline()
                }
                // Any network he has been on can be named — the one he is on (named or not), and the
                // ones seen lately, a "not a place" too — as a kind or his own name (2026-10-07).
                var naming by remember { mutableStateOf<String?>(null) }
                var customName by remember { mutableStateOf("") }
                val ssid = state.currentSsid
                @Composable
                fun NetworkChoice(net: String, line: String) {
                    Text(line, fontSize = 12.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 8.dp))
                    (PLACES + "OTHER").chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { place ->
                                if (place == "OTHER") Chip("other…") { naming = net; customName = "" }
                                else Chip(place) { vm.nameNetwork(context, net, place) }
                            }
                        }
                    }
                    if (naming == net) {
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = customName,
                                onValueChange = { customName = it.take(30) },
                                singleLine = true,
                                placeholder = { Text("e.g. Mama's place", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Save",
                                Modifier.padding(start = 10.dp).clickable(enabled = customName.isNotBlank()) { vm.nameNetwork(context, net, customName); naming = null },
                                color = if (customName.isNotBlank()) JarvisColors.Accent else JarvisColors.TextFaint,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
                if (ssid != null) {
                    val named = state.places[ssid]
                    NetworkChoice(ssid, if (named == null) "+ This network ($ssid) is…" else "This network ($ssid) is ${named.lowercase().replace('_', ' ')} — change it to…")
                } else {
                    Text(
                        "Not on Wi-Fi, or location is off — Android hides the network name without it.",
                        fontSize = 12.5.sp,
                        color = JarvisColors.TextFaint,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                state.recentNetworks.forEach { net -> NetworkChoice(net, "+ Seen lately: $net is…") }
                // Spots on the map: where he actually is, named once, 150 m round.
                state.spots.forEach { spot ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (spot.place in PLACES) spot.place.replace('_', ' ') else spot.label, Modifier.width(110.dp), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text, maxLines = 1)
                        Text(
                            "${"%.4f".format(spot.lat)}, ${"%.4f".format(spot.lon)} · ${spot.radiusM} m",
                            Modifier.weight(1f),
                            fontSize = 12.5.sp,
                            fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
                            color = JarvisColors.TextFaint,
                        )
                        Text("✕", Modifier.clickable { vm.forgetSpot(spot.label) }.padding(4.dp), color = JarvisColors.TextFaint)
                    }
                    Hairline()
                }
                val fix = state.currentFix
                if (fix != null) {
                    val ageMin = ((System.currentTimeMillis() - fix.atMillis) / 60_000L).toInt()
                    Text(
                        "This spot (${"%.4f".format(fix.lat)}, ${"%.4f".format(fix.lon)}, ±${fix.accuracyM} m, $ageMin min ago) is…",
                        fontSize = 12.5.sp,
                        color = JarvisColors.TextMuted,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    PLACES.chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { place -> Chip(place) { vm.nameSpot(context, place) } }
                        }
                    }
                } else {
                    Text(
                        "No location fix yet — open Maps once, or grant location below.",
                        fontSize = 12.5.sp,
                        color = JarvisColors.TextFaint,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                // His own places (2026-09-28): church, a friend's, the Rotaract hall — here, or from Maps.
                var ownName by remember { mutableStateOf("") }
                var mapLink by remember { mutableStateOf("") }
                FormLabel("YOUR OWN PLACES")
                // The map names where he stands (2026-09-29): one tap, no typing, no Maps link.
                LaunchedEffect(state.suggestedName) { state.suggestedName?.let { ownName = it } }
                Box(Modifier.padding(bottom = 6.dp)) {
                    SmallButton("Name where I am from the map", accent = true) { vm.nameFromMap(context) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Name for where you are — “Church”", ownName, Modifier.weight(1f)) { ownName = it }
                    SmallButton("Save here", accent = true, enabled = ownName.isNotBlank()) { vm.nameSpotAs(context, ownName); ownName = "" }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("…or a Google Maps link", mapLink, Modifier.weight(1f)) { mapLink = it }
                    SmallButton("Add", accent = true, enabled = mapLink.isNotBlank()) { vm.addPlaceFromLink(context, mapLink, ownName); mapLink = ""; ownName = "" }
                }
                var mapNaming by remember { mutableStateOf(com.jarvis.app.places.PlaceNamer.enabled(context)) }
                ToggleRow(
                    "Name places from the map",
                    "Stay half an hour somewhere new and Skye looks it up with the phone's map service — a library, a gym, a church — and saves it. Only a bare street is asked.",
                    mapNaming,
                ) {
                    mapNaming = !mapNaming
                    vm.setMapNaming(context, mapNaming)
                }
                Text(
                    "In Google Maps: open a place → Share → Skye also saves it. Your own places stay on the phone; the Dell only ever hears “UNKNOWN”.",
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }


            Tier("UNDER THE HOOD")
            // --- signals ---------------------------------------------------------------
            Group("SIGNALS", "${Sensor.entries.count { state.enabled[it] == true }} of ${Sensor.entries.size} on", open = open["SIGNALS"] == true, onToggle = { open["SIGNALS"] = open["SIGNALS"] != true }) {
                Sensor.entries.forEach { sensor ->
                    val detail =
                        when (sensor) {
                            Sensor.BATTERY ->
                                state.lastReading?.let { r ->
                                    buildString {
                                        append("${r.pct}% · ${if (r.charging) "charging" else "not charging"}")
                                        state.lastDrain?.let { append(" · ${"%.0f".format(it)}%/hr") }
                                        append(" · read ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.atMillis))}")
                                    }
                                } ?: sensor.detail
                            Sensor.PLACE -> state.currentSsid?.let { "Now on $it" } ?: sensor.detail
                            else -> sensor.detail
                        }
                    ToggleRow(sensor.title, detail, state.enabled[sensor] == true) {
                        vm.setSensor(context, sensor, state.enabled[sensor] != true)
                    }
                }
                state.note?.let { Text(it, fontSize = 12.5.sp, color = JarvisColors.Warn, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(8.dp))
                // Android's grants: the ones missing are listed; the ones given are one line.
                val missingGrants = grantList.filter { !it.granted }
                Text(
                    if (missingGrants.isEmpty()) "All ${grantList.size} Android grants given." else "${grantList.size - missingGrants.size} of ${grantList.size} Android grants given.",
                    fontSize = 12.5.sp,
                    color = if (missingGrants.isEmpty()) JarvisColors.Ok else JarvisColors.TextFaint,
                )
                if (missingGrants.isNotEmpty()) Row(
                    Modifier.padding(top = 6.dp).clip(RoundedCornerShape(2.dp)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(2.dp))
                        .clickable {
                            // Only what is missing: a granted permission is never asked for again.
                            val missing = RUNTIME_PERMISSIONS.filterNot { Sensors.has(context, it) }
                            if (missing.isNotEmpty()) runtime.launch(missing.toTypedArray())
                            else grantList.firstOrNull { !it.granted }?.open?.invoke(context)
                        }
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text("Allow everything", fontSize = 12.5.sp, color = JarvisColors.Accent, fontWeight = FontWeight.Medium)
                }
                missingGrants.forEach { grant ->
                    Row(
                        Modifier.fillMaxWidth().then(if (grant.granted) Modifier else Modifier.clickable { grant.open(context) }).padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (grant.granted) JarvisColors.Ok else JarvisColors.TextFaint))
                        Spacer(Modifier.width(10.dp))
                        Text(grant.name, Modifier.weight(1f), fontSize = 13.5.sp, color = JarvisColors.TextMuted)
                        Text(
                            if (grant.granted) "on" else "grant",
                            fontSize = 12.sp,
                            fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
                            color = if (grant.granted) JarvisColors.Ok else JarvisColors.Accent,
                        )
                    }
                    if (!grant.granted && grant.hint != null) {
                        Text(grant.hint, Modifier.padding(start = 18.dp, bottom = 6.dp), fontSize = 11.5.sp, lineHeight = 15.sp, color = JarvisColors.TextFaint)
                    }
                }
            }

            // --- quiet hours -----------------------------------------------------------
            Group("QUIET HOURS", "${state.quietFrom} – ${state.quietUntil}", open = open["QUIET HOURS"] == true, onToggle = { open["QUIET HOURS"] = open["QUIET HOURS"] != true }) {
                Text("${state.quietFrom} – ${state.quietUntil} · alarms still ring; asleep (charging, screen off) is quiet too.", fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(vertical = 6.dp))
            }

            // --- connection ------------------------------------------------------------
            Group("CONNECTION", (state.report?.let { if (it.ok) "connected" else "not reachable" } ?: if (state.token.isBlank()) "no token" else "set"), open = open["CONNECTION"] == true, onToggle = { open["CONNECTION"] = open["CONNECTION"] != true }) {
                OutlinedTextField(
                    value = state.baseUrl,
                    onValueChange = vm::onBaseUrlChange,
                    label = { Text("Dell address") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = state.token,
                    onValueChange = vm::onTokenChange,
                    label = { Text("Access token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton(if (state.saved) "Saved" else "Save", accent = true) { vm.save() }
                    SmallButton(if (state.checking) "Checking…" else "Check", accent = false, enabled = !state.checking) { vm.checkConnection() }
                }
                state.report?.let { report ->
                    Text(report.headline, fontSize = 13.sp, color = if (report.ok) JarvisColors.Ok else JarvisColors.Danger, modifier = Modifier.padding(top = 8.dp))
                    report.detail?.let { Text(it, fontSize = 12.sp, color = JarvisColors.TextFaint) }
                }
            }

            // --- the week: the one just gone against its plan, and this one so far ----------
            Group("WEEK", state.lastWeekLabel.ifBlank { "not enough yet" }, open = open["WEEK"] == true, onToggle = { open["WEEK"] = open["WEEK"] != true }) {
                if (state.lastWeek.isEmpty() && state.thisWeek.isEmpty()) {
                    Text("Nothing seen yet — the review fills in from the classes, gym, revision, M-Pesa and nights the phone keeps.", fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.TextFaint)
                }
                if (state.lastWeek.isNotEmpty()) {
                    Text("LAST WEEK", fontSize = 11.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 2.dp, bottom = 2.dp))
                    state.lastWeek.forEach { line -> Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(vertical = 3.dp)) }
                }
                if (state.weekAhead.isNotEmpty()) {
                    Text("THE WEEK AHEAD", fontSize = 11.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                    state.weekAhead.forEach { line -> Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.Text, modifier = Modifier.padding(vertical = 3.dp)) }
                }
                if (state.thisWeek.isNotEmpty()) {
                    Text("THIS WEEK SO FAR", fontSize = 11.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                    state.thisWeek.forEach { line -> Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(vertical = 3.dp)) }
                }
            }

            // --- what Jarvis has learned -------------------------------------------------
            Group("LEARNED", "${state.eventCount} events", open = open["LEARNED"] == true, onToggle = { open["LEARNED"] = open["LEARNED"] != true }) {
                state.learned.forEach { line ->
                    Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(vertical = 3.dp))
                }
            }

            // --- why: Jarvis accounting for himself (pre-LLM hardening §10) ------------------------
            Group("WHY", "${state.why.size} in the last day", open = open["WHY"] == true, onToggle = { open["WHY"] = open["WHY"] != true }) {
                FormLabel("WHAT I THINK IS HAPPENING")
                state.thought.forEach { Text(it, fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(vertical = 2.dp)) }
                com.jarvis.app.brain.Explain.Question.entries.filter { it != com.jarvis.app.brain.Explain.Question.THOUGHT }.forEach { q ->
                    val lines = state.why.filter { it.question == q }
                    if (lines.isNotEmpty()) {
                        FormLabel(q.label.uppercase())
                        lines.take(10).forEach { Text(it.line, fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(vertical = 2.dp)) }
                    }
                }
                if (state.why.isEmpty()) Text("Nothing said or held in the last day.", fontSize = 12.5.sp, color = JarvisColors.TextFaint)
            }

            // --- what he missed (2026-10-19, Brian's pack: "an I missed this panel for the last 7 days") ----------------
            val missed by androidx.compose.runtime.produceState(initialValue = emptyList<com.jarvis.app.brain.MissedAudit.Item>()) {
                value =
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            val zone = java.time.ZoneId.systemDefault()
                            val today = java.time.LocalDate.now(zone)
                            val dao = app.container.database.scheduleChangeDao()
                            val changes = (0..7L).flatMap { d -> dao.onDate(today.minusDays(d).toString()) }
                            com.jarvis.app.brain.MissedAudit.items(changes, com.jarvis.app.notifications.AlarmTrail.recent(context, System.currentTimeMillis() - 8L * 86_400_000L), today, System.currentTimeMillis(), zone)
                        }.getOrDefault(emptyList())
                    }
            }
            Group("MISSED", if (missed.isEmpty()) "nothing in 7 days" else "${missed.size} in 7 days", open = open["MISSED"] == true, onToggle = { open["MISSED"] = open["MISSED"] != true }) {
                Text("Events from your chats and alarms from the last 7 days that have passed: when Skye heard of each, what it made of it, and what kept it from you.", fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextFaint)
                missed.take(25).forEach { Text(it.line, fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.Text, modifier = Modifier.padding(vertical = 4.dp)) }
                if (missed.isEmpty()) Text("Nothing passed unseen.", fontSize = 12.5.sp, color = JarvisColors.TextFaint)
            }

            // --- the watch ---------------------------------------------------------------
            Group("WATCH", "Oraimo Watch 5 Max", open = open["WATCH"] == true, onToggle = { open["WATCH"] = open["WATCH"] != true }) {
                WatchGroup(app)
            }

            // --- the lock screen (2026-09-25) ----------------------------------------------
            var lockOn by remember { mutableStateOf(com.jarvis.app.surfaces.LockScreen.enabled(app)) }
            Group("LOCK SCREEN", if (lockOn) "today's classes" else "your wallpaper", open = open["LOCK SCREEN"] == true, onToggle = { open["LOCK SCREEN"] = open["LOCK SCREEN"] != true }) {
                Text(
                    "Android lets no app replace the lock screen — its clock, notifications and shortcuts stay the phone's. What Skye can do is draw " +
                        "the lock screen's picture: today's classes with their rooms, what's next and the week's tests, low on the screen where the clock isn't. " +
                        "It is redrawn only when that changes. Off gives the lock screen your home wallpaper back. If the phone rotates lock-screen pictures " +
                        "(a magazine or carousel lock screen), turn that off or it will cover this.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                ToggleRow("Skye on the lock screen", if (lockOn) "Today's classes as the lock-screen picture" else "Off — the lock screen shows your own wallpaper", lockOn) {
                    lockOn = !lockOn
                    if (lockOn) com.jarvis.app.surfaces.LockScreen.enable(app) else com.jarvis.app.surfaces.LockScreen.disable(app)
                    // Draw it now rather than at the next tick.
                    if (lockOn) com.jarvis.app.sensors.SensorWorker.enqueue(app)
                }
                // The live line in the shade shows on the lock screen too, when the phone allows it.
                Text(
                    "The live \"what's next\" line also shows on the lock screen: Android settings → Notifications → Lock screen → show all.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            // --- privacy: what may leave the phone for a model to read (2026-09-25) ------------
            var dellReads by remember { mutableStateOf(com.jarvis.app.reasoning.PrivacySettings.dellReadsMessages(app)) }
            Group("PRIVACY", if (dellReads) "the Dell reads unclear messages" else "messages stay on the phone", open = open["PRIVACY"] == true, onToggle = { open["PRIVACY"] = open["PRIVACY"] != true }) {
                Text(
                    "Skye decides on the phone, with rules, not a model. One thing leaves for a model to read: a message the rules can't place " +
                        "is sent, with the six lines before it and your timetable, to the Dell, whose model may be a hosted one. Off keeps every message here. " +
                        "A reasoning model, if one is ever added, reads states, times and how sure Skye is; money, health and your own words only when a " +
                        "request needs them; never where you are, your Wi-Fi, your calendar titles, contacts or messages. It never decides what Skye may do.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                ToggleRow("The Dell reads unclear messages", if (dellReads) "On — only what the rules could not place" else "Off — the rules alone read your messages", dellReads) {
                    dellReads = !dellReads
                    com.jarvis.app.reasoning.PrivacySettings.setDellReadsMessages(app, dellReads)
                }
            }

            // --- the app ---------------------------------------------------------------
            Group("APP", "${BuildConfig.VERSION_NAME}", open = open["APP"] == true, onToggle = { open["APP"] = open["APP"] != true }) {
                val updateState by app.container.updates.state.collectAsState()
                val scope = rememberCoroutineScope()
                Text("Installed ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", fontSize = 13.sp, color = JarvisColors.TextMuted)
                // Jarvis as the phone's home screen (2026-09-23) — chosen, and undone, in Android's own settings.
                Text(
                    "Home screen: Skye can be your launcher — this screen over your wallpaper, a dock of the apps you use, a drawer that folds away the rest. Pick Skye under Home app; pick the old launcher there to go back.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Box(Modifier.padding(top = 8.dp)) {
                    SmallButton("Make Skye the home screen", accent = true) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                    }
                }
                updateState.report?.let { report ->
                    Text(report.headline, fontSize = 12.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 2.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton(
                        if (updateState.checking) "Checking…" else "Check for updates",
                        accent = false,
                        enabled = !updateState.checking && !updateState.downloading,
                    ) {
                        scope.launch { app.container.updates.check() }
                    }
                    updateState.available?.let { update ->
                        SmallButton(
                            if (updateState.downloading) "Downloading…" else "Update to ${update.versionName}",
                            accent = true,
                            enabled = !updateState.downloading,
                        ) {
                            scope.launch { app.container.updates.downloadAndInstall() }
                        }
                    }
                }
                if (updateState.message.isNotEmpty()) {
                    Text(updateState.message, fontSize = 12.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 6.dp))
                }
                // Updates by themselves (2026-09-29): installed while charging with the screen off, never in class.
                var autoUpdate by remember { mutableStateOf(app.container.updates.autoInstall) }
                ToggleRow(
                    "Install updates by itself",
                    "Only on charge with the screen off, never in class or before an alarm. Android asks once; then no dialog.",
                    autoUpdate,
                ) {
                    autoUpdate = !autoUpdate
                    app.container.updates.autoInstall = autoUpdate
                }
            }

            if (view.selected != null) Spacer(Modifier.height(32.dp))
            if (view.selected == null) {
                TileGroup("YOUR LIFE", view, listOf("TIMETABLE", "HOW I LIVE", "MONEY", "PLACES", "ALARMS", "VOICE", "QUIET HOURS"))
                TileGroup("PHONE & WATCH", view, listOf("SIGNALS", "WATCH", "LOCK SCREEN", "PRIVACY"))
                TileGroup("SKYE", view, listOf("WEEK", "LEARNED", "WHY", "MISSED"))
                Text(
                    "SKYE ${BuildConfig.VERSION_NAME.uppercase()} · TAP FOR UPDATES",
                    fontSize = 11.sp,
                    fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
                    color = JarvisColors.TextFaint,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clickable { view.selected = "APP" }.padding(top = 16.dp, bottom = 12.dp),
                )
            }
        }
        }
    }
}

// --- how I live --------------------------------------------------------------------

/**
 * The routine, as he states it — never as Jarvis guesses it. Every field
 * is optional; blank means unknown, and the planner plans nothing for it.
 * Classes are facts and always come first; everything here is placed
 * around them.
 */
@Composable
private fun HowILive(routine: Routine, nags: Boolean, onSave: (Routine) -> Unit, onNags: (Boolean) -> Unit) {
    var wake by remember(routine) { mutableStateOf(routine.wakeTarget?.toString() ?: "") }
    var sleepHours by remember(routine) { mutableStateOf(routine.sleepHours?.let { "%.1f".format(it).removeSuffix(".0") } ?: "") }
    var bedtime by remember(routine) { mutableStateOf(routine.bedtimeLatest?.toString() ?: "") }
    var windDown by remember(routine) { mutableStateOf(routine.windDown?.toString() ?: "") }
    var gymDays by remember(routine) { mutableStateOf(routine.gymDays) }
    var gymStart by remember(routine) { mutableStateOf(routine.gymStart?.toString() ?: "") }
    var gymMinutes by remember(routine) { mutableStateOf(routine.gymMinutes?.toString() ?: "") }
    var split by remember(routine) { mutableStateOf(RoutineForm.formatSplit(routine)) }
    val cycleNote = routine.gymCycle.takeIf { it.isNotEmpty() }?.joinToString(" → ") { it.name }
    var revision by remember(routine) { mutableStateOf(routine.revisionMinutes?.toString() ?: "") }
    var breakfast by remember(routine) { mutableStateOf(routine.breakfastAfterWakeMinutes?.toString() ?: "") }
    var supper by remember(routine) { mutableStateOf(routine.supperPrep?.toString() ?: "") }
    var chores by remember(routine) { mutableStateOf(RoutineForm.formatChores(routine)) }
    var weekly by remember(routine) { mutableStateOf(RoutineForm.formatWeekly(routine)) }
    var gymOpen by remember(routine) { mutableStateOf(RoutineForm.formatGymOpen(routine)) }

    Text(
        "Only what you write here is planned; a blank field is unknown, not assumed. Classes always come first.",
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        color = JarvisColors.TextFaint,
    )
    // One tap to take the plan Jarvis proposes — a Push/Pull/Legs rotation
    // that carries missed days forward, two meals, revision — then edit anything.
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Accent.copy(alpha = 0.12f))
            .border(1.dp, JarvisColors.Accent.copy(alpha = 0.4f), RoundedCornerShape(2.dp))
            .clickable { onSave(Routine.jarvisPlan()) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Use Skye's plan", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Accent)
            Text("Push / Pull / Legs Mon–Fri that carries missed days forward, meals, revision — around your classes. Edit anything.", fontSize = 12.sp, lineHeight = 16.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp))
        }
        Text("＋", fontSize = 20.sp, color = JarvisColors.Accent, modifier = Modifier.padding(start = 8.dp))
    }
    FormLabel("SLEEP")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Up at", wake, Modifier.weight(1f)) { wake = it }
        Field("Hours", sleepHours, Modifier.weight(1f)) { sleepHours = it }
        Field("Bed by", bedtime, Modifier.weight(1f)) { bedtime = it }
        Field("Wind down", windDown, Modifier.weight(1f)) { windDown = it }
    }
    FormLabel("GYM")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        java.time.DayOfWeek.entries.forEach { day ->
            val on = day in gymDays
            Text(
                day.name.take(2).lowercase().replaceFirstChar { it.uppercase() },
                fontSize = 12.sp,
                color = if (on) JarvisColors.OnAccent else JarvisColors.TextMuted,
                modifier =
                    Modifier.clip(RoundedCornerShape(2.dp))
                        .background(if (on) JarvisColors.Accent else JarvisColors.Surface3)
                        .clickable { gymDays = if (on) gymDays - day else gymDays + day }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Start", gymStart, Modifier.weight(1f)) { gymStart = it }
        Field("Minutes", gymMinutes, Modifier.weight(1f)) { gymMinutes = it }
        Spacer(Modifier.weight(2f))
    }
    Field("Gym hours where they differ — “Sat 9am-1pm”", gymOpen, Modifier.fillMaxWidth().padding(top = 6.dp)) { gymOpen = it }
    Field("Split — “Push: bench press 4x8, …” then “Mon push, Thu push”", split, Modifier.fillMaxWidth().padding(top = 6.dp), single = false) { split = it }
    if (cycleNote != null) {
        Text("Rotation: $cycleNote — carries a missed day to the next gym day.", fontSize = 11.5.sp, lineHeight = 15.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 4.dp))
    }
    FormLabel("REVISION · MEALS")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Revision min/day", revision, Modifier.weight(1f)) { revision = it }
        Field("Breakfast, min after up", breakfast, Modifier.weight(1f)) { breakfast = it }
        Field("Supper from", supper, Modifier.weight(1f)) { supper = it }
    }
    FormLabel("EVERY WEEK")
    Field("One per line — “Church, Sun, 10am-1pm, church”, “Rotaract, Wed, 7-9pm”", weekly, Modifier.fillMaxWidth(), single = false) { weekly = it }
    FormLabel("CHORES")
    Field("One per line — “Laundry, every 7 days, Sat, 90 min”", chores, Modifier.fillMaxWidth(), single = false) { chores = it }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        SmallButton("Save", accent = true) {
            val parsedSplit = RoutineForm.parseSplit(split)
            val days = if (gymDays.isEmpty() && parsedSplit.isNotEmpty()) parsedSplit.keys else gymDays
            // Keep the rotation: a cycle from the edited split in weekday order,
            // else the one Jarvis's plan set, so a missed day still carries.
            val cycle =
                if (parsedSplit.isNotEmpty()) parsedSplit.entries.sortedBy { it.key.value }.map { it.value }
                else routine.gymCycle
            onSave(
                Routine(
                    enabled = true,
                    gymDays = days,
                    gymSplit = if (cycle.isNotEmpty()) emptyMap() else parsedSplit,
                    gymCycle = cycle,
                    gymStart = RoutineForm.clock(gymStart),
                    gymMinutes = gymMinutes.trim().toIntOrNull(),
                    wakeTarget = RoutineForm.clock(wake),
                    breakfastAfterWakeMinutes = breakfast.trim().toIntOrNull(),
                    supperPrep = RoutineForm.clock(supper),
                    revisionMinutes = revision.trim().toIntOrNull(),
                    windDown = RoutineForm.clock(windDown),
                    bedtimeLatest = RoutineForm.clock(bedtime),
                    sleepHours = sleepHours.trim().toDoubleOrNull(),
                    places = routine.places,
                    chores = RoutineForm.parseChores(chores),
                    weekly = RoutineForm.parseWeekly(weekly),
                    gymOpen = RoutineForm.parseGymOpen(gymOpen),
                )
            )
        }
        SmallButton("Forget it all", accent = false) { onSave(Routine()) }
    }
    ToggleRow("Nag me", "Charge, sleep, get up — repeated until done, only for what is stated above.", nags) { onNags(!nags) }
}

@Composable
private fun FormLabel(text: String) {
    Text(text, fontSize = 11.sp, letterSpacing = 1.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier, single: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
        singleLine = single,
        minLines = if (single) 1 else 3,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
        modifier = modifier,
    )
}

// --- pieces -----------------------------------------------------------------------

/** Which group is open on its own screen, and the tiles the groups recorded this pass (redesign v2). */
private class SettingsView {
    var selected by mutableStateOf<String?>(null)
    val tiles = mutableListOf<Pair<String, String>>()
}

private val LocalSettingsView = androidx.compose.runtime.staticCompositionLocalOf<SettingsView?> { null }

/** A section's tiles, two to a row: the label and one short value; a tap opens it. */
@Composable
private fun TileGroup(title: String, view: SettingsView, names: List<String>) {
    val tiles = names.mapNotNull { n -> view.tiles.firstOrNull { it.first == n } }
    if (tiles.isEmpty()) return
    Text(title, fontSize = 11.sp, letterSpacing = 3.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
    tiles.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { (name, value) ->
                Column(
                    Modifier.weight(1f).heightIn(min = 52.dp).background(com.jarvis.app.ui.Hud.Card).border(1.dp, com.jarvis.app.ui.Hud.Line).clickable { view.selected = name }.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(if (name == "WEEK") "LAST WEEK" else name, fontSize = 10.sp, letterSpacing = 2.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint)
                    Text(value, fontSize = 14.sp, color = JarvisColors.Text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** PHONE, DELL and P4 joined by lines: solid when the Dell answers, dashed amber when only some does; a tap opens CONNECTION. */
@Composable
private fun StatusCard(state: SettingsSheetState, onOpen: () -> Unit) {
    val reach = state.link?.reachability
    val up = reach == com.jarvis.app.data.sync.Reachability.ONLINE
    val part = reach == com.jarvis.app.data.sync.Reachability.DEGRADED
    val tint = if (up) JarvisColors.Ok else if (part) JarvisColors.Warn else JarvisColors.TextFaint
    val word = if (state.token.isBlank()) "NO LINK" else if (up) "DELL · CONNECTED" else if (part) "LOCAL · DELL NOT ANSWERING" else "ALONE · THE PHONE ON ITS OWN"
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).background(com.jarvis.app.ui.Hud.Card).border(1.dp, tint.copy(alpha = 0.6f)).clickable { onOpen() }.padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
            Text("  $word", fontSize = 12.sp, letterSpacing = 2.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = tint, modifier = Modifier.weight(1f), maxLines = 1)
            state.linkCheckedAt?.let { t ->
                val at = java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                Text("CHECKED $at", fontSize = 11.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Node("PHONE", JarvisColors.Ok)
            Link(tint, dashed = !up, Modifier.weight(1f))
            Node("DELL", tint)
            Link(if (up && state.p4Read.isNotBlank()) tint else JarvisColors.TextFaint, dashed = !up, Modifier.weight(1f))
            Node("P4", if (up) tint else JarvisColors.TextFaint)
        }
        val pending = state.link?.pendingWrites ?: 0
        val p4 = com.jarvis.app.ai.P4State.read(LocalContext.current)?.let { com.jarvis.app.ai.P4State.line(it) }
        val line = listOfNotNull(if (pending > 0) "$pending waiting to reach the Dell" else "Everything sent", state.p4Read.ifBlank { "the P4 reads your days while the Dell is on" }, p4).joinToString(" · ")
        Text(line, fontSize = 13.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun Node(name: String, tint: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(26.dp).border(1.dp, tint))
        Text(name, fontSize = 10.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Link(tint: Color, dashed: Boolean, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier.height(2.dp).padding(horizontal = 6.dp)) {
        drawLine(
            tint,
            androidx.compose.ui.geometry.Offset(0f, size.height / 2),
            androidx.compose.ui.geometry.Offset(size.width, size.height / 2),
            strokeWidth = size.height,
            pathEffect = if (dashed) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null,
        )
    }
}

/** A section: in the tile view it records its tile; opened, it is the whole screen; otherwise nothing (redesign v2). */
@Composable
private fun Group(title: String, summary: String, open: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    val view = LocalSettingsView.current
    if (view != null) {
        when (view.selected) {
            // The newest summary replaces the old one (device audit D9: a recomposition added a second entry and the tile
            // kept showing the first, "0 classes a week" beside six classes).
            null -> {
                view.tiles.removeAll { it.first == title }
                view.tiles += title to summary
            }
            title -> content()
            else -> Unit
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(top = 15.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 10.5.sp, letterSpacing = 1.5.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = if (open) JarvisColors.Accent else JarvisColors.TextMuted)
        Spacer(Modifier.width(12.dp))
        Text(summary, Modifier.weight(1f), fontSize = 12.5.sp, color = JarvisColors.TextFaint, maxLines = 1)
        Icon(
            com.jarvis.app.ui.JarvisIcons.ChevronRight,
            contentDescription = if (open) "Fold" else "Unfold",
            tint = JarvisColors.TextFaint,
            modifier = Modifier.size(16.dp).rotate(if (open) 90f else 0f),
        )
    }
    if (open) content()
    Hairline()
}

/** A quiet heading that splits the sheet into what he sets up and what runs itself; none among the tiles. */
@Composable
private fun Tier(text: String) {
    if (LocalSettingsView.current != null) return
    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("+", fontSize = 11.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.Accent)
        Spacer(Modifier.width(7.dp))
        Text(text, fontSize = 9.5.sp, letterSpacing = 2.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        fontSize = 11.5.sp,
        letterSpacing = 0.7.sp,
        fontWeight = FontWeight.Medium,
        color = JarvisColors.TextFaint,
        modifier = Modifier.padding(top = 22.dp, bottom = 4.dp),
    )
}

@Composable
private fun Hairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(JarvisColors.HairlineSoft))
}

@Composable
private fun ToggleRow(name: String, detail: String, on: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
            Text(detail, fontSize = 12.5.sp, color = JarvisColors.TextFaint)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.width(40.dp)
                .height(20.dp)
                .clip(RoundedCornerShape(2.dp))
                .border(1.dp, if (on) JarvisColors.Accent else JarvisColors.Hairline, RoundedCornerShape(2.dp))
                .background(if (on) JarvisColors.Accent.copy(alpha = 0.18f) else JarvisColors.Surface),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.padding(3.dp).size(14.dp).clip(RoundedCornerShape(1.dp)).background(if (on) JarvisColors.Accent else JarvisColors.TextFaint))
        }
    }
    Hairline()
}

@Composable
private fun Chip(place: String, onClick: () -> Unit) {
    Text(
        place.lowercase().replace('_', ' '),
        Modifier.clip(RoundedCornerShape(2.dp))
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(2.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        fontSize = 12.sp,
        color = JarvisColors.TextMuted,
    )
}

/**
 * The watch, read through Health Connect. oraimo health writes the watch's
 * sleep, steps and heart rate there; one grant and Jarvis reads them — real
 * rhythm, no Bluetooth reverse-engineering (docs/JARVIS_ON_WATCH.md, L1).
 */
@Composable
private fun WatchGroup(app: JarvisApp) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(HealthConnect.Status.UNAVAILABLE) }
    var granted by remember { mutableStateOf(false) }
    val snapshot by app.container.sensors.healthSnapshot.collectAsState(initial = null)

    val launcher =
        rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { result ->
            granted = result.intersect(HealthConnect.PERMISSIONS).isNotEmpty()
            if (granted) SensorWorker.enqueue(ctx) // pull a first read now, don't wait for the tick
        }

    LaunchedEffect(Unit) {
        status = HealthConnect.status(ctx)
        granted = HealthConnect.hasAny(ctx)
    }

    // --- Jarvis on the wrist, over Bluetooth (MoYoung) ---------------------------------
    val ble by app.container.watch.live.collectAsState()
    var pairing by remember { mutableStateOf(false) }
    var bleStatus by remember { mutableStateOf<String?>(null) }
    suspend fun doPair() {
        pairing = true
        val r = app.container.watch.pair()
        pairing = false
        bleStatus =
            when (r.outcome) {
                BleWatchProvider.Outcome.CONNECTING -> "Linking to ${r.name ?: "your watch"}…"
                BleWatchProvider.Outcome.NO_BLUETOOTH -> "Turn Bluetooth on, then try again."
                BleWatchProvider.Outcome.NO_PERMISSION -> "Bluetooth permission is needed to reach the watch."
                BleWatchProvider.Outcome.NOT_FOUND ->
                    "Couldn't find the watch. Keep it near and unlocked — and if the oraimo app is open, close it, then retry."
            }
    }
    val blePerms =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.all { it }) scope.launch { doPair() } else bleStatus = "Bluetooth permission is needed to reach the watch."
        }
    fun connectWatch() {
        bleStatus = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blePerms.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        } else {
            scope.launch { doPair() }
        }
    }

    Text("ON THE WRIST · BLUETOOTH", fontSize = 11.sp, letterSpacing = 1.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 6.dp))
    Text(
        "Skye talks to the watch directly — reads your heart rate and battery off it, and buzzes " +
            "it or pushes a nudge to your wrist. The phone is the brain; the watch is the limb.",
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = JarvisColors.TextFaint,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
    )
    if (ble.connected) {
        val parts =
            buildList {
                ble.batteryPct?.let { add("$it%") }
                ble.heartRate?.let { add("HR $it") }
            }
        Text(
            "Connected" + if (parts.isNotEmpty()) " · ${parts.joinToString(" · ")}" else " · reading…",
            fontSize = 13.sp,
            color = JarvisColors.Ok,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Buzz my watch", accent = true) { app.container.watch.buzz() }
            SmallButton("Read heart rate", accent = false) { app.container.watch.requestHeartRate() }
        }
        Spacer(Modifier.height(8.dp))
        SmallButton("Send “what's next” to my wrist", accent = false) {
            scope.launch {
                val c = runCatching { app.container.context.build() }.getOrNull()
                if (c != null) app.container.watch.tell("Skye", com.jarvis.app.watch.WatchLine.whatsNext(c))
            }
        }
    } else {
        Text(
            if (app.container.watch.configured()) "Chosen — waiting for the watch. If it is paired to a computer, the computer holds it: remove it there and it comes back here."
            else "Link it once — Skye finds it over Bluetooth and keeps the link.",
            fontSize = 12.5.sp,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        SmallButton(if (pairing) "Searching…" else "Connect over Bluetooth", accent = true, enabled = !pairing) { connectWatch() }
    }
    bleStatus?.let {
        Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 8.dp))
    }

    // What the wrist does for Jarvis without new firmware (2026-09-23).
    val linkOn by app.container.sensors.watchLinkOn.collectAsState(initial = true)
    var statusOn by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { statusOn = app.container.sensors.wristStatusOn() }
    Spacer(Modifier.height(10.dp))
    ToggleRow(
        "Keep the watch linked",
        "A silent service holds the link — and keeps Android from putting Skye to sleep, so reminders land on time.",
        linkOn,
    ) {
        scope.launch {
            app.container.sensors.setWatchLink(!linkOn)
            com.jarvis.app.watch.WatchLinkService.ensure(ctx)
        }
    }
    ToggleRow(
        "Status line on the music screen",
        "The watch's music screen shows what's next. While a reminder rings, play dismisses it and back snoozes it; next and find-my-phone ask what's next.",
        statusOn,
    ) {
        scope.launch {
            statusOn = !statusOn
            app.container.sensors.setWristStatus(statusOn)
        }
    }

    // The watch's own switches, set from here (2026-09-23): what he does not use goes quiet.
    Text("THE WATCH'S OWN SETTINGS", fontSize = 11.sp, letterSpacing = 1.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 14.dp))
    Text(
        "Sent to the watch when it is linked. Its menu itself cannot be trimmed over this link — the firmware ignores that command (tested from the Dell); that comes with the JieLi channel.",
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = JarvisColors.TextFaint,
        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
    )
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Quiet 23:00–07:00", accent = false) { app.container.watch.setQuietHours(true); bleStatus = "Watch: quiet 23:00–07:00 sent." }
        SmallButton("Never quiet", accent = false) { app.container.watch.setQuietHours(false); bleStatus = "Watch: do-not-disturb off." }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Sit buzz off", accent = false) { app.container.watch.setSedentary(false); bleStatus = "Watch: its own sit-too-long buzz is off — Skye's break nudge stays." }
        SmallButton("Sit buzz on", accent = false) { app.container.watch.setSedentary(true); bleStatus = "Watch: sit-too-long buzz on." }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Raise to wake on", accent = false) { app.container.watch.setRaiseToWake(true); bleStatus = "Watch: raise to wake on." }
        SmallButton("Off", accent = false) { app.container.watch.setRaiseToWake(false); bleStatus = "Watch: raise to wake off." }
    }
    // The Jarvis face (v2, 2026-09-25): the week, as the watch's custom background (docs/JARVIS_ON_WATCH.md, L3).
    Text("SKYE FACE", fontSize = 11.sp, letterSpacing = 1.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 10.dp))
    Text(
        "The face is a picture the watch keeps until Skye sends another — only its clock moves. So it carries what stays true all week: " +
            "your classes with their rooms (changes you accepted included) and the week's CAT or exam. Skye sends it over the link itself — " +
            "the button does it now, and a new week or room goes on by itself. Without the link, the picture is in your photos (Pictures/Skye) for oraimo health → Watch faces → Custom.",
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = JarvisColors.TextFaint,
        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
    )
    var corner by remember { mutableStateOf(com.jarvis.app.watch.WatchFaceRenderer.corner(app)) }
    var faceStatus by remember { mutableStateOf<String?>(null) }
    Text("CLOCK ON THE WATCH", fontSize = 10.sp, letterSpacing = 1.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 4.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in listOf("Top right" to com.jarvis.app.brain.ClockCorner.TOP_RIGHT, "Bottom right" to com.jarvis.app.brain.ClockCorner.BOTTOM_RIGHT)) {
            SmallButton(if (corner == value) "● $label" else label, accent = corner == value) {
                corner = value
                com.jarvis.app.watch.WatchFaceRenderer.setCorner(app, value)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Put this week's face on the watch", accent = true) {
            scope.launch {
                runCatching {
                    val now = app.container.context.build()
                    val face = com.jarvis.app.watch.WatchFaceRenderer
                    face.refresh(app, com.jarvis.app.brain.WatchFace.model(now, corner))
                    val watch = app.container.watch
                    // Over the link, the way oraimo does it (2026-09-29: "opens oraimo and does nothing").
                    faceStatus = if (watch.linked) "Sending the face to the watch…" else "The watch isn't linked — connect it and try again, or use oraimo."
                    // On the app's scope: closing Settings must not cut a transfer in half.
                    if (watch.linked) faceStatus = app.container.scope.async { face.push(app, watch) }.await()
                }.onFailure { faceStatus = "Could not send the face: ${it.message}" }
            }
        }
        // The old road, kept for a watch that is not linked: the picture is in his photos, oraimo applies it.
        SmallButton("oraimo", accent = false) {
            scope.launch {
                runCatching {
                    val face = com.jarvis.app.watch.WatchFaceRenderer
                    if (android.os.Build.VERSION.SDK_INT >= 29 && app.getSharedPreferences("jarvis_face", android.content.Context.MODE_PRIVATE).getString("photo_uri", null) == null) face.saveToPhotos(app)
                    app.startActivity(face.putOnWatchIntent(app))
                    android.widget.Toast.makeText(app, face.HOW, android.widget.Toast.LENGTH_LONG).show()
                    faceStatus = face.HOW
                }.onFailure { faceStatus = "Could not open oraimo: ${it.message}" }
            }
        }
    }
    var autoFace by remember { mutableStateOf(com.jarvis.app.watch.WatchFaceRenderer.autoPush(app)) }
    ToggleRow("A new face goes on by itself", "When the week or a room changes and the watch is linked, Skye sends the new face — no taps.", autoFace) {
        autoFace = !autoFace
        com.jarvis.app.watch.WatchFaceRenderer.setAutoPush(app, autoFace)
    }
    // The face's own status, under its button: the watch section's line sits far above, off screen (2026-09-29).
    faceStatus?.let { Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)) }
    // What the link has been doing — the same lines the Dell sees in the snapshot.
    val journal = app.container.watch.journal()
    if (journal.isNotEmpty()) {
        Text("LINK LOG", fontSize = 11.sp, letterSpacing = 1.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 10.dp))
        journal.takeLast(6).forEach { Text(it, fontSize = 11.sp, fontFamily = com.jarvis.app.ui.theme.JarvisType.Data, color = JarvisColors.TextFaint) }
    }

    Spacer(Modifier.height(14.dp))
    Text("BODY DATA · HEALTH CONNECT", fontSize = 11.sp, letterSpacing = 1.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp))

    Text(
        "Skye reads the watch through Health Connect — the sleep, steps and heart rate the " +
            "oraimo app already syncs there. Real sleep becomes your rhythm; the plan moves to match it. " +
            "Notifications still buzz your wrist on their own. The firmware stays; nothing is re-flashed.",
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = JarvisColors.TextFaint,
        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
    )

    when (status) {
        HealthConnect.Status.AVAILABLE -> {
            val snap = snapshot
            if (granted && snap != null) {
                val parts =
                    buildList {
                        snap.lastSleepMinutes?.let { add("sleep ${it / 60}h ${it % 60}m") }
                        snap.steps?.let { add("$it steps") }
                        snap.heartRate?.let { add("HR $it") }
                    }
                Text(
                    if (parts.isEmpty()) "Connected — no sleep, steps or heart rate synced yet."
                    else "Reading from your watch: ${parts.joinToString(" · ")}",
                    fontSize = 13.sp,
                    color = JarvisColors.TextMuted,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
                Text(
                    "Last read ${relTime(snap.at)} · ${snap.nights.size} nights of sleep on record.",
                    fontSize = 12.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                SmallButton("Manage in Health Connect", accent = false) { openHealthConnect(ctx) }
            } else if (granted) {
                Text(
                    "Connected — waiting for the watch to sync. Open the oraimo app and sync, then Skye reads it on its next check.",
                    fontSize = 13.sp,
                    color = JarvisColors.TextMuted,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("Read now", accent = true) { SensorWorker.enqueue(ctx) }
                    SmallButton("Manage in Health Connect", accent = false) { openHealthConnect(ctx) }
                }
            } else {
                Text(
                    "One tap grants Skye read-only access to sleep, steps and heart rate.",
                    fontSize = 12.5.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                SmallButton("Connect health data", accent = true) { launcher.launch(HealthConnect.PERMISSIONS) }
            }
        }
        HealthConnect.Status.UPDATE_REQUIRED -> {
            Text(
                "Health Connect needs updating on this phone before Skye can read the watch.",
                fontSize = 13.sp,
                color = JarvisColors.TextMuted,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            SmallButton("Update Health Connect", accent = true) { openPlay(ctx) }
        }
        HealthConnect.Status.UNAVAILABLE -> {
            Text(
                "Health Connect isn't installed. Install it, then open the oraimo app once so it writes the watch's data there.",
                fontSize = 13.sp,
                color = JarvisColors.TextMuted,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            SmallButton("Get Health Connect", accent = true) { openPlay(ctx) }
        }
    }
}

/** "3 min ago", "2 h ago", or a clock time for anything older than a day. */
private fun relTime(atMillis: Long): String {
    val mins = (System.currentTimeMillis() - atMillis) / 60_000L
    return when {
        mins < 1 -> "just now"
        mins < 60 -> "$mins min ago"
        mins < 24 * 60 -> "${mins / 60} h ago"
        else -> java.time.Instant.ofEpochMilli(atMillis).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
    }
}

/** Open Health Connect's own settings so he can see and change the grant. */
private fun openHealthConnect(ctx: Context) {
    runCatching {
        ctx.startActivity(Intent("androidx.health.connect.action.HEALTH_CONNECT_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { openPlay(ctx) }
}

/** The Play listing for Health Connect, for install / update. */
private fun openPlay(ctx: Context) {
    runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${HealthConnect.PROVIDER_PACKAGE}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure {
        runCatching {
            ctx.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=${HealthConnect.PROVIDER_PACKAGE}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

@Composable
private fun SmallButton(label: String, accent: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(2.dp))
            .background(if (accent && enabled) JarvisColors.Accent else JarvisColors.Surface3)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Text(
            label.uppercase(),
            fontSize = 11.sp,
            letterSpacing = 1.sp,
            fontFamily = com.jarvis.app.ui.theme.JarvisType.Data,
            color = if (accent && enabled) JarvisColors.OnAccent else JarvisColors.TextMuted,
        )
    }
}

// --- the OS's grants ----------------------------------------------------------------

/**
 * Every grant the OS can give this app, and whether it has. [hint] is shown
 * under a grant that is off and needs a step Android hides: on 13+ a
 * sideloaded app's notification access is a "restricted setting" until the
 * owner allows it from the app's own info page.
 */
/**
 * The voice, its switch and its proof (2026-10-19, Brian's pack, brief 02): what the last morning brief did — spoken,
 * failed and why, or skipped because the voice is off — which engine and voice speak, a test line, and a preview of the
 * brief that never marks the morning as briefed.
 */
@Composable
private fun VoiceSettings(app: JarvisApp, speaks: Boolean, onSpeaks: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var heard by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    ToggleRow(
        "Skye speaks",
        if (speaks) "A morning brief when you turn the wake alarm off, a status report when you hold the ring or type \"status\", and pressing alerts in your earbuds — never in class" else "Off — Skye stays silent, and the morning brief is skipped",
        speaks,
    ) {
        onSpeaks(!speaks)
        com.jarvis.app.speech.Voice.setEnabled(context, !speaks)
        tick += 1
    }
    val last = remember(tick, heard) { com.jarvis.app.speech.MorningBrief.last(context) }
    val zone = java.time.ZoneId.systemDefault()
    val lastLine =
        last?.let { l ->
            val at = java.time.Instant.ofEpochMilli(l.at).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH))
            "Last morning brief (${l.day}): ${l.state.replace('_', ' ')} at $at" + (l.why?.let { " — $it" } ?: "")
        } ?: "No morning brief yet: it comes when you turn the wake alarm off."
    Text(lastLine, fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 6.dp))
    Text("Engine: " + (com.jarvis.app.speech.Voice.engineLine() ?: "starts on the first line"), fontSize = 12.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 2.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Test voice", accent = true) {
            heard = "Saying a test line…"
            com.jarvis.app.speech.Voice.say(context, "This is Skye. If you can hear this, the voice works.") { state, why -> heard = "Test line: ${state.name.lowercase()}" + (why?.let { " — $it" } ?: "") }
        }
        SmallButton("Preview brief", accent = false) {
            heard = "Reading this morning's brief…"
            scope.launch {
                val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.jarvis.app.brain.Briefing.morning(app.container.context.build()) }.getOrNull() } ?: com.jarvis.app.speech.MorningBrief.FALLBACK
                // A preview: said, never counted as this morning's brief.
                com.jarvis.app.speech.Voice.say(context, text) { state, why -> heard = "Preview: ${state.name.lowercase()}" + (why?.let { " — $it" } ?: "") }
            }
        }
    }
    heard?.let { Text(it, fontSize = 12.5.sp, color = JarvisColors.TextFaint) }
}

/**
 * Is the alarm armed, and will it ring? (2026-10-19, Brian's pack, brief 01 B): the next alarm the phone itself holds,
 * a test alarm two minutes ahead through the same path as his own, the grants an alarm needs, and each recent alarm's
 * trail ([com.jarvis.app.notifications.AlarmTrail]) so a silent one says where it stopped.
 */
@Composable
private fun AlarmChecks(app: JarvisApp, grantList: List<Grant>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var said by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val zone = java.time.ZoneId.systemDefault()
    fun hm(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).let { java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", java.util.Locale.ENGLISH).format(it) }
    val next = remember(tick) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager
        runCatching { am?.nextAlarmClock }.getOrNull()?.let { info ->
            val who = runCatching { info.showIntent?.creatorPackage }.getOrNull()
            "${hm(info.triggerTime)} · " + when (who) {
                null -> "set by an app"
                context.packageName -> "Skye's"
                else -> if (who.contains("clock", ignoreCase = true) || who.contains("deskclock")) "the Clock app's" else who
            }
        } ?: "none"
    }
    val trails = remember(tick) { com.jarvis.app.notifications.AlarmTrail.recent(context, System.currentTimeMillis() - 48 * 60 * 60_000L).take(5) }
    Text("Next alarm the phone holds: $next", fontSize = 13.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton("Test alarm", accent = true) {
            scope.launch {
                val at = java.time.ZonedDateTime.now(zone).plusMinutes(2).withSecond(0).withNano(0)
                runCatching { com.jarvis.app.notifications.LocalReminders.add(app.container, context, "Test alarm", at) }
                said = "Test alarm set for ${"%02d:%02d".format(at.hour, at.minute)}. Lock the phone; it should ring then. Each step shows below."
                tick += 1
            }
        }
        SmallButton(if (checking) "Hide checks" else "Check permissions", accent = false) { checking = !checking; tick += 1 }
    }
    said?.let { Text(it, fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextFaint) }
    if (checking) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        val channelOn = Build.VERSION.SDK_INT < 26 || runCatching { nm?.getNotificationChannel(com.jarvis.app.notifications.NotificationChannels.ALARMS)?.importance != android.app.NotificationManager.IMPORTANCE_NONE }.getOrDefault(true)
        val wanted = listOf("Unrestricted battery", "Notifications", "Exact alarms", "Alarms over the lock screen")
        val rows = grantList.filter { g -> wanted.any { g.name.startsWith(it) } }.map { it.name.substringBefore(" (") to it } +
            listOf("Alarm notifications channel" to Grant("Alarm notifications channel", channelOn, open = { c -> c.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }))
        rows.forEach { (name, g) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (g.granted) "✓  " else "✗  ") + name, fontSize = 13.sp, color = if (g.granted) JarvisColors.Text else JarvisColors.Danger, modifier = Modifier.weight(1f))
                if (!g.granted) SmallButton("Fix", accent = true) { g.open(context) }
            }
        }
    }
    if (trails.isNotEmpty()) {
        Text("RECENT ALARMS", fontSize = 11.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 8.dp))
        trails.forEach { t -> Text(com.jarvis.app.notifications.AlarmTrail.line(t, zone), fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.Text, modifier = Modifier.padding(vertical = 3.dp)) }
    }
}

private data class Grant(
    val name: String,
    val granted: Boolean,
    val open: (Context) -> Unit,
    val hint: String? = null,
)

private fun grants(context: Context): List<Grant> {
    fun has(p: String) = Sensors.has(context, p)
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val battery = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    val listener = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    val appSettings = { c: Context ->
        c.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
    return listOf(
        Grant(
            "Unrestricted battery (Tecno kills background work)",
            battery,
            open = { c ->
                c.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
        ),
        Grant("Notifications", Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS), appSettings),
        Grant(
            "Exact alarms (a reminder rings on the minute)",
            Build.VERSION.SDK_INT < 31 || (context.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager)?.canScheduleExactAlarms() == true,
            open = { c ->
                if (Build.VERSION.SDK_INT >= 31) {
                    c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
        ),
        Grant(
            "Alarms over the lock screen (the full-screen page)",
            Build.VERSION.SDK_INT < 34 ||
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)?.canUseFullScreenIntent() == true,
            open = { c ->
                if (Build.VERSION.SDK_INT >= 34) {
                    c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
        ),
        Grant(
            "Location (the Wi-Fi name, and the coordinates when Location is on)",
            has(Manifest.permission.ACCESS_FINE_LOCATION),
            appSettings,
        ),
        Grant(
            "Location in the background (the place, every 15 min)",
            Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            appSettings,
        ),
        Grant(
            "Usage access (screen time)",
            Sensors.usageAccessGranted(context),
            open = { c -> c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
        ),
        Grant(
            "Notification access (M-Pesa)",
            listener,
            open = { c -> c.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
            hint =
                if (Build.VERSION.SDK_INT >= 33)
                    "Android 13 blocks this for apps installed outside the Play Store (\"Restricted " +
                        "setting\"). Once: long-press the Jarvis icon → App info → ⋮ (top right) → " +
                        "Allow restricted settings. Then tap here and switch Skye on."
                else null,
        ),
    )
}

private val RUNTIME_PERMISSIONS =
    buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

/** Read a picked document into memory, with its display name. */
internal fun readUri(context: Context, uri: Uri): Pair<ByteArray, String>? {
    val resolver = context.contentResolver
    var name = "timetable.pdf"
    resolver.query(uri, null, null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index)?.let { name = it }
    }
    val bytes =
        resolver.openInputStream(uri)?.use { stream ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var count = stream.read(buffer)
            while (count != -1) {
                require(output.size() + count <= 10 * 1024 * 1024) { "A timetable is a page or two; choose a file under 10 MB." }
                output.write(buffer, 0, count)
                count = stream.read(buffer)
            }
            output.toByteArray()
        } ?: return null
    return bytes to name
}
