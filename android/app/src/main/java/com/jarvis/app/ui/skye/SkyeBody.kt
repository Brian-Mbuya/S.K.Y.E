package com.jarvis.app.ui.skye

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Row as DayRow
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * BODY (board "Body", v3 B1–B6): the watch chip (linked with its battery, not seen for a while, or phone only; a tap
 * opens Settings), Skye's one verdict line, three tiles (SLEEP, STEPS, HEART; with no watch HEART is "+ Add a watch")
 * where the chosen tile picks the chart under them, and the gym card with its nudge (MOVE, then UNDO) and its exercises.
 * Opening the gym hides the chart so the page never scrolls.
 */
@Composable
fun SkyeBody(
    state: HomeUiState,
    insets: PageInsets,
    onConnect: () -> Unit,
    onGymMark: (Int, Boolean) -> Unit,
    onSettings: () -> Unit = {},
    onMoveGym: (DayRow, LocalTime) -> Unit = { _, _ -> },
    onTake: (DayRow) -> Unit = {},
    onUndoTake: (DayRow) -> Unit = {},
    onCoachAlarm: () -> Unit = {},
) {
    val t = T
    val b = state.body
    val on = b.slept.isNotBlank() || b.steps != null || b.heartRate != null || b.watchLinked || b.week.any { it.steps != null || it.sleepMinutes != null }
    val watch = BodyBoard.watch(b)
    val gym: DayRow? = state.today.firstOrNull { it.exercises.isNotEmpty() }
    var tile by rememberSaveable { mutableStateOf("sleep") }
    var gymOpen by rememberSaveable { mutableStateOf(false) }
    val tileKey = if (watch == BodyBoard.Watch.NONE && tile == "heart") "sleep" else tile
    PageColumn(insets, gap = 14.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text("BODY", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)), modifier = Modifier.weight(1f))
            WatchChip(if (on) watch else null, b, onSettings)
        }
        if (!on) {
            Panel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // With activity allowed the phone is already counting: say so, not "off" (2026-12-01, fresh-phone run).
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val counting = android.os.Build.VERSION.SDK_INT < 29 || androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    Kicker(if (counting) "BODY · STARTING" else "BODY IS OFF", t.skyeText)
                    Text(if (counting) "Counting your steps from now" else "Let Skye see your steps and sleep", style = words(20f, t.text, FontWeight.SemiBold, 1.25f))
                    Text(if (counting) "A watch adds sleep and heart." else "Phone alone, or any watch.", style = words(14f, t.sub, lineHeight = 1.5f))
                    PrimaryButton(if (counting) "ADD A WATCH" else "CONNECT HEALTH CONNECT", onConnect, Modifier.fillMaxWidth())
                }
            }
            return@PageColumn
        }
        Text(
            buildAnnotatedString {
                withStyle(mono(11f, t.skyeText, 0.14f).toSpanStyle()) { append("SKYE  ") }
                append(BodyBoard.verdict(b))
            },
            style = words(17f, t.text, FontWeight.SemiBold),
            maxLines = 2,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val sleepMin = minutesOf(b.slept)
            Tile("SLEEP", sleepMin?.let { "${it / 60}h ${it % 60}m" } ?: "—", "", if (watch == BodyBoard.Watch.NONE) "estimate" else "goal 8h", (sleepMin ?: 0) / 480f, t.sleep, tileKey == "sleep", false, Modifier.weight(1f)) { tile = "sleep"; gymOpen = false }
            Tile("STEPS", b.steps?.let { MoneyView.fmt(it) } ?: "—", "", "goal ${MoneyView.fmt(b.stepsGoal)}", (b.steps ?: 0).toFloat() / b.stepsGoal.coerceAtLeast(1), t.steps, tileKey == "steps", false, Modifier.weight(1f)) { tile = "steps"; gymOpen = false }
            if (watch == BodyBoard.Watch.NONE) {
                Column(
                    Modifier.weight(1f).heightIn(min = 92.dp).border(1.dp, t.edge).clickable(role = Role.Button, onClick = onSettings).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Text("HEART", style = mono(11f, t.sub, 0.12f))
                    Text("+ Add a watch", style = words(14f, t.accentText, FontWeight.SemiBold))
                }
            } else {
                val lost = watch == BodyBoard.Watch.LOST
                Tile(
                    // No live reading: his resting rate is the number, not a dash (2026-12-01).
                    "HEART", (b.heartRate ?: b.sitting)?.toString() ?: "—", "bpm",
                    if (b.heartRate == null && b.sitting != null) "resting" else if (lost) b.heartAge.ifBlank { "not seen" } else b.sitting?.let { "resting $it" } ?: "today",
                    (b.heartRate ?: 0) / 180f, t.heart, tileKey == "heart", live = watch == BodyBoard.Watch.LINKED && b.heartRate != null, Modifier.weight(1f),
                ) { tile = "heart"; gymOpen = false }
            }
        }
        if (!gymOpen) {
            when (tileKey) {
                "heart" -> HeartChart(b)
                "steps" -> Bars("Steps · 7 days", b.week.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.let { "avg " + MoneyView.fmt(it.sum() / it.size) }.orEmpty(), b.week.map { it.date to it.steps?.toFloat() }, b.stepsGoal.toFloat(), t.steps)
                else -> {
                    LastNight(b)
                    Bars("Last 7 nights", b.week.mapNotNull { it.sleepMinutes }.takeIf { it.isNotEmpty() }?.let { val a = it.sum() / it.size; "avg ${a / 60}h ${a % 60}m" }.orEmpty(), b.week.map { it.date to it.sleepMinutes?.toFloat() }, 540f, t.sleep)
                }
            }
        }
        GymCard(state, gym, gymOpen, { gymOpen = !gymOpen }, onGymMark, onMoveGym, onTake, onUndoTake)
        // Skye's one body advice, back (2026-11-25, "where are the healthy life choices … when am I supposed to sleep"):
        // the coach's line for tonight (bed by, after a short night, before an early class), with its alarm when it has one.
        // Every body line the coach has, one at a time — a tap shows the next (2026-12-01: only the first of up to four,
        // sleep, gym, steps and meals, ever reached him). The task line is on TASKS.
        val bodyTips = b.coach.filter { it.isNotBlank() && !it.startsWith("Finish what's carried over") }
        var tipAt by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        val tip = bodyTips.getOrNull(tipAt % bodyTips.size.coerceAtLeast(1)) ?: b.tonight.takeIf { it.isNotBlank() }?.let { "Bed by ${it.substringBefore(" →")} tonight" }
        if (tip != null && !gymOpen) {
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TipPanel(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 14.dp, top = 12.dp, end = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Kicker(if (bodyTips.size > 1) "SKYE · ${tipAt % bodyTips.size + 1}/${bodyTips.size} ›" else "SKYE · TONIGHT", t.skyeText)
                        Text(tip, style = words(15f, t.text, FontWeight.SemiBold, 1.3f), modifier = Modifier.clickable { tipAt++ })
                    }
                    if (b.coachAlarm.isNotBlank()) SkyeButton("ALARM ${b.coachAlarm}", onCoachAlarm, height = 40.dp)
                }
            }
        }
    }
}

