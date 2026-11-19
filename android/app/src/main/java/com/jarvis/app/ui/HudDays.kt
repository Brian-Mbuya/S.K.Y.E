package com.jarvis.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

private val TodayLine = Color(0xFF3A2614)
private val NowFill = Color(0xFF2A1A0E)
private val ClassFill = Color(0xFF5A3418)
private val CatLine = Color(0xFF4A3A6A)

/** Two things on his day at once: the pair, earliest first. */
private fun clashes(rows: List<Row>): List<Pair<Row, Row>> {
    val timed = rows.filter { it.at != null && it.end != null }.sortedBy { it.at }
    val out = mutableListOf<Pair<Row, Row>>()
    for (i in timed.indices) for (j in i + 1 until timed.size) {
        val a = timed[i]
        val b = timed[j]
        if (b.at!!.isBefore(a.end!!) && a.at!!.isBefore(b.end!!) && out.none { it.first == a || it.second == a || it.first == b || it.second == b }) out += a to b
    }
    return out
}

/** A free stretch on today's schedule. */
private data class FreeGap(val start: ZonedDateTime, val end: ZonedDateTime)

/** "16:00 · 45m free · + ADD": a dashed row; the tap opens quick add at its start. */
@Composable
private fun FreeGapRow(g: FreeGap, onAdd: () -> Unit) {
    val m = java.time.Duration.between(g.start, g.end).toMinutes()
    val len = if (m >= 60) "${m / 60}h${if (m % 60 > 0) " ${m % 60}m" else ""}" else "${m}m"
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 40.dp).clickable(onClick = onAdd), verticalAlignment = Alignment.CenterVertically) {
        Text(hm(g.start), style = Hud.mono(12.sp, Hud.Disabled), modifier = Modifier.width(56.dp))
        Row(
            Modifier.weight(1f).heightIn(min = 34.dp).drawBehind {
                drawRect(Hud.Orange.copy(alpha = 0.5f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))))
            }.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).rotate(45f).background(Hud.Orange))
            Text("  $len free · till ${hm(g.end)}", style = Hud.words(13.sp, Hud.Muted), modifier = Modifier.weight(1f), maxLines = 1)
            Text("+ ADD", style = Hud.mono(10.sp, Hud.Orange, 1.sp))
        }
    }
}

private fun hm(t: ZonedDateTime?) = t?.let { "%02d:%02d".format(it.hour, it.minute) }.orEmpty()

/**
 * TODAY, as the canvas draws it (2026-10-14): the day as a strip from 08:00 to 22:00 with now on it; the schedule —
 * NOW, then each thing's time, its room and end, LEAVE when he must go, AT HILLSIDE when he is elsewhere; a clash as one
 * card that asks him to keep one; then TO DO, ticked from here. A tap on a thing opens it.
 */
