package com.jarvis.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.ExerciseLine
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.Urgency
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.Pace
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType
import com.jarvis.app.ui.theme.brackets
import com.jarvis.app.ui.theme.dotMatrix
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The one screen, v7 (2026-09-25): techy orange, one focus — "the launcher
 * sucks", and the brief's §24: what matters right now, not a dashboard. The
 * research and principles are in `docs/design/JARVIS_INTERFACE.md`.
 *
 * Top to bottom, in the order a glance asks:
 *  - the status rail — day, time, place, heart, power, the Dell link (or the
 *    phone alone): the periphery, small;
 *  - the core — one ring around the one thing: its countdown, what and where,
 *    the consequence in a breath, the answers when an alert speaks; the ring is
 *    also Jarvis's state (steady, or pulsing while it speaks);
 *  - one hunch — what Jarvis noticed, its reason a tap away;
 *  - NEEDS YOU · N — decisions, a place to name, settings that are off: one
 *    line that opens one queue;
 *  - TODAY — the next few, "+N more", tomorrow and ahead a tap away;
 *  - the signals — watch, place, money — each a tap deep;
 *  - HEARD folded to one line; a footer line from Jarvis.
 *
 * The dock and the capture bar sit under it, owned by the activity. The shade,
 * the widget, the watch and its face say the same things from the same context.
 */
@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onCapture: (String) -> Unit, translucent: Boolean = false, focus: HomeFocus? = null, page: JarvisPage = JarvisPage.ALL, drives: Boolean = true) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(app.container) } })
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    var systems by remember { mutableStateOf(missingSystems(context)) }

    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        // The launcher's pages share one view model, and the launcher drives it: a page that drove it too
        // rebuilt the context once per page every 30 s (2026-10-08).
        if (!drives) return@LaunchedEffect
        vm.load()
        // Only while the screen is actually seen (2026-09-29). Jarvis is the launcher, so this
        // composition lives for days; the old loop rebuilt the whole context every 30 s through
        // the night with the screen off — the top CPU user on his phone.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(30_000)
                vm.tick(ZonedDateTime.now())
            }
        }
    }
    DisposableEffect(lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && drives) {
                    vm.load()
                    systems = missingSystems(context)
                }
            }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            delay(2400)
            vm.clearToast()
        }
    }

    // Grants, asked from the SYSTEMS card and the watch tile.
    val ble =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            systems = missingSystems(context)
            if (res.values.all { it }) scope.launch { runCatching { app.container.watch.pair() }; vm.load() }
        }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { systems = missingSystems(context) }
    val calendars =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            systems = missingSystems(context)
            vm.load()
        }
    val location =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            systems = missingSystems(context)
            if (Build.VERSION.SDK_INT >= 29 && res[Manifest.permission.ACCESS_FINE_LOCATION] == true) background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    fun linkWatch() {
        if (Build.VERSION.SDK_INT >= 31) ble.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        else scope.launch { runCatching { app.container.watch.pair() }; vm.load() }
    }
    fun fix(item: SystemItem) {
        when (item.key) {
            "watch" -> linkWatch()
            "location" ->
                if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION)) location.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else if (Build.VERSION.SDK_INT >= 29) background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            "messages" -> runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "calendar" -> calendars.launch(Manifest.permission.READ_CALENDAR)
            "battery" ->
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            "health:NOTIFICATIONS" ->
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            "health:EXACT_ALARMS" ->
                if (Build.VERSION.SDK_INT >= 31) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            "health:LOCATION" -> runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "health:USAGE_ACCESS" -> runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "health:HOME" -> runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "health:STORAGE" -> runCatching { context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            // Everything else the watchdog raised: look again and try what can be tried.
            else -> if (item.key.startsWith("health:")) vm.heal()
        }
    }

    // A long press on a reminder asks once, then takes it back.
    // The edit sheet, when no launcher shows it for us (the app's own screen).
    var editing by remember { mutableStateOf<Row?>(null) }
    editing?.let { row -> row.editKind()?.let { kind -> EditSheet(row, kind, editActions(vm)) { editing = null } } }
    // A long press on coursework: when it is due (it then rings the evening before and on the day), or not his.
    var dating by remember { mutableStateOf<Row?>(null) }
    dating?.let { row ->
        val today = java.time.LocalDate.now()
        fun set(date: java.time.LocalDate) {
            vm.setCourseworkDue(row, date)
            dating = null
        }
        AlertDialog(
            onDismissRequest = { dating = null },
            containerColor = JarvisColors.Surface2,
            titleContentColor = JarvisColors.Text,
            textContentColor = JarvisColors.TextMuted,
            title = { Text("When is ${row.title} due?", fontSize = 18.sp) },
            text = {
                Column {
                    Text("Skye reminds you the evening before and on the day, and aims revision at it.", fontSize = 13.sp, color = JarvisColors.TextMuted)
                    Spacer(Modifier.height(10.dp))
                    listOf("Tomorrow" to today.plusDays(1), "In 3 days" to today.plusDays(3), "In a week" to today.plusWeeks(1), "In 2 weeks" to today.plusWeeks(2))
                        .chunked(2)
                        .forEach { pair ->
                            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                pair.forEach { (label, date) -> Chip(label) { set(date) } }
                            }
                        }
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip("Pick a date") {
                            android.app.DatePickerDialog(context, { _, y, m, d -> set(java.time.LocalDate.of(y, m + 1, d)) }, today.year, today.monthValue - 1, today.dayOfMonth)
                                .apply { datePicker.minDate = System.currentTimeMillis() - 86_400_000L }
                                .show()
                        }
                        Chip("Not mine") {
                            vm.skipTask(row.taskId ?: row.id, "not mine")
                            dating = null
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { dating = null }) { Text("Not yet", color = JarvisColors.TextMuted) } },
        )
    }
    // A long press on a class: skip it, it's off, I'm here — or, once it is over, set the record straight.
    var classing by remember { mutableStateOf<Row?>(null) }
    classing?.let { row ->
        val over = row.at?.let { at -> row.meta.substringAfter("until ", "").takeIf { it.length == 5 }?.let { runCatching { at.toLocalDate().atTime(java.time.LocalTime.parse(it)).atZone(at.zone) }.getOrNull() } ?: at.plusHours(2) }?.isBefore(java.time.ZonedDateTime.now()) == true
        val words = if (over) listOf(HomeViewModel.ClassWord.WAS_THERE, HomeViewModel.ClassWord.DID_NOT_HAPPEN) else listOf(HomeViewModel.ClassWord.SKIP, HomeViewModel.ClassWord.CANCELLED, HomeViewModel.ClassWord.HERE)
        AlertDialog(
            onDismissRequest = { classing = null },
            containerColor = JarvisColors.Surface2,
            titleContentColor = JarvisColors.Text,
            textContentColor = JarvisColors.TextMuted,
            title = { Text("${row.title} · ${row.time}", fontSize = 18.sp) },
            text = {
                Column {
                    Text(if (over) "Skye's record of it is wrong?" else "What's true about it?", fontSize = 13.sp, color = JarvisColors.TextMuted)
                    Spacer(Modifier.height(10.dp))
                    words.forEach { w -> Row(Modifier.padding(bottom = 6.dp)) { Chip(w.label) { vm.classWord(row, w); classing = null } } }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { classing = null }) { Text("Never mind", color = JarvisColors.TextMuted) } },
        )
    }
    // A tap on the place tile: where he is, in his word — the phone guesses wrong sometimes.
    var where by remember { mutableStateOf(false) }
    if (where) {
        AlertDialog(
            onDismissRequest = { where = false },
            containerColor = JarvisColors.Surface2,
            titleContentColor = JarvisColors.Text,
            textContentColor = JarvisColors.TextMuted,
            title = { Text("Where are you?", fontSize = 18.sp) },
            text = {
                Column {
                    Text("Skye goes by your word for the next hour and a half.", fontSize = 13.sp, color = JarvisColors.TextMuted)
                    Spacer(Modifier.height(10.dp))
                    // The map's name for here, when none of his places covers it: one tap saves it (2026-09-29).
                    if (state.hereLabel.isNotBlank()) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Chip("Here: ${state.hereLabel}") { vm.saveHere(); where = false } }
                    }
                    state.knownPlaces.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { p -> Chip(p.lowercase().replace('_', ' ')) { vm.setPlace(p); where = false } }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { where = false; onOpenSettings() }) { Text("Add a place", color = JarvisColors.Accent) } },
        )
    }
    // A tap on a task is a question, not a tick (2026-10-10: "any accidental hit and it's marked as completed").
    var confirming by remember { mutableStateOf<String?>(null) }
    confirming?.let { id ->
        val title = (state.today + state.coursework).firstOrNull { it.id == id }?.title ?: "this"
        HudDialog(
            title = "Done: $title?",
            body = "Only if it's really done — a tap by mistake changes nothing.",
            confirm = "Done" to { vm.completeTask(id); confirming = null },
            dismiss = "Not yet" to { confirming = null },
        )
    }
    // A "maybe" (an event read off a group): add it, or not.
    var maybe by remember { mutableStateOf<Row?>(null) }
    maybe?.let { row ->
        HudDialog(
            title = "Add ${row.title}?",
            body = listOf("${row.time} today", row.meta).filter { it.isNotBlank() }.joinToString(" · ") + "\nJarvis will tell you when to leave.",
            confirm = "Add" to { vm.decideMaybe(row, add = true); maybe = null },
            dismiss = "Ignore" to { vm.decideMaybe(row, add = false); maybe = null },
        )
    }

    val gym = GymActions(onDone = { vm.gymMark(it, done = true) }, onSkip = { vm.gymMark(it, done = false) }, onUndo = vm::gymUndo)
    HomeContent(
        state = state,
        systems = systems,
        translucent = translucent,
        focus = focus,
        actions =
            HomeActions(
                openSettings = onOpenSettings,
                fix = { fix(it) },
                linkWatch = { linkWatch() },
                answerClass = { vm.answerClass(it) },
                answer = { alert, action -> vm.answer(alert, action) },
                dismiss = { vm.dismiss(it) },
                namePlace = { ssid, place -> vm.namePlace(ssid, place) },
                declinePlace = { vm.declinePlace(it) },
                tick = { confirming = it },
                hold = { r ->
                    when {
                        r.id.startsWith("suggest:") -> vm.declineSuggestion(r)
                        r.coursework && r.taskId != null -> dating = r
                        r.editKind() != null -> if (focus != null) focus.editing = r else editing = r
                        r.classId != null -> classing = r
                    }
                },
                maybe = { if (it.id.startsWith("suggest:")) vm.takeSuggestion(it) else maybe = it },
                gym = gym,
                where = { where = true },
                findWatch = { vm.findWatch() },
                pulse = { vm.pulse() },
            ),
        page = page,
    )
}