/** The pure parts of BODY, tested in [com.jarvis.app.ui.skye.BodyBoardTest]. */
object BodyBoard {
    enum class Watch { LINKED, LOST, NONE }

    /** Linked and heard in the last 30 minutes; linked once but not heard since; or no watch. */
    fun watch(b: com.jarvis.app.ui.Body): Watch =
        when {
            !b.watchLinked && b.watchSyncedMinutes == null && b.watchBattery == null -> Watch.NONE
            (b.watchSyncedMinutes ?: Long.MAX_VALUE) <= 30 -> Watch.LINKED
            else -> Watch.LOST
        }

    /** "LINKED · 64%", "NOT SEEN 2H", "PHONE ONLY". */
    fun watchLabel(w: Watch, b: com.jarvis.app.ui.Body): String =
        when (w) {
            Watch.LINKED -> "LINKED" + (b.watchBattery?.let { " · $it%" } ?: "")
            Watch.LOST -> b.watchSyncedMinutes?.let { m -> if (m < 60) "NOT SEEN ${m}M" else "NOT SEEN ${m / 60}H" } ?: "NOT SEEN"
            Watch.NONE -> "PHONE ONLY"
        }

    /** One line, the board's "Rested, but slept late." */
    fun verdict(b: com.jarvis.app.ui.Body): String {
        b.sleepVerdict.takeIf { it.isNotBlank() }?.let { return it.substringBefore(". ").trimEnd('.') + "." }
        val m = minutesOf(b.slept) ?: return if ((b.steps ?: 0) > b.stepsGoal / 2) "Moving well today." else "No sleep read for last night."
        return when {
            m >= 450 -> "Rested."
            m >= 360 -> "A little short on sleep."
            else -> "Short night. Go easy."
        }
    }
}

