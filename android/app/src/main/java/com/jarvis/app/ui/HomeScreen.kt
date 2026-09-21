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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ImportantMessageDto
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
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

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            TopMark(onOpenSettings)
            Kicker(state)
            state.nextUp?.let { HeroCard(it) }
            state.alerts.forEach { alert -> AlertCard(alert) { vm.dismiss(alert) } }

            SectionHeader("TODAY")
            if (state.today.isEmpty()) Muted("That's today. Tomorrow is below.")
            Timeline(state.today, onTick = vm::completeTask, onToggle = vm::toggleExercise, onHold = { removing = it })

            SectionHeader("TOMORROW", trailing = state.tomorrowNote)
            if (state.tomorrow.isEmpty()) Muted("A free day.")
            Timeline(state.tomorrow, onTick = {}, onToggle = { _, _ -> }, onHold = { removing = it })

            SectionHeader("AHEAD")
            if (state.ahead.isEmpty()) Muted("No deadlines in the next two weeks — tell Jarvis one below.")
            Timeline(state.ahead, onTick = {}, onToggle = { _, _ -> }, onHold = { removing = it })

            state.money?.let { MoneyBlock(it) }

            if (state.messages.isNotEmpty()) {
                SectionHeader("MESSAGES")
                state.messages.forEachIndexed { index, message ->
                    MessageRow(message, last = index == state.messages.lastIndex) { message.suggestedCapture?.let(onCapture) }
                }
            }

            SectionHeader("JARVIS")
            Text(state.jarvisLine, fontSize = 13.sp, lineHeight = 20.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 10.dp))
            when {
                state.needsToken -> Note("Not connected to the Dell yet — set its address and token behind the gear. Jarvis still runs here.", JarvisColors.Warn)
                state.serverMissing.isNotEmpty() -> Note(ServerFeatures.describe(state.serverMissing), JarvisColors.Warn)
                state.status.pendingWrites > 0 -> Note("${state.status.pendingWrites} thing(s) waiting to reach the Dell — they will, when it is back.", JarvisColors.TextFaint)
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

/** "SUNDAY · 10:26 · HOSTEL" on the left, the battery on the right. */
@Composable
private fun Kicker(state: HomeUiState) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(state.kicker, fontSize = 12.sp, letterSpacing = 0.7.sp, color = JarvisColors.TextFaint, modifier = Modifier.weight(1f))
        state.battery?.let { b ->
            val tint = if (b.charging) JarvisColors.Ok else if (b.pct <= 20) JarvisColors.Danger else JarvisColors.TextFaint
            Text("${b.pct}%" + if (b.charging) " ⚡" else "", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = tint)
        }
    }
}

/**
 * The next thing, as a card: a label and a countdown on one line, the title
 * in serif, where and when under it, and the consequence. Coral only while
 * it is live.
 */
@Composable
private fun HeroCard(next: NextUp) {
    val shape = RoundedCornerShape(18.dp)
    val edge = if (next.live) JarvisColors.Accent.copy(alpha = 0.45f) else JarvisColors.Hairline
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 12.dp, bottom = 8.dp)
            .clip(shape)
            .background(JarvisColors.Surface2)
            .border(1.dp, edge, shape)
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
    }
}