/**
 * Everything the home screen can do, as callbacks, so [HomeContent] renders
 * from its state alone — the launcher wires them to the view model; previews
 * and the screen renderings in CI leave them empty.
 */
class HomeActions(
    val openSettings: () -> Unit = {},
    val fix: (SystemItem) -> Unit = {},
    val linkWatch: () -> Unit = {},
    val answerClass: (InterventionAction) -> Unit = {},
    val answer: (Alert, InterventionAction) -> Unit = { _, _ -> },
    val dismiss: (Alert) -> Unit = {},
    val namePlace: (String, String) -> Unit = { _, _ -> },
    val declinePlace: (String) -> Unit = {},
    val tick: (String) -> Unit = {},
    val hold: (Row) -> Unit = {},
    val maybe: (Row) -> Unit = {},
    val gym: GymActions = GymActions({}, {}, {}),
    /** "Where are you?": a tap on the place tile. */
    val where: () -> Unit = {},
    /** BODY: buzz the watch, take a pulse now. */
    val findWatch: () -> Unit = {},
    val pulse: () -> Unit = {},
)

/** The home screen as a picture of [state]: no view model, no services — the same UI the launcher shows. */
@Composable
fun HomeContent(state: HomeUiState, systems: List<SystemItem>, actions: HomeActions, translucent: Boolean = false, focus: HomeFocus? = null, page: JarvisPage = JarvisPage.ALL) {
    if (page != JarvisPage.ALL) {
        LauncherPage(state, systems, actions, page, translucent)
        return
    }
    var moneyOpen by remember { mutableStateOf(false) }
    // Everything past the core is a tap deep: the periphery earns the centre (v7). The
    // launcher's HOME page can open a fold on its way here (NEEDS YOU tapped there).
    val own = remember { HomeFocus() }
    val folds = focus ?: own
    var dayOpen by remember { mutableStateOf(false) }
    var aheadOpen by remember { mutableStateOf(false) }
    var heardOpen by remember { mutableStateOf(false) }
    var weekOpen by remember { mutableStateOf(false) }
    var costsOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(if (translucent) Color.Transparent else JarvisColors.Background).dotMatrix()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            // The periphery: the day, the time, and every system's state — small.
            StatusRail(state, actions.openSettings)

            // The core: the one thing that matters now, its countdown, and Jarvis's state — the ring.
            Core(state.nextUp, state.ring, state.readLine, onAnswer = actions.answerClass)

            // A decision waits on him (a proposal, an adjustment); anything else Jarvis noticed is a hunch.
            val waiting = needs(state, systems)
            // A change he must act on soon is never folded: open, here, with its answers.
            waiting.pressing.forEach { alert -> AlertRow(alert, onAnswer = { actions.answer(alert, it) }) { actions.dismiss(alert) } }
            val hunches = waiting.hunches
            if (hunches.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                HunchLine(hunches.first(), open = folds.hunches, more = hunches.size - 1) { folds.hunches = !folds.hunches }
                if (folds.hunches) hunches.forEach { alert -> AlertRow(alert, onAnswer = { actions.answer(alert, it) }) { actions.dismiss(alert) } }
            }

            // NEEDS YOU: what only he can decide or switch on, in one place (Muse's rule).
            if (waiting.count > 0) {
                NeedsYouLine(waiting.count, open = folds.needs, what = waiting.summary) { folds.needs = !folds.needs }
                if (folds.needs) {
                    waiting.decisions.forEach { alert -> AlertRow(alert, onAnswer = { actions.answer(alert, it) }) { actions.dismiss(alert) } }
                    state.newPlace?.let { NewPlaceCard(it, onName = { place -> actions.namePlace(it.ssid, place) }, onDecline = { actions.declinePlace(it.ssid) }) }
                    if (waiting.systems.isNotEmpty()) SystemsCard(waiting.systems, onFix = actions.fix)
                }
            }

            // Sunday evening: the week just gone, one line; the review a tap under it.
            state.week?.let { WeekLine(it, open = weekOpen) { weekOpen = !weekOpen } }

            // What his choices are costing him (2026-09-28): measured, with what each rests on.
            if (state.costs.isNotEmpty()) CostsLine(state.costs, open = costsOpen) { costsOpen = !costsOpen }

            // COURSEWORK — the CATs and assignments he is carrying, dated or not (2026-09-29: "two CATs
            // in progress yet no reminder or anywhere showing"). Never folded behind "+N more".
            if (state.coursework.isNotEmpty()) {
                Section("COURSEWORK", trailing = "${state.coursework.size}")
                state.coursework.forEachIndexed { index, row ->
                    TimelineRow(row, last = index == state.coursework.lastIndex, onTick = actions.tick, gym = actions.gym, onHold = actions.hold, onMaybe = actions.maybe)
                }
                if (state.coursework.any { it.pill == "no date" }) Faint("Tick one when it's handed in · hold it to set the due date")
            }

            // TODAY — the next few, the rest a tap away.
            Section("TODAY", trailing = if (state.today.size > TODAY_SHOWN && !dayOpen) "+${state.today.size - TODAY_SHOWN}" else "")
            if (state.todayNote.isNotBlank()) Faint(state.todayNote)
            if (state.today.isEmpty() && state.todayNote.isBlank()) Faint("Nothing left today.")
            val shown = if (dayOpen) state.today else state.today.take(TODAY_SHOWN)
            shown.forEachIndexed { index, row ->
                TimelineRow(
                    row,
                    last = index == shown.lastIndex,
                    onTick = actions.tick,
                    gym = actions.gym,
                    onHold = actions.hold,
                    onMaybe = actions.maybe,
                )
            }
            val coming = state.tomorrow + state.ahead
            MoreLine(
                listOfNotNull(
                    ("+${state.today.size - TODAY_SHOWN} more today" to { dayOpen = true }).takeIf { state.today.size > TODAY_SHOWN && !dayOpen },
                    ((if (aheadOpen) "Hide what's next" else "Tomorrow & ahead ›") to { aheadOpen = !aheadOpen }).takeIf { coming.isNotEmpty() },
                ),
            )

            // NEXT — tomorrow and what is due, compact, when asked for.
            if (aheadOpen) {
                Section("NEXT", trailing = state.tomorrowNote)
                coming.take(7).forEach { CompactRow(it) }
                if (state.aheadMore > 0) Faint("+${state.aheadMore} more in the next two weeks")
            }

            // The signals, a tap deep each.
            Row(Modifier.fillMaxWidth().padding(top = 18.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WatchTile(state.watch, Modifier.weight(1f).fillMaxHeight()) { if (!state.watch.chosen) actions.linkWatch() else actions.openSettings() }
                PlaceTileView(state.placeTile, Modifier.weight(1f).fillMaxHeight()) { actions.where() }
                MoneyTile(state.money, Modifier.weight(1f).fillMaxHeight()) { moneyOpen = !moneyOpen }
            }
            if (moneyOpen) state.money?.let { MoneyDetail(it, state.moneyDayLine, state.moneyWeekLine, state.moneyRunwayLine) }

            // READINGS, THIS WEEK, PREDICTED (2026-10-08): what the sensors, the forecast and the learning
            // hold, each with what it rests on — the same hairlines and data face as the rest of the page.
            if (state.readings.isNotEmpty()) {
                Section("READINGS")
                state.readings.forEach { ReadingRow(it) }
            }
            if (state.weekAhead.any { it.classes.isNotEmpty() }) {
                Section("THIS WEEK", trailing = "EXPECTED")
                state.weekAhead.filter { it.classes.isNotEmpty() }.forEach { WeekDayRow(it) }
            }
            if (state.predictions.isNotEmpty()) {
                Section("PREDICTED")
                state.predictions.forEach { ReadingRow(it) }
            }

            // HEARD — what Jarvis read in the groups, folded to one line.
            if (state.heard.isNotEmpty()) {
                MoreLine(listOf((if (heardOpen) "Hide what was heard" else "Heard ${state.heard.size} in the groups today ›") to { heardOpen = !heardOpen }))
                if (heardOpen) state.heard.forEach { HeardRow(it) }
            }

            // JARVIS — one line, and the state of the link to the Dell.
            if (state.jarvisLine.isNotBlank() || state.needsToken || state.serverMissing.isNotEmpty() || state.status.pendingWrites > 0) {
                Section("SKYE")
                if (state.jarvisLine.isNotBlank()) Text(state.jarvisLine, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 6.dp))
                when {
                    state.needsToken -> Note("Not connected to the Dell yet — set its address and token behind the gear. Skye runs here on its own.", JarvisColors.Warn)
                    state.serverMissing.isNotEmpty() -> Note(ServerFeatures.describe(state.serverMissing), JarvisColors.Warn)
                    state.status.pendingWrites > 0 -> Note("${state.status.pendingWrites} waiting to reach the Dell — they will, when it is back.", JarvisColors.TextFaint)
                }
            }
            Spacer(Modifier.height(28.dp))
        }

        state.toast?.let { message ->
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                Text(
                    message,
                    fontSize = 13.sp,
                    color = JarvisColors.Text,
                    modifier =
                        Modifier.clip(RoundedCornerShape(3.dp))
                            .background(JarvisColors.Surface3)
                            .border(1.dp, JarvisColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
    }
}

/**
 * Which folds of the home screen are open. The launcher holds one (v8) so a tap
 * on NEEDS YOU on its HOME page lands on the JARVIS page with that fold open.
 */
class HomeFocus {
    var needs by mutableStateOf(false)
    var hunches by mutableStateOf(false)

    /** The row open in the edit sheet; the launcher shows the one sheet for every page (2026-10-09). */
    var editing by mutableStateOf<Row?>(null)
}

/** Everything that waits on him, split the way the home screen shows it ([needs]). */
internal data class Waiting(
    /**
     * A timetable change he must act on soon ([Alert.pressing]): never folded, it is shown
     * open under the ring on both pages, and it is not counted again in NEEDS YOU.
     */
    val pressing: List<Alert>,
    /** Alerts that ask for a decision (a proposal, an adjustment). */
    val decisions: List<Alert>,
    /** Everything else Jarvis noticed — one line, the rest a tap away. */
    val hunches: List<Alert>,
    /** Settings that are off and what the watchdog could not fix, as one list. */
    val systems: List<SystemItem>,
    /** NEEDS YOU · N. */
    val count: Int,
    /** "a decision, a setting". */
    val summary: String,
)

/** NEEDS YOU, worked out once for every surface that shows it: the JARVIS page and the launcher's HOME. */
internal fun needs(state: HomeUiState, systems: List<SystemItem>): Waiting {
    val (pressing, rest) = state.alerts.partition { it.pressing }
    val (decisions, hunches) = rest.partition { alert -> alert.actions.any { it == InterventionAction.ACCEPT || it == InterventionAction.ADJUST } }
    val broken = state.health.map { (check, problem) -> SystemItem("health:$check", healthTitle(check), problem.replaceFirstChar { it.uppercase() } + ".") }
    val count = systems.size + broken.size + decisions.size + (if (state.newPlace != null) 1 else 0)
    return Waiting(pressing, decisions, hunches, systems + broken, count, needsSummary(decisions.size, systems.size + broken.size, state.newPlace != null))
}

/** The Dell link as the rail says it: DELL, LOCAL, ALONE (a normal day), or NO LINK — and its colour. */
internal fun linkState(state: HomeUiState): Pair<String, Color> {
    val link = state.status.reachability
    return when {
        state.needsToken -> "NO LINK" to JarvisColors.TextFaint
        link == Reachability.ONLINE -> "DELL" to JarvisColors.Ok
        link == Reachability.DEGRADED -> "LOCAL" to JarvisColors.Warn
        // The phone alone is a normal day, not an error.
        else -> "ALONE" to JarvisColors.TextFaint
    }
}

// --- the periphery ------------------------------------------------------------------------

/** Items of TODAY shown before "+N more": the next few, not the whole day. */
private const val TODAY_SHOWN = 4

/** How long a new alert makes the ring breathe; after that it holds still (a steady ring costs no frames). */
private const val CORE_BREATH_MS = 20_000L

/**
 * The status rail (v7): the pulse, the day and time, and every system's state
 * at the edge — heart, power, the Dell link — with the gear. Small until one of
 * them needs him; then it is a line under the core instead.
 */
@Composable
private fun StatusRail(state: HomeUiState, onOpenSettings: () -> Unit) {
    // A blink, not a breath (2026-09-29): the infinite tween drew 60–120 frames a second for as
    // long as the page existed — offscreen beside HOME too — and RenderThread was a fifth of a core
    // on his phone. Two frames every 1.4 s says "alive" just as well.
    val pulse = remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1400)
            pulse.floatValue = if (pulse.floatValue > 0.5f) 0.35f else 1f
        }
    }
    val (linkLabel, linkTint) = linkState(state)
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)) {
        // The edge: the pulse and the clock, then heart, power, the link and the gear.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Read in the layer, not the composition: the dot redraws; the rail does not recompose every frame.
            Box(Modifier.size(7.dp).graphicsLayer { alpha = pulse.floatValue }.clip(CircleShape).background(JarvisColors.Accent))
            Spacer(Modifier.width(9.dp))
            Text(state.clock, fontSize = 15.sp, fontFamily = JarvisType.Data, letterSpacing = 1.sp, color = JarvisColors.Text, maxLines = 1)
            Spacer(Modifier.weight(1f))
            state.watchHr?.let { Readout("♥$it", JarvisColors.TextMuted) }
            state.battery?.let { b ->
                Readout("${b.pct}%${if (b.charging) "+" else ""}", if (b.charging) JarvisColors.Ok else if (b.pct <= 20) JarvisColors.Danger else JarvisColors.TextMuted)
            }
            if (state.status.pendingWrites > 0) Readout("⇅${state.status.pendingWrites}", JarvisColors.TextFaint)
            Box(Modifier.size(6.dp).clip(CircleShape).background(linkTint))
            Spacer(Modifier.width(5.dp))
            Text(linkLabel, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.sp, color = linkTint)
            Box(Modifier.padding(start = 4.dp).size(40.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
                Icon(JarvisIcons.Settings, contentDescription = "Settings", tint = JarvisColors.TextMuted, modifier = Modifier.size(19.dp))
            }
        }
        // Under it, the width to itself: the day, the place, what he is doing.
        if (state.kicker.isNotBlank()) {
            Text(
                state.kicker.uppercase(),
                fontSize = 10.5.sp,
                fontFamily = JarvisType.Data,
                letterSpacing = 1.5.sp,
                color = JarvisColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp, end = 4.dp),
            )
        }
    }
}

