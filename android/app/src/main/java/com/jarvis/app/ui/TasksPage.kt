package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/*
 * TASKS, calendar-style (redesign 2026-11-19, the canvas's "Tasks · Calendar" page): the month's name, DAY | WEEK | MONTH,
 * and a + that adds an event, a task or a reminder. DAY is this week's strip and the picked day: today is the live day
 * (now, the schedule, clashes, free stretches, the tasks), any other day what Skye knows of it. WEEK is the next seven days
 * and what is dated after them; MONTH is the grid. Every day reads [HomeUiState.calendar]; nothing is drawn that is not in it.
 */

private val People = Color(0xFFB49CFF)
private val PeopleSoft = Color(0xFFCDBEFF)
private val Health = Color(0xFF3FD6C6)
private val Peach = Color(0xFFFFB27A)

private fun kindTint(kind: String): Color =
    when (kind) {
        "school" -> Hud.Orange
        "event" -> People
        "health" -> Health
        "holiday" -> Hud.Faint
        else -> Hud.Orange
    }

private fun dayName(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase()

@Composable
internal fun HudTasks(state: HomeUiState, actions: HomeActions, onAdd: (ZonedDateTime?) -> Unit = {}) {
    val today = LocalDate.now()
    var view by rememberSaveable { mutableStateOf(0) }
    var picked by rememberSaveable { mutableStateOf(today.toString()) }
    val day = runCatching { LocalDate.parse(picked) }.getOrDefault(today)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable { view = 2 }, verticalAlignment = Alignment.CenterVertically) {
            Text(day.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH).uppercase(), style = Hud.display(13.sp, Hud.Text, 1.sp), maxLines = 1, softWrap = false)
            Text("  ▾", style = Hud.mono(10.sp, Hud.Orange))
        }
        Segmented(listOf("DAY", "WEEK", "MONTH"), view, Hud.Orange, Modifier.width(156.dp)) { view = it }
    }
    when (view) {
        1 -> CalWeek(state.calendar, today, onOpen = { picked = it.toString(); view = 0 })
        2 -> CalMonth(state.calendar, today, day, onPick = { picked = it.toString() }, onOpen = { picked = it.toString(); view = 0 })
        else -> {
            WeekPicker(state.calendar, today, day, onPick = { picked = it.toString() })
            TasksProgress(state.progress)
            if (day == today) HudToday(state, actions, onAdd = onAdd) else CalDayList(state.calendar[day].orEmpty(), day, onAdd = { onAdd(day.atTime(9, 0).atZone(java.time.ZoneId.systemDefault())) })
        }
    }
    // Room under the last row for the + button (52dp + its 12dp margin), so it never covers a row (on-phone check 11-19).
    Spacer(Modifier.height(72.dp))
}

/** Sunday to Saturday of this week, today in a block; a dot under a day that holds anything. */
@Composable
private fun WeekPicker(cal: Map<LocalDate, List<CalItem>>, today: LocalDate, picked: LocalDate, onPick: (LocalDate) -> Unit) {
    val sunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(48.dp)) {
        (0..6).map { sunday.plusDays(it.toLong()) }.forEach { d ->
            val on = d == picked
            val past = d.isBefore(today)
            Column(Modifier.weight(1f).heightIn(min = 44.dp).clickable { onPick(d) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(dayName(d).take(1), style = Hud.mono(9.sp, if (d == today) Hud.Orange else if (past) Hud.Disabled else Hud.Faint))
                Box(
                    Modifier.padding(top = 2.dp).then(if (on) Modifier.background(if (d == today) Hud.Orange else Hud.Line2, Hud.chamfer(5.dp)) else if (d == today) Modifier.border(1.dp, Hud.Orange, Hud.chamfer(5.dp)) else Modifier).padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text("${d.dayOfMonth}", style = Hud.words(14.sp, if (on && d == today) Color(0xFF0B0907) else if (past) Hud.Faint else Hud.Text, FontWeight.SemiBold))
                }
                Box(Modifier.padding(top = 2.dp).size(3.dp).background(if (cal[d].orEmpty().isNotEmpty()) Hud.Orange.copy(alpha = 0.7f) else Color.Transparent))
            }
        }
    }
}

