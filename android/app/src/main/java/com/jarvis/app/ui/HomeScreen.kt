package com.jarvis.app.ui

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.ExerciseLine
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.data.remote.ImportantMessageDto
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.sensors.Pace
import com.jarvis.app.ui.theme.JarvisColors
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * The one screen (v5), top to bottom: the next thing as a card, the alerts,
 * today as a timeline, tomorrow, what is ahead, the money, the messages, and
 * one line about what Jarvis did. The capture bar sits under it, fixed,
 * owned by the activity.
 *
 * What it leaves out is the point. Background things — the class alarms the
 * Dell arms, the checks Jarvis runs every quarter hour, Friday's timetable —
 * stay in the background. The screen answers three questions and stops:
 * what now, what tomorrow, what is due.
 *
 * One type system: serif once, for the next thing; sans for everything else
 * at three sizes (14.5 body, 12.5 meta, 11.5 kickers); monospace only for
 * numbers that line up. One accent — coral — for the mark, whatever is live,
 * and the save button. Green, amber and red say only good, watch, over.
 */
@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onCapture: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(app.container) } })
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) {
        vm.load()
        while (true) {
            delay(30_000)
            vm.tick(ZonedDateTime.now())
        }
    }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) vm.load() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            delay(2200)
            vm.clearToast()
        }
    }

    // A long press on a reminder asks once, then takes it back.
    var removing by remember { mutableStateOf<Row?>(null) }
    removing?.let { row ->
        AlertDialog(
            onDismissRequest = { removing = null },
            containerColor = JarvisColors.Surface2,
            titleContentColor = JarvisColors.Text,
            textContentColor = JarvisColors.TextMuted,
            title = { Text("Remove this reminder?", fontFamily = FontFamily.Serif, fontSize = 20.sp) },
            text = { Text("“${row.title}” at ${row.time} won't ring.", fontSize = 14.sp, lineHeight = 20.sp) },
            confirmButton = { TextButton(onClick = { vm.removeReminder(row); removing = null }) { Text("Remove", color = JarvisColors.Accent) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep", color = JarvisColors.TextMuted) } },
        )
    }

    // A long press on a task asks why, in one tap, and keeps the answer.
    var skipping by remember { mutableStateOf<Row?>(null) }
    skipping?.let { row ->
        AlertDialog(
            onDismissRequest = { skipping = null },
            containerColor = JarvisColors.Surface2,
            titleContentColor = JarvisColors.Text,
            textContentColor = JarvisColors.TextMuted,
            title = { Text("Not doing “${row.title}”?", fontFamily = FontFamily.Serif, fontSize = 20.sp) },
            text = {
                Column {
                    Text("Say why — it is kept, not judged.", fontSize = 13.sp, color = JarvisColors.TextMuted)
                    Spacer(Modifier.height(10.dp))
                    SKIP_REASONS.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pair.forEach { reason -> ReasonChip(reason) { vm.skipTask(row.taskId ?: row.id, reason); skipping = null } }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { skipping = null }) { Text("Keep it", color = JarvisColors.TextMuted) } },
        )
    }

    val gym = GymActions(onDone = { vm.gymMark(it, done = true) }, onSkip = { vm.gymMark(it, done = false) }, onUndo = vm::gymUndo)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            TopMark(onOpenSettings)
            StatusStrip(state)

            // THE NOW — the command centre: the current focus, dominant. When
            // nothing is live, a calm "clear" frame with what Jarvis reads.
            state.nextUp?.let { HeroCard(it, onAnswer = vm::answerClass) }
                ?: ClearFrame(state)
            state.newPlace?.let { NewPlaceCard(it, onName = { place -> vm.namePlace(it.ssid, place) }, onDecline = { vm.declinePlace(it.ssid) }) }
            state.alerts.forEach { alert -> AlertCard(alert, onAnswer = { vm.answer(alert, it) }) { vm.dismiss(alert) } }

            // TODAY — the one full timeline, the day itself.
            SectionHeader("TODAY")
            if (state.todayNote.isNotBlank()) Muted(state.todayNote)
            if (state.today.isEmpty() && state.todayNote.isBlank()) Muted("Nothing left today.")
            Timeline(state.today, onTick = vm::completeTask, gym = gym, onHold = { row -> if (row.reminderId != null) removing = row else if (row.taskId != null) skipping = row })

            // COMING UP — tomorrow and the near deadlines, compact, one glance
            // (replaces the two stacked timelines that made this a wall).
            ComingUp(state.tomorrow, state.tomorrowNote, state.ahead, state.aheadMore)

            // TELEMETRY — money and messages, secondary, tucked under the plan.
            state.money?.let { MoneyBlock(it, state.moneyDayLine, state.moneyWeekLine) }

            if (state.messages.isNotEmpty()) {
                SectionHeader("MESSAGES")
                state.messages.forEachIndexed { index, message ->
                    MessageRow(message, last = index == state.messages.lastIndex) { message.suggestedCapture?.let(onCapture) }
                }
            }

            if (state.jarvisLine.isNotBlank() || state.needsToken || state.serverMissing.isNotEmpty() || state.status.pendingWrites > 0) {
                SectionHeader("JARVIS")
                if (state.jarvisLine.isNotBlank()) {
                    Text(state.jarvisLine, fontSize = 13.sp, lineHeight = 20.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 10.dp))
                }
                when {
                    state.needsToken -> Note("Not connected to the Dell yet — set its address and token behind the gear. Jarvis still runs here.", JarvisColors.Warn)
                    state.serverMissing.isNotEmpty() -> Note(ServerFeatures.describe(state.serverMissing), JarvisColors.Warn)
                    state.status.pendingWrites > 0 -> Note("${state.status.pendingWrites} thing(s) waiting to reach the Dell — they will, when it is back.", JarvisColors.TextFaint)
                }
            }
            Spacer(Modifier.height(28.dp))
        }

        state.toast?.let { message ->
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                Text(
                    message,
                    fontSize = 13.5.sp,
                    color = JarvisColors.Text,
                    modifier =
                        Modifier.clip(RoundedCornerShape(11.dp))
                            .background(JarvisColors.Surface3)
                            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(11.dp))
                            .padding(horizontal = 15.dp, vertical = 9.dp),
                )
            }
        }
    }
}