@Composable
private fun Readout(text: String, tint: Color) {
    Text(text, fontSize = 11.sp, fontFamily = JarvisType.Data, color = tint, modifier = Modifier.padding(end = 9.dp))
}

// --- SYSTEMS ------------------------------------------------------------------------------

data class SystemItem(val key: String, val title: String, val detail: String)

/** The SYSTEMS title for something the watchdog raised. */
internal fun healthTitle(check: String): String =
    when (check) {
        "WORKER" -> "Background checks"
        "WATCH_LINK" -> "Watch link"
        "SYNC" -> "The Dell"
        "REMINDER_ALARMS" -> "Reminder alarms"
        "NOTIFICATIONS" -> "Notifications"
        "EXACT_ALARMS" -> "Alarms on time"
        "LOCATION" -> "Location"
        "USAGE_ACCESS" -> "Usage access"
        "HOME" -> "Home screen"
        "STORAGE" -> "Storage"
        "DATABASE" -> "Skye's records"
        "HEALTH_SYNC" -> "Watch health data"
        "UPDATES" -> "Updates"
        else -> check.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

private fun has(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

/** What Jarvis needs and does not have — each one a thing that silently fails without it. */
fun missingSystems(context: Context): List<SystemItem> {
    val out = mutableListOf<SystemItem>()
    val app = context.applicationContext as? JarvisApp
    if (Build.VERSION.SDK_INT >= 31 && !has(context, Manifest.permission.BLUETOOTH_CONNECT)) {
        out += SystemItem("watch", "Watch link", "Bluetooth, so Skye reaches your wrist.")
    } else if (app != null && !app.container.watch.configured()) {
        out += SystemItem("watch", "Watch link", "Pick the Oraimo once — then it stays linked.")
    }
    if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION) || (Build.VERSION.SDK_INT >= 29 && !has(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION))) {
        out += SystemItem("location", "Location · all the time", "So “leave now” comes from where you actually are.")
    }
    if (!NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) {
        out += SystemItem("messages", "Read the groups", "Notification access, so class groups are read for you.")
    }
    if (!has(context, Manifest.permission.READ_CALENDAR)) {
        out += SystemItem("calendar", "Your calendars", "So your Google Calendar events count as commitments — read on the phone, never sent.")
    }
    // The Dell stopped taking this phone's token (2026-10-07): the queue waits, nothing is dropped.
    if (app?.container?.outbox?.signInRefusedAt != null) {
        out += SystemItem("signin", "Sign in to the Dell again", "Skye can't reach the Dell with this token — your tasks and reminders are kept until you paste a new one in Settings.")
    }
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
        out += SystemItem("battery", "Run unrestricted", "Or the phone delays reminders to save battery.")
    }
    return out
}