@Composable
private fun WatchChip(w: BodyBoard.Watch?, b: com.jarvis.app.ui.Body, onSettings: () -> Unit) {
    val t = T
    val label = w?.let { BodyBoard.watchLabel(it, b) } ?: "OFF"
    // Board Body: ok #0E8A5F / #3DDC97, bad #C62828 / #FF6B6B.
    val dot = when (w) { BodyBoard.Watch.LINKED -> if (t.dark) Color(0xFF3DDC97) else Color(0xFF0E8A5F); BodyBoard.Watch.LOST -> t.warn; else -> t.sub }
    val aria = when (w) {
        BodyBoard.Watch.LINKED -> "Watch linked" + (b.watchBattery?.let { ", battery $it percent" } ?: "")
        BodyBoard.Watch.LOST -> "Watch not seen lately. Open settings"
        BodyBoard.Watch.NONE -> "No watch. Add one in settings"
        null -> "Body is off"
    }
    Panel(Modifier.height(40.dp).width(androidx.compose.foundation.layout.IntrinsicSize.Max).semantics { contentDescription = aria }, corner = 8.dp, onClick = onSettings) {
        Row(Modifier.fillMaxHeight().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.size(14.dp, 18.dp)) {
                val s = size.width / 14f
                val st = Stroke(1.6f * s)
                drawLine(t.text, Offset(4f * s, 1f * s), Offset(10f * s, 1f * s), 1.6f * s)
                drawLine(t.text, Offset(4f * s, 17f * s), Offset(10f * s, 17f * s), 1.6f * s)
                drawRoundRect(t.text, Offset(1.5f * s, 3.5f * s), Size(11f * s, 11f * s), androidx.compose.ui.geometry.CornerRadius(2f * s), style = st)
            }
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Text(label, style = mono(12f, t.text, 0.06f), maxLines = 1)
        }
    }
}

@Composable
private fun Tile(label: String, value: String, unit: String, note: String, fraction: Float, color: Color, on: Boolean, live: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val t = T
    Panel(modifier.semantics { contentDescription = "$label $value $unit $note" }, edge = if (on) color else t.edge, edgeWidth = if (on) 2.dp else 1.dp, corner = 10.dp, onClick = onPick) {
        Column(Modifier.padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = mono(11f, t.sub, 0.12f), modifier = Modifier.weight(1f))
                if (live) Box(Modifier.size(14.dp).clip(CircleShape).background(t.heart.copy(alpha = 0.22f)), contentAlignment = Alignment.Center) { Box(Modifier.size(8.dp).clip(CircleShape).background(t.heart)) }
            }
            Text(
                buildAnnotatedString {
                    append(value)
                    if (unit.isNotBlank()) withStyle(SpanStyle(fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight.Normal, color = t.sub)) { append(" $unit") }
                },
                style = words(21f, t.text, FontWeight.SemiBold),
                maxLines = 1,
            )
            Box(Modifier.fillMaxWidth().height(4.dp).background(t.track)) { Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color)) }
            Text(note, style = words(12f, t.sub), maxLines = 2)
        }
    }
}