// --- the top ----------------------------------------------------------------------------

@Composable
private fun TopMark(onOpenSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(JarvisColors.Accent))
        Spacer(Modifier.width(9.dp))
        Text("JARVIS", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 3.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
        Box(Modifier.size(32.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
            Icon(JarvisIcons.Settings, contentDescription = "Settings", tint = JarvisColors.TextFaint, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * The status readout under the mark: day, time, place and state on the left,
 * power and link on the right, framed like an instrument line. A HUD, not
 * decoration — every glyph is a live signal, monospace so it never jitters.
 */
@Composable
private fun StatusStrip(state: HomeUiState) {
    val link = state.status.reachability
    val (linkLabel, linkTint) =
        when {
            state.needsToken -> "NO LINK" to JarvisColors.TextFaint
            link == Reachability.ONLINE -> "LINK" to JarvisColors.Ok
            link == Reachability.DEGRADED -> "LOCAL" to JarvisColors.Warn
            else -> "OFFLINE" to JarvisColors.TextFaint
        }
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(6.dp))
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(linkTint))
        Spacer(Modifier.width(8.dp))
        Text(
            state.kicker.replace(" · ", "  ·  "),
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.5.sp,
            color = JarvisColors.TextMuted,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        state.battery?.let { b ->
            val tint = if (b.charging) JarvisColors.Ok else if (b.pct <= 20) JarvisColors.Danger else JarvisColors.TextMuted
            Text("${b.pct}%${if (b.charging) "▴" else "▾"}", fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = tint)
            Spacer(Modifier.width(8.dp))
        }
        if (state.status.pendingWrites > 0) {
            Text("⇅${state.status.pendingWrites}", fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = JarvisColors.TextFaint)
            Spacer(Modifier.width(8.dp))
        }
        Text(linkLabel, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp, color = linkTint)
    }
}

/** Corner brackets, drawn just inside the bounds — the HUD signifier, static, thin. */
private fun Modifier.hudCorners(color: Color, len: Dp = 13.dp, stroke: Dp = 1.5.dp): Modifier =
    this.drawBehind {
        val l = len.toPx()
        val s = stroke.toPx()
        val w = size.width
        val h = size.height
        val i = s / 2
        // top-left
        drawLine(color, Offset(i, i), Offset(l, i), s)
        drawLine(color, Offset(i, i), Offset(i, l), s)
        // top-right
        drawLine(color, Offset(w - i, i), Offset(w - l, i), s)
        drawLine(color, Offset(w - i, i), Offset(w - i, l), s)
        // bottom-left
        drawLine(color, Offset(i, h - i), Offset(l, h - i), s)
        drawLine(color, Offset(i, h - i), Offset(i, h - l), s)
        // bottom-right
        drawLine(color, Offset(w - i, h - i), Offset(w - l, h - i), s)
        drawLine(color, Offset(w - i, h - i), Offset(w - i, h - l), s)
    }

/**
 * The next thing, as a card: a label and a countdown on one line, the title
 * in serif, where and when under it, and the consequence. Coral only while
 * it is live.
 */
@Composable
private fun HeroCard(next: NextUp, onAnswer: (InterventionAction) -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    val edge = if (next.live) JarvisColors.Accent.copy(alpha = 0.45f) else JarvisColors.Hairline
    val bracket = if (next.live) JarvisColors.Accent else JarvisColors.Accent.copy(alpha = 0.5f)
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 12.dp, bottom = 8.dp)
            .clip(shape)
            .background(JarvisColors.Surface2)
            .border(1.dp, edge, shape)
            .hudCorners(bracket)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (next.live) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(JarvisColors.Accent))
                Spacer(Modifier.width(7.dp))
            }
            Text(
                next.label,
                fontSize = 11.sp,
                letterSpacing = 1.6.sp,
                fontWeight = FontWeight.Medium,
                color = if (next.live) JarvisColors.Accent else JarvisColors.TextFaint,
                modifier = Modifier.weight(1f),
            )
            if (next.whenText.isNotBlank()) {
                Text(next.whenText, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = if (next.live) JarvisColors.Accent else JarvisColors.TextMuted)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(next.title, fontFamily = FontFamily.Serif, fontSize = 28.sp, lineHeight = 33.sp, color = JarvisColors.Text)
        if (next.meta.isNotBlank()) {
            Text(next.meta, fontSize = 13.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 4.dp))
        }
        if (next.consequence.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(next.consequence, fontSize = 13.5.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted)
        }
        if (next.actions.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                next.actions.forEach { action -> ActionButton(action.label, accent = action == InterventionAction.GOING) { onAnswer(action) } }
            }
        }
    }
}

