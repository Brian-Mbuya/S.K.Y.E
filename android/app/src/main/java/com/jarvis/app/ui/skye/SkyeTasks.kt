package com.jarvis.app.ui.skye

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.RecScope
import com.jarvis.app.brain.Recommendation
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.editKind
import com.jarvis.app.ui.Row as DayRow
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * TASKS (board "Tasks", v3 K1–K5). TODAY: SCHEDULE (fixed things, one line each, the next one marked; the gym opens
 * Body; a clash is one row with two short choices) and TO DO (only what is due today, a checkbox each, "+ Add task").
 * WEEK: eight days, folded, a tap opens one; then ANYTIME. Skye's plan card shows on Today only. What the rows hold is
 * worked out in [TasksBoard].
 */
@Composable
fun SkyeTasks(
    state: HomeUiState,
    now: ZonedDateTime,
    insets: PageInsets,
    onRow: (DayRow) -> Unit,
    onBody: () -> Unit,
    onNoted: (String) -> Unit,
    notedClash: Set<String>,
    onRecAct: (Recommendation, InterventionAction) -> Unit,
    onRecHide: (Recommendation, Boolean) -> Unit,
    onTick: (DayRow) -> Unit,
    onAdd: (String) -> Unit,
    onNotGoing: (DayRow) -> Unit,
    onGoing: (DayRow) -> Unit = {},
    onTell: (String) -> Unit = {},
    onTake: (DayRow) -> Unit = {},
    onSkip: (DayRow) -> Unit = {},
    onUndoTake: (DayRow) -> Unit = {},
    onAddDetailed: ((String, java.time.LocalDate?, java.time.LocalTime?, String) -> Unit)? = null,
) {
    val t = T
    var view by rememberSaveable { mutableIntStateOf(0) }
    // Ticked here: struck through and moved to the bottom at once, before the day is read again.
    var ticked by rememberSaveable { mutableStateOf(setOf<String>()) }
    val todos = TasksBoard.todo(state, now)
    val left = todos.count { it.key !in ticked }
    val tick: (String, DayRow) -> Unit = { k, r -> if (k !in ticked) { ticked = ticked + k; onTick(r) } }
    PageColumn(insets, gap = 12.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("TASKS", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)))
                // The board's "THU 19 NOV · 1 LEFT"; when that does not fit one line (large text or display size) the month
                // goes, never the count (G2).
                var short by remember { mutableStateOf(false) }
                Text(
                    now.format(DateTimeFormatter.ofPattern(if (short) "EEE d" else "EEE d MMM", Locale.ENGLISH)).uppercase(Locale.ROOT) + " · $left LEFT",
                    style = mono(12f, t.sub, 0.06f), maxLines = 2,
                    onTextLayout = { if (!short && it.lineCount > 1) short = true },
                )
            }
            Spacer(Modifier.width(8.dp))
            Segmented(listOf("Today", "Week"), view, { view = it }, Modifier.width(140.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (view == 0) {
                // Skye's card first and in the scroll (2026-12-01: pinned at the bottom it covered the last rows).
                // The TASKS plan when there is one, else the next free stretch Skye has filled; then one task tip.
                if (state.recs?.tabs?.get(RecScope.TASKS)?.firstOrNull() != null) PlanCard(state, onRecAct, onRecHide)
                else OfferCard(state, onTake, onSkip, onUndoTake)
                state.taskTip?.let { tip ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Diamond(T.skye, 7.dp, Modifier.padding(top = 7.dp))
                        Text(tip, style = words(14f, T.text, lineHeight = 1.4f))
                    }
                }
                Today(state, now, todos, ticked, tick, onRow, onBody, onNoted, notedClash, onAdd, onNotGoing, onGoing, onTell, onAddDetailed)
            } else Week(state, now, ticked, tick)
        }
    }
}

@Composable
private fun Label(text: String, top: Boolean = false) =
    Text(text, style = mono(11f, T.label, 0.14f), modifier = Modifier.padding(start = 2.dp, bottom = 4.dp, top = if (top) 14.dp else 0.dp))

/** A row's bottom rule (the board's 1 px line between rows). */
private fun Modifier.rule(color: androidx.compose.ui.graphics.Color) = drawBehind { drawLine(color.copy(alpha = 0.16f), Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f) }