@Composable
private fun SystemsCard(items: List<SystemItem>, onFix: (SystemItem) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(3.dp)).background(JarvisColors.Surface).border(1.dp, JarvisColors.Warn.copy(alpha = 0.45f), RoundedCornerShape(3.dp)).padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text("SYSTEMS · ${items.size} OFF", fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Warn)
        items.forEach { item ->
            Row(Modifier.fillMaxWidth().clickable { onFix(item) }.padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = JarvisColors.Text)
                    Text(item.detail, fontSize = 12.5.sp, color = JarvisColors.TextFaint)
                }
                Text("FIX", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Accent)
            }
        }
    }
}

// --- the core -------------------------------------------------------------------------------

/**
 * The core (v7): one ring, the one thing. The arc is the countdown (to leave, to
 * the start, what is left of it); the ring is also Jarvis's state — steady and
 * dim when all is well, pulsing when an alert is speaking. Inside: what, where,
 * how long. Under it: the consequence in a breath, and the answers when there
 * are any. With nothing ahead, the ring rests and says so.
 */
@Composable
internal fun Core(next: NextUp?, ring: Ring?, readLine: String, onAnswer: (InterventionAction) -> Unit, ringSize: Dp = 236.dp) {
    // Everything inside scales with the ring, so a smaller one still fits "COSC 464".
    val k = (ringSize.value / 236f).coerceIn(0.72f, 1f)
    val speaking = next?.actions?.isNotEmpty() == true
    val live = next?.live == true
    // The breath runs only while an alert is new: a resting ring asks for no frames at all. It used to
    // breathe for as long as the alert had answers — "Gym — Push underway" pulsed all morning (2026-09-29).
    val alertKey = next?.let { "${it.label}|${it.title}|${it.actions}" }
    var fresh by remember(alertKey) { mutableStateOf(speaking) }
    LaunchedEffect(alertKey) {
        if (speaking) {
            delay(CORE_BREATH_MS)
            fresh = false
        }
    }
    val beat = if (speaking && fresh) rememberInfiniteTransition(label = "core").animateFloat(0.45f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "core") else null
    val arc =
        when {
            speaking || live -> JarvisColors.Accent
            next != null -> JarvisColors.Accent.copy(alpha = 0.75f)
            else -> JarvisColors.Accent.copy(alpha = 0.35f)
        }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(ringSize), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension / 2
                val hair = 1.dp.toPx()
                drawCircle(JarvisColors.HairlineSoft, r - hair, c, style = Stroke(hair))
                // The countdown: the track, then the part of the wait that is gone.
                val rArc = r - 12.dp.toPx() * k
                val stroke = 3.dp.toPx()
                val topLeft = Offset(c.x - rArc, c.y - rArc)
                val arcSize = Size(rArc * 2, rArc * 2)
                drawArc(JarvisColors.HairlineSoft, -90f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                val sweep = 360f * (ring?.progress?.coerceIn(0.02f, 1f) ?: if (next == null) 1f else 0f)
                val a = beat?.value ?: 1f
                drawArc(arc.copy(alpha = arc.alpha * a), -90f, sweep, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                if (ring != null) {
                    val end = Math.toRadians((sweep - 90f).toDouble())
                    val tip = Offset(c.x + rArc * Math.cos(end).toFloat(), c.y + rArc * Math.sin(end).toFloat())
                    if (speaking) drawCircle(JarvisColors.Glow, 9.dp.toPx() * a, tip)
                    drawCircle(JarvisColors.AccentHot, 4.dp.toPx(), tip)
                }
                // The bezel: sixty ticks, the quarters longer — a watch's face, not decoration.
                val rTick = r - 24.dp.toPx() * k
                for (i in 0 until 60) {
                    val ang = Math.toRadians(i * 6.0 - 90.0)
                    val quarter = i % 15 == 0
                    val len = (if (quarter) 7.dp else 3.5.dp).toPx() * k
                    val cos = Math.cos(ang).toFloat()
                    val sin = Math.sin(ang).toFloat()
                    drawLine(
                        if (quarter) JarvisColors.TextFaint else JarvisColors.Hairline,
                        Offset(c.x + rTick * cos, c.y + rTick * sin),
                        Offset(c.x + (rTick - len) * cos, c.y + (rTick - len) * sin),
                        hair,
                    )
                }
                drawCircle(JarvisColors.Surface3, r - 40.dp.toPx() * k, c, style = Stroke(hair))
            }
            Column(Modifier.width(ringSize * 0.712f), horizontalAlignment = Alignment.CenterHorizontally) {
                val label = next?.label ?: "ALL CLEAR"
                Text(label.uppercase(), fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 2.5.sp, color = if (speaking || live) JarvisColors.Accent else JarvisColors.TextMuted, maxLines = 1)
                val title = next?.title ?: "Clear"
                Text(
                    title,
                    fontSize = if (title.length > 12) (22 * k).sp else (30 * k).sp,
                    lineHeight = if (title.length > 12) (26 * k).sp else (34 * k).sp,
                    fontWeight = FontWeight.Bold,
                    color = JarvisColors.Text,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                val meta = next?.meta ?: ""
                if (meta.isNotBlank()) Text(meta, fontSize = 12.5.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextMuted, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                when {
                    ring != null ->
                        Text("${ring.value} ${ring.unit.lowercase()}", fontSize = (16 * k).sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp, color = if (speaking || live) JarvisColors.Accent else JarvisColors.AccentHot, modifier = Modifier.padding(top = 6.dp))
                    next != null && next.whenText.isNotBlank() ->
                        Text(next.whenText, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = JarvisColors.AccentHot, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        val consequence = next?.consequence?.takeIf { it.isNotBlank() } ?: readLine.ifBlank { if (next == null) "Nothing asks anything of you right now." else "" }
        if (consequence.isNotBlank()) {
            Text(consequence, fontSize = 14.sp, lineHeight = 20.sp, color = JarvisColors.TextMuted, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
        }
        if (speaking) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                next!!.actions.forEach { action -> BigButton(action.label, primary = action == InterventionAction.GOING, modifier = Modifier.weight(1f)) { onAnswer(action) } }
            }
        }
    }
}

/** A full-height answer under the core: 44 dp, the accent when it is the thing to do. */
@Composable
private fun BigButton(label: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(3.dp))
            .then(if (primary) Modifier.background(JarvisColors.Accent) else Modifier.background(JarvisColors.Background.copy(alpha = 0.45f)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(3.dp)))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label.uppercase(), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp, color = if (primary) JarvisColors.OnAccent else JarvisColors.Text)
    }
}

/** What Jarvis noticed, one line: the first hunch and its reason a tap away; the rest behind "+N". */
@Composable
internal fun HunchLine(first: Alert, open: Boolean, more: Int, onWallpaper: Boolean = false, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(if (onWallpaper) 14.dp else 3.dp))
            .background(if (onWallpaper) JarvisColors.Background.copy(alpha = 0.62f) else JarvisColors.Surface)
            .border(1.dp, if (onWallpaper) JarvisColors.Text.copy(alpha = 0.1f) else JarvisColors.HairlineSoft, RoundedCornerShape(if (onWallpaper) 14.dp else 3.dp))
            .clickable { onToggle() }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("▸", fontSize = 14.sp, color = if (first.warn) JarvisColors.Warn else JarvisColors.Accent, modifier = Modifier.padding(end = 10.dp))
        Text(first.title, fontSize = 14.sp, lineHeight = 19.sp, color = JarvisColors.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            if (open) "FOLD" else if (more > 0) "+$more" else "WHY",
            fontSize = 11.sp,
            fontFamily = JarvisType.Data,
            letterSpacing = 1.5.sp,
            color = JarvisColors.Accent,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

/** NEEDS YOU · N — what only he can decide or switch on, folded to one line. */
@Composable
internal fun NeedsYouLine(count: Int, open: Boolean, what: String, onWallpaper: Boolean = false, onToggle: () -> Unit) {
    // On his wallpaper the words keep a shadow and more ink, so they read on any picture.
    val shadow = if (onWallpaper) Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 1.5f), 6f) else null
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).clickable { onToggle() }.padding(vertical = 8.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).rotate(45f).border(1.5.dp, JarvisColors.Warn))
        Spacer(Modifier.width(10.dp))
        Text("NEEDS YOU · $count", style = TextStyle(fontSize = 12.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Warn, shadow = shadow))
        Spacer(Modifier.weight(1f))
        Text(
            (if (open) "fold" else what).uppercase(),
            // The same face as the count: a bare TextStyle fell back to the phone's serif (2026-10-09 screenshot).
            style = TextStyle(fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = if (onWallpaper) JarvisColors.Text.copy(alpha = 0.82f) else JarvisColors.TextFaint, shadow = shadow),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * WHAT IT'S COSTING: the week's sleep, classes, gym, revision and phone, one line each, the
 * worst first; the count of what is costing him now on the fold. Each says what it rests on.
 */
@Composable
private fun CostsLine(lines: List<com.jarvis.app.brain.Costs.Line>, open: Boolean, onToggle: () -> Unit) {
    val sorted = lines.sortedByDescending { it.severity }
    val costing = lines.count { it.severity >= 2 }
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(3.dp))
            .clickable { onToggle() }
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("WHAT IT'S COSTING", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = if (costing > 0) JarvisColors.Warn else JarvisColors.Accent)
            Spacer(Modifier.weight(1f))
            Text(if (open) "FOLD" else if (costing > 0) "$costing NOW" else "ON TRACK", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.TextFaint)
        }
        if (!open) {
            Text(sorted.first().headline, fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 6.dp))
        } else {
            sorted.forEach { l ->
                Column(Modifier.padding(top = 9.dp)) {
                    Text(l.headline, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = if (l.severity >= 2) JarvisColors.Warn else JarvisColors.Text)
                    Text(l.detail, fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp))
                    Text(l.basis.uppercase(), fontSize = 9.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

/**
 * The week just gone (Sunday evening): each measure as done/of in the data face,
 * the review — what it rests on, what moved, what is ahead — a tap under it.
 */
@Composable
private fun WeekLine(week: WeekCard, open: Boolean, onToggle: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(3.dp))
            .clickable { onToggle() }
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("LAST WEEK", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent)
            Spacer(Modifier.weight(1f))
            Text(if (open) "FOLD" else "REVIEW", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Accent)
        }
        // Each measure keeps together: the line breaks only between them.
        Text(week.headline.split(" · ").joinToString(" · ") { it.replace(' ', '\u00A0') }, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = JarvisType.Data, color = JarvisColors.Text, modifier = Modifier.padding(top = 6.dp))
        if (open) {
            week.lines.forEach { line ->
                Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 7.dp))
            }
            if (week.ahead.isNotEmpty()) {
                Text("THE WEEK AHEAD", fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 12.dp))
                week.ahead.forEach { line ->
                    Text(line, fontSize = 13.sp, lineHeight = 19.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

/** "a class change, a place" — what is waiting, in the fewest words. */
internal fun needsSummary(decisions: Int, systems: Int, place: Boolean): String =
    listOfNotNull(
        when (decisions) {
            0 -> null
            1 -> "a decision"
            else -> "$decisions decisions"
        },
        "a place".takeIf { place },
        when (systems) {
            0 -> null
            1 -> "a setting"
            else -> "$systems settings"
        },
    ).joinToString(", ")

/** One or two quiet links under a section: "+2 more today", "Tomorrow & ahead ›". */
@Composable
private fun MoreLine(links: List<Pair<String, () -> Unit>>) {
    if (links.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(start = TIME_COLUMN + 26.dp, top = 2.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        links.forEach { (text, onClick) ->
            Text(text, fontSize = 13.sp, color = JarvisColors.Accent, modifier = Modifier.clickable { onClick() }.padding(vertical = 8.dp))
        }
    }
}

// --- the signals ----------------------------------------------------------------------------

@Composable
private fun Tile(label: String, modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(3.dp)).background(JarvisColors.Surface).border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(3.dp)).clickable { onClick() }.padding(horizontal = 10.dp, vertical = 9.dp)) {
        Text(label, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.height(5.dp))
        content()
    }
}

@Composable
private fun WatchTile(w: WatchTile, modifier: Modifier, onClick: () -> Unit) {
    Tile("WATCH", modifier, onClick) {
        val (word, tint) =
            when {
                w.linked -> "LINKED" to JarvisColors.Ok
                w.chosen -> "SEARCHING" to JarvisColors.Warn
                else -> "LINK" to JarvisColors.Accent
            }
        Text(word, fontSize = 14.sp, fontFamily = JarvisType.Data, color = tint)
        Text(
            listOfNotNull(w.hr?.let { "♥$it" }, w.battery?.let { "$it%" }).joinToString(" · ").ifBlank { if (w.chosen) "Oraimo" else "tap to link" },
            fontSize = 10.5.sp,
            color = JarvisColors.TextFaint,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlaceTileView(p: PlaceTile, modifier: Modifier, onClick: () -> Unit) {
    Tile("PLACE", modifier, onClick) {
        // Somewhere of no place of his: what the map calls it, faint, rather than a dash (2026-09-29).
        val shown = p.place?.replace('_', ' ') ?: p.basis.removePrefix("near ").takeIf { p.basis.startsWith("near ") } ?: "—"
        Text(shown, fontSize = 13.sp, fontFamily = JarvisType.Data, color = if (p.place != null) JarvisColors.Text else JarvisColors.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            p.accuracyM?.let { if (it <= 100) "±$it m" else "rough fix" } ?: "no fix",
            fontSize = 10.5.sp,
            color = if ((p.accuracyM ?: 999) <= 100) JarvisColors.TextFaint else JarvisColors.Warn,
        )
    }
}

@Composable
private fun MoneyTile(money: MoneySummary?, modifier: Modifier, onClick: () -> Unit) {
    Tile("MONEY", modifier, onClick) {
        if (money == null) {
            Text("—", fontSize = 13.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextFaint)
            Text("no M-Pesa yet", fontSize = 10.5.sp, color = JarvisColors.TextFaint)
            return@Tile
        }
        val pace = money.week
        val tint = if (pace.over) JarvisColors.Danger else if (pace.onCourseToOverstep) JarvisColors.Warn else JarvisColors.Ok
        Text(Money.format(pace.spentKes), fontSize = 13.sp, fontFamily = JarvisType.Data, color = JarvisColors.Text, maxLines = 1)
        Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp).background(JarvisColors.Surface3)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(pace.ratio.coerceIn(0.0, 1.0).toFloat()).background(tint))
        }
        Text("of ${Money.format(pace.budgetKes)}", fontSize = 10.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 3.dp), maxLines = 1)
    }
}