/** The NOW frame when nothing is live: the same instrument frame, calm. */
@Composable
private fun ClearFrame(state: HomeUiState) {
    val shape = RoundedCornerShape(4.dp)
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 12.dp, bottom = 8.dp)
            .clip(shape)
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, shape)
            .hudCorners(JarvisColors.Accent.copy(alpha = 0.5f))
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Text("NOW", fontSize = 11.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.Medium, color = JarvisColors.TextFaint)
        Spacer(Modifier.height(10.dp))
        Text("You're clear", fontFamily = FontFamily.Serif, fontSize = 26.sp, color = JarvisColors.Text)
        Text(
            state.readLine.ifBlank { "Nothing scheduled right now." },
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = JarvisColors.TextMuted,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Tomorrow and the near deadlines in one glance — compact rows, not a second timeline. */
@Composable
private fun ComingUp(tomorrow: List<Row>, tomorrowNote: String, ahead: List<Row>, aheadMore: Int) {
    SectionHeader("COMING UP", trailing = tomorrowNote)
    val rows = tomorrow + ahead
    if (rows.isEmpty()) {
        Muted("Nothing set — a free day.")
        return
    }
    rows.take(7).forEach { CompactRow(it) }
    if (aheadMore > 0) Muted("+$aheadMore more in the next two weeks")
}

@Composable
private fun CompactRow(r: Row) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.time.ifBlank { "—" }, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = JarvisColors.TextFaint, modifier = Modifier.width(54.dp))
        Text(
            r.title,
            fontSize = 14.sp,
            color = JarvisColors.TextMuted,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (r.pill.isNotBlank()) {
            Text(r.pill.uppercase(), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 0.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** One of the answers: "I'm going" in coral, the rest quiet. */
@Composable
private fun ActionButton(label: String, accent: Boolean, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = if (accent) JarvisColors.OnAccent else JarvisColors.Text,
        modifier =
            Modifier.clip(RoundedCornerShape(20.dp))
                .background(if (accent) JarvisColors.Accent else JarvisColors.Surface3)
                .clickable { onClick() }
                .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/**
 * A Wi-Fi the phone has been on for a while and cannot name (§2): one tap
 * makes it a place — and the spot it was seen at, when there was a fix.
 */
@Composable
private fun NewPlaceCard(place: NewPlace, onName: (String) -> Unit, onDecline: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 4.dp, bottom = 6.dp)
            .clip(shape)
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text("New place", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
        Text(
            "On “${place.ssid}” for ${place.minutes} min" + (if (place.hasFix) ", and Jarvis knows where." else ".") + " This is…",
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = JarvisColors.TextMuted,
            modifier = Modifier.padding(top = 2.dp),
        )
        PLACE_NAMES.chunked(4).forEach { rowNames ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rowNames.forEach { name -> ReasonChip(name.replace('_', ' ').lowercase()) { onName(name) } }
            }
        }
        Text("Not a place", fontSize = 12.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 10.dp).clickable { onDecline() })
    }
}

@Composable
private fun ReasonChip(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 12.5.sp,
        color = JarvisColors.Text,
        modifier =
            Modifier.clip(RoundedCornerShape(20.dp))
                .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(20.dp))
                .clickable { onClick() }
                .padding(horizontal = 11.dp, vertical = 5.dp),
    )
}