@Composable
private fun Today(
    state: HomeUiState,
    now: ZonedDateTime,
    todos: List<TasksBoard.Todo>,
    ticked: Set<String>,
    onTick: (String, DayRow) -> Unit,
    onRow: (DayRow) -> Unit,
    onBody: () -> Unit,
    onNoted: (String) -> Unit,
    notedClash: Set<String>,
    onAdd: (String) -> Unit,
    onNotGoing: (DayRow) -> Unit,
    onGoing: (DayRow) -> Unit,
    onTell: (String) -> Unit,
    onAddDetailed: ((String, java.time.LocalDate?, java.time.LocalTime?, String) -> Unit)? = null,
) {
    val t = T
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val clash = state.collision?.takeIf { it.id !in notedClash && it.at.toLocalDate() == now.toLocalDate() }
    // The clash is one row (board): the two events in it are not rows of their own as well (G6).
    val sched = TasksBoard.schedule(state.today, now).filterNot { r -> clash != null && TasksBoard.inClash(r, clash) }
    val next = TasksBoard.next(sched, now)
    val clashEntry = clash?.let { com.jarvis.app.ui.collisionEntry(state, notedClash, onNoted, ctx).firstOrNull() }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    Column {
        Label("SCHEDULE")
        if (sched.isEmpty() && clash == null) Text("Nothing fixed today.", style = words(15f, t.sub), modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp))
        var clashShown = false
        sched.forEach { r ->
            if (!clashShown && clash != null && clashEntry != null && r.at != null && clash.at.isBefore(r.at)) {
                ClashRow(clash, clashEntry)
                clashShown = true
            }
            // Two things at once (2026-11-25: "gym" at 16:00 beside COSC 464 at 16:00): the one that is not the class says so
            // in red, and a tap opens Move / Not going under it.
            val over = TasksBoard.overlapsClass(r, sched)
            ScheduleRow(r, r === next, now, open = opened == r.id, clashWith = over, onTap = {
                if (over != null && r.editKind() == null) { opened = if (opened == r.id) null else r.id; return@ScheduleRow }
                when {
                    r.exercises.isNotEmpty() -> onBody()
                    r.editKind() != null -> onRow(r)
                    // An event with no sheet of its own (a "maybe" from a chat): a tap opens Not going under it.
                    r.classId == null -> opened = if (opened == r.id) null else r.id
                }
            }, onNotGoing = { opened = null; onNotGoing(r) }, onGoing = { opened = null; onGoing(r) }, onChange = { opened = null; onTell("move ${r.title} to ") })
        }
        if (!clashShown && clash != null && clashEntry != null) ClashRow(clash, clashEntry)

        // A to-do already on the schedule is not listed twice (2026-12-01: "Finish codelabs" at 18:00 and again in TO DO).
        val listed = todos.filterNot { td -> sched.any { r -> r.title.contains(td.title, ignoreCase = true) } }
        Label("TO DO", top = true)
        if (listed.isEmpty()) Text("Nothing due today.", style = words(15f, t.sub), modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp))
        listed.sortedBy { it.key in ticked }.forEach { td -> TodoRow(td, td.key in ticked) { onTick(td.key, td.row) } }
        AddTask(onAdd, onAddDetailed)
        PlanSection(state, now)
    }
}