@Composable
private fun MoneyDetail(money: MoneySummary, dayLine: String, weekLine: String, runwayLine: String = "") {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).background(JarvisColors.Surface).padding(horizontal = 12.dp, vertical = 10.dp).animateContentSize()) {
        val have = money.position.effectiveKes
        val fuliza = money.position.fulizaOutstandingKes
        val position =
            when {
                have == null -> "No M-Pesa balance read yet."
                fuliza > 0 -> "${Money.format(maxOf(money.position.balanceKes ?: 0.0, 0.0))} · Fuliza ${Money.format(fuliza)} owed" + (money.position.fulizaDue?.let { " by $it" } ?: "")
                else -> "${Money.format(have)} on M-Pesa"
            }
        Text(position, fontSize = 13.sp, fontFamily = JarvisType.Data, color = if (have != null && have < 200) JarvisColors.Warn else JarvisColors.Text)
        // A forecast from his own days, said as one.
        if (runwayLine.isNotBlank()) Text(runwayLine, fontSize = 12.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 4.dp))
        Bar("TODAY", money.today, dayLine)
        Bar("WEEK · SUN–SAT", money.week, weekLine)
        if (money.oneOffs.isNotEmpty()) {
            Text("one-offs, not counted: " + money.oneOffs.take(2).joinToString(" · ") { (kind, who, amount) -> "${Money.format(amount)} ${who ?: kind}" }, fontSize = 11.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun Bar(label: String, pace: Pace, band: String) {
    val tint = if (pace.over) JarvisColors.Danger else if (pace.onCourseToOverstep) JarvisColors.Warn else JarvisColors.Ok
    Column(Modifier.fillMaxWidth().padding(top = 9.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 9.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.2.sp, color = JarvisColors.TextFaint, modifier = Modifier.weight(1f))
            Text("${Money.format(pace.spentKes)} / ${Money.format(pace.budgetKes)} · ${(pace.ratio * 100).toInt()}%", fontSize = 11.5.sp, fontFamily = JarvisType.Data, color = if (pace.over) JarvisColors.Danger else JarvisColors.TextMuted)
        }
        Box(Modifier.fillMaxWidth().padding(top = 5.dp).height(3.dp).background(JarvisColors.Surface3)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(pace.ratio.coerceIn(0.0, 1.0).toFloat()).background(tint))
        }
        if (band.isNotBlank()) Text(band, fontSize = 11.sp, color = if (pace.over) JarvisColors.Danger else JarvisColors.Warn, modifier = Modifier.padding(top = 3.dp))
    }
}

// --- alerts and proposals -------------------------------------------------------------------

