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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (view == 0) Today(state, now, todos, ticked, tick, onRow, onBody, onNoted, notedClash, onAdd, onNotGoing, onGoing, onTell, onAddDetailed)
            else Week(state, now, ticked, tick)
        }
        // One Skye card on Today (G7): the TASKS plan when there is one, else the next free stretch Skye has filled.
        if (view == 0 && state.recs?.tabs?.get(RecScope.TASKS)?.firstOrNull() != null) PlanCard(state, onRecAct, onRecHide)
        else if (view == 0) OfferCard(state, onTake, onSkip, onUndoTake)
        // One task tip, where the tasks are (2026-12-01, "better task tips"): work due soon matched to a free stretch.
        if (view == 0) state.taskTip?.let { tip ->
            TipPanel(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(start = 14.dp, top = 10.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Kicker("SKYE · TASKS", T.skyeText)
                    Text(tip, style = words(14f, T.text, lineHeight = 1.35f), maxLines = 3)
                }
            }
        }
    }
}

@Composable
private fun Label(text: String, top: Boolean = false) =
    Text(text, style = mono(11f, T.label, 0.14f), modifier = Modifier.padding(start = 2.dp, bottom = 4.dp, top = if (top) 14.dp else 0.dp))

/** A row's bottom rule (the board's 1 px line between rows). */
private fun Modifier.rule(color: androidx.compose.ui.graphics.Color) = drawBehind { drawLine(color, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f) }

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

        Label("TO DO", top = true)
        if (todos.isEmpty()) Text("Nothing due today.", style = words(15f, t.sub), modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp))
        todos.sortedBy { it.key in ticked }.forEach { td -> TodoRow(td, td.key in ticked) { onTick(td.key, td.row) } }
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
            Text(r.time, style = mono(13f, if (clashWith != null) t.warn else if (isNext) t.text else t.sub), modifier = Modifier.width(44.dp), maxLines = 1)
            // A class's room too (2026-11-25: Home said "COSC 464 · LAB 5", Tasks only "COSC 464").
            val place = r.where.ifBlank { shortMeta(r.meta, "") }
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = if (isNext) FontWeight.SemiBold else FontWeight.Normal)) { append(r.title) }
                    if (place.isNotBlank() && !gym && clashWith == null) withStyle(SpanStyle(color = t.sub, fontWeight = FontWeight.Normal)) { append(" · $place") }
                    if (clashWith != null) withStyle(SpanStyle(color = t.warn, fontWeight = FontWeight.Normal)) { append(" · clashes with $clashWith") }
                },
                style = words(15f, t.text),
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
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
            Text(c.at.format(DateTimeFormatter.ofPattern("HH:mm")), style = mono(13f, t.warn), modifier = Modifier.width(44.dp))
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
                append(td.title)
            },
            style = words(15f, if (done) t.sub else t.text).copy(textDecoration = if (done) TextDecoration.LineThrough else null),
            maxLines = 2,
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

/** WEEK (v3 K2): eight days folded, a tap opens one and a second tap closes it; then ANYTIME. */
@Composable
private fun Week(state: HomeUiState, now: ZonedDateTime, ticked: Set<String>, onTick: (String, DayRow) -> Unit) {
    val t = T
    var sel by rememberSaveable { mutableIntStateOf(-1) }
    val nowBg = if (t.dark) t.accent.copy(alpha = 0.08f) else t.panel
    Column {
        TasksBoard.week(state, now).forEachIndexed { i, d ->
            val on = i == sel
            Column(
                Modifier.fillMaxWidth().background(if (on) nowBg else androidx.compose.ui.graphics.Color.Transparent).rule(t.line)
                    .clickable(role = Role.Button) { sel = if (on) -1 else i }.padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(d.label, style = mono(12f, if (d.today) t.accentText else t.sub), modifier = Modifier.width(56.dp), maxLines = 1)
                    Row(Modifier.width(44.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        d.dots.forEach { k -> Box(Modifier.size(8.dp).background(when (k) { TasksBoard.Dot.DUE -> t.warn; TasksBoard.Dot.CLASS -> t.c1; TasksBoard.Dot.OTHER -> t.off })) }
                    }
                    Text(
                        d.sum,
                        style = words(14f, if (d.red) t.warn else if (d.sum == "Free") t.sub else t.text, if (d.red) FontWeight.SemiBold else FontWeight.Normal),
                        modifier = Modifier.weight(1f), maxLines = 2,
                    )
                }
                if (on) {
                    Column(Modifier.padding(start = 68.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        d.items.forEach { Text(it, style = words(13f, t.sub), maxLines = 2) }
                    }
                }
            }
        }
        val any = TasksBoard.anytime(state)
        Label("ANYTIME", top = true)
        if (any.isEmpty()) Text("Nothing without a date.", style = words(15f, t.sub), modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp))
        any.sortedBy { it.key in ticked }.forEach { td -> TodoRow(td, td.key in ticked) { onTick(td.key, td.row) } }
        Spacer(Modifier.height(4.dp))
    }
}