/** Last night on a 22:00 → 10:00 strip, his usual bedtime marked (board: "▲ usual 00:40"). */
@Composable
private fun LastNight(b: com.jarvis.app.ui.Body) {
    val t = T
    if (b.sleepBed.isBlank() || b.sleepWake.isBlank()) {
        Text("No reading for last night yet", style = words(14f, t.sub), modifier = Modifier.padding(horizontal = 2.dp))
        return
    }
    fun pos(hhmm: String): Float {
        val (h, m) = hhmm.split(":").map { it.toIntOrNull() ?: 0 }
        val mins = (h * 60 + m - 22 * 60).let { if (it < 0) it + 1440 else it }
        return (mins / 720f).coerceIn(0f, 1f)
    }
    val from = pos(b.sleepBed)
    val to = pos(b.sleepWake).coerceAtLeast(from)
    val usual = b.usualBed.takeIf { Regex("""\d{2}:\d{2}""").matches(it) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text("Last night", style = words(14f, t.text), modifier = Modifier.weight(1f))
            Text("${b.sleepBed} → ${b.sleepWake}", style = mono(12f, t.sub))
        }
        Box(Modifier.fillMaxWidth().height(18.dp).background(t.track)) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(t.sleep, Offset(size.width * from, 0f), Size(size.width * (to - from), size.height))
                usual?.let { u -> drawRect(t.skye, Offset(size.width * pos(u) - 1f, -4.dp.toPx()), Size(2.dp.toPx(), size.height + 8.dp.toPx())) }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text("22:00", style = mono(11f, t.sub))
            Text(usual?.let { "▲ usual $it" }.orEmpty(), style = mono(11f, t.skyeText), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text("10:00", style = mono(11f, t.sub))
        }
        if (b.screen.isNotBlank() && b.sleepSource.contains("phone", ignoreCase = true)) Text("Phone until ${b.sleepBed}", style = words(13f, t.sub))
    }
}

/** Seven bars, today's in colour (board: "Last 7 nights avg 7h 22m", "Steps · 7 days avg 3,830"). */
@Composable
private fun Bars(title: String, side: String, days: List<Pair<java.time.LocalDate, Float?>>, top: Float, color: Color) {
    val t = T
    if (days.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            Text(title, style = words(14f, t.text), modifier = Modifier.weight(1f))
            Text(side, style = mono(12f, t.sub))
        }
        Row(Modifier.fillMaxWidth().height(80.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEachIndexed { i, (d, v) ->
                val last = i == days.lastIndex
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        val f = ((v ?: 0f) / top).coerceIn(0.05f, 1f)
                        Box(Modifier.fillMaxWidth().fillMaxHeight(f).background(if (last) color else t.track))
                    }
                    Text(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, Locale.ENGLISH), style = mono(11f, if (last) t.text else t.sub), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** Today's heart rate as a line, his resting rate dashed under it (board: "Heart today 52–128"). */
@Composable
private fun HeartChart(b: com.jarvis.app.ui.Body) {
    val t = T
    val pts = b.pulseDay
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text("Heart today", style = words(14f, t.text), modifier = Modifier.weight(1f))
            if (pts.isNotEmpty()) Text("${pts.minOf { it.second }}–${pts.maxOf { it.second }}", style = mono(12f, t.sub))
        }
        if (pts.size < 2) {
            Text("No heart readings today yet.", style = words(14f, t.sub))
            return
        }
        val nowMin = pts.maxOf { it.first }.coerceAtLeast(1)
        fun y(v: Int, h: Float) = h - ((v - 40).coerceIn(0, 100) * h / 100f)
        Canvas(Modifier.fillMaxWidth().height(80.dp).semantics { contentDescription = "Heart rate today, ${pts.minOf { it.second }} to ${pts.maxOf { it.second }} bpm" }) {
            b.sitting?.let { r -> drawLine(t.track, Offset(0f, y(r, size.height)), Offset(size.width, y(r, size.height)), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))) }
            val p = Path()
            pts.forEachIndexed { i, (m, v) -> val x = size.width * m / nowMin; if (i == 0) p.moveTo(x, y(v, size.height)) else p.lineTo(x, y(v, size.height)) }
            drawPath(p, t.heart, style = Stroke(2.dp.toPx()))
            drawCircle(t.heart, 3.5.dp.toPx(), Offset(size.width, y(pts.last().second, size.height)))
        }
        Row(Modifier.fillMaxWidth()) {
            Text("00:00", style = mono(11f, t.sub))
            Text(b.sitting?.let { "- - resting $it" }.orEmpty(), style = mono(11f, t.sub), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text("NOW", style = mono(11f, t.sub))
        }
    }
}

/**
 * The gym card (v3 B5): "Gym · Upper A · 16:45", "1 of 6 done", OPEN ▼; Skye's nudge under it when a better time is
 * free today (MOVE, then UNDO); the exercises, each ticked. A day with no session says when the next is (U1), and offers
 * a free stretch when Skye has one (a gym he cancelled this morning, 2026-11-24).
 */