@Composable
internal fun AlertRow(alert: Alert, onAnswer: (InterventionAction) -> Unit, onDismiss: () -> Unit) {
    val tint = if (alert.urgency == Urgency.URGENT) JarvisColors.Danger else if (alert.warn) JarvisColors.Warn else if (alert.intervention) JarvisColors.Accent else JarvisColors.Danger
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(3.dp))
            .drawBehind { drawRect(tint, size = Size(2.dp.toPx(), size.height)) }
            .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(alert.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = JarvisColors.Text, lineHeight = 19.sp)
                if (alert.detail.isNotBlank()) Text(alert.detail, fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 3.dp))
            }
            Text("✕", fontSize = 13.sp, color = JarvisColors.TextFaint, modifier = Modifier.clickable { onDismiss() }.padding(start = 12.dp))
        }
        // Three to a row: "why are you home" asks with six answers (2026-10-13), and one row ran off the card.
        alert.actions.chunked(3).forEachIndexed { i, row ->
            Row(Modifier.padding(top = if (i == 0) 9.dp else 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { action ->
                    val label = if (action == InterventionAction.ACCEPT && alert.title.startsWith("Add ")) "Add" else action.label
                    // The first of his reasons is Jarvis's guess: shown as the likely one.
                    val guess = alert.id.startsWith("home-why:") && i == 0 && action == row.first()
                    HudButton(label, primary = guess || action in setOf(InterventionAction.GOING, InterventionAction.ACCEPT, InterventionAction.ADJUST)) { onAnswer(action) }
                }
            }
        }
    }
}

/**
 * A Wi-Fi the phone has been on for a while and cannot name (§2): one tap
 * makes it a place — and the spot it was seen at, when there was a fix.
 */
@Composable
private fun NewPlaceCard(place: NewPlace, onName: (String) -> Unit, onDecline: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).background(JarvisColors.Surface).brackets(JarvisColors.Hairline, len = 8.dp).padding(horizontal = 13.dp, vertical = 11.dp)) {
        Text("NEW PLACE", fontSize = 9.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.TextFaint)
        Text("On “${place.ssid}” for ${place.minutes} min" + (if (place.hasFix) ", and Skye knows where." else ".") + " This is…", fontSize = 13.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 4.dp))
        PLACE_NAMES.chunked(4).forEach { rowNames ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rowNames.forEach { name -> Chip(name.replace('_', ' ').lowercase()) { onName(name) } }
            }
        }
        Text("Not a place", fontSize = 12.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 10.dp).clickable { onDecline() })
    }
}

private val PLACE_NAMES = com.jarvis.app.brain.World.PICKABLE

// --- sections -------------------------------------------------------------------------------

/** "TODAY ———————" — the section's name in the HUD's mono, and a hairline. */
@Composable
private fun Section(title: String, trailing: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 2.5.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
        if (trailing.isNotBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(trailing, fontSize = 11.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextFaint)
        }
    }
}

/** One reading: its label in the data face, the value, and under it what it rests on. */
@Composable
private fun ReadingRow(r: Reading) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Text(r.label, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Accent.copy(alpha = 0.85f), modifier = Modifier.width(96.dp).padding(top = 2.dp))
        Column(Modifier.weight(1f)) {
            Text(r.value, fontSize = 13.5.sp, lineHeight = 18.sp, color = JarvisColors.Text)
            if (r.basis.isNotBlank()) Text(r.basis, fontSize = 11.sp, lineHeight = 15.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 1.dp))
        }
    }
}

/** A day of the week ahead: TODAY / TOMORROW / WED 14, and its classes as expected. */
@Composable
private fun WeekDayRow(d: WeekDay) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(d.label, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = if (d.today) JarvisColors.Accent else JarvisColors.TextMuted, modifier = Modifier.width(96.dp).padding(top = 2.dp))
        Column(Modifier.weight(1f)) {
            d.classes.forEach { Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = if (it.contains("maybe") || it.contains("cancelled")) JarvisColors.Warn else JarvisColors.Text) }
        }
    }
}

@Composable
private fun Faint(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
}

@Composable
private fun Note(text: String, tint: Color) {
    Text(text, fontSize = 12.5.sp, lineHeight = 18.sp, color = tint, modifier = Modifier.padding(top = 6.dp))
}

@Composable
fun HudButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Text(
        label.uppercase(),
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
        color = if (primary) JarvisColors.OnAccent else JarvisColors.Text,
        modifier =
            Modifier.clip(RoundedCornerShape(3.dp))
                .then(if (primary) Modifier.background(JarvisColors.Accent) else Modifier.background(JarvisColors.Background.copy(alpha = 0.45f)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(3.dp)))
                .clickable { onClick() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 12.5.sp,
        color = JarvisColors.Text,
        modifier = Modifier.clip(RoundedCornerShape(2.dp)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(2.dp)).clickable { onClick() }.padding(horizontal = 11.dp, vertical = 6.dp),
    )
}

@Composable
private fun HudDialog(title: String, body: String, confirm: Pair<String, () -> Unit>, dismiss: Pair<String, () -> Unit>) {
    AlertDialog(
        onDismissRequest = dismiss.second,
        containerColor = JarvisColors.Surface2,
        titleContentColor = JarvisColors.Text,
        textContentColor = JarvisColors.TextMuted,
        shape = RoundedCornerShape(4.dp),
        title = { Text(title, fontSize = 18.sp) },
        text = { Text(body, fontSize = 14.sp, lineHeight = 20.sp) },
        confirmButton = { TextButton(onClick = confirm.second) { Text(confirm.first.uppercase(), fontFamily = JarvisType.Data, color = JarvisColors.Accent) } },
        dismissButton = { TextButton(onClick = dismiss.second) { Text(dismiss.first.uppercase(), fontFamily = JarvisType.Data, color = JarvisColors.TextMuted) } },
    )
}

// --- the timeline -----------------------------------------------------------------------------

/** What the gym rows can do: Done / Skip on an exercise, and untick. */
data class GymActions(val onDone: (Int) -> Unit, val onSkip: (Int) -> Unit, val onUndo: (Int) -> Unit)

private val TIME_COLUMN = 48.dp

/**
 * One row on the spine: the time in the margin, a node, the thing. A filled
 * node is a commitment, a hollow ring the routine, the accent one live, a
 * dashed diamond a "maybe", a box a task (his to tick).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimelineRow(row: Row, last: Boolean, onTick: (String) -> Unit, gym: GymActions, onHold: (Row) -> Unit, onMaybe: (Row) -> Unit) {
    val hasChecklist = row.exercises.isNotEmpty()
    val allDone = hasChecklist && row.exercises.all { it.done || it.skipped }
    var expanded by remember(row.id) { mutableStateOf(row.live && hasChecklist && !allDone) }
    val tap =
        when {
            row.tentative -> Modifier.combinedClickable(onClick = { onMaybe(row) }, onLongClick = { onHold(row) })
            hasChecklist -> Modifier.clickable { expanded = !expanded }
            !row.fixed -> Modifier.combinedClickable(onClick = { onTick(row.id) }, onLongClick = { onHold(row) })
            // A tap opens it (2026-10-09: "click them and set the time"): a reminder, a class, a block that moves.
            row.reminderId != null || row.classId != null || row.editKind() != null -> Modifier.combinedClickable(onClick = { onHold(row) }, onLongClick = { onHold(row) })
            else -> Modifier
        }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).then(tap)) {
        Text(
            row.time.ifBlank { "·" },
            fontSize = 12.5.sp,
            fontFamily = JarvisType.Data,
            color = if (row.live) JarvisColors.Accent else JarvisColors.TextFaint,
            modifier = Modifier.width(TIME_COLUMN).padding(top = 9.dp),
        )
        // The spine and its node.
        Box(Modifier.width(18.dp).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2
                val y = 16.dp.toPx()
                if (!last) drawLine(JarvisColors.HairlineSoft, Offset(cx, y + 6.dp.toPx()), Offset(cx, size.height), 1.dp.toPx())
                when {
                    row.tentative -> {
                        val d = 5.dp.toPx()
                        val path = androidx.compose.ui.graphics.Path().apply { moveTo(cx, y - d); lineTo(cx + d, y); lineTo(cx, y + d); lineTo(cx - d, y); close() }
                        drawPath(path, if (row.pill == "suggested") JarvisColors.Ok else JarvisColors.Accent, style = Stroke(1.2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f))))
                    }
                    !row.fixed && !hasChecklist -> drawRect(JarvisColors.TextMuted, Offset(cx - 5.dp.toPx(), y - 5.dp.toPx()), Size(10.dp.toPx(), 10.dp.toPx()), style = Stroke(1.2.dp.toPx()))
                    row.live -> {
                        drawCircle(JarvisColors.Glow, 8.dp.toPx(), Offset(cx, y))
                        drawCircle(JarvisColors.Accent, 3.5.dp.toPx(), Offset(cx, y))
                    }
                    allDone -> drawCircle(JarvisColors.Ok, 3.5.dp.toPx(), Offset(cx, y))
                    row.routine -> drawCircle(JarvisColors.TextFaint, 3.5.dp.toPx(), Offset(cx, y), style = Stroke(1.2.dp.toPx()))
                    else -> drawCircle(JarvisColors.TextMuted, 3.dp.toPx(), Offset(cx, y))
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 8.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.title,
                    fontSize = 15.sp,
                    fontWeight = if (row.live) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        row.pill == "suggested" -> JarvisColors.Text
                        row.tentative -> JarvisColors.TextMuted
                        allDone -> JarvisColors.TextMuted
                        else -> JarvisColors.Text
                    },
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasChecklist) {
                    Text(row.progress, fontSize = 11.sp, fontFamily = JarvisType.Data, color = if (allDone) JarvisColors.Ok else JarvisColors.TextFaint)
                    Icon(JarvisIcons.ChevronRight, contentDescription = if (expanded) "Collapse" else "Expand", tint = JarvisColors.TextFaint, modifier = Modifier.padding(start = 4.dp).size(16.dp).rotate(if (expanded) 90f else 0f))
                } else if (row.pill.isNotBlank()) {
                    Text(
                        row.pill.uppercase(),
                        fontSize = 10.sp,
                        fontFamily = JarvisType.Data,
                        letterSpacing = 1.sp,
                        color = when {
                            row.pill == "suggested" -> JarvisColors.Ok
                            row.tentative -> JarvisColors.Accent
                            row.pill == "due" || row.pill == "clash" -> JarvisColors.Danger
                            row.pill.startsWith("leave") || row.pill == "running late" -> JarvisColors.Accent
                            else -> JarvisColors.TextFaint
                        },
                    )
                }
            }
            if (row.meta.isNotBlank()) Text(row.meta, fontSize = 12.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 1.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.tentative) Text(if (row.pill == "suggested") "tap to take · hold to skip" else "read off the group · tap to add", fontSize = 10.5.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 2.dp))
            if (hasChecklist && expanded) {
                Spacer(Modifier.height(6.dp))
                row.exercises.forEach { line -> ExerciseRow(line, onTap = { if (line.done) gym.onUndo(line.index) else gym.onDone(line.index) }) }
                val current = row.exercises.firstOrNull { it.current }
                if (current != null) {
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        HudButton("Done", primary = true) { gym.onDone(current.index) }
                        HudButton("Skip", primary = false) { gym.onSkip(current.index) }
                        Text(current.name, fontSize = 12.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(start = 4.dp))
                    }
                } else if (allDone) {
                    Text("Workout done.", fontSize = 12.5.sp, color = JarvisColors.Ok, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

/** One exercise: the box fills mint when done, greys when skipped; the current one is outlined in the accent. */
@Composable
private fun ExerciseRow(line: ExerciseLine, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onTap() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(17.dp)
                .clip(RoundedCornerShape(2.dp))
                .then(
                    when {
                        line.done -> Modifier.background(JarvisColors.Ok)
                        line.skipped -> Modifier.background(JarvisColors.Surface3)
                        else -> Modifier.border(1.2.dp, if (line.current) JarvisColors.Accent else JarvisColors.Hairline, RoundedCornerShape(2.dp))
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (line.done) Icon(JarvisIcons.Check, contentDescription = "Done", tint = JarvisColors.Background, modifier = Modifier.size(12.dp))
        }
        Spacer(Modifier.width(11.dp))
        Text(
            "${line.index + 1}. ${line.name}",
            fontSize = 13.5.sp,
            color = when {
                line.done || line.skipped -> JarvisColors.TextFaint
                line.current -> JarvisColors.Text
                else -> JarvisColors.TextMuted
            },
            textDecoration = if (line.done || line.skipped) TextDecoration.LineThrough else null,
            modifier = Modifier.weight(1f),
        )
        Text(if (line.skipped) "skipped" else line.target, fontSize = 11.5.sp, fontFamily = JarvisType.Data, color = if (line.current) JarvisColors.Accent else JarvisColors.TextFaint)
    }
}