private val PLACE_NAMES = listOf("HOME", "HOSTEL", "CAMPUS", "LIBRARY", "GYM", "TOWN", "LECTURE_HALL")
private val SKIP_REASONS = listOf("forgot", "busy", "too tired", "already done", "couldn't", "didn't want to")

@Composable
private fun AlertCard(alert: Alert, onAnswer: (InterventionAction) -> Unit = {}, onDismiss: () -> Unit) {
    // Instrument row: a coral/amber signal bar on the left, tight, framed — not a card.
    val tint = if (alert.warn) JarvisColors.Warn else if (alert.intervention) JarvisColors.Accent else JarvisColors.Danger
    Column(
        Modifier.fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(JarvisColors.Surface)
            .drawBehind { drawRect(tint, size = androidx.compose.ui.geometry.Size(2.5.dp.toPx(), size.height)) }
            .padding(start = 14.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(alert.title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text, lineHeight = 18.sp)
                if (alert.detail.isNotBlank()) {
                    Text(alert.detail, fontSize = 12.sp, lineHeight = 16.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 3.dp))
                }
            }
            Text("✕", fontSize = 14.sp, color = JarvisColors.TextFaint, modifier = Modifier.clickable { onDismiss() }.padding(start = 12.dp))
        }
        if (alert.actions.isNotEmpty()) {
            Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                alert.actions.forEach { action -> ActionButton(action.label, accent = action in setOf(InterventionAction.GOING, InterventionAction.ACCEPT, InterventionAction.ADJUST)) { onAnswer(action) } }
            }
        }
    }
}