@Composable
private fun AlertCard(alert: Alert, onDismiss: () -> Unit) {
    val tint = if (alert.warn) JarvisColors.Warn else JarvisColors.Danger
    Row(
        Modifier.fillMaxWidth()
            .padding(top = 4.dp, bottom = 6.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(tint.copy(alpha = 0.07f))
            .border(1.dp, tint.copy(alpha = 0.38f), RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(alert.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
            if (alert.detail.isNotBlank()) {
                Text(alert.detail, fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Text("✕", fontSize = 15.sp, color = JarvisColors.TextFaint, modifier = Modifier.clickable { onDismiss() }.padding(start = 10.dp, end = 2.dp))
    }
}

// --- sections ---------------------------------------------------------------------------

/** "TODAY ————", or "TOMORROW ———— up at 05:45" when the section has one thing to add. */
@Composable
private fun SectionHeader(title: String, trailing: String = "") {
    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 11.5.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
        if (trailing.isNotBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(trailing, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = JarvisColors.TextFaint)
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
@Composable
private fun Timeline(rows: List<Row>, onTick: (String) -> Unit, onToggle: (Row, Int) -> Unit, onHold: (Row) -> Unit) {
    rows.forEachIndexed { index, row ->
        TimelineRow(row, first = index == 0, last = index == rows.lastIndex, onTick = onTick, onToggle = onToggle, onHold = onHold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimelineRow(row: Row, first: Boolean, last: Boolean, onTick: (String) -> Unit, onToggle: (Row, Int) -> Unit, onHold: (Row) -> Unit) {
    val hasChecklist = row.checklist.isNotEmpty()
    val allDone = hasChecklist && row.ticked.size >= row.checklist.size
    // The gym opens itself while he is there; otherwise it opens on a tap.
    var expanded by remember(row.id) { mutableStateOf(row.live && hasChecklist && !allDone) }
    val dotTint =
        when {
            row.live -> JarvisColors.Accent
            allDone -> JarvisColors.Ok
            row.routine -> JarvisColors.TextFaint
            else -> JarvisColors.TextMuted
        }
    val tap =
        when {
            hasChecklist -> Modifier.clickable { expanded = !expanded }
            !row.fixed -> Modifier.clickable { onTick(row.id) }
            // A reminder is his to take back: hold it.
            row.reminderId != null -> Modifier.combinedClickable(onClick = {}, onLongClick = { onHold(row) })
            else -> Modifier
        }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).then(tap)) {
        Text(
            row.time,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            color = if (row.live) JarvisColors.Accent else JarvisColors.TextFaint,
            modifier = Modifier.width(TIME_COLUMN).padding(top = 13.dp),
        )
        Spine(first = first, last = last, tint = dotTint, hollow = row.routine && !row.live && !allDone, box = !row.fixed)
        Column(Modifier.weight(1f).padding(start = 8.dp, top = 11.dp, bottom = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.title,
                    fontSize = 14.5.sp,
                    color = if (allDone) JarvisColors.TextMuted else JarvisColors.Text,
                    modifier = Modifier.weight(1f),
                )
                if (hasChecklist) {
                    Text(
                        "${row.ticked.size}/${row.checklist.size}",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (allDone) JarvisColors.Ok else JarvisColors.TextFaint,
                    )
                    Icon(
                        JarvisIcons.ChevronRight,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = JarvisColors.TextFaint,
                        modifier = Modifier.padding(start = 4.dp).size(16.dp).rotate(if (expanded) 90f else 0f),
                    )
                }
            }
            if (row.meta.isNotBlank() || row.pill.isNotBlank()) {
                Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (row.meta.isNotBlank()) Text(row.meta, fontSize = 12.5.sp, color = JarvisColors.TextFaint)
                    if (row.pill.isNotBlank()) Pill(row.pill, if (row.pill == "due") JarvisColors.Danger else JarvisColors.Warn)
                }
            }
            if (hasChecklist && expanded) {
                Spacer(Modifier.height(6.dp))
                row.checklist.forEachIndexed { index, exercise ->
                    ChecklistItem(exercise, done = index in row.ticked) { onToggle(row, index) }
                }
            }
        }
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

/** One exercise: a box that fills green when it is done, the name struck through. */
@Composable
private fun ChecklistItem(text: String, done: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .then(if (done) Modifier.background(JarvisColors.Ok) else Modifier.border(1.5.dp, JarvisColors.Hairline, RoundedCornerShape(5.dp))),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(JarvisIcons.Check, contentDescription = "Done", tint = JarvisColors.Background, modifier = Modifier.size(12.dp))
        }
        Spacer(Modifier.width(11.dp))
        Text(
            text,
            fontSize = 13.5.sp,
            color = if (done) JarvisColors.TextFaint else JarvisColors.Text,
            textDecoration = if (done) TextDecoration.LineThrough else null,
        )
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
private fun MoneyBlock(money: MoneySummary) {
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
    BudgetLine("Today", money.today)
    BudgetLine("This week", money.week)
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
private fun BudgetLine(label: String, pace: Pace) {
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
                "${Money.format(pace.spentKes)} of ${Money.format(pace.budgetKes)}",
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace,
                color = if (pace.over) JarvisColors.Danger else JarvisColors.TextMuted,
            )
        }
        Box(Modifier.fillMaxWidth().padding(top = 5.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Surface3)) {
            if (fill > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(tint))
        }
        if (pace.onCourseToOverstep && !pace.over) {
            Text("At this rate: ${Money.format(pace.projectedKes)}", fontSize = 11.5.sp, color = JarvisColors.Warn, modifier = Modifier.padding(top = 3.dp))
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