/** Tomorrow and what is due — compact rows, not a second timeline. */
@Composable
private fun CompactRow(r: Row) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.time.ifBlank { "—" }, fontSize = 11.5.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextFaint, modifier = Modifier.width(TIME_COLUMN + 18.dp))
        Text(r.title, fontSize = 14.sp, color = JarvisColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
        if (r.pill.isNotBlank()) Text(r.pill.uppercase(), fontSize = 9.sp, fontFamily = JarvisType.Data, letterSpacing = 1.sp, color = if (r.pill == "due") JarvisColors.Danger else JarvisColors.TextFaint, modifier = Modifier.padding(start = 8.dp))
    }
}

// --- HEARD ------------------------------------------------------------------------------------

/** One message Jarvis read: a glyph for what it was, the one line he made of it, who and when. A tap shows the words. */
@Composable
private fun HeardRow(h: Heard) {
    var open by remember(h.id) { mutableStateOf(false) }
    val (glyph, tint) =
        when (h.kind) {
            "CONFIRM" -> "✓" to JarvisColors.Ok
            "EVENT" -> "◆" to JarvisColors.Accent
            "CHANGE" -> "↻" to JarvisColors.Warn
            "TASK" -> "□" to JarvisColors.Text
            "REMINDER" -> "◷" to JarvisColors.Accent
            "ASK" -> "?" to JarvisColors.Accent
            else -> "≡" to JarvisColors.TextMuted
        }
    Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 7.dp).animateContentSize(), verticalAlignment = Alignment.Top) {
        Text(glyph, fontSize = 14.sp, fontFamily = JarvisType.Data, color = tint, modifier = Modifier.width(22.dp))
        Column(Modifier.weight(1f)) {
            Text(h.summary, fontSize = 14.sp, lineHeight = 19.sp, color = JarvisColors.Text)
            Text(
                listOfNotNull(h.source.takeIf { it.isNotBlank() }, h.time, "read by the Dell".takeIf { h.via == "model" }, h.outcome.takeIf { it.isNotBlank() }).joinToString(" · "),
                fontSize = 10.5.sp,
                fontFamily = JarvisType.Data,
                color = JarvisColors.TextFaint,
                modifier = Modifier.padding(top = 1.dp),
            )
            if (open) Text("“${h.text.take(400)}”", fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 5.dp))
        }
    }
}

// --- the launcher's pages around HOME (2026-10-08) ------------------------------------------------

/**
 * The pages either side of HOME (2026-10-08, Brian: "it's a launcher yet we've restricted it to one tab …
 * what about the left, the left of left … it's wordy … make it cool, and spread out"). Each page is one
 * thing, in its own colour, short:
 *  - INBOX (two left): what came in that needs him — decisions, events to add, asks — then what was read;
 *  - BODY (left): the watch and the phone as numbers — steps, pulse, sleep, batteries, screen time;
 *  - TODAY (right): the day as a timeline, the suggested uses of free time in their places;
 *  - WEEK (two right): money, the week ahead, what Jarvis predicts and what habits cost.
 * [ALL] is the single long page the app (not the launcher) still shows.
 */
enum class JarvisPage { ALL, INBOX, BODY, TODAY, WEEK }

/** Each page's colour: sky for what came in, the watch's teal for the body, Jarvis orange for the day, violet for the week. */
object PageTint {
    val Inbox = Color(0xFF5AB8FF)
    val Body = Color(0xFF35E0D0)
    val Today = Color(0xFFFF7A1A)
    val Week = Color(0xFFC59BFF)
}

@Composable
private fun LauncherPage(state: HomeUiState, systems: List<SystemItem>, actions: HomeActions, page: JarvisPage, translucent: Boolean) {
    Box(Modifier.fillMaxSize().background(if (translucent) Color.Transparent else JarvisColors.Background)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            when (page) {
                JarvisPage.INBOX -> InboxPage(state, systems, actions)
                JarvisPage.BODY -> BodyPage(state, actions)
                JarvisPage.TODAY -> TodayPage(state, systems, actions)
                JarvisPage.WEEK -> WeekPage(state)
                JarvisPage.ALL -> Unit
            }
            Spacer(Modifier.height(28.dp))
        }
        state.toast?.let { message ->
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                Text(
                    message,
                    fontSize = 13.sp,
                    color = JarvisColors.Text,
                    modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(JarvisColors.Surface3).border(1.dp, JarvisColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(3.dp)).padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
    }
}

/** A page's head: a diamond in its colour, the name, a count badge, a note at the edge, and a line that fades out. */
@Composable
private fun PageHead(title: String, tint: Color, right: String = "", count: Int = 0) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).rotate(45f).background(tint))
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 22.sp, fontFamily = JarvisType.Data, letterSpacing = 4.sp, color = JarvisColors.Text)
        if (count > 0) {
            Box(Modifier.padding(start = 10.dp).clip(CircleShape).background(tint).padding(horizontal = 7.dp, vertical = 1.dp)) {
                Text(if (count > 99) "99+" else count.toString(), fontSize = 11.sp, fontFamily = JarvisType.Data, color = Color(0xFF0A0A0A))
            }
        }
        Spacer(Modifier.weight(1f))
        if (right.isNotBlank()) Text(right, fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = tint, maxLines = 1)
    }
    Box(Modifier.fillMaxWidth().height(2.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(tint, tint.copy(alpha = 0f)))))
}

/** A small head inside a page: the tint's dot and a few letters. */
@Composable
private fun SubHead(title: String, tint: Color, right: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
        Spacer(Modifier.width(8.dp))
        Text(title, fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 2.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
        if (right.isNotBlank()) Text(right, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.sp, color = JarvisColors.TextFaint)
    }
}

/** "FREE TILL 17:40": the stretch he is in, as a chip in the page's colour. */
@Composable
private fun FreeChip(text: String, tint: Color) {
    Row(
        Modifier.padding(top = 12.dp).clip(RoundedCornerShape(14.dp)).background(tint.copy(alpha = 0.14f)).border(1.dp, tint.copy(alpha = 0.5f), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(tint))
        Spacer(Modifier.width(8.dp))
        Text(text.uppercase(), fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = tint)
    }
}