@Composable
private fun ScheduleRow(r: DayRow, isNext: Boolean, now: ZonedDateTime, open: Boolean, clashWith: String? = null, onTap: () -> Unit, onNotGoing: () -> Unit, onGoing: () -> Unit, onChange: () -> Unit) {
    val t = T
    val gym = r.exercises.isNotEmpty()
    val nowBg = if (t.dark) t.accent.copy(alpha = 0.08f) else t.panel
    val base = Modifier.fillMaxWidth().heightIn(min = 44.dp)
    val shaped =
        if (isNext) base.clip(cut(8.dp)).background(nowBg).drawBehind { drawRect(t.accent, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
        else base.rule(t.line)
    Column(shaped.clickable(role = Role.Button, onClick = onTap).padding(horizontal = 10.dp)) {
        Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(r.time, style = mono(13f, if (clashWith != null) t.warn else if (isNext) t.text else t.sub), modifier = Modifier.widthIn(min = 44.dp), maxLines = 1, softWrap = false)
            // A class's room too (2026-11-25: Home said "COSC 464 · LAB 5", Tasks only "COSC 464").
            val place = r.where.ifBlank { shortMeta(r.meta, "") }.takeUnless { it.startsWith("from ") }.orEmpty()
            // Fewer words (2026-12-01): no "at 14:00" beside a row that already says 13:50, a clash is a red mark (tap for
            // the choices), and the whole title shows, never cut.
            val title = r.title.replace(Regex("""\s+at\s+\d{1,2}:\d{2}(?!\d)"""), "").replace(Regex("""\s*·\s*from .*$"""), "").trim()
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = if (isNext) FontWeight.SemiBold else FontWeight.Normal)) { append(title) }
                    if (place.isNotBlank() && !gym && clashWith == null) withStyle(SpanStyle(color = t.sub, fontWeight = FontWeight.Normal)) { append(" · $place") }
                },
                style = words(15f, t.text),
                modifier = Modifier.weight(1f),
            )
            if (clashWith != null) Box(Modifier.size(10.dp).clip(cut(2.dp)).background(t.warn).semantics { contentDescription = "Clashes with $clashWith" })
            when {
                gym -> Text("${r.progress.ifBlank { "0/${r.exercises.size}" }} ›", style = mono(12f, t.sub))
                isNext && r.at != null -> Text(TasksBoard.inWords(r.at, now), style = mono(12f, t.accentText))
            }
        }
        if (open) {
            // An event with no sheet of its own: a "maybe" from a chat (Going adds it to his day) or one on his calendar.
            // Change time opens Tell Skye with "move <it> to " for him to finish (2026-11-24: "i can't edit the with Tracy").
            Row(Modifier.padding(start = 56.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (r.tentative) ChoiceButton("Going", onGoing, Modifier.weight(1f), compact = true)
                ChoiceButton("Not going", onNotGoing, Modifier.weight(1.4f), compact = true)
                ChoiceButton("Move", onChange, Modifier.weight(1f), compact = true)
            }
        }
    }
}

/** The clash as one row (the board): "Two events clash — pick one", two short choices, then "<kept> · other declined" and Undo. */
@Composable
private fun ClashRow(c: com.jarvis.app.brain.Collisions.Collision, e: com.jarvis.app.ui.NeedEntry) {
    val t = T
    var chosen by rememberSaveable(c.id) { mutableStateOf<String?>(null) }
    fun short(s: String) = TasksBoard.shortName(s)
    Column(Modifier.fillMaxWidth().rule(t.line).padding(horizontal = 10.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(c.at.format(DateTimeFormatter.ofPattern("HH:mm")), style = mono(13f, t.warn), modifier = Modifier.widthIn(min = 44.dp), softWrap = false)
            val pick = chosen
            Text(
                if (pick == null) "Two events clash — pick one" else "${short(if (pick == "a") c.aTitle else c.bTitle)} · other declined",
                style = words(15f, t.text), modifier = Modifier.weight(1f), maxLines = 2,
            )
            if (pick != null) LinkText("Undo", { e.onAction("undo:$pick"); chosen = null }, size = 14f)
        }
        if (chosen == null) {
            val choices = e.choices.ifEmpty { listOf(com.jarvis.app.ui.NeedAction("noted", "Noted")) }
            Row(Modifier.padding(start = 56.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { a ->
                    val label = when (a.id) { "a" -> short(c.aTitle); "b" -> short(c.bTitle); else -> a.label }
                    ChoiceButton(label, { if (a.id == "noted") e.onAction("noted") else { chosen = a.id; e.onAction(a.id) } }, Modifier.weight(1f), compact = true)
                }
            }
        }
    }
}

@Composable
private fun TodoRow(td: TasksBoard.Todo, done: Boolean, onTick: () -> Unit) {
    val t = T
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).rule(t.line), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.size(44.dp).clickable(role = Role.Checkbox, onClick = onTick)
                .semantics { contentDescription = (if (done) "Mark not done: " else "Mark done: ") + listOf(td.unit, td.title).filter { it.isNotBlank() }.joinToString(" ") },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(20.dp).clip(cut(5.dp)).background(if (done) t.accent else t.off), contentAlignment = Alignment.Center) {
                if (done) Text("✓", style = words(14f, t.onAccent, FontWeight.Bold)) else Box(Modifier.size(16.dp).clip(cut(4.dp)).background(t.bg))
            }
        }
        Text(
            buildAnnotatedString {
                if (td.unit.isNotBlank()) withStyle(mono(12f, t.sub).toSpanStyle()) { append(td.unit + "  ") }
                // No symbols the font can't draw (2026-12-01: an arrow emoji showed as an empty box).
                append(td.title.replace(Regex("""[\p{So}\x{1F000}-\x{1FFFF}]"""), "").trim())
            },
            style = words(15f, if (done) t.sub else t.text).copy(textDecoration = if (done) TextDecoration.LineThrough else null),
            modifier = Modifier.weight(1f),
        )
        Text(if (done) "DONE" else td.due, style = mono(11f, if (!done && td.red) t.warn else t.sub, 0.04f), modifier = Modifier.padding(end = 2.dp), maxLines = 1)
    }
}