/** Skye's plan for this page (v3 K3): the TASKS recommendation with its answers. Today only. */
@Composable
private fun PlanCard(state: HomeUiState, onAct: (Recommendation, InterventionAction) -> Unit, onHide: (Recommendation, Boolean) -> Unit) {
    val t = T
    val rec = state.recs?.tabs?.get(RecScope.TASKS)?.firstOrNull() ?: return
    TipPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, top = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The title as the line, a short kicker, the reason under it once (2026-11-25: "stop making it so wordy").
            Kicker("SKYE", t.skyeText)
            Text(rec.title, style = words(15f, t.text, FontWeight.SemiBold), maxLines = 2)
            rec.why.substringBefore(" · ").takeIf { it.isNotBlank() }?.let { Text(it, style = words(13f, t.sub), maxLines = 1) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rec.actions.lastOrNull { it != InterventionAction.DISMISS && it.name != "IGNORE" }?.let { a -> SkyeButton(a.label.uppercase(Locale.ROOT), { onAct(rec, a) }, height = 42.dp) }
                QuietButton("Not now", { onHide(rec, false) })
            }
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
    TipPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, top = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Kicker("SKYE · FREE $span", t.skyeText)
            Text("${offer.title}?" + offer.meta.takeIf { it.isNotBlank() && it.length <= 40 }?.let { " $it." }.orEmpty(), style = words(15f, t.text), maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SkyeButton("ADD", { taken = offer.id; onTake(offer) }, height = 42.dp)
                QuietButton("Not now", { onSkip(offer) })
            }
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
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    val today = state.oneDay.plan.entries.filter { it.placed && it.end.isAfter(now) }
    val tomorrow = state.tomorrowPlan.plan.entries
    val (label, entries) = if (today.isNotEmpty()) "SKYE'S PLAN · TODAY" to today else "TOMORROW · SKYE'S PLAN" to tomorrow
    if (entries.isEmpty() && state.body.tonight.isBlank()) return
    Label(label, top = true)
    if (today.isEmpty() && state.body.tonight.isNotBlank()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).rule(t.line).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(state.body.tonight.substringBefore(" →"), style = mono(13f, t.sub), modifier = Modifier.width(44.dp), maxLines = 1)
            Text("Bed tonight" + state.body.tonight.substringAfter(" → ", "").takeIf { it.isNotBlank() }?.let { " · up $it" }.orEmpty(), style = words(15f, t.text), modifier = Modifier.weight(1f), maxLines = 2)
        }
    }
    entries.forEach { e ->
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).rule(t.line).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(e.start.format(clock), style = mono(13f, t.sub), modifier = Modifier.width(44.dp), maxLines = 1)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(e.title, style = words(15f, t.text, if (e.placed) FontWeight.Normal else FontWeight.SemiBold), maxLines = 2)
                val sub = listOfNotNull("until " + e.end.format(clock), e.why.takeIf { it.isNotBlank() && e.placed }).joinToString(" · ")
                Text(sub, style = words(12f, t.sub), maxLines = 2)
            }
            if (e.placed) Text("SKYE", style = mono(10f, t.skyeText, 0.12f))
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
    return rows.filterNot { it.at == null && it.taskId == null && it.title.trim().lowercase(Locale.ROOT) in timed }
        .distinctBy { Triple(it.title.trim().lowercase(Locale.ROOT), it.at?.toLocalTime(), it.taskId) }
}