@Composable
internal fun HudToday(state: HomeUiState, actions: HomeActions, onAdd: (ZonedDateTime?) -> Unit = {}) {
    val now = ZonedDateTime.now()
    val timed = state.today.filter { it.at != null && !it.tentative && it.at.toLocalDate() == now.toLocalDate() }.sortedBy { it.at }
    // The day rolls over (spec §5): once the last thing has ended and it is 20:00, or at 22:00 at the latest, TODAY shows
    // tomorrow, with "Back to today" until midnight. Before that the header says when.
    val lastEnd = timed.mapNotNull { (it.end ?: it.at)?.toLocalTime() }.maxOrNull()
    val rollAt = minOf(maxOf(lastEnd ?: java.time.LocalTime.of(20, 0), java.time.LocalTime.of(20, 0)), java.time.LocalTime.of(22, 0))
    var backToToday by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (!now.toLocalTime().isBefore(rollAt) && !backToToday && state.tomorrow.isNotEmpty()) {
        HudTomorrow(state, now, onBack = { backToToday = true })
        return
    }
    val tomorrowWord = if (now.hour >= 17 && state.tomorrow.isNotEmpty()) "TOMORROW AFTER ${hm(now.with(rollAt))}" else state.kicker.substringBefore(" · ").uppercase()
    HudTitle("TODAY", Hud.Orange, TodayLine, right = tomorrowWord)
    DayStrip(timed, now, state.cancelledToday)
    val pairs = clashes(timed.filter { it.routine || it.classId != null || it.reminderId == null })
    val inPair = pairs.flatMap { listOf(it.first, it.second) }.toSet()
    // Only the next class gets NEXT (the canvas): the first class not yet started.
    val next = timed.firstOrNull { it.classId != null && !it.live && it.at!!.isAfter(now) }
    // What is off today sits in its place on the day, struck through, with Undo (roadmap M2).
    // His free stretches from now to bed (redesign 2026-11-19): each one a row with + ADD, so something can go in it.
    val gaps = state.freeGaps.filter { (a, _) -> a.toLocalDate() == now.toLocalDate() }.map { (a, b) -> hm(a) to FreeGap(a, b) }
    val items: List<Pair<String, Any>> = (timed.map { hm(it.at) to it } + state.cancelledToday.map { it.time to it } + gaps).sortedBy { it.first }
    Column(Modifier.padding(top = 10.dp)) {
        if (items.isEmpty()) Text("Nothing on the clock today.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(vertical = 10.dp))
        items.forEach { (_, item) ->
            if (item is Cancelled) {
                CancelledRow(item, onUndo = { actions.undo(item.changeId, item.title) })
                return@forEach
            }
            if (item is FreeGap) {
                FreeGapRow(item, onAdd = { onAdd(item.start) })
                return@forEach
            }
            val row = item as Row
            val pair = pairs.firstOrNull { it.first == row }
            when {
                pair != null -> ClashCard(pair.first, pair.second, onKeep = { keep -> actions.drop(if (keep == pair.first) pair.second else pair.first) })
                row in inPair -> Unit
                // The workout is the first structured task: its exercises are the card's steps (Tasks redesign).
                row.exercises.isNotEmpty() -> TaskCard(
                    title = row.title,
                    meta = listOf(hm(row.at), row.meta).filter { it.isNotBlank() }.joinToString(" · "),
                    steps = workoutSteps(row.exercises),
                    actions = TaskCardActions(
                        onDone = { actions.hold(row) },
                        onOpen = { actions.hold(row) },
                        onStep = { s -> if (s.done) actions.gym.onUndo(s.index) else actions.gym.onDone(s.index) },
                        onSkipStep = { s -> actions.gym.onSkip(s.index) },
                    ),
                    startOpen = row.live,
                )
                else -> ScheduleRow(row, state.body.place, next = row == next, now = now, onOpen = { actions.hold(row) })
            }
        }
    }
    // What he has to do: tasks and the coursework he is carrying.
    val todo = state.today.filter { it.at == null && !it.fixed } + state.coursework
    if (todo.isNotEmpty()) {
        // One compact list, not a stack of cards (2026-11-15, Brian: "remove those to do checklist stuff, just put
        // them in one section so that is just one optimized day"). A row is a tick, the words and where it came
        // from; the checklist, its buttons and everything else live in the sheet a tap opens.
        HudLabel("TASKS · ${todo.size}", modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
        todo.forEachIndexed { i, row ->
            TodoRow(row, last = i == todo.lastIndex, onTick = { actions.tick(row.taskId ?: row.id) }, onOpen = { actions.hold(row) }, onConfirm = { d -> actions.confirmDue(row, d) })
        }
    }
    TodayBriefLine(state.briefToday, actions)
    SkyeRead(state.heard.filter { it.readAs.isNotBlank() }, actions)
}

/** TODAY after the rollover: tomorrow's schedule, its date in the header, and a chip back to today. */
@Composable
private fun HudTomorrow(state: HomeUiState, now: ZonedDateTime, onBack: () -> Unit) {
    val day = now.toLocalDate().plusDays(1)
    HudTitle("TOMORROW", Hud.Orange, TodayLine, right = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase() + " " + day.dayOfMonth)
    Box(
        Modifier.padding(top = 10.dp).heightIn(min = 36.dp).border(1.dp, Hud.Line, RoundedCornerShape(18.dp)).clickable { onBack() }.padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text("Back to today", style = Hud.words(13.sp, Hud.Muted)) }
    Column(Modifier.padding(top = 10.dp)) {
        state.tomorrow.filter { r -> r.rid?.let { it.startsWith("routine:sleep") || it.startsWith("routine:wind_down") } != true }.sortedBy { it.at }.forEach { row -> ScheduleRow(row, "", next = false, now = now, onOpen = {}) }
    }
}

/** Today's brief at any hour (Brian, 2026-10-27): folded to one line under the day, its words in full when opened. */
@Composable
private fun TodayBriefLine(brief: BriefCard?, actions: HomeActions) {
    Text(
        if (brief != null) "Hide today's brief" else "Today's brief ›",
        style = Hud.words(13.sp, Hud.Faint),
        modifier = Modifier.padding(top = 18.dp, start = 4.dp).clickable { actions.brief(brief == null) },
    )
    if (brief != null) {
        Text(brief.text, style = Hud.words(14.sp, Hud.Text), modifier = Modifier.padding(top = 6.dp, start = 4.dp))
        Text(com.jarvis.app.ai.TodayBrief.byLine(brief.by).uppercase(), style = Hud.label(10.sp, Hud.Faint), modifier = Modifier.padding(top = 6.dp, start = 4.dp))
    }
}

/** A reading's kind on its tag. */
private val SHORT_KIND = mapOf("task" to "TASK", "ask" to "QUESTION", "event" to "EVENT", "move" to "MOVED", "cancel" to "OFF", "venue" to "ROOM", "confirm" to "ON", "fyi" to "NEWS", "noise" to "NOISE")

/**
 * What Skye's models read today, folded under the day (roadmap M1): each line with the kind it was read as. A press on a
 * line asks whether that reading was right, wrong (and what it really was) or not useful.
 */
@Composable
private fun SkyeRead(read: List<Heard>, actions: HomeActions) {
    if (read.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    var answering by remember { mutableStateOf<Heard?>(null) }
    answering?.let { h -> ReadingAnswer(h, onAnswer = { outcome, correct -> actions.label(h, outcome, correct) }) { answering = null } }
    Text(
        if (open) "Hide what Skye read" else "Skye read ${read.size} line${if (read.size == 1) "" else "s"} today ›",
        style = Hud.words(13.sp, Hud.Faint),
        modifier = Modifier.padding(top = 18.dp, start = 4.dp).clickable { open = !open },
    )
    if (open) {
        Text("Hold a line to say whether Skye read it right.", style = Hud.words(12.sp, Hud.Faint), modifier = Modifier.padding(top = 4.dp, start = 4.dp, bottom = 4.dp))
        read.forEachIndexed { i, h -> ReadLine(h, last = i == read.lastIndex) { answering = h } }
    }
}

/** One line Skye read: the line, who and when, what he said of the reading; its kind on the right. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReadLine(h: Heard, last: Boolean, onAnswer: () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onAnswer, onLongClick = onAnswer).padding(vertical = 9.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(h.summary, style = Hud.words(14.sp, Hud.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(h.source.takeIf { it.isNotBlank() }, h.time, h.answered.takeIf { it.isNotBlank() }?.let { "you said $it" }).joinToString(" · "),
                style = Hud.mono(10.sp, Hud.Faint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        HudTag(SHORT_KIND[h.readAs] ?: h.readAs.uppercase(), if (h.answered.isNotBlank()) Hud.Muted else Hud.Blue)
    }
    if (!last) HudRule()
}

/** The day from 08:00 to 22:00: what is on as blocks, a clash in red, now as a line with its time over it. */
@Composable
private fun DayStrip(rows: List<Row>, now: ZonedDateTime, off: List<Cancelled> = emptyList()) {
    val from = 8 * 60
    val to = 22 * 60
    fun minute(t: ZonedDateTime) = t.hour * 60 + t.minute
    val clashed = clashes(rows).flatMap { listOf(it.first, it.second) }.toSet()
    val nowMin = minute(now)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 22.dp).height(58.dp)) {
        val w = maxWidth
        if (nowMin in from..to) {
            Text(hm(now), style = Hud.mono(10.sp, Hud.Orange), modifier = Modifier.padding(start = (w * ((nowMin - from) / (to - from).toFloat()) - 12.dp).coerceAtLeast(0.dp)))
        }
        Canvas(Modifier.fillMaxWidth().padding(top = 16.dp).height(22.dp)) {
            val width = size.width
            fun x(m: Int) = ((m - from).coerceIn(0, to - from) / (to - from).toFloat()) * width
            drawRect(Hud.Card, Offset.Zero, Size(width, size.height))
            val half = size.height / 2f - 1f
            var clashTop = true
            rows.forEach { r ->
                val a = r.at ?: return@forEach
                val e = r.end ?: a.plusMinutes(30)
                val left = x(minute(a))
                val right = x(if (e.toLocalDate() == a.toLocalDate()) minute(e) else to)
                if (right <= left) return@forEach
                when {
                    r in clashed -> {
                        drawRect(Hud.Red, Offset(left, if (clashTop) 0f else half + 2f), Size(right - left - 2f, half))
                        clashTop = !clashTop
                    }
                    r.live -> {
                        drawRect(NowFill, Offset(left, 0f), Size(right - left - 2f, size.height))
                        drawRect(Hud.Orange, Offset(left, 0f), Size(right - left - 2f, size.height), style = Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))))
                    }
                    r.classId != null -> drawRect(ClassFill, Offset(left, 0f), Size(right - left - 2f, size.height))
                    else -> drawRect(Hud.Line2, Offset(left, 0f), Size((right - left - 2f).coerceAtLeast(6f), size.height))
                }
            }
            // What is off today: hatched, so the gap reads as a class that is not happening rather than free time.
            off.forEach { c ->
                val a = runCatching { java.time.LocalTime.parse(c.time) }.getOrNull() ?: return@forEach
                val e = runCatching { java.time.LocalTime.parse(c.end) }.getOrNull() ?: a.plusHours(2)
                val left = x(a.hour * 60 + a.minute)
                val right = x(e.hour * 60 + e.minute)
                if (right <= left) return@forEach
                drawRect(Color(0xFF17110C), Offset(left, 0f), Size(right - left - 2f, size.height))
                clipRect(left, 0f, right - 2f, size.height) {
                    var hx = left - size.height
                    while (hx < right) {
                        drawLine(Color(0xFF2A1D13), Offset(hx, size.height), Offset(hx + size.height, 0f), strokeWidth = 4f)
                        hx += 8f
                    }
                }
            }
            if (nowMin in from..to) drawRect(Hud.Orange, Offset(x(nowMin) - 1f, -8f), Size(2.dp.toPx(), size.height + 16f))
        }
        listOf(8, 12, 16, 20).forEach { h ->
            val f = (h * 60 - from) / (to - from).toFloat()
            Text("%02d".format(h), style = Hud.mono(10.sp), modifier = Modifier.padding(start = w * f, top = 44.dp))
        }
    }
}