@Composable
private fun GymCard(
    state: HomeUiState,
    gym: DayRow?,
    open: Boolean,
    onToggle: () -> Unit,
    onGymMark: (Int, Boolean) -> Unit,
    onMoveGym: (DayRow, LocalTime) -> Unit,
    onTake: (DayRow) -> Unit,
    onUndoTake: (DayRow) -> Unit,
) {
    val t = T
    val offer = state.suggestions.firstOrNull { it.id.startsWith("suggest:gym") && it.at != null }
    var moved by rememberSaveable { mutableStateOf<String?>(null) }
    var took by rememberSaveable { mutableStateOf(false) }
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    Panel {
        Column {
            if (gym != null) {
                val n = gym.exercises.count { it.done }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable(role = Role.Button, onClick = onToggle).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(8.dp).background(t.skye))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(listOf(gym.title, gym.time).filter { it.isNotBlank() }.joinToString(" · "), style = words(16f, t.text, FontWeight.SemiBold), maxLines = 2)
                        Text((moved?.let { "Moved to $it · " } ?: "") + "$n of ${gym.exercises.size} done", style = words(13f, t.sub))
                    }
                    Text(if (open) "HIDE ▲" else "OPEN ▼", style = mono(12f, t.sub))
                }
                // A free stretch today the gym fits better (an offer Skye made for the gym at another time).
                val to = offer?.at?.takeIf { gym.at == null || it.toLocalTime() != gym.at.toLocalTime() }
                if (!open && (to != null || moved != null)) {
                    Nudge(
                        if (moved != null) "Moved." else "Free at ${to!!.format(clock)}. Move it there?",
                        if (moved != null) "UNDO" else "MOVE",
                        moved != null,
                    ) {
                        val back = moved
                        if (back == null) {
                            moved = to!!.format(clock)
                            onMoveGym(gym, to.toLocalTime())
                        } else {
                            moved = null
                            gym.at?.let { onMoveGym(gym, it.toLocalTime()) }
                        }
                    }
                }
                if (open) {
                    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp)) {
                        gym.exercises.forEach { e ->
                            Hairline()
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Checkbox) { onGymMark(e.index, !e.done) },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.size(22.dp).clip(cut(5.dp)).background(if (e.done) t.accent else t.sub), contentAlignment = Alignment.Center) {
                                    if (e.done) Text("✓", style = words(14f, t.onAccent, FontWeight.Bold)) else Box(Modifier.size(18.dp).clip(cut(4.dp)).background(t.panel))
                                }
                                Text(e.name, style = words(15f, if (e.skipped) t.sub else t.text), modifier = Modifier.weight(1f), maxLines = 2)
                                Text(e.target, style = mono(13f, t.sub))
                            }
                        }
                    }
                }
            } else {
                val next = (state.tomorrow + state.ahead).firstOrNull { it.title.contains("gym", ignoreCase = true) && it.at != null }
                Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(8.dp).background(t.off))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // Learned from where he went (GymPattern), never "set your gym days" over two months of visits.
                        val b = state.body
                        Text(if (b.gymDayToday) "Gym day · usually ${b.gymUsualTime}" else "No gym today", style = words(16f, t.text, FontWeight.SemiBold))
                        Text(
                            next?.at?.let { "Next · " + it.format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)) + (b.gymUsual.takeIf { u -> u.isNotBlank() }?.let { u -> " · $u" } ?: "") }
                                ?: b.gymUsual.ifBlank { state.nextGym.takeIf { it.isNotBlank() }?.let { "Next · $it" } ?: "No gym visits seen yet." },
                            style = words(13f, t.sub), maxLines = 2,
                        )
                    }
                }
                if (offer?.at != null || took) {
                    Nudge(if (took) "Added." else "Free at ${offer!!.at!!.format(clock)}. Gym then?", if (took) "UNDO" else "ADD", took) {
                        if (!took) { took = true; offer?.let(onTake) } else { took = false; offer?.let(onUndoTake) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Nudge(text: String, action: String, undo: Boolean, onAct: () -> Unit) {
    val t = T
    Row(Modifier.fillMaxWidth().padding(start = 34.dp, end = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(text, style = words(14f, t.skyeText), modifier = Modifier.weight(1f), maxLines = 2)
        if (undo) LinkText(action, onAct, color = t.skyeText, size = 13f)
        else SkyeButton(action, onAct, height = 36.dp)
    }
}