/** "+ Add task": a field in place; the line goes through the same reader as Tell Skye ("print notes by Fri"). */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun AddTask(onAdd: (String) -> Unit, onAddDetailed: ((String, java.time.LocalDate?, java.time.LocalTime?, String) -> Unit)? = null) {
    val t = T
    var adding by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    // Details (2026-11-25, Brian: "add task is just adding a name, where do I add stuff about the task"): a day, a time
    // of day, notes. No day keeps it on Today with no date; a later day puts it in Week until then.
    var dayPick by rememberSaveable { mutableIntStateOf(-1) }
    var timePick by rememberSaveable { mutableIntStateOf(-1) }
    val focus = remember { FocusRequester() }
    val today = java.time.LocalDate.now()
    val days = listOf("Today" to today, "Tomorrow" to today.plusDays(1)) + (2L..6L).map { today.plusDays(it).let { d -> d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH) to d } }
    val times = listOf("Morning" to java.time.LocalTime.of(9, 0), "Afternoon" to java.time.LocalTime.of(14, 0), "Evening" to java.time.LocalTime.of(19, 0))
    fun done() {
        if (text.isNotBlank()) {
            val d = days.getOrNull(dayPick)?.second
            val tm = times.getOrNull(timePick)?.second
            if (onAddDetailed != null) onAddDetailed(text.trim(), d ?: tm?.let { today }, tm, notes.trim()) else onAdd(text.trim())
        }
        text = ""; notes = ""; dayPick = -1; timePick = -1; adding = false
    }
    if (!adding) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button) { adding = true }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("+", style = words(20f, t.accentText), modifier = Modifier.width(40.dp), textAlign = TextAlign.Center)
            Text("Add task", style = words(15f, t.accentText))
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).drawBehind { drawLine(t.accent, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("+", style = words(20f, t.accentText), modifier = Modifier.width(40.dp), textAlign = TextAlign.Center)
            Box(Modifier.weight(1f)) {
                if (text.isEmpty()) Text("New task", style = words(15f, t.sub))
                BasicTextField(
                    text, { text = it }, textStyle = words(15f, t.text), cursorBrush = SolidColor(t.accent), singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "New task" },
                )
            }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEachIndexed { i, (label, _) -> ChoiceButton(label, { dayPick = if (dayPick == i) -1 else i }, selected = dayPick == i, compact = true) }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            times.forEachIndexed { i, (label, _) -> ChoiceButton(label, { timePick = if (timePick == i) -1 else i }, selected = timePick == i, compact = true) }
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).drawBehind { drawLine(t.line, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f) }.padding(start = 50.dp), contentAlignment = Alignment.CenterStart) {
            if (notes.isEmpty()) Text("Notes", style = words(14f, t.sub))
            BasicTextField(notes, { notes = it }, textStyle = words(14f, t.text), cursorBrush = SolidColor(t.accent), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Notes" })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SkyeButton("ADD", { done() }, height = 40.dp)
            QuietButton("Cancel", { text = ""; notes = ""; dayPick = -1; timePick = -1; adding = false })
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * WEEK as one picture (2026-12-01, Brian: "weeks we are just wasting space … mostly represent stuff visually"): eight days
 * side by side, each a column of blocks — a class white, an event grey, something due red — so a busy or free week reads
 * at a glance. A tap on a day lists what is in it underneath; today is open first. ANYTIME only when it holds something.
 */
@Composable
private fun Week(state: HomeUiState, now: ZonedDateTime, ticked: Set<String>, onTick: (String, DayRow) -> Unit) {
    val t = T
    val days = TasksBoard.week(state, now)
    var sel by rememberSaveable { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            days.forEachIndexed { i, d ->
                val on = i == sel
                Column(
                    Modifier.weight(1f).clip(cut(6.dp)).background(if (on) t.accent.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable(role = Role.Button) { sel = i }
                        .semantics { contentDescription = d.label + ": " + d.sum }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(d.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, Locale.ENGLISH), style = mono(11f, if (d.today) t.accentText else t.sub))
                    Text("${d.date.dayOfMonth}", style = mono(15f, if (d.today) t.accentText else t.text, weight = FontWeight.SemiBold))
                    // The day's load: one block per thing, up to four.
                    Column(Modifier.height(56.dp), verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.Bottom)) {
                        d.dots.take(4).forEach { k ->
                            Box(Modifier.size(width = 22.dp, height = 11.dp).clip(cut(2.dp)).background(when (k) { TasksBoard.Dot.DUE -> t.warn; TasksBoard.Dot.CLASS -> t.text; TasksBoard.Dot.OTHER -> t.sub }))
                        }
                    }
                }
            }
        }
        // A key in three marks, no sentence.
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("class" to t.text, "event" to t.sub, "due" to t.warn).forEach { (w, c) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(width = 12.dp, height = 7.dp).background(c))
                    Text(w, style = mono(10f, t.sub, 0.08f))
                }
            }
        }
        days.getOrNull(sel)?.let { d ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Kicker(d.label, if (d.today) t.accentText else t.sub)
                if (d.items.isEmpty() || d.sum == "Free") Text("Free", style = words(15f, t.sub))
                d.items.filter { it != "Nothing fixed" }.forEach { line ->
                    val time = Regex("""^\d{1,2}:\d{2}""").find(line)?.value
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(time.orEmpty(), style = mono(13f, t.sub), modifier = Modifier.widthIn(min = 44.dp), softWrap = false)
                        Text(line.removePrefix(time.orEmpty()).replace(Regex("""\s+at\s+\d{1,2}:\d{2}(?!\d)"""), "").trim(), style = words(15f, t.text), modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        val any = TasksBoard.anytime(state)
        if (any.isNotEmpty()) {
            Label("ANYTIME", top = true)
            any.sortedBy { it.key in ticked }.forEach { td -> TodoRow(td, td.key in ticked) { onTick(td.key, td.row) } }
        }
    }
}

/** Skye's plan for this page (v3 K3): the TASKS recommendation with its answers. Today only. */
@Composable
private fun PlanCard(state: HomeUiState, onAct: (Recommendation, InterventionAction) -> Unit, onHide: (Recommendation, Boolean) -> Unit) {
    val t = T
    val rec = state.recs?.tabs?.get(RecScope.TASKS)?.firstOrNull() ?: return
    // One quiet line, not a big orange card (2026-12-01, "too visually loud"): Skye's mark, what she says, its one
    // action if it has one, and × to set it aside.
    val action = rec.actions.lastOrNull { it != InterventionAction.DISMISS && it.name != "IGNORE" }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Diamond(t.skye, 7.dp)
        Text(
            buildAnnotatedString {
                append(rec.title)
                rec.why.substringBefore(" · ").takeIf { it.isNotBlank() }?.let { withStyle(SpanStyle(color = t.sub)) { append(" · $it") } }
            },
            style = words(14f, t.text, lineHeight = 1.35f), modifier = Modifier.weight(1f),
        )
        action?.let { a -> LinkText(a.label, { onAct(rec, a) }, size = 14f) }
        Box(Modifier.size(40.dp).clickable(role = Role.Button) { onHide(rec, false) }.semantics { contentDescription = "Not now" }, contentAlignment = Alignment.Center) {
            Text("×", style = words(18f, t.sub))
        }
    }
}