/**
 * One thing on the schedule: its time (NOW while on, NEXT under it for the next class — TODAY's one glow), what and where
 * (a course code in Michroma), and a tag — LEAVE, AT HILLSIDE, DUE.
 */
@Composable
private fun ScheduleRow(row: Row, place: String, next: Boolean, now: ZonedDateTime, onOpen: () -> Unit) {
    // A class only the timetable predicts says so, and gives no leave time (2026-10-30).
    val guess = row.classId != null && row.status == com.jarvis.app.ui.CommitStatus.PREDICTED && !row.live
    val leave = row.pill.takeIf { it.startsWith("leave by") && !guess }?.removePrefix("leave by ")
    val elsewhere = row.live && row.classId != null && place.isNotBlank() && !place.equals("Lecture hall", ignoreCase = true) && !place.equals("Campus", ignoreCase = true)
    Row(
        Modifier.fillMaxWidth().clickable { onOpen() }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(52.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(if (row.live) "NOW" else row.time, style = Hud.mono(13.sp, if (row.live) Hud.Orange else if (next) Hud.Text else Hud.Muted))
            if (next) Text("NEXT", style = Hud.label(10.sp, Hud.Orange).copy(shadow = androidx.compose.ui.graphics.Shadow(Hud.Orange.copy(alpha = 0.6f), blurRadius = 16f)))
        }
        StatusMark(row.status, Modifier.padding(start = 2.dp, end = 10.dp))
        val code = row.classId != null
        Column(Modifier.weight(1f)) {
            Text(row.title, style = if (code) Hud.display(15.sp, Hud.Text) else Hud.words(17.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val minutes = row.at?.let { java.time.Duration.between(now, it).toMinutes() }
            val sub = listOf(row.meta.replace("until ", "to "), if (next && minutes != null && minutes in 1..180) "in $minutes min" else "", if (guess) "not confirmed yet" else "").filter { it.isNotBlank() }.joinToString(" · ")
            // A class keeps its whole code: its leave time goes under it, in signal orange, not in a tag beside it.
            val leaveUnder = code && leave != null && !elsewhere
            if (sub.isNotBlank() || leaveUnder) {
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        append(sub)
                        if (leaveUnder) {
                            if (sub.isNotBlank()) append(" · ")
                            pushStyle(androidx.compose.ui.text.SpanStyle(color = Hud.Orange, fontWeight = FontWeight.SemiBold))
                            append("leave $leave")
                            pop()
                        }
                    },
                    style = Hud.words(14.sp, Hud.Muted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        when {
            elsewhere -> HudTag("AT ${place.uppercase()}", Hud.Amber)
            leave != null && !code -> HudTag("LEAVE $leave", Hud.Orange, filled = true)
            row.pill == "due" -> HudTag("DUE", Hud.Violet)
        }
    }
    HudRule()
}

/** A class or event that is off today, in its place: struck through, CANCELLED, and Undo. */
@Composable
private fun CancelledRow(c: Cancelled, onUndo: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(c.time, style = Hud.mono(13.sp, Hud.Disabled), modifier = Modifier.width(52.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(c.title, style = Hud.display(14.sp, Hud.Faint).copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (c.byHim) "CANCELLED · YOU SAID" else "CANCELLED", style = Hud.label(10.sp, Hud.Faint))
        }
        Box(Modifier.heightIn(min = 44.dp).clickable { onUndo() }, contentAlignment = Alignment.Center) {
            Text("Undo", style = Hud.words(13.sp, Color(0xFFD9D1C7)), modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.6f)).border(1.dp, Hud.Line, RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 9.dp))
        }
    }
    HudRule()
}

/** Two things at once: keep one, the other goes (a block off today, a reminder taken back), or opens to be changed. */
@Composable
private fun ClashCard(a: Row, b: Row, onKeep: (Row) -> Unit) {
    val start = listOfNotNull(a.at, b.at).minOrNull()
    val end = listOfNotNull(a.end, b.end).maxOrNull()
    Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
        HudCard(Hud.RedLine, Hud.RedCard, padding = 12.dp) {
            Column {
                Text("${hm(start)}–${hm(end)} · CLASH · KEEP ONE", style = Hud.mono(11.sp, Hud.Red, 2.sp))
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(a, b).forEach { r ->
                        Column(
                            Modifier.weight(1f).heightIn(min = 52.dp).border(1.dp, Hud.Line2).background(Hud.Card).clickable { onKeep(r) }.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(r.title, style = Hud.words(14.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val sub = r.meta.substringBefore(" · until").substringBefore(" · ")
                            if (sub.isNotBlank()) Text(sub, style = Hud.words(12.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/**
 * One thing to do: a box to tick, its words, where it came from; coursework with its kind. A day named in undated
 * coursework is worked out in code and shown with Confirm and Change (the canvas: no more "hold to set the date").
 */
@Composable
private fun TodoRow(row: Row, last: Boolean, onTick: () -> Unit, onOpen: () -> Unit, onConfirm: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(44.dp).clickable { onTick() }.padding(12.dp)) {
            Box(Modifier.size(20.dp).clip(RoundedCornerShape(3.dp)).border(1.5.dp, Hud.Orange, RoundedCornerShape(3.dp)))
        }
        Spacer(Modifier.width(2.dp))
        Column(Modifier.weight(1f).clickable { onOpen() }.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val kind = if (row.coursework) KIND.find(row.title)?.value?.uppercase() else null
                if (kind != null) {
                    Text(kind, style = Hud.label(10.sp, Hud.Violet), modifier = Modifier.border(1.dp, CatLine).padding(horizontal = 5.dp, vertical = 1.dp))
                    Spacer(Modifier.width(8.dp))
                }
                // The tag says the kind; the words keep the unit and anything else ("CAT/test Monday" → the tag CAT).
                val words = if (kind != null) row.title.replace(Regex("""\s*[—-]?\s*\b(?:cat|test|assignment|project|exam)(?:\s*/\s*(?:cat|test))?\b""", RegexOption.IGNORE_CASE), "").let { t -> row.inferred?.let { t.replace(Regex("""(?i)\s*\b${it.second}\b"""), "") } ?: t }.trim() else row.title
                Text(words, style = Hud.words(16.sp, Hud.Text, if (kind != null) FontWeight.SemiBold else FontWeight.Normal), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val inferred = row.inferred
            if (inferred != null) {
                val (day, said) = inferred
                Text("${day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} · from “$said”", style = Hud.words(14.sp, Hud.Muted))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("Confirm", strong = true) { onConfirm(day) }
                    SmallButton("Change", strong = false) { onOpen() }
                }
            } else {
                // Its checklist's progress rides the line (2026-11-15): the steps themselves stay in the sheet.
                val steps = row.steps.takeIf { it.isNotEmpty() }?.let { s -> "${s.count { it.done }}/${s.size} steps" }.orEmpty()
                val sub = listOf(row.meta.ifBlank { if (row.coursework) "no date yet" else "" }, steps).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, style = Hud.words(13.sp, Hud.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Where it happens (2026-10-14): ONLINE, IN TOWN, AT CAMPUS …; nothing for anywhere.
        if (row.where.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.padding(top = 10.dp)) { HudTag(row.where, if (row.where == "ONLINE") Hud.Blue else Hud.Amber) }
        }
    }
    if (!last) HudRule()
}

private val KIND = Regex("""\b(CAT|ASSIGNMENT|PROJECT|EXAM|TEST)\b""", RegexOption.IGNORE_CASE)

/** A row's small button: 40 dp tall, 4 dp corners; [strong] raised, else outlined. */
@Composable
private fun SmallButton(text: String, strong: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(4.dp))
            .then(if (strong) Modifier.background(Hud.Tile).border(1.dp, Hud.Line2, RoundedCornerShape(4.dp)) else Modifier.border(1.dp, Hud.Line, RoundedCornerShape(4.dp)))
            .clickable { onClick() }.padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Hud.words(14.sp, if (strong) Hud.Text else Hud.Muted, FontWeight.Medium)) }
}

/**
 * WEEK, as the canvas draws it (2026-10-14): what he has on M-Pesa and how long it lasts at his own pace, the week's
 * spending against its budget, today's; then his classes day by day with how often he made each unit.
 */
@Composable
internal fun HudWeek(state: HomeUiState, withMoney: Boolean = true) {
    val today = LocalDate.now()
    val sunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    val saturday = sunday.plusDays(6)
    fun d(x: LocalDate) = x.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase() + " " + x.dayOfMonth
    HudTitle("WEEK", Hud.Violet, Hud.VioletLine, right = "${d(sunday)} – ${d(saturday)}")
    if (withMoney) state.money?.let { m -> Money(m, state.moneyRunwayLine) }
    HudRule(modifier = Modifier.padding(top = 18.dp))
    Column(Modifier.padding(top = 16.dp)) {
        HudLabel("CLASSES", Hud.Violet)
        state.weekClasses.forEach { day ->
            val classes = day.classes.filterNot { it.event }
            Text(day.label, style = Hud.label(11.sp, if (day.today) Hud.Text else Hud.Faint), modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            if (classes.isEmpty()) Text("No classes", style = Hud.words(15.sp, Hud.Faint), modifier = Modifier.padding(start = 56.dp, top = 6.dp, bottom = 6.dp))
            classes.forEach { c ->
                val off = c.status == "CANCELLED"
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.time, style = Hud.mono(12.sp, if (off) Hud.Disabled else if (c.status == "EARLY" || c.status == "NEXT") Hud.Orange else Hud.Muted), modifier = Modifier.width(46.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.unit, style = Hud.words(16.sp, if (off) Hud.Faint else Hud.Text).copy(textDecoration = if (off) androidx.compose.ui.text.style.TextDecoration.LineThrough else null), maxLines = 1)
                        if (c.venue.isNotBlank()) Text(c.venue, style = Hud.words(12.sp, if (off) Hud.Disabled else Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (c.clash) HudTag("CLASH", Hud.Red) else if (c.status.isNotBlank()) Text(c.status, style = Hud.label(10.sp, statusTint(c.status)))
                }
            }
        }
        // Events from his chats (a club's session, a fellowship) are not classes (2026-10-27, ChatGPT's review: "There is a
        // boy/girl" sat under CLASSES): their own list, by day.
        val events = state.weekClasses.flatMap { day -> day.classes.filter { it.event }.map { day.label to it } }
        if (events.isNotEmpty()) {
            HudLabel("EVENTS", Hud.Violet, Modifier.padding(top = 20.dp))
            events.forEach { (label, c) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label.substringAfter("TODAY · ").take(6), style = Hud.mono(12.sp, Hud.Muted), modifier = Modifier.width(56.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.unit, style = Hud.words(15.sp, Hud.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(c.time, c.venue).filter { it.isNotBlank() }.joinToString(" · "), style = Hud.words(12.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    // What is due by Saturday (spec §5): his tasks and coursework, each with where it came from.
    if (state.weekDue.isNotEmpty()) {
        HudLabel("DUE THIS WEEK", Hud.Violet, Modifier.padding(top = 20.dp))
        state.weekDue.forEach { (day, title, source) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(day, style = Hud.mono(12.sp, if (day == "TODAY") Hud.Orange else Hud.Muted), modifier = Modifier.width(56.dp))
                Text(title, style = Hud.words(15.sp, Hud.Text), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(source, style = Hud.label(10.sp, Hud.Faint))
            }
        }
    }
    // Past Saturday (2026-11-05): his calendar and dated coursework, the next eight weeks, six at most.
    if (state.comingUp.isNotEmpty()) {
        HudLabel("COMING UP", Hud.Violet, Modifier.padding(top = 20.dp))
        state.comingUp.forEach { (day, title, detail) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(day, style = Hud.mono(12.sp, Hud.Muted), modifier = Modifier.width(92.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = Hud.words(15.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (detail.isNotBlank()) Text(detail, style = Hud.words(12.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    // Sunday evening: the week gone, in one line and a few after it (WeeklyReview).
    state.week?.let { w ->
        HudRule(modifier = Modifier.padding(top = 16.dp))
        HudLabel("LAST WEEK", Hud.Violet, Modifier.padding(top = 14.dp))
        Text(w.headline, style = Hud.words(15.sp, Hud.Text), modifier = Modifier.padding(top = 6.dp))
        w.lines.take(4).forEach { Text(it, style = Hud.words(13.sp, Hud.Muted), modifier = Modifier.padding(top = 3.dp)) }
    }
}

/**
 * WEEK's money, as the canvas has it (the UI brief §3 and §4d, one budget model): what is on M-Pesa, how long it lasts at
 * his usual (the median of what he spends a day), then one bar of the week's spending against its budget — the part over
 * it in red — and what is left: what over means for the days to come, or what each day to Saturday may spend
 * ((budget − spent) ÷ days left, never below nothing). No separate "today" line.
 */
@Composable
private fun Money(m: com.jarvis.app.sensors.MoneySummary, runwayLine: String, label: String = "MONEY") {
    fun kes(x: Double) = "%,d".format(x.toLong())
    Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HudLabel(label, Hud.Violet)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(m.position.balanceKes?.let { "KSh ${kes(it)}" } ?: "KSh —", style = Hud.display(28.sp, Hud.Text))
            Text("  M-Pesa", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(bottom = 3.dp))
        }
        if (m.position.fulizaOutstandingKes > 0) Text("Fuliza owed KSh ${kes(m.position.fulizaOutstandingKes)}" + (m.position.fulizaDue?.let { " · due $it" } ?: ""), style = Hud.words(14.sp, Hud.RedText))
        m.runway?.let { r ->
            val lasts = if (r.days < 1) "Less than a day" else if (r.days < 2) "About 1 day" else "About ${r.days.toInt()} days"
            Text("$lasts at your usual ${kes(r.perDayKes)}/day", style = Hud.words(15.sp, Hud.Orange))
        } ?: run { if (runwayLine.isNotBlank()) Text(runwayLine, style = Hud.words(15.sp, Hud.Orange)) }
        val week = m.week
        if (week.budgetKes > 0) {
            val span = maxOf(week.spentKes, week.budgetKes).coerceAtLeast(1.0)
            val within = minOf(week.spentKes, week.budgetKes)
            val over = (week.spentKes - week.budgetKes).coerceAtLeast(0.0)
            Row(Modifier.padding(top = 4.dp).fillMaxWidth().height(10.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF1E1813))) {
                if (within > 0) Box(Modifier.weight((within / span).toFloat()).fillMaxHeight().background(Hud.Violet))
                if (over > 0) Box(Modifier.weight((over / span).toFloat()).fillMaxHeight().background(Hud.Red))
                val rest = (span - within - over).coerceAtLeast(0.0)
                if (rest > 0) Spacer(Modifier.weight((rest / span).toFloat()))
            }
            Row(Modifier.fillMaxWidth()) {
                Text("SPENT ${kes(week.spentKes)}", style = Hud.mono(12.sp, Hud.Text), modifier = Modifier.weight(1f))
                Text("BUDGET ${kes(week.budgetKes)}", style = Hud.mono(12.sp, Hud.Muted))
            }
            val today = LocalDate.now()
            val saturday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
            val daysLeft = java.time.temporal.ChronoUnit.DAYS.between(today, saturday) + 1
            fun short(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
            if (over > 0) {
                val after = if (today == saturday) "today" else if (today.plusDays(1) == saturday) "Sat" else "${short(today.plusDays(1))}–Sat"
                Text("${kes(over)} over · nothing left for $after", style = Hud.words(14.sp, Hud.RedText))
            } else {
                val left = week.budgetKes - week.spentKes
                Text("${kes(left)} left · about ${kes(left / daysLeft)} a day to Saturday", style = Hud.words(14.sp, Hud.Muted))
            }
        }
    }
}

/** A class's word in its colour: signal orange only for what is next or early, teal for went, red for missed. */
private fun statusTint(status: String): Color =
    when (status) {
        "NEXT", "EARLY", "NOW" -> Hud.Orange
        "WENT" -> Hud.Teal
        "MISSED" -> Hud.RedText
        else -> Hud.Faint
    }

/**
 * TASKS (Brian's four-tab spec, step 2, 2026-10-27): TODAY and WEEK as two views of one tab, a 36dp switch on top. The
 * two pages are moved in as they were; WEEK's money card now lives on MONEY.
 */

/**
 * MONEY (2026-10-28, Brian: "where are the spending range, time, hour, tips for better spending"): what is on M-Pesa and
 * the week against its budget, then his last seven days, his usual day, when and where it goes, and tips that each name
 * their number ([com.jarvis.app.sensors.MoneyInsights]). Red only for over.
 */
@Composable
internal fun HudMoney(state: HomeUiState) {
    HudTitle("MONEY", Hud.Violet, Hud.VioletLine)
    val m = state.money
    if (m == null) {
        Text("No M-Pesa messages read yet. Skye reads them as they arrive.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(top = 16.dp))
        return
    }
    // Two views of one tab (spec §6): what he is spending now, and what Skye has learned and he could keep.
    var habits by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Segmented(listOf("SPENDING", "HABITS + SAVING"), if (habits) 1 else 0, Hud.Violet, Modifier.padding(top = 12.dp)) { habits = it == 1 }
    if (habits) MoneyHabits(state) else MoneySpending(state, m)
}

/** SPENDING: the balance, its source and age; the week against its budget and where it ends; the last seven days. */
@Composable
private fun MoneySpending(state: HomeUiState, m: com.jarvis.app.sensors.MoneySummary) {
    fun kes(x: Double) = com.jarvis.app.sensors.MoneyInsights.kes(x)
    Money(m, state.moneyRunwayLine, label = "THIS WEEK")
    m.position.balanceAt?.let { at ->
        val t = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
        Text("Balance from M-Pesa's message · " + t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + hm(t), style = Hud.mono(11.sp, Hud.Faint), modifier = Modifier.padding(top = 6.dp))
    }
    // Where the week ends at this pace, once a quarter of it has gone by.
    if (m.week.budgetKes > 0 && m.week.elapsed >= 0.25) {
        val end = m.week.projectedKes
        Text(
            "At this pace the week ends near KSh ${kes(end)}" + if (end > m.week.budgetKes) ", ${kes(end - m.week.budgetKes)} over." else ", within budget.",
            style = Hud.words(14.sp, if (end > m.week.budgetKes) Hud.RedText else Hud.Muted),
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    val i = state.moneyInsight ?: return
    // The last seven days, one bar each, a dashed line at his daily budget; a day over it in red.
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HudLabel("LAST 7 DAYS", Hud.Violet)
        val budget = m.today.budgetKes
        val most = maxOf(i.days.maxOf { it.kes }, budget).coerceAtLeast(1.0)
        Box(Modifier.fillMaxWidth().height(72.dp)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                i.days.forEach { d ->
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                        val over = d.kes > budget && budget > 0
                        Box(Modifier.fillMaxWidth().height((56 * (d.kes / most)).coerceAtLeast(2.0).dp).clip(RoundedCornerShape(2.dp)).background(if (over) Hud.Red else if (d.today) Hud.Violet else Hud.Violet.copy(alpha = 0.45f)))
                        Text(d.label.uppercase(), style = Hud.mono(10.sp, if (d.today) Hud.Text else Hud.Faint), modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            if (budget > 0) {
                Canvas(Modifier.fillMaxWidth().height(56.dp)) {
                    val y = size.height * (1f - (budget / most).toFloat())
                    drawLine(Hud.Muted, Offset(0f, y), Offset(size.width, y), 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
                }
            }
        }
        if (budget > 0) Text("Dashed line: your daily budget, KSh ${kes(budget)}", style = Hud.mono(10.sp, Hud.Faint))
        if (i.sampleDays >= 5) Text("Your usual day: KSh ${kes(i.low)}–${kes(i.high)} · middle ${kes(i.median)}", style = Hud.words(14.sp, Hud.Muted))
    }
}

/**
 * HABITS + SAVING: when and where it goes (four weeks), what Skye noticed with how sure it is, and a first saving buffer.
 * Each block stays hidden until there is enough data (spec §6). Nothing here is invented: every number is his ledger's.
 */
@Composable
internal fun MoneyHabits(state: HomeUiState) {
    fun kes(x: Double) = com.jarvis.app.sensors.MoneyInsights.kes(x)
    val i = state.moneyInsight
    if (i == null) {
        Text("Not enough M-Pesa messages yet to see your habits.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(top = 16.dp))
        return
    }
    // How sure Skye is: two weeks of days is a habit; less is still learning.
    val sure = i.sampleDays >= 14
    Text(if (sure) "From ${i.sampleDays} days of your M-Pesa messages." else "Still learning: ${i.sampleDays} days of M-Pesa messages so far.", style = Hud.mono(11.sp, Hud.Faint), modifier = Modifier.padding(top = 14.dp))
    // When it goes: four parts of the day, each with its share of four weeks.
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            HudLabel("WHEN YOU SPEND", Hud.Violet)
            Spacer(Modifier.weight(1f))
            i.peakHour?.let { Text("PEAK %02d:00".format(it), style = Hud.mono(11.sp, Hud.Muted)) }
        }
        i.bands.forEach { b ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(b.name, style = Hud.words(14.sp, Hud.Text), modifier = Modifier.width(92.dp))
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF1E1813))) {
                    if (b.share > 0) Box(Modifier.fillMaxWidth(b.share.toFloat().coerceIn(0.02f, 1f)).fillMaxHeight().background(Hud.Violet))
                }
                Text("${(b.share * 100).toInt()}%", style = Hud.mono(12.sp, Hud.Muted), modifier = Modifier.width(44.dp).padding(start = 8.dp))
            }
        }
    }

    // Where it goes.
    if (i.top.isNotEmpty()) {
        Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HudLabel("WHERE IT GOES · 4 WEEKS", Hud.Violet)
            i.top.forEach { (who, v) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(who, style = Hud.words(14.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("KSh ${kes(v)}", style = Hud.mono(12.sp, Hud.Muted))
                }
            }
            if (i.feesKes > 0) Text("Fees KSh ${kes(i.feesKes)}", style = Hud.words(13.sp, Hud.Faint))
        }
    }

    // Tips, each with its number.
    if (i.tips.isNotEmpty()) {
        Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HudLabel("TIPS", Hud.Violet)
            i.tips.forEach { t ->
                Row {
                    Box(Modifier.padding(top = 7.dp).size(5.dp).background(Hud.Violet))
                    Text(t, style = Hud.words(14.sp, Hud.Text), modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
    }
    // Saving (spec §6): no goal of his yet, so a first buffer is suggested, from his own usual week, never invented.
    if (i.sampleDays >= 7 && i.median > 0) {
        Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HudLabel("SAVING", Hud.Violet)
            Text("No saving goal yet. A first buffer: one usual week, about KSh ${kes(i.median * 7)}.", style = Hud.words(14.sp, Hud.Text))
            Text("Your middle day is KSh ${kes(i.median)}; a week of it covers a bad week without Fuliza.", style = Hud.words(13.sp, Hud.Muted))
        }
    }
}

/** A 36dp two-or-three-way switch inside a tab, the active part underlined in the tab's accent. */
@Composable
internal fun Segmented(labels: List<String>, selected: Int, accent: Color, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().height(36.dp).border(1.dp, Hud.Line, RoundedCornerShape(4.dp))) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).fillMaxHeight().background(if (on) accent.copy(alpha = 0.12f) else Color.Transparent).clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                // A long label (TRANSACTIONS) tightens rather than wrapping onto two lines.
                Text(label, style = Hud.mono(if (label.length > 8) 9.sp else 10.sp, if (on) accent else Hud.Faint, if (label.length > 8) 0.5.sp else 2.sp), maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * Where a thing stands, as a 10dp mark before it (spec §5): CONFIRMED a filled dot, PREDICTED a dashed ring, UNCONFIRMED
 * a thin ring (its time passed and nothing says what happened, never "missed"), COMPLETED a tick. CANCELLED rows are
 * struck through on their own; nothing known draws nothing.
 */
@Composable
internal fun StatusMark(status: com.jarvis.app.ui.CommitStatus?, modifier: Modifier = Modifier) {
    val label =
        when (status) {
            com.jarvis.app.ui.CommitStatus.CONFIRMED -> "confirmed"
            com.jarvis.app.ui.CommitStatus.PREDICTED -> "predicted"
            com.jarvis.app.ui.CommitStatus.UNCONFIRMED -> "not confirmed"
            com.jarvis.app.ui.CommitStatus.COMPLETED -> "done"
            com.jarvis.app.ui.CommitStatus.CANCELLED -> "cancelled"
            null -> null
        }
    Canvas(modifier.size(10.dp).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)) {
        val r = size.minDimension / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        when (status) {
            com.jarvis.app.ui.CommitStatus.CONFIRMED -> drawCircle(Hud.Orange, r * 0.8f, c)
            com.jarvis.app.ui.CommitStatus.PREDICTED -> drawCircle(Hud.Muted, r * 0.8f, c, style = Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 3f))))
            com.jarvis.app.ui.CommitStatus.UNCONFIRMED -> drawCircle(Hud.Faint, r * 0.8f, c, style = Stroke(1f))
            com.jarvis.app.ui.CommitStatus.COMPLETED -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(size.width * 0.12f, size.height * 0.55f)
                    lineTo(size.width * 0.42f, size.height * 0.85f)
                    lineTo(size.width * 0.9f, size.height * 0.2f)
                }
                drawPath(p, Hud.Teal, style = Stroke(1.8f))
            }
            com.jarvis.app.ui.CommitStatus.CANCELLED -> {
                drawLine(Hud.Disabled, Offset(0f, 0f), Offset(size.width, size.height), 1.5f)
                drawLine(Hud.Disabled, Offset(size.width, 0f), Offset(0f, size.height), 1.5f)
            }
            null -> Unit
        }
    }
}
