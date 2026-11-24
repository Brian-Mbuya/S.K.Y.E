package com.jarvis.app.ui.skye

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.RecScope
import com.jarvis.app.brain.Recommendation
import com.jarvis.app.ui.CommitStatus
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Row as DayRow
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * TASKS (canvas "Tasks"): TODAY as his day in order — classes, events, tasks and reminders, each with its type and its
 * time, the free stretches with what Skye suggests for them, two things that clash — and WEEK as how full each day is.
 * Under them, Skye's one plan for the coursework that is coming. A tap on a row opens it (move, done, delete).
 */
@Composable
fun SkyeTasks(
    state: HomeUiState,
    now: ZonedDateTime,
    insets: PageInsets,
    onRow: (DayRow) -> Unit,
    onBody: () -> Unit,
    onTake: (DayRow) -> Unit,
    onSkip: (DayRow) -> Unit,
    onNoted: (String) -> Unit,
    notedClash: Set<String>,
    onRecAct: (Recommendation, InterventionAction) -> Unit,
    onRecHide: (Recommendation, Boolean) -> Unit,
    onKeepTask: (DayRow) -> Unit,
    onNotTask: (DayRow) -> Unit,
    onLabel: (com.jarvis.app.ui.Heard, String, String?) -> Unit,
) {
    val t = T
    var view by rememberSaveable { mutableIntStateOf(0) }
    val rows = tidy(state.today)
    // The one thing that is on now, else the next one still ahead: lit, as the board's current row (v3 K1).
    val focus = rows.firstOrNull { liveAt(it, now) } ?: rows.firstOrNull { it.at != null && it.at.isAfter(now) && it.status != CommitStatus.COMPLETED && it.status != CommitStatus.CANCELLED }
    PageColumn(insets, gap = 14.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("TASKS", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)))
                Text(now.format(DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)).uppercase() + " · ${rows.size} TODAY", style = mono(12f, t.sub, 0.06f), maxLines = 1)
            }
            Segmented(listOf("Today", "Week"), view, { view = it }, Modifier.width(140.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (view == 0) {
                if (rows.isEmpty()) {
                    Text(state.todayNote.ifBlank { "Nothing on today. Tell Skye what you're doing and it lands here." }, style = words(15f, t.sub, lineHeight = 1.45f), modifier = Modifier.padding(4.dp))
                }
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val clash = state.collision?.takeIf { it.id !in notedClash && it.at.toLocalDate() == now.toLocalDate() }
                val clashEntry = clash?.let { com.jarvis.app.ui.collisionEntry(state, notedClash, onNoted, ctx).firstOrNull() }
                val free = state.suggestions.firstOrNull()
                var freeShown = false
                var clashShown = false
                rows.forEach { r ->
                    if (!freeShown && free != null && r.at != null && free.at != null && free.at.isBefore(r.at)) {
                        FreeLine(free, rows, onTake, onSkip)
                        freeShown = true
                    }
                    if (!clashShown && clash != null && clashEntry != null && r.at != null && clash.at.isBefore(r.at)) {
                        ClashCard(clash, clashEntry)
                        clashShown = true
                    }
                    val kept = (r.taskId ?: r.id) in state.keptTasks
                    if (r !== focus && plain(r, now, kept)) PlainLine(r, now, onRow) else TaskLine(r, now, onRow, onBody, onKeepTask, onNotTask, kept = kept, lit = r === focus)
                }
                if (!freeShown && free != null) FreeLine(free, rows, onTake, onSkip)
                if (!clashShown && clash != null && clashEntry != null) ClashCard(clash, clashEntry)
                if (state.heard.isNotEmpty()) Heard(state.heard, onLabel)
            } else {
                WeekView(state)
                // Coursework lives with the week (v3 K2): open work is about days ahead, not today's timeline.
                if (state.coursework.isNotEmpty()) {
                    Kicker("COURSEWORK · OPEN", modifier = Modifier.padding(top = 6.dp, start = 2.dp))
                    state.coursework.forEach { c -> TaskLine(c, now, onRow, onBody, onKeepTask, onNotTask, kept = true, lit = false) }
                }
            }
        }
        PlanCard(state, onRecAct, onRecHide)
    }
}