@Composable
private fun TodayPage(state: HomeUiState, systems: List<SystemItem>, actions: HomeActions) {
    val waiting = needs(state, systems)
    val far = java.time.ZonedDateTime.now().plusYears(10)
    // The day and the suggested uses of its free time, in time order; tasks with no time after.
    val rows = (state.today + state.suggestions).sortedBy { it.at ?: far }
    PageHead("TODAY", PageTint.Today, right = state.kicker.substringBefore(" · "), count = state.suggestions.size)
    if (state.freeLine.isNotBlank()) FreeChip(state.freeLine, PageTint.Body)
    waiting.pressing.forEach { alert -> AlertRow(alert, onAnswer = { actions.answer(alert, it) }) { actions.dismiss(alert) } }
    Spacer(Modifier.height(8.dp))
    if (rows.isEmpty()) Faint("Nothing left today — the evening is yours.")
    rows.forEachIndexed { i, row -> TimelineRow(row, last = i == rows.lastIndex, onTick = actions.tick, gym = actions.gym, onHold = actions.hold, onMaybe = actions.maybe) }
    if (state.coursework.isNotEmpty()) {
        SubHead("COURSEWORK", PageTint.Week, right = "${state.coursework.size}")
        state.coursework.forEachIndexed { i, row -> TimelineRow(row, last = i == state.coursework.lastIndex, onTick = actions.tick, gym = actions.gym, onHold = actions.hold, onMaybe = actions.maybe) }
    }
    val coming = state.tomorrow + state.ahead
    if (coming.isNotEmpty()) {
        SubHead("NEXT", PageTint.Today, right = state.tomorrowNote.uppercase())
        coming.take(6).forEach { CompactRow(it) }
    }
}

@Composable
private fun InboxPage(state: HomeUiState, systems: List<SystemItem>, actions: HomeActions) {
    val waiting = needs(state, systems)
    val maybes = state.today.filter { it.tentative }
    val asks = state.heard.filter { it.kind == "ASK" || it.kind == "TASK" }
    PageHead("INBOX", PageTint.Inbox, right = "${state.heard.size} READ TODAY", count = waiting.decisions.size + maybes.size + asks.size)
    if (waiting.decisions.isEmpty() && maybes.isEmpty() && waiting.hunches.isEmpty() && asks.isEmpty()) {
        Spacer(Modifier.height(10.dp))
        Faint("Nothing in the groups needs you.")
    }
    if (waiting.decisions.isNotEmpty()) {
        SubHead("DECIDE", PageTint.Inbox)
        waiting.decisions.forEach { alert -> AlertRow(alert, onAnswer = { actions.answer(alert, it) }) { actions.dismiss(alert) } }
    }
    if (maybes.isNotEmpty()) {
        SubHead("EVENTS TO ADD", PageTint.Inbox)
        maybes.forEachIndexed { i, row -> TimelineRow(row, last = i == maybes.lastIndex, onTick = actions.tick, gym = actions.gym, onHold = actions.hold, onMaybe = actions.maybe) }
    }
    if (asks.isNotEmpty()) {
        SubHead("FOR YOU", PageTint.Inbox, right = "${asks.size}")
        asks.forEach { HeardRow(it) }
    }
    if (waiting.hunches.isNotEmpty()) {
        SubHead("NOTICED", PageTint.Inbox)
        waiting.hunches.forEach { alert -> AlertRow(alert, onAnswer = { actions.answer(alert, it) }) { actions.dismiss(alert) } }
    }
    if (waiting.systems.isNotEmpty()) SystemsCard(waiting.systems, onFix = actions.fix)
    val rest = state.heard.filterNot { it in asks }
    if (rest.isNotEmpty()) {
        SubHead("READ IN THE GROUPS", PageTint.Inbox, right = "${rest.size}")
        rest.forEach { HeardRow(it) }
    }
}

@Composable
private fun BodyPage(state: HomeUiState, actions: HomeActions) {
    val b = state.body
    PageHead("BODY", PageTint.Body, right = if (b.watchLinked) "WATCH LINKED" else "WATCH NOT LINKED")
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("STEPS", b.steps?.let { "%,d".format(it) } ?: "—", b.stepsSplit.ifBlank { "of %,d".format(b.stepsGoal) }, PageTint.Body, Modifier.weight(1f).fillMaxHeight(), progress = b.steps?.let { it.toFloat() / b.stepsGoal })
        StatTile("PULSE", b.heartRate?.let { "♥ $it" } ?: "—", listOf(b.heartAge, b.heartDay, b.resting).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "tap to measure" }, Color(0xFFFF5C7A), Modifier.weight(1f).fillMaxHeight(), onClick = actions.pulse)
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("SLEPT", b.slept.ifBlank { "—" }, b.sleptLine.ifBlank { b.tonight.takeIf { it.isNotBlank() }?.let { "tonight $it" } ?: "no night read yet" }, PageTint.Week, Modifier.weight(1f).fillMaxHeight())
        StatTile(
            "WATCH", b.watchBattery?.let { "$it%" } ?: if (b.watchLinked) "ON" else "OFF",
            if (b.watchLinked) "linked · tap to buzz" else listOf(b.watchSeen, "tap to relink").filter { it.isNotBlank() }.joinToString(" · "),
            PageTint.Inbox, Modifier.weight(1f).fillMaxHeight(), progress = b.watchBattery?.let { it / 100f }, onClick = actions.findWatch,
        )
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile("PHONE", b.phoneBattery?.let { "$it%${if (b.charging) "+" else ""}" } ?: "—", b.screen.takeIf { it.isNotBlank() }?.let { "screen $it today" } ?: "", PageTint.Today, Modifier.weight(1f).fillMaxHeight(), progress = b.phoneBattery?.let { it / 100f })
        StatTile("OUTSIDE", b.temp.ifBlank { "—" }, listOf(b.sky, b.place).filter { it.isNotBlank() }.joinToString(" · "), JarvisColors.Warn, Modifier.weight(1f).fillMaxHeight())
    }
    if (state.readings.isNotEmpty()) {
        SubHead("READINGS", PageTint.Body)
        state.readings.forEach { ReadingRow(it) }
    }
}

/** One number, big, in its colour: what it is, the number, a line under it, and a bar when it has a goal. */
@Composable
private fun StatTile(label: String, value: String, sub: String, tint: Color, modifier: Modifier, progress: Float? = null, onClick: (() -> Unit)? = null) {
    Column(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(JarvisColors.Surface.copy(alpha = 0.92f))
            .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(label, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = tint)
        Text(value, fontSize = 28.sp, lineHeight = 34.sp, fontFamily = JarvisType.Data, color = JarvisColors.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (progress != null) {
            Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Surface3)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(tint))
            }
        }
        if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = JarvisColors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
    }
}

@Composable
private fun WeekPage(state: HomeUiState) {
    PageHead("WEEK", PageTint.Week, right = "MONEY · CLASSES")
    state.money?.let { m ->
        SubHead("MONEY", PageTint.Week)
        MoneyDetail(m, state.moneyDayLine, state.moneyWeekLine, state.moneyRunwayLine)
    }
    if (state.weekAhead.any { it.classes.isNotEmpty() }) {
        SubHead("THIS WEEK", PageTint.Week, right = "EXPECTED")
        state.weekAhead.filter { it.classes.isNotEmpty() }.forEach { WeekDayRow(it) }
    }
    if (state.predictions.isNotEmpty()) {
        SubHead("PREDICTED", PageTint.Week)
        state.predictions.forEach { ReadingRow(it) }
    }
    if (state.costs.isNotEmpty()) {
        // The card says its own name ("WHAT IT'S COSTING"); a heading above it said it twice (2026-10-12, emulator).
        Spacer(Modifier.height(12.dp))
        CostsLine(state.costs, open = true) {}
    }
    state.week?.let { w ->
        SubHead("LAST WEEK", PageTint.Week)
        Text(w.headline, fontSize = 14.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 4.dp))
        w.lines.take(4).forEach { Faint(it) }
    }
}

/** The edit sheet's actions, on the one view model. */
fun editActions(vm: HomeViewModel): EditActions =
    EditActions(
        saveReminder = { row, title, date, time -> vm.editReminder(row, title, date, time) },
        deleteReminder = { vm.removeReminder(it) },
        moveBlock = { row, time -> vm.moveBlock(row, time) },
        notToday = { vm.blockNotToday(it) },
        done = { vm.completeTask(it.taskId ?: it.id) },
        notDoing = { row, reason -> vm.skipTask(row.taskId ?: row.id, reason) },
        remindAt = { row, time -> vm.remindTask(row, time) },
        deleteTask = { vm.deleteTask(it) },
        checklist = { vm.checklist(it) },
        tickItem = { row, i -> vm.tickItem(row, i) },
        addItem = { row, text -> vm.addItem(row, text) },
        saveTask = { row, title, date, time, notes -> vm.editTask(row, title, date, time, notes) },
        taskDue = { vm.taskDue(it) },
        taskNotes = { vm.taskNotes(it) },
    )