/**
 * Skye's next plan for a free stretch today (2026-11-24, "Skye is supposed to optimize … yet tasks are empty"): the gym,
 * revision, an outing, a film; ADD takes it (a block in his day, its ring set), Not now declines it, Undo hands it back.
 */
@Composable
private fun OfferCard(state: HomeUiState, onTake: (DayRow) -> Unit, onSkip: (DayRow) -> Unit, onUndo: (DayRow) -> Unit) {
    val t = T
    if (FirstWeek.day(androidx.compose.ui.platform.LocalContext.current) != null) return
    var taken by rememberSaveable { mutableStateOf<String?>(null) }
    val offer = state.suggestions.firstOrNull { it.at != null && (taken == null || it.id == taken) } ?: return
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    val span = offer.at!!.format(clock) + (offer.end?.let { "–" + it.format(clock) } ?: "")
    if (taken == offer.id) {
        Panel(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Added ${offer.title} · $span", style = words(14f, t.text), modifier = Modifier.weight(1f), maxLines = 2)
                LinkText("Undo", { taken = null; onUndo(offer) }, size = 14f)
            }
        }
        return
    }
    // One line like the plan's (2026-12-01): the time, the offer, ADD, ×.
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Diamond(t.skye, 7.dp)
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = t.skyeText)) { append("$span  ") }
                append(offer.title)
                offer.meta.takeIf { it.isNotBlank() }?.let { withStyle(SpanStyle(color = t.sub)) { append(" · $it") } }
            },
            style = words(14f, t.text, lineHeight = 1.35f), modifier = Modifier.weight(1f),
        )
        LinkText("ADD", { taken = offer.id; onTake(offer) }, size = 14f)
        Box(Modifier.size(40.dp).clickable(role = Role.Button) { onSkip(offer) }.semantics { contentDescription = "Not now" }, contentAlignment = Alignment.Center) {
            Text("×", style = words(18f, t.sub))
        }
    }
}