/** One thing on his day: its time, what it is and what kind, and a chip for the next one. */
@Composable
private fun TaskLine(r: DayRow, now: ZonedDateTime, onRow: (DayRow) -> Unit, onBody: () -> Unit, onKeep: (DayRow) -> Unit, onNot: (DayRow) -> Unit, kept: Boolean, lit: Boolean) {
    val t = T
    val isClass = r.classId != null
    val gym = r.exercises.isNotEmpty()
    val soon = r.at?.let { java.time.Duration.between(now, it).toMinutes() }?.takeIf { it in 0..120 }
    val live = liveAt(r, now)
    val chip = when { live -> "NOW"; soon != null -> "IN $soon MIN"; else -> null }
    val fromMessage = r.taskId != null && r.origin != null && !kept
    val kind = kindOf(r)
    val sub = listOf(
        kind.takeIf { !gym },
        r.where.ifBlank { shortMeta(r.meta, kind) }.takeIf { it.isNotBlank() && it != kind },
        r.end?.takeIf { live && !isClass }?.let { "until " + it.format(DateTimeFormatter.ofPattern("HH:mm")) },
        r.progress.takeIf { gym && it.isNotBlank() }?.let { "${it.replace("/", " of ")} exercises · opens Body" },
    ).filterNotNull().filter { it.isNotBlank() }.joinToString(" · ")
    val faded = r.status == CommitStatus.COMPLETED || r.status == CommitStatus.CANCELLED
    Panel(
        edge = if (lit) t.text else t.edge,
        left = if (lit) 2.dp else 1.dp,
        onClick = { if (gym) onBody() else onRow(r) },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(listOfNotNull(r.time.ifBlank { r.pill.takeIf { it.isNotBlank() } ?: "—" }, r.end?.format(DateTimeFormatter.ofPattern("HH:mm"))?.takeIf { isClass }).joinToString("\n"), style = mono(13f, t.sub), modifier = Modifier.width(46.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(r.title, style = words(16f, if (faded) t.sub else t.text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (sub.isNotBlank()) Text(sub, style = words(13f, t.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                when {
                    // The lit row's chip is light on dark, as the board's "IN 33 MIN"; any other is quiet.
                    chip != null -> Box(Modifier.height(26.dp).clip(cut(6.dp)).background(if (lit) t.text else t.track).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                        Text(chip, style = mono(11f, if (lit) t.bg else t.sub))
                    }
                    gym -> Box(Modifier.size(8.dp).background(t.c3))
                    r.status == CommitStatus.UNCONFIRMED || r.tentative -> Text("?", style = mono(13f, t.sub))
                }
            }
            if (fromMessage) {
                Row(Modifier.padding(start = 58.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceButton("Keep", { onKeep(r) })
                    ChoiceButton("Not a task", { onNot(r) })
                }
            }
        }
    }
}

/** On now: his word that it is live, or now falls inside its start and end. */
private fun liveAt(r: DayRow, now: ZonedDateTime): Boolean = r.live || (r.at != null && r.end != null && !now.isBefore(r.at) && now.isBefore(r.end))

/**
 * Today's rows once each: the same thing twice (a task at 21:00 and the same task undated, "See Tracy" on 24 Nov) is
 * one row, the timed one; two rows at the same time with the same title are one.
 */
internal fun tidy(rows: List<DayRow>): List<DayRow> {
    val timed = rows.filter { it.at != null }.map { it.title.trim().lowercase(Locale.ROOT) }.toSet()
    return rows.filterNot { it.at == null && it.title.trim().lowercase(Locale.ROOT) in timed }
        .distinctBy { it.title.trim().lowercase(Locale.ROOT) to it.at?.toLocalTime() }
}

/** The meta word worth keeping under a title: one short part, never the planner's "PLANNED …" note. */
internal fun shortMeta(meta: String, kind: String): String =
    meta.split(" · ").map { it.trim() }.firstOrNull { it.isNotBlank() && it.length <= 22 && !it.uppercase(Locale.ROOT).startsWith("PLANNED") && !it.startsWith("until") && !it.equals(kind, true) } ?: ""

/** A row that needs no box: his routine (supper, a habit) that is not on now, not soon and not the gym. */
private fun plain(r: DayRow, now: ZonedDateTime, kept: Boolean): Boolean {
    if (!r.routine || r.exercises.isNotEmpty() || liveAt(r, now)) return false
    val fromMessage = r.taskId != null && r.origin != null && !kept
    val soon = r.at?.let { java.time.Duration.between(now, it).toMinutes() }?.takeIf { it in 0..120 }
    return soon == null && !fromMessage
}

/** A light row, time and title only (the board's "21:15 Supper"). */
@Composable
private fun PlainLine(r: DayRow, now: ZonedDateTime, onRow: (DayRow) -> Unit) {
    val t = T
    val past = r.end?.isBefore(now) ?: r.at?.isBefore(now) ?: false
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button) { onRow(r) }.padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(r.time.ifBlank { "—" }, style = mono(13f, t.sub), modifier = Modifier.width(46.dp))
        Text(r.title, style = words(15f, if (past) t.sub else t.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Two events at once, in the timeline at their time: pick the one he is going to; the other leaves his day, Undo puts it back. */
@Composable
private fun ClashCard(c: com.jarvis.app.brain.Collisions.Collision, e: com.jarvis.app.ui.NeedEntry) {
    val t = T
    var chosen by rememberSaveable(c.id) { mutableStateOf<String?>(null) }
    Panel(edge = t.warn, fill = t.warnBg, left = 3.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(c.at.format(DateTimeFormatter.ofPattern("HH:mm")), style = mono(13f, t.warn), modifier = Modifier.width(46.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val pick = chosen
                    Text(if (pick == null) "Two events clash" else e.doneTitle(pick), style = words(16f, t.text, FontWeight.SemiBold), maxLines = 1)
                    Text(if (pick != null) e.doneText(pick) else if (e.choices.isEmpty()) c.detail else "Pick the one you are going to", style = words(13f, t.sub, lineHeight = 1.35f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Column(Modifier.padding(start = 58.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val pick = chosen
                when {
                    e.choices.isEmpty() -> LinkText("Noted", { e.onAction("noted") })
                    pick == null -> e.choices.forEach { a -> ChoiceButton(a.label.removePrefix("Go to ").trim('\u201C', '\u201D'), { chosen = a.id; e.onAction(a.id) }) }
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        LinkText("Undo", { e.onAction("undo:$pick"); chosen = null })
                        LinkText("Done", { e.onAction("next") })
                    }
                }
            }
        }
    }
}

/** Class, event, task, reminder, coursework, gym: every row says its type. */
private fun kindOf(r: DayRow): String =
    when {
        r.classId != null -> "Class"
        r.exercises.isNotEmpty() -> "Gym"
        r.coursework -> "Coursework"
        r.reminderId != null -> "Reminder"
        r.taskId != null -> "Task"
        r.routine -> "Routine"
        r.pill.isNotBlank() -> r.pill.replaceFirstChar { it.uppercase() }
        else -> "Event"
    }

@Composable
private fun FreeLine(s: DayRow, rows: List<DayRow>, onTake: (DayRow) -> Unit, onSkip: (DayRow) -> Unit) {
    val t = T
    // How long the gap is: to the next thing on his day after it ("45 min free").
    val gap = s.at?.let { a -> rows.mapNotNull { it.at }.filter { it.isAfter(a) }.minOrNull()?.let { java.time.Duration.between(a, it).toMinutes() } }?.takeIf { it in 15..240 }
    Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(s.time, style = mono(13f, t.sub), modifier = Modifier.width(46.dp))
        Text((gap?.let { "$it min free" } ?: "Free") + " — Skye suggests ${s.title}", style = words(14f, t.skyeText), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        LinkText("Add", { onTake(s) }, color = t.skyeText)
        LinkText("Skip", { onSkip(s) }, color = t.sub)
    }
}

/** WEEK: a row a day, a cell per thing on it (red when it is full), a tap says what it holds. */
@Composable
private fun WeekView(state: HomeUiState) {
    val t = T
    val days = state.weekClasses
    if (days.isEmpty()) {
        Text("Nothing on the week yet. Classes come from your timetable; events from your calendar.", style = words(15f, t.sub, lineHeight = 1.45f))
        return
    }
    var sel by rememberSaveable { mutableIntStateOf(days.indexOfFirst { it.today }.coerceAtLeast(0)) }
    days.forEachIndexed { i, d ->
        val on = i == sel
        val n = d.classes.size
        val busy = n >= 5
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(cut(8.dp)).background(if (on) t.panel else Color.Transparent).clickable(role = Role.Button) { sel = i }.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(d.label.removePrefix("TODAY · "), style = mono(12f, if (on || d.today) t.text else t.sub, weight = if (d.today) FontWeight.Bold else FontWeight.Normal), modifier = Modifier.width(56.dp), maxLines = 1)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                (0 until 6).forEach { k -> Box(Modifier.weight(1f).height(10.dp).background(if (k < n) (if (busy) t.warn else t.c1) else t.off)) }
            }
        }
    }
    val d = days.getOrNull(sel) ?: return
    Panel {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Kicker(d.label)
            if (d.classes.isEmpty()) Text(d.note.ifBlank { "Nothing scheduled." }, style = words(14f, t.text, lineHeight = 1.45f))
            d.classes.forEach { c ->
                Text(
                    listOf(c.time, c.unit, c.venue, c.status.takeIf { it.isNotBlank() }, if (c.clash) "clash" else null).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "),
                    style = words(14f, if (c.clash) t.warn else t.text, lineHeight = 1.4f),
                )
            }
            state.weekDue.filter { (k, _, _) -> if (k == "TODAY") d.today else d.label.removePrefix("TODAY · ").startsWith(k) }.forEach { (_, what, kind) ->
                Text("Due · $what · $kind", style = words(14f, t.skyeText))
            }
        }
    }
    if (state.comingUp.isNotEmpty()) {
        Kicker("LATER", modifier = Modifier.padding(top = 6.dp, start = 2.dp))
        state.comingUp.forEach { (day, what, detail) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(day, style = mono(12f, t.sub), modifier = Modifier.width(96.dp), maxLines = 1)
                Text(listOf(what, detail).filter { it.isNotBlank() }.joinToString(" · "), style = words(14f, t.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Skye's one plan for this page: the TASKS recommendation with its answers, else what coursework is next. */
@Composable
private fun PlanCard(state: HomeUiState, onAct: (Recommendation, InterventionAction) -> Unit, onHide: (Recommendation, Boolean) -> Unit) {
    val t = T
    val rec = state.recs?.tabs?.get(RecScope.TASKS)?.firstOrNull()
    if (rec != null) {
        TipPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 14.dp, top = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Kicker("SKYE PLAN · ${rec.certainty.name}", t.skyeText)
                Text(rec.title, style = words(16f, t.text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(rec.why, style = words(14f, t.sub, lineHeight = 1.4f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rec.actions.lastOrNull { it != InterventionAction.DISMISS && it.name != "IGNORE" }?.let { a -> SkyeButton(a.label, { onAct(rec, a) }, height = 42.dp) }
                    QuietButton("Not now", { onHide(rec, false) })
                }
            }
        }
    }
    // No ALL-CAPS coursework footer (v3 K5): the open coursework is already in the list above.
}

/**
 * What Skye read from his messages today (roadmap M1's labels): folded to one line; opened, each reading, and on a tap
 * his answer — Right, Not useful, or Wrong and what it really was. Kept on the phone; it teaches the readers.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Heard(heard: List<com.jarvis.app.ui.Heard>, onLabel: (com.jarvis.app.ui.Heard, String, String?) -> Unit) {
    val t = T
    var open by rememberSaveable { mutableStateOf(false) }
    var answering by rememberSaveable { mutableStateOf<String?>(null) }
    var wrong by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.padding(top = 6.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button) { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                Kicker("SKYE READ ${heard.size} MESSAGE${if (heard.size == 1) "" else "S"} TODAY", modifier = Modifier.weight(1f))
                Text(if (open) "HIDE ▲" else "SHOW ▼", style = mono(12f, t.sub))
            }
            if (open) {
                heard.take(12).forEach { h ->
                    Hairline()
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { if (h.readAs.isNotBlank()) { answering = if (answering == h.id) null else h.id; wrong = false } }.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(h.summary, style = words(14f, t.text, lineHeight = 1.35f))
                        Text(listOfNotNull(h.source.takeIf { it.isNotBlank() }, h.time, h.answered.takeIf { it.isNotBlank() }?.let { "you said $it" }).joinToString(" · "), style = mono(11f, t.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (answering == h.id) {
                            Text("“${h.text.take(200)}”", style = words(13f, t.sub, lineHeight = 1.4f), modifier = Modifier.padding(top = 4.dp))
                            Text("Skye read it as: " + (com.jarvis.app.ui.KIND_WORDS[h.readAs] ?: h.readAs).lowercase(), style = words(13f, t.skyeText), modifier = Modifier.padding(top = 4.dp))
                            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (!wrong) {
                                    ChoiceButton("Right", { onLabel(h, com.jarvis.app.ai.LabelBook.RIGHT, null); answering = null })
                                    ChoiceButton("Wrong", { wrong = true })
                                    ChoiceButton("Not useful", { onLabel(h, com.jarvis.app.ai.LabelBook.NOT_USEFUL, null); answering = null })
                                } else {
                                    com.jarvis.app.ui.KIND_WORDS.filterKeys { it != h.readAs }.forEach { (k, w) -> ChoiceButton(w, { onLabel(h, com.jarvis.app.ai.LabelBook.WRONG, k); answering = null }) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