/** A day that is not today: what Skye knows of it, timed first, then what is due; empty says so, with + ADD. */
@Composable
private fun CalDayList(items: List<CalItem>, day: LocalDate, onAdd: () -> Unit) {
    HudTitle("${dayName(day)} ${day.dayOfMonth}", Hud.Orange, Color(0xFF3A2614), right = if (items.isEmpty()) "FREE" else "${items.size}")
    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (items.isEmpty()) Text("Nothing known for this day yet.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(vertical = 6.dp))
        items.forEach { CalBlock(it) }
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onAdd), verticalAlignment = Alignment.CenterVertically) {
            Text("+ ADD TO ${dayName(day)} ${day.dayOfMonth}", style = Hud.mono(10.sp, Hud.Orange, 1.sp))
        }
    }
}

/** One thing as a block in its kind's colour: a class or a gym hour filled, a due date outlined, a holiday dashed. */
@Composable
private fun CalBlock(c: CalItem) {
    val tint = kindTint(c.kind)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(c.time.ifBlank { if (c.kind == "task") "DUE" else "DAY" }, style = Hud.mono(10.sp, if (c.cancelled) Hud.Disabled else Hud.Muted), modifier = Modifier.width(44.dp))
        Row(
            Modifier.weight(1f).heightIn(min = 34.dp).then(
                when {
                    c.kind == "holiday" -> Modifier.drawBehind { drawRect(Hud.Faint, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f)))) }
                    c.kind == "task" -> Modifier.border(1.dp, tint.copy(alpha = 0.7f), Hud.chamfer(7.dp))
                    else -> Modifier.background(tint.copy(alpha = 0.16f), Hud.chamfer(7.dp)).border(1.dp, tint.copy(alpha = 0.6f), Hud.chamfer(7.dp))
                },
            ).padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(c.title, style = Hud.words(13.sp, if (c.cancelled) Hud.Faint else Hud.Text, FontWeight.SemiBold).copy(textDecoration = if (c.cancelled) TextDecoration.LineThrough else null), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOf(if (c.end.isNotBlank()) "${c.time}–${c.end}" else "", c.detail, if (c.cancelled) "OFF" else "").filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) Text(sub.uppercase(), style = Hud.mono(9.sp, if (c.kind == "event") PeopleSoft else if (c.kind == "health") Color(0xFF7FE6DB) else Peach), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (c.kind == "task") Text(c.detail.uppercase(), style = Hud.mono(8.sp, Peach))
        }
    }
}

/**
 * WEEK: today and the six days after it, each with its things; a run of empty days folded into one "FREE" line; then what is
 * dated later this month and into the next, under the month's name. A day's head opens it in DAY.
 */