/**
 * What Skye planned (2026-11-24, "tasks are still empty … Skye is supposed to optimize"): the rest of today's plan, each
 * block with its time and why; in the evening, when today's is done, tomorrow as she would plan it now, bedtime first.
 */
@Composable
private fun PlanSection(state: HomeUiState, now: ZonedDateTime) {
    val t = T
    if (FirstWeek.day(androidx.compose.ui.platform.LocalContext.current) != null) return
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    // What the schedule above already shows is not listed again (2026-12-01: "Finish codelabs" 18:00 twice).
    val shown = state.today.mapNotNull { r -> r.at?.let { it.toLocalTime().withSecond(0).withNano(0) to r.title.trim().lowercase(Locale.ROOT) } }.toSet()
    val today = state.oneDay.plan.entries.filter { it.placed && it.end.isAfter(now) && (it.start.toLocalTime().withSecond(0).withNano(0) to it.title.trim().lowercase(Locale.ROOT)) !in shown }
    val tomorrow = state.tomorrowPlan.plan.entries
    val (label, entries) = if (today.isNotEmpty()) "SKYE'S PLAN · TODAY" to today else "TOMORROW · SKYE'S PLAN" to tomorrow
    if (entries.isEmpty() && state.body.tonight.isBlank()) return
    Label(label, top = true)
    if (today.isEmpty() && state.body.tonight.isNotBlank()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).rule(t.line).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(state.body.tonight.substringBefore(" →"), style = mono(13f, t.sub), modifier = Modifier.widthIn(min = 44.dp), maxLines = 1, softWrap = false)
            Text("Bed tonight" + state.body.tonight.substringAfter(" → ", "").takeIf { it.isNotBlank() }?.let { " · up $it" }.orEmpty(), style = words(15f, t.text), modifier = Modifier.weight(1f), maxLines = 2)
        }
    }
    PlanTimeline(entries)
}

/**
 * The plan as a day, drawn (2026-12-01, Brian: "there are a lot of stuff clashing, like why is something starting from now
 * till a certain time but there's still stuff inside"): each block at its hour, as tall as it lasts; blocks that overlap
 * sit side by side in lanes instead of one list where a 16:00–19:00 class hid the 17:00 items under it; two fixed things
 * that cannot both happen are outlined red; a row seen twice is drawn once; sleep is left out.
 */