// --- sections ---------------------------------------------------------------------------

/** "TODAY ————", or "TOMORROW ———— up at 05:45" when the section has one thing to add. */
@Composable
private fun SectionHeader(title: String, trailing: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 2.2.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
        if (trailing.isNotBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(trailing, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = JarvisColors.TextFaint)
        }
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
}

@Composable
private fun Note(text: String, tint: Color) {
    Text(text, fontSize = 12.5.sp, lineHeight = 18.sp, color = tint, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Hairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(JarvisColors.HairlineSoft))
}

// --- the timeline -----------------------------------------------------------------------

private val TIME_COLUMN = 46.dp
private val SPINE_COLUMN = 22.dp
private val DOT_Y = 21.dp

/**
 * Rows on one spine: the time in the margin, a dot on a line, the thing.
 * A filled dot is a commitment, a hollow one the routine, coral one live;
 * a task has a box instead, because it is his to tick.
 */
/** What the gym rows can do: Done / Skip on an exercise, and untick. */
data class GymActions(val onDone: (Int) -> Unit, val onSkip: (Int) -> Unit, val onUndo: (Int) -> Unit)

@Composable
private fun Timeline(rows: List<Row>, onTick: (String) -> Unit, gym: GymActions, onHold: (Row) -> Unit) {
    rows.forEachIndexed { index, row ->
        TimelineRow(row, first = index == 0, last = index == rows.lastIndex, onTick = onTick, gym = gym, onHold = onHold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimelineRow(row: Row, first: Boolean, last: Boolean, onTick: (String) -> Unit, gym: GymActions, onHold: (Row) -> Unit) {
    val hasChecklist = row.exercises.isNotEmpty()
    val allDone = hasChecklist && row.exercises.all { it.done || it.skipped }
    // The gym opens itself while he is there; otherwise it opens on a tap.
    var expanded by remember(row.id) { mutableStateOf(row.live && hasChecklist && !allDone) }
    val tap =
        when {
            hasChecklist -> Modifier.clickable { expanded = !expanded }
            // A task ticks on a tap; a hold asks why not.
            !row.fixed -> Modifier.combinedClickable(onClick = { onTick(row.id) }, onLongClick = { onHold(row) })
            // A reminder is his to take back: hold it.
            row.reminderId != null -> Modifier.combinedClickable(onClick = {}, onLongClick = { onHold(row) })
            else -> Modifier
        }
    // HUD readout: a mono time column, a single state glyph, the thing. No spine.
    Column(Modifier.fillMaxWidth().then(tap).padding(vertical = 7.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                row.time.ifBlank { "·" },
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = if (row.live) JarvisColors.Accent else JarvisColors.TextFaint,
                modifier = Modifier.width(TIME_COLUMN).padding(top = 2.dp),
            )
            Box(Modifier.width(20.dp).padding(top = 2.dp), contentAlignment = Alignment.TopStart) {
                when {
                    !row.fixed && !hasChecklist ->
                        Box(Modifier.size(16.dp).clip(RoundedCornerShape(4.dp)).border(1.5.dp, JarvisColors.Hairline, RoundedCornerShape(4.dp)))
                    row.live -> Box(Modifier.padding(top = 3.dp).size(7.dp).clip(CircleShape).background(JarvisColors.Accent))
                    allDone -> Icon(JarvisIcons.Check, contentDescription = null, tint = JarvisColors.Ok, modifier = Modifier.size(15.dp))
                    else -> Box(Modifier.padding(top = 5.dp).size(5.dp).clip(CircleShape).background(if (row.routine) JarvisColors.TextFaint else JarvisColors.TextMuted))
                }
            }
            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.title,
                        fontSize = 14.5.sp,
                        color = if (allDone) JarvisColors.TextMuted else JarvisColors.Text,
                        modifier = Modifier.weight(1f),
                    )
                    if (hasChecklist) {
                        Text(row.progress, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = if (allDone) JarvisColors.Ok else JarvisColors.TextFaint)
                        Icon(
                            JarvisIcons.ChevronRight,
                            contentDescription = if (expanded) "Collapse" else "Expand",
                            tint = JarvisColors.TextFaint,
                            modifier = Modifier.padding(start = 4.dp).size(16.dp).rotate(if (expanded) 90f else 0f),
                        )
                    } else if (row.pill.isNotBlank()) {
                        Text(row.pill.uppercase(), fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, letterSpacing = 0.8.sp, color = if (row.pill == "due") JarvisColors.Danger else JarvisColors.TextFaint)
                    }
                }
                if (row.meta.isNotBlank()) {
                    Text(row.meta, fontSize = 12.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 1.dp))
                }
                if (hasChecklist && expanded) {
                    Spacer(Modifier.height(6.dp))
                    row.exercises.forEach { line -> ExerciseRow(line, onTap = { if (line.done) gym.onUndo(line.index) else gym.onDone(line.index) }) }
                    val current = row.exercises.firstOrNull { it.current }
                    if (current != null) {
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ActionButton("Done", accent = true) { gym.onDone(current.index) }
                            ActionButton("Skip", accent = false) { gym.onSkip(current.index) }
                            Text(current.name, fontSize = 12.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(start = 4.dp))
                        }
                    } else if (allDone) {
                        Text("Workout done.", fontSize = 12.5.sp, color = JarvisColors.Ok, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

/** One exercise: the box fills green when done, greys when skipped; the current one is named in coral. */
@Composable
private fun ExerciseRow(line: ExerciseLine, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onTap() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .then(
                    when {
                        line.done -> Modifier.background(JarvisColors.Ok)
                        line.skipped -> Modifier.background(JarvisColors.Surface3)
                        else -> Modifier.border(1.5.dp, if (line.current) JarvisColors.Accent else JarvisColors.Hairline, RoundedCornerShape(5.dp))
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
        Text(
            if (line.skipped) "skipped" else line.target,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = if (line.current) JarvisColors.Accent else JarvisColors.TextFaint,
        )
    }
}

/** The line and the dot. The line starts at the first dot and stops at the last. */
@Composable
private fun Spine(first: Boolean, last: Boolean, tint: Color, hollow: Boolean, box: Boolean) {
    val line = JarvisColors.Hairline
    Canvas(Modifier.width(SPINE_COLUMN).fillMaxHeight()) {
        val cx = size.width / 2
        val dotY = DOT_Y.toPx()
        val top = if (first) dotY else 0f
        val bottom = if (last) dotY else size.height
        if (bottom > top) drawLine(line, Offset(cx, top), Offset(cx, bottom), strokeWidth = 1.dp.toPx())
        if (box) {
            val side = 15.dp.toPx()
            drawRoundRect(
                color = line,
                topLeft = Offset(cx - side / 2, dotY - side / 2),
                size = Size(side, side),
                cornerRadius = CornerRadius(4.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx()),
            )
            // Paint over the line inside the box so it reads as a box, not a bead.
            drawRoundRect(
                color = JarvisColors.Background,
                topLeft = Offset(cx - side / 2 + 1.5.dp.toPx(), dotY - side / 2 + 1.5.dp.toPx()),
                size = Size(side - 3.dp.toPx(), side - 3.dp.toPx()),
                cornerRadius = CornerRadius(3.dp.toPx()),
            )
        } else if (hollow) {
            drawCircle(JarvisColors.Background, radius = 4.5.dp.toPx(), center = Offset(cx, dotY))
            drawCircle(tint, radius = 4.dp.toPx(), center = Offset(cx, dotY), style = Stroke(width = 1.5.dp.toPx()))
        } else {
            if (tint == JarvisColors.Accent) drawCircle(JarvisColors.Glow, radius = 8.dp.toPx(), center = Offset(cx, dotY))
            drawCircle(JarvisColors.Background, radius = 5.5.dp.toPx(), center = Offset(cx, dotY))
            drawCircle(tint, radius = 4.dp.toPx(), center = Offset(cx, dotY))
        }
    }
}

@Composable
private fun Pill(text: String, tint: Color) {
    Text(
        text,
        fontSize = 11.sp,
        color = tint,
        modifier = Modifier.border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(20.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

// --- money ------------------------------------------------------------------------------

/**
 * Money, as the position and two budget lines. The bar is the pace: green
 * inside the budget, amber when on course to overstep it, red once over.
 * Large one-offs — fees, a Sacco withdrawal — are named and kept out of the
 * bars, because a KSh 19,000 paybill is not "today's spending".
 */
@Composable
private fun MoneyBlock(money: MoneySummary, dayLine: String, weekLine: String) {
    SectionHeader("MONEY")
    val have = money.position.effectiveKes
    val fuliza = money.position.fulizaOutstandingKes
    val positionLine =
        when {
            have == null -> "No M-Pesa message read yet."
            fuliza > 0 -> "${Money.format(maxOf(money.position.balanceKes ?: 0.0, 0.0))} · Fuliza ${Money.format(fuliza)} owed" + (money.position.fulizaDue?.let { " by $it" } ?: "")
            else -> "${Money.format(have)} on M-Pesa"
        }
    val low = have != null && have < 200
    Text(positionLine, fontSize = 14.5.sp, color = if (low) JarvisColors.Warn else JarvisColors.Text, modifier = Modifier.padding(top = 10.dp))
    BudgetLine("Today", money.today, dayLine)
    BudgetLine("This week", money.week, weekLine)
    if (money.oneOffs.isNotEmpty()) {
        Text(
            "One-offs, not counted: " + money.oneOffs.take(2).joinToString(" · ") { (kind, who, amount) -> "${Money.format(amount)} ${who ?: kind}" },
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    val top = money.byKindThisWeek.entries.take(3)
    if (top.isNotEmpty()) {
        Text(
            top.joinToString(" · ") { "${it.key} ${"%,.0f".format(it.value)}" },
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun BudgetLine(label: String, pace: Pace, band: String) {
    val tint =
        when {
            pace.over -> JarvisColors.Danger
            pace.onCourseToOverstep -> JarvisColors.Warn
            else -> JarvisColors.Ok
        }
    val fill = pace.ratio.coerceIn(0.0, 1.0).toFloat()
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
            Text(
                "${Money.format(pace.spentKes)} / ${Money.format(pace.budgetKes)} · ${(pace.ratio * 100).toInt()}% used",
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace,
                color = if (pace.over) JarvisColors.Danger else JarvisColors.TextMuted,
            )
        }
        Box(Modifier.fillMaxWidth().padding(top = 5.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Surface3)) {
            if (fill > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(tint))
        }
        if (band.isNotBlank()) {
            Text(band, fontSize = 11.5.sp, color = if (pace.over) JarvisColors.Danger else JarvisColors.Warn, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

// --- messages ---------------------------------------------------------------------------

/** A message worth a line; a tap types its deadline into the capture bar. */
@Composable
private fun MessageRow(message: ImportantMessageDto, last: Boolean, onTap: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = message.suggestedCapture != null) { onTap() }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    listOfNotNull(message.group, message.sender.takeIf { it.isNotBlank() && it != message.group }).joinToString(" · "),
                    fontSize = 12.5.sp,
                    color = JarvisColors.TextFaint,
                )
                Text(message.text.take(140), fontSize = 14.sp, lineHeight = 19.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 2.dp))
                message.suggestedCapture?.let { Text("＋ $it", fontSize = 12.5.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        if (!last) Hairline()
    }
}