@Composable
private fun CalWeek(cal: Map<LocalDate, List<CalItem>>, today: LocalDate, onOpen: (LocalDate) -> Unit) {
    Column(Modifier.padding(top = 8.dp)) {
        var freeFrom: LocalDate? = null
        @Composable
        fun flush(until: LocalDate) {
            val f = freeFrom ?: return
            val label = if (f == until) "${dayName(f)} ${f.dayOfMonth} · FREE" else "${dayName(f)} ${f.dayOfMonth} – ${dayName(until)} ${until.dayOfMonth} · FREE"
            Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = Hud.mono(9.sp, Hud.Disabled, 1.sp))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f).height(1.dp).drawBehind { drawLine(Hud.Line, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(size.width, 0f), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))) })
            }
            freeFrom = null
        }
        (0..6).map { today.plusDays(it.toLong()) }.forEach { d ->
            val items = cal[d].orEmpty()
            if (items.isEmpty() && d != today) {
                if (freeFrom == null) freeFrom = d
                if (d == today.plusDays(6)) flush(d)
                return@forEach
            }
            freeFrom?.let { flush(d.minusDays(1)) }
            DayHead(d, today, items.size, onOpen)
            if (items.isEmpty()) Text("Nothing on today.", style = Hud.words(13.sp, Hud.Muted), modifier = Modifier.padding(start = 46.dp, bottom = 4.dp))
            items.forEach { WeekRow(it) }
        }
        // Later: what is dated past the week, grouped under its month.
        val later = cal.filterKeys { it.isAfter(today.plusDays(6)) }.toSortedMap().filterValues { v -> v.any { it.kind != "health" } }
        var month = today.month
        later.forEach { (d, items) ->
            if (d.month != month) {
                month = d.month
                Row(Modifier.fillMaxWidth().padding(top = 12.dp).height(34.dp).border(1.dp, Hud.Line, Hud.chamfer(10.dp)).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(d.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH).uppercase(), style = Hud.display(12.sp, Hud.Text, 1.sp))
                }
            }
            items.filter { it.kind != "health" }.forEach { c ->
                Row(Modifier.fillMaxWidth().heightIn(min = 34.dp).clickable { onOpen(d) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("${dayName(d)} ${d.dayOfMonth}", style = Hud.mono(10.sp, Hud.Muted), modifier = Modifier.width(52.dp))
                    KindDot(c)
                    Text("  ${c.title}", style = Hud.words(14.sp, if (c.kind == "holiday") Hud.Muted else Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DayHead(d: LocalDate, today: LocalDate, count: Int, onOpen: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(30.dp).clickable { onOpen(d) }, verticalAlignment = Alignment.CenterVertically) {
        if (d == today) {
            Box(Modifier.background(Hud.Orange).padding(horizontal = 6.dp, vertical = 1.dp)) { Text("${dayName(d)} ${d.dayOfMonth}", style = Hud.mono(10.sp, Color(0xFF0B0907), 1.sp)) }
            Text("  TODAY", style = Hud.mono(9.sp, Hud.Orange, 1.sp))
        } else {
            Text("${dayName(d)} ${d.dayOfMonth}", style = Hud.mono(10.sp, Hud.Text, 1.sp))
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(1.dp).background(Hud.Line))
        if (count > 0) Text("  $count", style = Hud.mono(9.sp, Hud.Faint))
    }
}

@Composable
private fun KindDot(c: CalItem) {
    val tint = kindTint(c.kind)
    Box(Modifier.size(8.dp).then(if (c.kind == "task" || c.kind == "holiday") Modifier.border(1.dp, tint) else Modifier.background(if (c.cancelled) Hud.Disabled else tint)))
}

@Composable
private fun WeekRow(c: CalItem) {
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(c.time.ifBlank { if (c.kind == "task") "DUE" else "" }, style = Hud.mono(10.sp, Hud.Muted), modifier = Modifier.width(46.dp))
        KindDot(c)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(c.title, style = Hud.words(14.sp, if (c.cancelled) Hud.Faint else Hud.Text, FontWeight.SemiBold).copy(textDecoration = if (c.cancelled) TextDecoration.LineThrough else null), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(c.detail, if (c.cancelled) "OFF" else "").filter { it.isNotBlank() }.joinToString(" · ")
            if (sub.isNotBlank() && c.kind != "task") Text(sub.uppercase(), style = Hud.mono(9.sp, if (c.kind == "event") PeopleSoft else if (c.kind == "health") Color(0xFF7FE6DB) else Peach), maxLines = 1)
        }
        if (c.kind == "task") Text(c.detail.uppercase(), style = Hud.mono(8.sp, Peach))
    }
}

/** MONTH: the grid, a bar per thing in its kind's colour (four at most), today outlined; the picked day spelled out below. */
@Composable
private fun CalMonth(cal: Map<LocalDate, List<CalItem>>, today: LocalDate, picked: LocalDate, onPick: (LocalDate) -> Unit, onOpen: (LocalDate) -> Unit) {
    val first = today.withDayOfMonth(1)
    val lead = first.dayOfWeek.value % 7 // Sunday first
    val cells = ((lead + first.lengthOfMonth() + 6) / 7) * 7
    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        listOf("S", "M", "T", "W", "T", "F", "S").forEach { Text(it, style = Hud.mono(9.sp, Hud.Disabled), modifier = Modifier.weight(1f).padding(start = 3.dp)) }
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).border(1.dp, Hud.Line3)) {
        (0 until cells / 7).forEach { w ->
            Row(Modifier.fillMaxWidth().height(50.dp)) {
                (0..6).forEach { i ->
                    val d = first.plusDays((w * 7 + i - lead).toLong())
                    val inMonth = d.month == first.month
                    val items = if (inMonth) cal[d].orEmpty() else emptyList()
                    Column(
                        Modifier.weight(1f).height(50.dp).border(0.5.dp, Hud.Line3).then(if (d == picked && inMonth) Modifier.background(Hud.Orange.copy(alpha = 0.08f)).border(1.dp, Hud.Orange) else Modifier).clickable(enabled = inMonth) { onPick(d) }.padding(3.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (d == today) {
                            Box(Modifier.background(Hud.Orange).padding(horizontal = 4.dp)) { Text("${d.dayOfMonth}", style = Hud.words(11.sp, Color(0xFF0B0907), FontWeight.Bold)) }
                        } else {
                            Text("${d.dayOfMonth}", style = Hud.words(11.sp, if (!inMonth) Color(0xFF3A332D) else if (d.isBefore(today)) Hud.Disabled else Hud.Text, FontWeight.SemiBold))
                        }
                        items.take(4).forEach { c ->
                            val tint = kindTint(c.kind)
                            Box(Modifier.fillMaxWidth().height(3.dp).then(if (c.kind == "task" || c.kind == "holiday" || c.cancelled) Modifier.border(0.5.dp, tint) else Modifier.background(tint)))
                        }
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf("SCHOOL" to "school", "PEOPLE" to "event", "HEALTH" to "health", "DUE" to "task").forEach { (label, kind) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                KindDot(CalItem("", "", "", kind))
                Text(" $label", style = Hud.mono(8.sp, Hud.Faint, 1.sp))
            }
        }
    }
    val items = cal[picked].orEmpty()
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${dayName(picked)} ${picked.dayOfMonth} · ${if (items.isEmpty()) "NOTHING KNOWN" else "${items.size} ITEMS"}", style = Hud.mono(10.sp, Hud.Orange, 1.sp), modifier = Modifier.weight(1f))
            Box(Modifier.heightIn(min = 36.dp).clickable { onOpen(picked) }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) { Text("Open day ›", style = Hud.words(13.sp, Hud.Orange, FontWeight.SemiBold)) }
        }
        items.take(4).forEach { c ->
            Row {
                Text(c.time.ifBlank { if (c.kind == "task") "DUE" else "—" }, style = Hud.mono(11.sp, kindTint(c.kind)), modifier = Modifier.width(44.dp))
                Text(c.title, style = Hud.words(13.sp, if (c.cancelled) Hud.Faint else Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Quick add (the + on TASKS): EVENT, TASK or REMINDER; the words; the day; a time, with Skye's suggestion from today's free
 * stretches; Save writes it the way the bar does ([HomeViewModel.quickAdd]). A sheet over the page, its own scrim.
 */
@Composable
internal fun QuickAddSheet(start: ZonedDateTime?, gaps: List<Pair<ZonedDateTime, ZonedDateTime>>, onSave: (String, String, LocalDate, LocalTime?, Int) -> Unit, onClose: () -> Unit) {
    val now = ZonedDateTime.now()
    var kind by remember { mutableStateOf("TASK") }
    var title by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(start?.toLocalDate() ?: now.toLocalDate()) }
    var time by remember { mutableStateOf<LocalTime?>(start?.toLocalTime()?.withSecond(0)?.withNano(0)) }
    var minutes by remember { mutableStateOf(45) }
    val gap = gaps.firstOrNull { (a, b) -> b.isAfter(now) && java.time.Duration.between(a, b).toMinutes() >= 30 }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.74f)).clickable(onClick = onClose)) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xFF14100C)).border(1.dp, Color(0xFF5A3315)).clickable(enabled = false) {}.padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Segmented(listOf("EVENT", "TASK", "REMINDER"), listOf("EVENT", "TASK", "REMINDER").indexOf(kind), Hud.Orange) { kind = listOf("EVENT", "TASK", "REMINDER")[it] }
            Column {
                Text("TITLE", style = Hud.mono(9.sp, Hud.Faint, 1.sp))
                BasicTextField(
                    value = title,
                    onValueChange = { title = it.take(80) },
                    singleLine = true,
                    textStyle = Hud.words(20.sp, Hud.Text, FontWeight.SemiBold),
                    cursorBrush = SolidColor(Hud.Orange),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 40.dp).drawBehind { drawLine(Hud.Orange, androidx.compose.ui.geometry.Offset(0f, size.height), androidx.compose.ui.geometry.Offset(size.width, size.height), 1.dp.toPx()) },
                )
            }
            // The day: today and the next six, one tap each.
            Column {
                Text(if (kind == "TASK") "DUE" else "DAY", style = Hud.mono(9.sp, Hud.Faint, 1.sp))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (0..6).map { now.toLocalDate().plusDays(it.toLong()) }.forEach { d ->
                        val on = d == date
                        Box(Modifier.weight(1f).height(40.dp).border(1.dp, if (on) Hud.Orange else Hud.Line).background(if (on) Hud.Orange.copy(alpha = 0.16f) else Color.Transparent).clickable { date = d }, contentAlignment = Alignment.Center) {
                            Text(if (d == now.toLocalDate()) "TDY" else "${dayName(d).take(2)}\n${d.dayOfMonth}", style = Hud.mono(9.sp, if (on) Hud.Text else Hud.Muted))
                        }
                    }
                }
            }
            // The time: a stepper by 15 minutes, none for a task due by the end of the day.
            Column {
                Text(if (kind == "TASK") "BY (OPTIONAL)" else "TIME", style = Hud.mono(9.sp, Hud.Faint, 1.sp))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stepper("−") { time = (time ?: LocalTime.of(9, 0)).minusMinutes(15) }
                    Text(time?.let { "%02d:%02d".format(it.hour, it.minute) } ?: if (kind == "TASK") "end of day" else "09:00", style = Hud.mono(18.sp, Hud.Text), modifier = Modifier.weight(1f))
                    Stepper("+") { time = (time ?: LocalTime.of(9, 0)).plusMinutes(15) }
                    if (kind == "EVENT") {
                        Stepper("${minutes}m") { minutes = if (minutes >= 180) 30 else minutes + 15 }
                    }
                }
                gap?.let { (a, b) ->
                    Row(Modifier.padding(top = 8.dp).heightIn(min = 36.dp).clickable { date = a.toLocalDate(); time = a.toLocalTime().withSecond(0).withNano(0); minutes = java.time.Duration.between(a, b).toMinutes().toInt().coerceAtMost(180) }, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).rotate(45f).background(Hud.Orange))
                        Text("  Skye: you're free ${"%02d:%02d".format(a.hour, a.minute)}–${"%02d:%02d".format(b.hour, b.minute)} today · use it", style = Hud.words(12.sp, Hud.Muted))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).height(48.dp).border(1.dp, Hud.Line2).clickable(onClick = onClose), contentAlignment = Alignment.Center) { Text("Cancel", style = Hud.words(15.sp, Hud.Text)) }
                Box(
                    Modifier.weight(1f).height(48.dp).background(if (title.isBlank()) Hud.Line2 else Hud.Orange).clickable(enabled = title.isNotBlank()) { onSave(kind, title, date, time, minutes); onClose() },
                    contentAlignment = Alignment.Center,
                ) { Text("Save", style = Hud.words(15.sp, Color(0xFF0B0907), FontWeight.SemiBold)) }
            }
        }
    }
}

@Composable
private fun Stepper(label: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 40.dp).width(if (label.length > 1) 56.dp else 44.dp).border(1.dp, Hud.Line2).background(Color(0xFF221911)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = Hud.mono(14.sp, Hud.Text))
    }
}