@Composable
private fun PlanTimeline(all: List<com.jarvis.app.brain.DayPlan.Entry>) {
    val t = T
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    val items =
        all.filterNot { it.title.equals("Sleep", ignoreCase = true) }
            .distinctBy { Triple(it.start.toLocalTime(), it.end.toLocalTime(), it.title.trim().lowercase(Locale.ROOT)) }
            .map { if (it.end.isAfter(it.start.plusMinutes(20))) it else it.copy(end = it.start.plusMinutes(30)) }
            .sortedBy { it.start }
    if (items.isEmpty()) return
    // Lanes: each block takes the first lane free at its start.
    val laneEnds = mutableListOf<ZonedDateTime>()
    val lane = items.associateWith { e ->
        val free = laneEnds.indexOfFirst { !it.isAfter(e.start) }
        if (free >= 0) { laneEnds[free] = e.end; free } else { laneEnds += e.end; laneEnds.lastIndex }
    }
    val lanes = laneEnds.size.coerceIn(1, 3)
    val from = items.first().start.withMinute(0)
    val to = items.maxOf { it.end }
    val hour = 46.dp
    fun y(at: ZonedDateTime) = hour * (java.time.Duration.between(from, at).toMinutes() / 60f)
    fun fixed(e: com.jarvis.app.brain.DayPlan.Entry) = !e.placed && e.kind != com.jarvis.app.brain.DayPlan.Kind.ROUTINE && e.kind != com.jarvis.app.brain.DayPlan.Kind.REMINDER
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(y(to) + 8.dp).padding(top = 4.dp)) {
        val gutter = 46.dp
        val laneW = (maxWidth - gutter) / lanes
        var h = from
        while (!h.isAfter(to)) {
            Text(h.format(clock), style = mono(10f, t.sub), modifier = Modifier.offset(0.dp, y(h) - 6.dp))
            Box(Modifier.offset(gutter, y(h)).fillMaxWidth().height(1.dp).background(t.sub.copy(alpha = 0.18f)))
            h = h.plusHours(1)
        }
        items.forEach { e ->
            val col =
                when (e.kind) {
                    com.jarvis.app.brain.DayPlan.Kind.CLASS -> t.c1
                    com.jarvis.app.brain.DayPlan.Kind.ROUTINE -> t.good
                    com.jarvis.app.brain.DayPlan.Kind.REMINDER -> t.sub
                    else -> t.skye
                }
            val clash = fixed(e) && items.any { o -> o !== e && fixed(o) && o.start.isBefore(e.end) && e.start.isBefore(o.end) }
            val top = y(e.start)
            val tall = (y(e.end) - top).coerceAtLeast(26.dp)
            Column(
                Modifier.offset(gutter + laneW * (lane.getValue(e).coerceAtMost(lanes - 1)), top + 1.dp)
                    .width(laneW - 3.dp).height(tall - 2.dp)
                    .background(col.copy(alpha = 0.16f))
                    .drawBehind {
                        drawRect(if (clash) t.warn else col, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height))
                        if (clash) drawRect(t.warn, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                    }
                    .padding(start = 7.dp, end = 3.dp, top = 2.dp),
            ) {
                Text(e.title, style = words(12f, t.text, if (e.placed) FontWeight.Normal else FontWeight.SemiBold), maxLines = if (tall > 44.dp) 2 else 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (tall > 44.dp) Text(e.start.format(clock) + "–" + e.end.format(clock), style = mono(10f, t.sub), maxLines = 1)
            }
        }
    }
}


/** The meta word worth keeping beside a title: one short part, never the planner's "PLANNED …" note. */
internal fun shortMeta(meta: String, kind: String): String =
    meta.split(" · ").map { it.trim() }.firstOrNull { it.isNotBlank() && it.length <= 22 && !it.uppercase(Locale.ROOT).startsWith("PLANNED") && !it.startsWith("until") && !it.equals(kind, true) } ?: ""

/**
 * Today's rows once each: an undated row with the same title as a timed one (not a task) is the timed one; two rows with
 * the same title, time and task are one.
 */
internal fun tidy(rows: List<DayRow>): List<DayRow> {
    val timed = rows.filter { it.at != null }.map { it.title.trim().lowercase(Locale.ROOT) }.toSet()
    // A taken offer is a block with its own ring: the block is the row, so it reads as the gym (not "a reminder") and its
    // sheet moves the block and the ring together (2026-12-02, Brian: "why is gym still counted as a reminder … why can't
    // i move it").
    fun key(r: DayRow) = r.title.substringBefore(" · ").trim().lowercase(Locale.ROOT) to r.at?.toLocalTime()?.withSecond(0)?.withNano(0)
    val blocks = rows.filter { it.routine && it.at != null }.map(::key).toSet()
    return rows.filterNot { it.at == null && it.taskId == null && it.title.trim().lowercase(Locale.ROOT) in timed }
        .filterNot { it.reminderId != null && key(it) in blocks }
        // A club session at the gym is the gym block itself (2026-12-02, Brian: "the task chuka university boxing team is the
        // gym"): shown once, as the gym with its checklist.
        .filterNot { r -> !r.routine && r.classId != null && com.jarvis.app.brain.DayTick.GYM_EVENT.containsMatchIn(r.title) && rows.any { it.routine && it.exercises.isNotEmpty() } }
        .distinctBy { Triple(it.title.trim().lowercase(Locale.ROOT), it.at?.toLocalTime(), it.taskId) }
}
