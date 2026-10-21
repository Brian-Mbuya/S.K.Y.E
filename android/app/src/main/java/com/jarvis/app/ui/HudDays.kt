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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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

private fun hm(t: ZonedDateTime?) = t?.let { "%02d:%02d".format(it.hour, it.minute) }.orEmpty()

/**
 * TODAY, as the canvas draws it (2026-10-14): the day as a strip from 08:00 to 22:00 with now on it; the schedule —
 * NOW, then each thing's time, its room and end, LEAVE when he must go, AT HILLSIDE when he is elsewhere; a clash as one
 * card that asks him to keep one; then TO DO, ticked from here. A tap on a thing opens it.
 */
@Composable
internal fun HudToday(state: HomeUiState, actions: HomeActions) {
    val now = ZonedDateTime.now()
    val timed = state.today.filter { it.at != null && !it.tentative && it.at.toLocalDate() == now.toLocalDate() }.sortedBy { it.at }
    HudTitle("TODAY", Hud.Orange, TodayLine, right = state.kicker.substringBefore(" · ").uppercase())
    DayStrip(timed, now)
    val pairs = clashes(timed.filter { it.routine || it.classId != null || it.reminderId == null })
    val inPair = pairs.flatMap { listOf(it.first, it.second) }.toSet()
    Column(Modifier.padding(top = 10.dp)) {
        if (timed.isEmpty()) Text("Nothing on the clock today.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(vertical = 10.dp))
        timed.forEach { row ->
            val pair = pairs.firstOrNull { it.first == row }
            when {
                pair != null -> ClashCard(pair.first, pair.second, onKeep = { keep -> actions.drop(if (keep == pair.first) pair.second else pair.first) })
                row in inPair -> Unit
                row.exercises.isNotEmpty() -> TimelineRow(row, last = false, onTick = actions.tick, gym = actions.gym, onHold = actions.hold, onMaybe = actions.maybe)
                else -> ScheduleRow(row, state.body.place, onOpen = { actions.hold(row) })
            }
        }
    }
    // What he has to do: tasks and the coursework he is carrying.
    val todo = state.today.filter { it.at == null && !it.fixed } + state.coursework
    if (todo.isNotEmpty()) {
        HudLabel("TO DO · ${todo.size}", modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
        todo.forEachIndexed { i, row -> TodoRow(row, last = i == todo.lastIndex, onTick = { actions.tick(row.taskId ?: row.id) }, onOpen = { actions.hold(row) }) }
    }
    SkyeRead(state.heard.filter { it.readAs.isNotBlank() }, actions)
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
private fun DayStrip(rows: List<Row>, now: ZonedDateTime) {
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
            if (nowMin in from..to) drawRect(Hud.Orange, Offset(x(nowMin) - 1f, -8f), Size(2.dp.toPx(), size.height + 16f))
        }
        listOf(8, 12, 16, 20).forEach { h ->
            val f = (h * 60 - from) / (to - from).toFloat()
            Text("%02d".format(h), style = Hud.mono(10.sp), modifier = Modifier.padding(start = w * f, top = 44.dp))
        }
    }
}

/** One thing on the schedule: its time (NOW while on), what and where, and a tag — LEAVE, AT HILLSIDE, DUE. */
@Composable
private fun ScheduleRow(row: Row, place: String, onOpen: () -> Unit) {
    val leave = row.pill.takeIf { it.startsWith("leave by") }?.removePrefix("leave by ")
    val elsewhere = row.live && row.classId != null && place.isNotBlank() && !place.equals("Lecture hall", ignoreCase = true) && !place.equals("Campus", ignoreCase = true)
    Row(
        Modifier.fillMaxWidth().clickable { onOpen() }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (row.live) "NOW" else row.time, style = Hud.mono(13.sp, if (row.live) Hud.Orange else Hud.Muted), modifier = Modifier.width(52.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = row.meta.replace("until ", "to ")
            if (sub.isNotBlank()) Text(sub, style = Hud.words(12.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            elsewhere -> HudTag("AT ${place.uppercase()}", Hud.Amber)
            leave != null -> HudTag("LEAVE $leave", Hud.Orange, filled = true)
            row.pill == "due" -> HudTag("DUE", Hud.Violet)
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

/** One thing to do: a box to tick, its words, where it came from; coursework with its kind. */
@Composable
private fun TodoRow(row: Row, last: Boolean, onTick: () -> Unit, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(20.dp).clip(RoundedCornerShape(3.dp)).border(1.5.dp, Hud.Orange, RoundedCornerShape(3.dp)).clickable { onTick() })
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).clickable { onOpen() }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val kind = if (row.coursework) Regex("""\b(CAT|ASSIGNMENT|PROJECT|EXAM|TEST)\b""", RegexOption.IGNORE_CASE).find(row.title)?.value?.uppercase() else null
                if (kind != null) {
                    Text(kind, style = Hud.mono(11.sp, Hud.Violet), modifier = Modifier.border(1.dp, CatLine).padding(horizontal = 5.dp, vertical = 1.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (kind != null) row.title.replace(Regex("""\s*[—-]?\s*\b$kind\b""", RegexOption.IGNORE_CASE), "").trim() else row.title, style = Hud.words(15.sp, Hud.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val sub = row.meta.ifBlank { if (row.coursework) "no date yet" else "" }
            if (sub.isNotBlank()) Text(sub, style = Hud.words(12.sp, Hud.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // Where it happens (2026-10-14): ONLINE, IN TOWN, AT CAMPUS …; nothing for anywhere.
        if (row.where.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            HudTag(row.where, if (row.where == "ONLINE") Hud.Blue else Hud.Amber)
        }
    }
    if (!last) HudRule()
}

/**
 * WEEK, as the canvas draws it (2026-10-14): what he has on M-Pesa and how long it lasts at his own pace, the week's
 * spending against its budget, today's; then his classes day by day with how often he made each unit.
 */
@Composable
internal fun HudWeek(state: HomeUiState) {
    val today = LocalDate.now()
    val sunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    val saturday = sunday.plusDays(6)
    fun d(x: LocalDate) = x.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase() + " " + x.dayOfMonth
    HudTitle("WEEK", Hud.Violet, Hud.VioletLine, right = "${d(sunday)} – ${d(saturday)}")
    state.money?.let { m -> Money(m, state.moneyRunwayLine) }
    HudRule(modifier = Modifier.padding(top = 16.dp))
    Column(Modifier.padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel("CLASSES", modifier = Modifier.weight(1f))
            Text("●", style = Hud.mono(10.sp, Hud.Violet))
            Text(" WENT  ", style = Hud.mono(10.sp))
            Text("○", style = Hud.mono(10.sp, Hud.Red))
            Text(" MISSED", style = Hud.mono(10.sp))
        }
        state.weekClasses.forEach { day ->
            Text(day.label, style = Hud.mono(11.sp, if (day.today) Hud.Orange else Hud.Faint, 2.sp), modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            if (day.classes.isEmpty()) Text(day.note.ifBlank { "No classes" }, style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(start = 56.dp, top = 5.dp, bottom = 5.dp))
            day.classes.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.time, style = Hud.mono(12.sp, if (c.time < "08:00") Hud.Amber else Hud.Muted), modifier = Modifier.width(46.dp))
                    Spacer(Modifier.width(10.dp))
                    Row(Modifier.weight(1f)) {
                        Text(c.unit, style = Hud.words(14.sp, Hud.Text), maxLines = 1)
                        if (c.venue.isNotBlank()) Text(" · ${c.venue}", style = Hud.words(14.sp, Hud.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (c.clash) HudTag("CLASH", Hud.Red) else Dots(c.went, c.of)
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

@Composable
private fun Money(m: com.jarvis.app.sensors.MoneySummary, runwayLine: String) {
    fun kes(x: Double) = "%,d".format(x.toLong())
    Column(Modifier.padding(top = 18.dp)) {
        HudLabel("MONEY", Hud.Violet)
        val have = m.position.balanceKes
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.Bottom) {
            Text(have?.let { "KSh ${kes(it)}" } ?: "KSh —", style = Hud.mono(36.sp, Hud.Text))
            Text(" on M-Pesa", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(bottom = 4.dp))
        }
        if (m.position.fulizaOutstandingKes > 0) Text("Fuliza owed KSh ${kes(m.position.fulizaOutstandingKes)}" + (m.position.fulizaDue?.let { " · due $it" } ?: ""), style = Hud.words(13.sp, Hud.Red))
        m.runway?.let { r ->
            val lasts = if (r.days < 1) "today" else if (r.days < 2) "tomorrow" else "about ${r.days.toInt()} days"
            Text("Lasts $lasts at your usual KSh ${kes(r.perDayKes)}/day", style = Hud.words(14.sp, Hud.Amber), modifier = Modifier.padding(top = 6.dp))
        } ?: run { if (runwayLine.isNotBlank()) Text(runwayLine, style = Hud.words(14.sp, Hud.Amber), modifier = Modifier.padding(top = 6.dp)) }
        val week = m.week
        if (week.budgetKes > 0) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 16.dp).height(52.dp)) {
                val w = maxWidth
                val span = maxOf(week.spentKes, week.budgetKes) * 1.12
                fun at(x: Double) = w * (x / span).toFloat().coerceIn(0f, 1f)
                Text("THIS WEEK", style = Hud.mono(10.sp, Hud.Faint, 1.sp))
                Text("BUDGET ${kes(week.budgetKes)}", style = Hud.mono(10.sp), modifier = Modifier.padding(start = (at(week.budgetKes) - 70.dp).coerceAtLeast(80.dp)))
                Box(Modifier.padding(top = 18.dp).fillMaxWidth().height(10.dp).background(Hud.Line3))
                Box(Modifier.padding(top = 18.dp).width(at(minOf(week.spentKes, week.budgetKes))).height(10.dp).background(Hud.Violet))
                if (week.spentKes > week.budgetKes) Box(Modifier.padding(start = at(week.budgetKes), top = 18.dp).width(at(week.spentKes) - at(week.budgetKes)).height(10.dp).background(Hud.Red))
                Box(Modifier.padding(start = at(week.budgetKes), top = 14.dp).width(2.dp).height(18.dp).background(Hud.Text))
                Text("KSh ${kes(week.spentKes)}", style = Hud.mono(12.sp, Hud.Text), modifier = Modifier.padding(top = 34.dp))
                val over = week.spentKes - week.budgetKes
                Text(if (over > 0) "+${kes(over)} OVER" else "${kes(-over)} LEFT", style = Hud.mono(12.sp, if (over > 0) Hud.Red else Hud.Teal), modifier = Modifier.align(Alignment.TopEnd).padding(top = 34.dp))
            }
        }
        if (m.today.budgetKes > 0) {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Text("TODAY", style = Hud.mono(12.sp, Hud.Muted), modifier = Modifier.weight(1f))
                Text("KSh ${kes(m.today.spentKes)} of ${kes(m.today.budgetKes)}", style = Hud.mono(12.sp, Hud.Muted))
            }
        }
    }
}

/** How often he made a unit: a filled dot for each class he went to, a hollow red one for each missed, at most six. */
@Composable
private fun Dots(went: Int, of: Int) {
    if (of <= 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        val shown = minOf(of, 6)
        val filled = minOf(went, shown)
        repeat(filled) { Box(Modifier.size(8.dp).clip(CircleShape).background(Hud.Violet)) }
        repeat(shown - filled) { Box(Modifier.size(7.dp).clip(CircleShape).border(1.dp, Hud.Red, CircleShape)) }
    }
}
