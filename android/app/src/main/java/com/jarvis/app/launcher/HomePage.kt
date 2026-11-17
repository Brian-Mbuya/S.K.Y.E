package com.jarvis.app.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.layout.layoutId
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.ui.Alert
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Hud
import com.jarvis.app.ui.HudCard
import com.jarvis.app.ui.HudLabel
import com.jarvis.app.ui.HudPill
import com.jarvis.app.ui.JarvisIcons
import com.jarvis.app.ui.SystemItem
import com.jarvis.app.ui.editKind
import com.jarvis.app.ui.needs
import kotlin.math.cos
import kotlin.math.sin

/**
 * HOME, as Brian's canvas draws it (the redesign, 2026-10-14: "fewer words, one picture of the day"):
 *  - the time, large; the day and where he is under it; the battery, the weather and the gear at the edge;
 *  - the NOW ring: what is on, how much of it is left, its answers (I'm going / Skip) and where he is;
 *  - "then … · LEAVE …": what comes after it;
 *  - NEEDS YOU: what waits on him, one chamfered card each with its one action — decisions, Skye's question, a
 *    use for his free time, settings that are off;
 *  - FOR NOW: the apps he opens at this hour, here.
 * The page names, the dock and the bar sit under it, owned by the launcher on every page. A tap on the ring opens the
 * thing on it when it is his to change, else TODAY; a hold says where things stand.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomePage(
    state: HomeUiState,
    systems: List<SystemItem>,
    suggestions: List<AppEntry>,
    actions: AppActions,
    onAnswer: (InterventionAction) -> Unit,
    /** To the JARVIS pages: TODAY, or INBOX when [needs]. */
    onJarvis: (needs: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    /** A hold on the ring: where things stand, said out loud. */
    onSpeak: () -> Unit = {},
    /** An answer to a card under NEEDS YOU (Accept / Ignore …), or its ✕. */
    onAlert: (Alert, InterventionAction) -> Unit = { _, _ -> },
    onDismissAlert: (Alert) -> Unit = {},
    /** The first suggested use of his free time: take it, or not today. */
    onTake: (com.jarvis.app.ui.Row) -> Unit = {},
    onSkip: (com.jarvis.app.ui.Row) -> Unit = {},
    /** What Skye asks (Questions): his answer, or "later". */
    onAnswerQuestion: (String, List<String>) -> Unit = { _, _ -> },
    onLaterQuestion: (String) -> Unit = {},
    /** The thing on the ring, opened to edit with a tap (2026-10-13: "why can't i just tap on the task and modify"). */
    onEditRow: (com.jarvis.app.ui.Row) -> Unit = {},
    /** Someone waiting on him: open their chat, or done with them (redesign v2: no INBOX page). */
    onOpenPerson: (com.jarvis.app.ui.Person) -> Unit = {},
    onPersonDone: (com.jarvis.app.ui.Person) -> Unit = {},
    /** A task read off a message: kept as his, or not a task (2026-10-28). */
    onKeepTask: (com.jarvis.app.ui.Row) -> Unit = {},
    onNotTask: (com.jarvis.app.ui.Row) -> Unit = {},
    /** A critical recommendation on HOME (spec §8): its action, or snooze / not useful. */
    onRecAct: (com.jarvis.app.brain.Recommendation, InterventionAction) -> Unit = { _, _ -> },
    onRecHide: (com.jarvis.app.brain.Recommendation, Boolean) -> Unit = { _, _ -> },
    /** Fix on a watchdog finding: heal it, or for the Dell's link, find out why and say so. */
    onFix: (com.jarvis.app.ui.SystemItem) -> Unit = {},
    /** Undo on a class that is off today (roadmap M2): its change id and its name. */
    onUndo: (Long, String) -> Unit = { _, _ -> },
    onNotSure: () -> Unit = {},
    /** The brief's sheet: opened by itself (false), or "Got it" (true). */
    onBrief: (id: String, read: Boolean) -> Unit = { _, _ -> },
    /** "Alarm 08:30" on the coach line: the plan's wake, set on his tap. */
    onCoachAlarm: () -> Unit = {},
    /** Undo on a line of what Skye did today ([com.jarvis.app.brain.SkyeLog]). */
    onUndoAct: (com.jarvis.app.brain.SkyeLog.Entry) -> Unit = {},
) {
    val context = LocalContext.current
    val waiting = needs(state, systems)
    // The ring is her face (Expression board): amber when a decision waits, teal when she just acted, dashed when what
    // is next is a guess. Settings that are off do not colour it, or it would be amber for weeks.
    val nextStatus = state.nextUp?.let { n -> state.today.firstOrNull { it.title == n.title }?.status }
    val mood =
        com.jarvis.app.brain.SkyeMood.of(
            decisions = waiting.decisions.size,
            pressing = waiting.pressing.isNotEmpty(),
            actedRecently = com.jarvis.app.brain.SkyeLog.recent(state.skyeLog, System.currentTimeMillis()) != null,
            nextUnconfirmed = nextStatus == com.jarvis.app.ui.CommitStatus.UNCONFIRMED || nextStatus == com.jarvis.app.ui.CommitStatus.PREDICTED,
        )
    var noted by remember { mutableStateOf(setOf<String>()) }
    val entries = recEntries(state, onRecAct, onRecHide) + briefEntry(state, onBrief) + collisionEntry(state, noted) { id -> com.jarvis.app.brain.CollisionsNoted.note(context, id); noted = noted + id } + needEntries(state, waiting, context, onAlert, onDismissAlert, onTake, onSkip, onAnswerQuestion, onLaterQuestion, onOpenSettings, onJarvis, onOpenPerson, onPersonDone, onKeepTask, onNotTask, onFix)
    var open by remember { mutableStateOf<String?>(null) }
    var all by remember { mutableStateOf(false) }
    var askPlace by remember { mutableStateOf(false) }
    // The brief pops up by itself, once (2026-10-22: "find a way to show it like the need you pop up").
    androidx.compose.runtime.LaunchedEffect(state.brief?.id, state.brief?.popped) {
        state.brief?.takeIf { !it.popped }?.let { b ->
            open = "brief:${b.id}"
            onBrief(b.id, false)
        }
    }
    Column(modifier.fillMaxSize().padding(horizontal = com.jarvis.app.ui.SafeArea.Side)) {
        Header(
            state, onOpenSettings, onClock = { HomeSystem.openClock(context) }, onDate = { HomeSystem.openCalendar(context) },
            onPlace = { askPlace = true },
        )
        // HOME never scrolls and never cuts (2026-11-05, Brian: "make every element in the home and body fit in the immediate
        // viewing screen"; a swipe up is the drawer, so whatever spilled under the dock was out of reach). FitStack keeps
        // what matters most and leaves the rest out whole: the ring, its answers, NEEDS YOU (in full, compact, or its
        // header), then the quiet lines. Everything left out is a tap away on TODAY or in NEEDS YOU's list.
        com.jarvis.app.ui.FitStack(Modifier.weight(1f).fillMaxWidth(), gap = 10.dp) {
            val nextRow = state.nextUp?.let { n -> (state.today + state.tomorrow).firstOrNull { it.title == n.title && it.editKind() != null } }
            Box(
                Modifier.layoutId(com.jarvis.app.ui.FitSlot(100)).fillMaxWidth()
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = onSpeak,
                        onClick = { nextRow?.let(onEditRow) ?: onJarvis(false) },
                    ),
                contentAlignment = Alignment.Center,
            ) { NowRing(state, mood) }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(90)).fillMaxWidth()) { Answers(state, onAnswer) }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(85)).fillMaxWidth()) { Cancelled(state, onUndo) }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(60)).fillMaxWidth()) { ThenLine(state) }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(55)).fillMaxWidth()) { CoachLine(state, onCoachAlarm, onUndoAct) { onJarvis(false) } }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(50)).fillMaxWidth()) { com.jarvis.app.ui.FilmHomeLine() }
            // NEEDS YOU: the top item as a card with its answers when there is room, else as one row, else its header alone.
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(70, "needs")).fillMaxWidth()) { NeedsFull(entries, onOpen = { open = it }, onAll = { all = true }) }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(69, "needs")).fillMaxWidth()) { NeedsCompact(entries, onOpen = { open = it }, onAll = { all = true }) }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(68, "needs")).fillMaxWidth()) { NeedsHeader(entries) { all = true } }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(20)).fillMaxWidth()) { if (entries.isEmpty()) Noticed(waiting) { onJarvis(false) } }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(40)).fillMaxWidth()) { TodoLine(state) { onJarvis(false) } }
            Box(Modifier.layoutId(com.jarvis.app.ui.FitSlot(30)).fillMaxWidth()) { NewsLine(state.news) }
        }
        ForNow(suggestions, actions)
    }
    entries.firstOrNull { it.item.id == open }?.let { e -> com.jarvis.app.ui.NeedsYouSheet(e) { open = null } }
    if (all) {
        // Every item, one row each: a tap opens that one.
        val list =
            com.jarvis.app.ui.NeedEntry(
                com.jarvis.app.ui.NeedsYouItem.of("all", com.jarvis.app.ui.NeedsYouItem.Kind.SYSTEM, "Needs you · ${entries.size}", source = "SKYE"),
                onAction = {},
                extra = { close ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        entries.forEach { e -> com.jarvis.app.ui.NeedsYouRow(e) { close(); open = e.item.id } }
                    }
                },
            )
        com.jarvis.app.ui.NeedsYouSheet(list) { all = false }
    }
    // Where Skye thinks he is, asked from the header's place (2026-11-05: no more "You're at Home" line under the ring;
    // the place is already in the header, and a tap there is how he says it's wrong).
    if (askPlace && state.body.place.isNotBlank()) {
        val e =
            com.jarvis.app.ui.NeedEntry(
                com.jarvis.app.ui.NeedsYouItem.of(
                    "place", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, "You're at ${state.body.place}?",
                    "Skye times your leave alerts from here. Not sure tells her to stop going by it until she knows.",
                    actions = listOf(com.jarvis.app.ui.NeedAction("notsure", "Not sure"), com.jarvis.app.ui.NeedAction("yes", "Yes", primary = true)),
                    source = "SKYE · WHERE",
                ),
                onAction = { id -> if (id == "notsure") onNotSure() },
            )
        com.jarvis.app.ui.NeedsYouSheet(e) { askPlace = false }
    }
}

/** "then 21:15 Supper · LEAVE 21:00": what comes after the thing on the ring. */
@Composable
private fun ThenLine(state: HomeUiState) {
    if (state.thenAt.isBlank()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Text("then ", style = Hud.words(14.sp, Hud.Muted))
        Text(state.thenAt, style = Hud.words(14.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (state.thenLeave.isNotBlank()) {
            Text(" · ", style = Hud.words(14.sp, Hud.Muted))
            Text("LEAVE ${state.thenLeave}", style = Hud.mono(13.sp, Hud.Orange, 1.sp), maxLines = 1)
        }
    }
}

/**
 * The top row, as the canvas sets it (roadmap M2): the time in mono and the day and where he is under it; at the edge the
 * weather, then the P4's state as a dot and how old that reading is (or LOCAL when the Dell is out of reach), then the gear.
 */
@Composable
private fun Header(state: HomeUiState, onOpenSettings: () -> Unit, onClock: () -> Unit, onDate: () -> Unit, onPlace: () -> Unit) {
    val quiet = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(state.clock.ifBlank { "--:--" }, style = Hud.mono(36.sp, Hud.Text).copy(fontWeight = FontWeight.Medium, lineHeight = 36.sp), maxLines = 1, modifier = Modifier.clickable(quiet, null) { onClock() })
            val place = state.body.place.ifBlank { state.hereLabel }
            val day = state.kicker.substringBefore(" · ").uppercase()
            // The day opens the calendar; the place asks whether Skye has it right (it used to be a line under the ring).
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (day.isNotBlank()) Text(day, style = Hud.label(11.sp, Hud.Muted), maxLines = 1, modifier = Modifier.clickable(quiet, null) { onDate() })
                if (day.isNotBlank() && place.isNotBlank()) Text(" · ", style = Hud.label(11.sp, Hud.Muted), maxLines = 1)
                if (place.isNotBlank()) Text(place.uppercase(), style = Hud.label(11.sp, if (state.body.place.isNotBlank()) Hud.Amber else Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable(quiet, null) { onPlace() })
            }
            // Below the date, within the height the right-hand column already takes: nothing under it moves.
            Text(greeting(java.time.LocalTime.now()), style = Hud.words(12.sp, Hud.Faint), maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // No battery here (2026-10-19, Brian: "it's provided by the system hence is a repetition").
            if (state.body.temp.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    com.jarvis.app.ui.WeatherGlyph(state.body.skyKind, rain = state.body.rainToday != null)
                    Text(" ${state.body.temp}", style = Hud.mono(13.sp, Hud.Text))
                }
            }
            // The P4's state and age (2026-10-19, "a compact state rail"); when the Dell is out of reach (read from sync
            // results, never a ping: data/sync/Reachability), the phone works alone and says LOCAL.
            val context = androidx.compose.ui.platform.LocalContext.current
            val p4 = remember(state.status) { com.jarvis.app.ai.P4State.read(context) }
            val (link, tint) = com.jarvis.app.ui.linkState(state)
            val line = if (p4 != null && link == "DELL") "P4 ${com.jarvis.app.ai.P4State.word(p4)} · ${com.jarvis.app.ai.P4State.age(p4.at).uppercase()}" else link
            Row(Modifier.heightIn(min = 24.dp).clickable { onOpenSettings() }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (line == link) tint else Color(0xFF5E564E)))
                Text(" $line", style = Hud.mono(10.sp, Hud.Faint, 1.sp), maxLines = 1)
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
                Icon(JarvisIcons.Settings, contentDescription = "Settings", tint = Hud.Faint, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun BatteryGlyph(pct: Int, tint: Color) {
    Canvas(Modifier.width(20.dp).height(12.dp)) {
        val w = size.width - 3.dp.toPx()
        drawRoundRect(tint, size = androidx.compose.ui.geometry.Size(w, size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()), style = Stroke(1.4.dp.toPx()))
        drawRect(tint, topLeft = Offset(w + 0.8.dp.toPx(), size.height * 0.33f), size = androidx.compose.ui.geometry.Size(1.8.dp.toPx(), size.height * 0.34f))
        val inner = (w - 4.dp.toPx()) * (pct.coerceIn(4, 100) / 100f)
        drawRect(tint, topLeft = Offset(2.dp.toPx(), 2.dp.toPx()), size = androidx.compose.ui.geometry.Size(inner, size.height - 4.dp.toPx()))
    }
}

/** The ring's size: 196 dp drew the canvas, 184 leaves NEEDS YOU its card on his phone at his font size (2026-11-05). */
private val RING = 184.dp

/** The ring around what is on: how much of it is gone, NOW or NEXT UP, the thing, its room and end, what is left. */
@Composable
private fun NowRing(state: HomeUiState, mood: com.jarvis.app.brain.SkyeMood = com.jarvis.app.brain.SkyeMood.CALM) {
    val next = state.nextUp
    val ring = state.ring
    Box(Modifier.size(RING), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(RING)) {
            val stroke = 2.dp.toPx()
            val r = size.minDimension / 2f - 8.dp.toPx()
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(Hud.Line, r, c, style = Stroke(stroke))
            // Her mood, as a second ring just outside the countdown (calm draws nothing, as before).
            val tint =
                when (mood) {
                    com.jarvis.app.brain.SkyeMood.CALM -> null
                    com.jarvis.app.brain.SkyeMood.ACTED -> Hud.Teal
                    com.jarvis.app.brain.SkyeMood.NEEDS_YOU -> Hud.Amber
                    com.jarvis.app.brain.SkyeMood.UNSURE -> Hud.Violet
                }
            if (tint != null) {
                val dash = if (mood == com.jarvis.app.brain.SkyeMood.UNSURE) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 8.dp.toPx())) else null
                drawCircle(tint.copy(alpha = 0.85f), r + 5.dp.toPx(), c, style = Stroke(if (mood == com.jarvis.app.brain.SkyeMood.NEEDS_YOU) 3.dp.toPx() else 2.dp.toPx(), pathEffect = dash))
            }
            // The four marks.
            val m = 6.dp.toPx()
            listOf(0f, 90f, 180f, 270f).forEach { a ->
                val rad = Math.toRadians(a.toDouble())
                val inner = r - 8.dp.toPx() - m
                drawLine(Hud.Line2, Offset(c.x + (inner * cos(rad)).toFloat(), c.y + (inner * sin(rad)).toFloat()), Offset(c.x + ((inner + m) * cos(rad)).toFloat(), c.y + ((inner + m) * sin(rad)).toFloat()), stroke)
            }
            val p = (ring?.progress ?: 0f).coerceIn(0f, 1f)
            if (p > 0f) {
                // HOME's one glow (the canvas: one glowing thing per screen): a soft wide arc under the sharp one.
                drawArc(Hud.Orange.copy(alpha = 0.22f), -90f, 360f * p, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(12.dp.toPx(), cap = StrokeCap.Round))
                drawArc(Hud.Orange, -90f, 360f * p, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                val end = Math.toRadians((-90f + 360f * p).toDouble())
                drawCircle(Hud.Orange, 5.dp.toPx(), Offset(c.x + (r * cos(end)).toFloat(), c.y + (r * sin(end)).toFloat()))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.width(158.dp)) {
            if (next == null) {
                Text("NOTHING ON", style = Hud.label(11.sp, Hud.Orange))
                Text("Your time", style = Hud.words(22.sp, Hud.Text, FontWeight.SemiBold), textAlign = TextAlign.Center)
            } else {
                Text(next.label.uppercase().removeSuffix(" UP"), style = Hud.mono(11.sp, Hud.Orange, 2.2.sp))
                // A course code in Michroma, as the canvas sets it; anything else in Barlow.
                val code = next.kind == com.jarvis.app.ui.Commitment.Kind.CLASS && next.title.length <= 9
                Text(
                    next.title,
                    style = if (code) Hud.display(20.sp, Hud.Text).copy(lineHeight = 26.sp) else Hud.words(if (next.title.length > 12) 19.sp else 22.sp, Hud.Text, FontWeight.SemiBold).copy(lineHeight = 24.sp),
                    textAlign = TextAlign.Center,
                    maxLines = if (code) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                // "at 13:00" says nothing the room's line ("BSL303 · 13:00–16:00") has not said already.
                val clock = Regex("""\d{1,2}:\d{2}""").find(next.whenText)?.value
                val meta = listOf(next.meta, next.whenText.takeUnless { clock != null && next.meta.contains(clock) }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
                if (meta.isNotBlank()) Text(meta, style = Hud.mono(11.sp, Hud.Muted), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                ring?.let { Text("${it.value} ${it.unit.lowercase()}", style = Hud.words(21.sp, Hud.Orange, FontWeight.SemiBold)) }
            }
        }
    }
}

/** Under the ring: every class or event off today, struck through, with Undo (roadmap M2), in the screen's own buttons. */
@Composable
private fun Cancelled(state: HomeUiState, onUndo: (Long, String) -> Unit) {
    if (state.cancelledToday.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.cancelledToday.take(2).forEach { c ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text(c.title, style = Hud.words(14.sp, Hud.Muted).copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text("  OFF · FREE", style = Hud.label(10.sp, Hud.Faint), maxLines = 1)
                Spacer(Modifier.width(12.dp))
                com.jarvis.app.ui.HudAction("Undo") { onUndo(c.changeId, c.title) }
            }
        }
    }
}

/**
 * Under the ring: the thing's answers (I'm going / Skip), as the screen's own buttons, "I'm going" filled. Where he is
 * lives in the header now (2026-11-05: the bare "You're at Home" line and its "Not sure" pill are gone from here).
 */
@Composable
private fun Answers(state: HomeUiState, onAnswer: (InterventionAction) -> Unit) {
    val next = state.nextUp ?: return
    if (next.actions.isEmpty()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        next.actions.take(2).forEach { a -> com.jarvis.app.ui.HudAction(a.label, primary = a == InterventionAction.GOING, modifier = Modifier.widthIn(min = 112.dp)) { onAnswer(a) } }
    }
}

/**
 * NEEDS YOU (the canvas "Skye UI Redesign", roadmap M2): a header with a solid count, the top item in full, at most one
 * more as a compact row, and "+N more" for the rest. Every item is a [com.jarvis.app.ui.NeedsYouItem], so none can run
 * long; a tap opens it in the sheet, where all of it scrolls. In order: alerts (pressing first), Skye's question,
 * people waiting, settings that are off, a use for free time, coursework. HOME draws it as big as its room allows
 * (2026-11-05): [NeedsFull], else [NeedsCompact], else [NeedsHeader]; the sheets live in [HomePage], drawn once.
 */
@Composable
private fun NeedsHeader(entries: List<com.jarvis.app.ui.NeedEntry>, onAll: () -> Unit) {
    if (entries.isEmpty()) return
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).clickable { onAll() }, verticalAlignment = Alignment.CenterVertically) {
        Text("NEEDS YOU", style = Hud.label(12.sp, Hud.Text))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.heightIn(min = 22.dp).width(if (entries.size > 9) 30.dp else 22.dp).clip(RoundedCornerShape(11.dp)).background(Hud.Orange), contentAlignment = Alignment.Center) {
            Text("${entries.size}", style = Hud.mono(12.sp, Hud.Ground).copy(fontWeight = FontWeight.Bold))
        }
        Spacer(Modifier.weight(1f))
        Text(if (entries.size > 1) "ALL ${entries.size} ›" else "›", style = Hud.label(10.sp, Hud.Faint), maxLines = 1)
    }
}

/** The top item as a card with its answers, and the second as a row. */
@Composable
private fun NeedsFull(entries: List<com.jarvis.app.ui.NeedEntry>, onOpen: (String) -> Unit, onAll: () -> Unit) {
    if (entries.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NeedsHeader(entries, onAll)
        com.jarvis.app.ui.NeedsYouCard(entries[0]) { onOpen(entries[0].item.id) }
        entries.getOrNull(1)?.let { e -> com.jarvis.app.ui.NeedsYouRow(e) { onOpen(e.item.id) } }
    }
}

/** Short of room: the top item as one row, its main answer still on it. */
@Composable
private fun NeedsCompact(entries: List<com.jarvis.app.ui.NeedEntry>, onOpen: (String) -> Unit, onAll: () -> Unit) {
    if (entries.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NeedsHeader(entries, onAll)
        com.jarvis.app.ui.NeedsYouRow(entries[0]) { onOpen(entries[0].item.id) }
    }
}

/** What Skye noticed but needs nothing for, when NEEDS YOU is empty: one quiet line. */
@Composable
private fun Noticed(waiting: com.jarvis.app.ui.Waiting, onOpen: () -> Unit) {
    val h = waiting.hunches.firstOrNull() ?: return
    Text("Noticed: ${h.title}", style = Hud.words(13.sp, Hud.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().clickable { onOpen() })
}

/**
 * Critical recommendations from the tabs (spec §8): at most two, on HOME's NEEDS YOU, each saying FROM TASKS / MONEY /
 * BODY and how sure. An item here has left its tab's Comms Line.
 */
private fun recEntries(
    state: HomeUiState,
    onRecAct: (com.jarvis.app.brain.Recommendation, InterventionAction) -> Unit,
    onRecHide: (com.jarvis.app.brain.Recommendation, Boolean) -> Unit,
): List<com.jarvis.app.ui.NeedEntry> =
    // An intervention already on HOME as an alert is not said twice.
    state.recs?.home.orEmpty().filter { r -> state.alerts.none { it.id == r.interventionId } }.map { r ->
        val answers = r.actions.map { com.jarvis.app.ui.NeedAction(it.name, it.label, primary = it == r.actions.last()) } + com.jarvis.app.ui.NeedAction("snooze", "Snooze") + com.jarvis.app.ui.NeedAction("not", "Not useful")
        com.jarvis.app.ui.NeedEntry(
            com.jarvis.app.ui.NeedsYouItem.of(r.id, com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, r.title, r.why, body = r.evidence.joinToString(" · "), actions = answers, priority = 3, source = "FROM ${r.scope.name} · ${r.certainty.name}"),
            onAction = { id ->
                when (id) {
                    "snooze" -> onRecHide(r, false)
                    "not" -> onRecHide(r, true)
                    else -> runCatching { InterventionAction.valueOf(id) }.getOrNull()?.let { onRecAct(r, it) }
                }
            },
        )
    }

/** The morning or weekly brief as NEEDS YOU's first item: its words in full in the sheet, and "Got it". */
private fun briefEntry(state: HomeUiState, onBrief: (String, Boolean) -> Unit): List<com.jarvis.app.ui.NeedEntry> {
    val b = state.brief ?: return emptyList()
    val by =
        when (b.by) {
            "p4" -> "BY THE P4"
            "gemma" -> "BY GEMMA"
            else -> "SKYE'S OWN LINES"
        }
    val first = b.text.split(Regex("""(?<=[.!?])\s+""")).firstOrNull().orEmpty()
    return listOf(
        com.jarvis.app.ui.NeedEntry(
            com.jarvis.app.ui.NeedsYouItem.of("brief:${b.id}", com.jarvis.app.ui.NeedsYouItem.Kind.SYSTEM, b.title, first, body = b.text, actions = listOf(com.jarvis.app.ui.NeedAction("read", "Got it", primary = true)), priority = 3, source = "SKYE · BRIEF · $by"),
            onAction = { onBrief(b.id, true) },
            extra = { _ -> FullBrief(state) },
        ),
    )
}

/**
 * Two things in his next three days that cannot both happen (2026-11-12, [com.jarvis.app.brain.Collisions]): one card,
 * never a push. "Noted" keeps it quiet until the day itself changes.
 */
private fun collisionEntry(state: HomeUiState, noted: Set<String>, onNoted: (String) -> Unit): List<com.jarvis.app.ui.NeedEntry> {
    val c = state.collision?.takeIf { it.id !in noted } ?: return emptyList()
    return listOf(
        com.jarvis.app.ui.NeedEntry(
            com.jarvis.app.ui.NeedsYouItem.of(c.id, com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, c.title, c.detail, body = c.detail, actions = listOf(com.jarvis.app.ui.NeedAction("noted", "Noted", primary = true)), priority = 2, source = "SKYE · AHEAD"),
            onAction = { onNoted(c.id) },
        ),
    )
}

/** Every item NEEDS YOU holds, each made into a [com.jarvis.app.ui.NeedsYouItem] with what its answers do. */
private fun needEntries(
    state: HomeUiState,
    waiting: com.jarvis.app.ui.Waiting,
    context: android.content.Context,
    onAlert: (Alert, InterventionAction) -> Unit,
    onDismissAlert: (Alert) -> Unit,
    onTake: (com.jarvis.app.ui.Row) -> Unit,
    onSkip: (com.jarvis.app.ui.Row) -> Unit,
    onAnswerQuestion: (String, List<String>) -> Unit,
    onLaterQuestion: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onJarvis: (Boolean) -> Unit,
    onOpenPerson: (com.jarvis.app.ui.Person) -> Unit,
    onPersonDone: (com.jarvis.app.ui.Person) -> Unit,
    onKeepTask: (com.jarvis.app.ui.Row) -> Unit,
    onNotTask: (com.jarvis.app.ui.Row) -> Unit,
    onFix: (com.jarvis.app.ui.SystemItem) -> Unit,
): List<com.jarvis.app.ui.NeedEntry> {
    val items = com.jarvis.app.ui.NeedsYouItem
    val out = mutableListOf<com.jarvis.app.ui.NeedEntry>()
    (waiting.pressing + waiting.decisions).forEach { a ->
        // The main answer second, so the card's two buttons always hold it (on the right, filled); dismiss last.
        val main = a.actions.firstOrNull { it != InterventionAction.DISMISS }
        val others = a.actions.filter { it != InterventionAction.DISMISS && it != main }.map { com.jarvis.app.ui.NeedAction(it.name, it.label) }
        val dismiss = if (InterventionAction.DISMISS in a.actions) listOf(com.jarvis.app.ui.NeedAction("OK", "Dismiss")) else emptyList()
        val answers = if (main == null) listOf(com.jarvis.app.ui.NeedAction("OK", "OK", primary = true)) else listOfNotNull(others.firstOrNull(), com.jarvis.app.ui.NeedAction(main.name, main.label, primary = true)) + others.drop(1) + dismiss
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("alert:${a.id}", com.jarvis.app.ui.NeedsYouItem.Kind.ALERT, a.title, a.detail, body = a.why.takeIf { it.isNotEmpty() }?.let { "Why: " + it.joinToString("; ") }, actions = answers, priority = if (a.pressing) 3 else 2, source = if (a.warn || a.pressing) "SKYE · NOW" else "SKYE"),
                onAction = { id -> if (id == "OK") onDismissAlert(a) else runCatching { InterventionAction.valueOf(id) }.getOrNull()?.let { onAlert(a, it) } },
            )
    }
    // Tasks Skye read off a message, until he keeps them (2026-10-28, Brian: "stuff that REALLY need my input should be
    // displayed on the screen and not somewhere hidden" — "See Peggy" sat at the bottom of TODAY's To do).
    state.today.filter { it.taskId != null && it.origin != null && (it.taskId ?: it.id) !in state.keptTasks }.forEach { r ->
        val who = r.origin.orEmpty().substringBefore('\n')
        val due = listOf(r.time, r.pill).filter { it.isNotBlank() }.joinToString(" · ")
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("task:${r.taskId}", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, r.title, listOf(due, who).filter { it.isNotBlank() }.joinToString(" · "), body = r.origin, actions = listOf(com.jarvis.app.ui.NeedAction("not", "Not a task"), com.jarvis.app.ui.NeedAction("keep", "Keep", primary = true)), priority = 2, source = "FROM A MESSAGE"),
                onAction = { id -> if (id == "keep") onKeepTask(r) else onNotTask(r) },
            )
    }
    // An hour somewhere none of his places is (2026-10-29): one question, the map's name as the answer to save.
    if (state.askWhere) {
        val here = state.hereLabel
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("where", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, if (here.isNotBlank()) "Are you at $here?" else "Where are you?", "You've been here over an hour. Saved once, Skye knows it next time.", actions = listOfNotNull(com.jarvis.app.ui.NeedAction("later", "Not now"), com.jarvis.app.ui.NeedAction("notsure", "Not sure"), com.jarvis.app.ui.NeedAction("save", "Yes, save it", primary = true).takeIf { here.isNotBlank() }), priority = 2, source = "SKYE ASKS"),
                onAction = { id -> onFix(com.jarvis.app.ui.SystemItem(if (id == "save") "where:save" else "where:later", "", "")) },
            )
    }
    state.question?.let { q ->
        val few = !q.id.startsWith("film.") && q.kind == com.jarvis.app.brain.Questions.Kind.ONE && q.options.size <= 3 && q.options.all { it.length <= items.LABEL_MAX }
        val actions = if (few) q.options.map { com.jarvis.app.ui.NeedAction("opt:$it", it) } + com.jarvis.app.ui.NeedAction("later", "Later") else listOf(com.jarvis.app.ui.NeedAction("later", "Later"), com.jarvis.app.ui.NeedAction("answer", "Answer", primary = true))
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("q:${q.id}", com.jarvis.app.ui.NeedsYouItem.Kind.QUESTION, q.ask, q.why, actions = actions, priority = 2, source = "SKYE ASKS"),
                onAction = { id ->
                    when {
                        id == "later" -> onLaterQuestion(q.id)
                        id.startsWith("opt:") -> onAnswerQuestion(q.id, listOf(id.removePrefix("opt:")))
                    }
                },
                extra = if (few) null else { close -> QuestionOptions(q, onAnswer = { close(); onAnswerQuestion(q.id, it) }) },
                opens = "answer",
            )
    }
    state.waiting.forEach { p ->
        val what = p.reading.ifBlank { p.quotes.lastOrNull().orEmpty() }
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("person:${p.key}", com.jarvis.app.ui.NeedsYouItem.Kind.PERSON, "${p.name}${if (p.count > 1) " · ${p.count}" else ""}", what, body = p.quotes.takeIf { it.isNotEmpty() }?.joinToString("\n\n") { "“$it”" }, actions = listOf(com.jarvis.app.ui.NeedAction("done", "Done"), com.jarvis.app.ui.NeedAction("open", "Open", primary = true)), priority = 1, source = "WAITING", time = p.last),
                onAction = { id -> if (id == "open") onOpenPerson(p) else onPersonDone(p) },
            )
    }
    waiting.systems.forEach { item ->
        val opens = item.opens?.let { pkg -> context.packageManager.getLaunchIntentForPackage(pkg) }
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("sys:${item.key}", com.jarvis.app.ui.NeedsYouItem.Kind.SYSTEM, item.title, item.detail, actions = listOf(com.jarvis.app.ui.NeedAction("fix", if (opens != null) "Open" else "Fix", primary = true)), source = "SKYE · SETUP"),
                // A watchdog finding is healed here, not sent to settings (2026-10-29): the Dell's link is diagnosed on the spot.
                onAction = { if (item.key.startsWith("health:") || item.key in FIXED_HERE) onFix(item) else if (opens != null) runCatching { context.startActivity(opens) } else onOpenSettings() },
            )
    }
    state.suggestions.firstOrNull()?.let { s ->
        out +=
            com.jarvis.app.ui.NeedEntry(
                items.of("suggest:${s.id}", com.jarvis.app.ui.NeedsYouItem.Kind.SUGGESTION, "${s.time}  ${s.title}".trim(), s.meta, actions = listOf(com.jarvis.app.ui.NeedAction("skip", "Not today"), com.jarvis.app.ui.NeedAction("take", "Take", primary = true)), source = listOf("SUGGESTED", state.freeLine).filter { it.isNotBlank() }.joinToString(" · ")),
                onAction = { id -> if (id == "take") onTake(s) else onSkip(s) },
            )
    }
    // Not in NEEDS YOU (2026-11-13, Brian: "What does this open even do?"): open coursework is a status, it asks him
    // nothing, and its one button only opened another page. It stays on the TASKS page, where it can be acted on.
    return out
}

/**
 * Skye's question's answers (Questions, Learner), in the sheet: the options as chips — the P4's guess first when it made
 * one. One answer for a single choice; for several, pick, then the Answer button. "Doesn't apply" is a durable answer.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun QuestionOptions(q: com.jarvis.app.brain.Questions.Question, onAnswer: (List<String>) -> Unit) {
    var picked by remember(q.id) { mutableStateOf(listOf<String>()) }
    val body = androidx.compose.ui.text.TextStyle(fontFamily = com.jarvis.app.ui.theme.JarvisType.Words, fontSize = 15.sp, color = Hud.Text)
    val many = q.kind == com.jarvis.app.brain.Questions.Kind.MANY
    // Several to pick: the chips pick, the Answer button under them sends (a "Done" chip read as one more option).
    val options = if (q.id.startsWith("film.")) q.options else q.options + "Doesn't apply"
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val on = option in picked
            val none = option == "Doesn't apply"
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .then(if (on) Modifier.background(Hud.Orange) else Modifier.background(Hud.Tile).border(1.dp, Hud.Line2, RoundedCornerShape(4.dp)))
                    .clickable {
                        when {
                            none -> onAnswer(listOf(com.jarvis.app.brain.Questions.NONE))
                            !many -> onAnswer(listOf(option))
                            option == com.jarvis.app.brain.Questions.NONE -> picked = listOf(option)
                            on -> picked = picked - option
                            else -> picked = (picked - com.jarvis.app.brain.Questions.NONE + option).takeLast(q.max)
                        }
                    }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(option, style = body.copy(color = if (on) Hud.Ground else if (none) Hud.Muted else Hud.Text))
            }
        }
    }
    if (many) {
        val ready = picked.isNotEmpty()
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (ready) Hud.Orange else Hud.Tile)
                .clickable(enabled = ready) { onAnswer(picked) },
            contentAlignment = Alignment.Center,
        ) {
            Text(if (ready) "Answer · ${picked.size}" else "Pick up to ${q.max}", style = body.copy(color = if (ready) Hud.Ground else Hud.Muted, fontWeight = FontWeight.SemiBold))
        }
    }
}

/** FOR NOW: the row of apps for this moment ([Suggestions]); nothing to suggest, no row. */
@Composable
private fun ForNow(apps: List<AppEntry>, actions: AppActions) {
    if (apps.isEmpty()) return
    val shown = apps.take(Suggestions.SIZE)
    Column(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        HudLabel("FOR NOW", modifier = Modifier.padding(bottom = 6.dp))
        Row(Modifier.fillMaxWidth()) {
            shown.forEach { app -> key(app.key) { AppCell(app, actions, Modifier.weight(1f), iconSize = 48.dp, onWallpaper = true) } }
            repeat(Suggestions.SIZE - shown.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/**
 * The morning's news on HOME (2026-10-29, Brian: "am I supposed to remember to open notifications everyday to see the
 * news"): one quiet line, the first headline and how many more; a tap opens all of them with their sources. The
 * notification stays as it was.
 */
@Composable
private fun NewsLine(news: List<com.jarvis.app.ai.NewsBrief.Line>) {
    if (news.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { open = true }, verticalAlignment = Alignment.CenterVertically) {
        Text("NEWS", style = Hud.label(10.sp, Hud.Faint), modifier = Modifier.width(52.dp))
        Text(news.first().title, style = Hud.words(14.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (news.size > 1) Text("  +${news.size - 1} ›", style = Hud.mono(11.sp, Hud.Faint))
    }
    if (open) {
        // Opening the news is his reaction to its topics (Interests): what he follows rises, and what he stops opening goes quiet.
        val context = androidx.compose.ui.platform.LocalContext.current
        androidx.compose.runtime.LaunchedEffect(Unit) { com.jarvis.app.ai.Interests.reacted(context, news.mapNotNull { it.topic }.distinct()) }
        val follows = remember { com.jarvis.app.ai.Interests.rank(news.mapNotNull { it.topic }.associateWith { 1 }, com.jarvis.app.ai.Interests.read(context), System.currentTimeMillis()) }
        // Each headline bold as a bullet, its source and why on a smaller muted line (2026-10-29: "proper formatting").
        val body = news.joinToString("\n\n") { l -> "- **${l.title}**" + listOfNotNull(l.source.takeIf { it.isNotBlank() }, l.topic?.let { "your chats talk about $it" }).joinToString(" · ").let { if (it.isBlank()) "" else "\n^ $it" } }
        val e =
            com.jarvis.app.ui.NeedEntry(
                com.jarvis.app.ui.NeedsYouItem.of("news", com.jarvis.app.ui.NeedsYouItem.Kind.SYSTEM, "Today's news", "${news.size} headlines", body = body, actions = listOf(com.jarvis.app.ui.NeedAction("ok", "Got it", primary = true)), source = "SKYE · NEWS"),
                onAction = { open = false },
                extra = { _ -> InterestPicker(follows) },
            )
        com.jarvis.app.ui.NeedsYouSheet(e) { open = false }
    }
}

/** Setup items HOME grants on the spot (Android's own permission prompt) instead of sending him to settings. */
internal val FIXED_HERE = setOf("calendar", "steps", "messages", "battery", "location")

/**
 * The full brief (Brian's spec §4, step 8): after the brief's own words, one thing Skye recommends (its why, evidence and how
 * sure), then the news for him with its source. Empty sections are left out; a headline never changes a commitment.
 */
@Composable
private fun FullBrief(state: HomeUiState) {
    val rec = (state.recs?.home.orEmpty() + state.recs?.tabs?.values?.flatten().orEmpty()).maxByOrNull { it.score }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rec?.let { r ->
            Text("SKYE RECOMMENDS", style = Hud.label(10.sp, Hud.Orange), modifier = Modifier.padding(top = 10.dp))
            Text(r.title, style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold))
            if (r.why.isNotBlank()) Text(r.why, style = Hud.words(14.sp, Hud.Muted))
            Text((r.evidence + r.certainty.name).joinToString(" · "), style = Hud.mono(10.sp, Hud.Faint))
        }
        if (state.news.isNotEmpty()) {
            Text("FOR YOU · NEWS", style = Hud.label(10.sp, Hud.Orange), modifier = Modifier.padding(top = 10.dp))
            state.news.take(5).forEach { l ->
                Text(l.title, style = Hud.words(14.sp, Hud.Text))
                val at = if (l.at > 0) java.time.Instant.ofEpochMilli(l.at).atZone(java.time.ZoneId.systemDefault()).let { "%02d:%02d".format(it.hour, it.minute) } else null
                Text(listOfNotNull(l.source.takeIf { it.isNotBlank() }, at, l.topic?.let { "your chats talk about $it" }).joinToString(" · "), style = Hud.mono(10.sp, Hud.Faint))
            }
        }
    }
}

/**
 * What he has to do, on HOME (2026-10-29, Brian at the gym: "where are the stuff am supposed to do"): one line, how many
 * open tasks and the first; a tap goes to TASKS, where they all are. Tasks a message made and he has not kept are on
 * NEEDS YOU already, so they are not counted twice.
 */
/**
 * What Skye recommends, on HOME (2026-11-03, Brian: "the recommendations are now just clutter in the body section, they are
 * important stuff why hide them"): the most pressing one in a line, "+N" for the rest. A tap opens all of them in full
 * (2026-11-04, Brian: "not expand when tapped to read the whole thing but just redirects to tasks"); only a line's own
 * button leaves the sheet.
 */
@Composable
private fun CoachLine(state: HomeUiState, onAlarm: () -> Unit, onUndo: (com.jarvis.app.brain.SkyeLog.Entry) -> Unit = {}, onTasks: () -> Unit) {
    // Body and money recommendations join the SKYE line (2026-11-15, Brian: "the recommendations are hidden on their
    // pages and they never come up on the home screen"): the top two by score after the coach's own tips, so what
    // the tabs learned reaches HOME without another section.
    val recs = state.recs?.tabs?.let { t -> t[com.jarvis.app.brain.RecScope.BODY].orEmpty() + t[com.jarvis.app.brain.RecScope.MONEY].orEmpty() }.orEmpty().sortedByDescending { it.score }
    val tips = state.body.coach + recs.take(2).map { r -> listOf(r.title, r.why).filter { it.isNotBlank() }.joinToString(" — ") }
    // What she did comes first, in her words (2026-11-16): an act of the last two hours is her line; the sheet lists
    // the day's acts, each with its Undo, above what she recommends.
    val did = state.skyeLog
    val zone = java.time.ZoneId.systemDefault()
    val fresh = com.jarvis.app.brain.SkyeLog.recent(did, System.currentTimeMillis())
    if (tips.isEmpty() && did.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    if (open) {
        val e =
            com.jarvis.app.ui.NeedEntry(
                com.jarvis.app.ui.NeedsYouItem.of("coach", com.jarvis.app.ui.NeedsYouItem.Kind.SYSTEM, "What Skye recommends", source = "SKYE"),
                onAction = {},
                extra = { close ->
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        if (did.isNotEmpty()) {
                            Text("WHAT I CHANGED TODAY", style = Hud.label(10.sp, Hud.Teal))
                            did.take(8).forEach { d ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(d.line, style = Hud.words(15.sp, Hud.Text).copy(lineHeight = 21.sp))
                                        Text("${d.clock(zone)} · FROM ${d.from}", style = Hud.mono(10.sp, Hud.Faint, 1.sp))
                                    }
                                    if (d.undo != null) {
                                        Text(
                                            "UNDO",
                                            style = Hud.mono(12.sp, Hud.Teal, 1.sp),
                                            modifier = Modifier.padding(start = 8.dp).clickable { close(); onUndo(d) }.heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 14.dp),
                                        )
                                    }
                                }
                            }
                            if (tips.isNotEmpty()) Text("WHAT I RECOMMEND", style = Hud.label(10.sp, Hud.Teal))
                        }
                        tips.forEach { tip ->
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(tip, style = Hud.words(16.sp, Hud.Text).copy(lineHeight = 23.sp))
                                val label =
                                    when (com.jarvis.app.brain.Coach.actionOf(tip)) {
                                        com.jarvis.app.brain.Coach.Action.ALARM -> state.body.coachAlarm.takeIf { it.isNotBlank() }?.let { "SET ALARM $it" }
                                        com.jarvis.app.brain.Coach.Action.TASKS -> "OPEN TASK"
                                        com.jarvis.app.brain.Coach.Action.TODAY -> "OPEN TODAY"
                                        null -> null
                                    }
                                if (label != null) {
                                    Text(
                                        label,
                                        style = Hud.mono(12.sp, Hud.Ground, 1.sp),
                                        modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).background(Hud.Teal)
                                            .clickable { close(); if (label.startsWith("SET ALARM")) onAlarm() else onTasks() }
                                            .heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 14.dp),
                                    )
                                }
                            }
                        }
                    }
                },
            )
        com.jarvis.app.ui.NeedsYouSheet(e) { open = false }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { open = true }, verticalAlignment = Alignment.CenterVertically) {
        Text("SKYE", style = Hud.label(10.sp, Hud.Teal), modifier = Modifier.width(52.dp))
        Text(fresh?.line ?: tips.firstOrNull() ?: did.first().line, style = Hud.words(14.sp, Hud.Text), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        // Still up: the plan's wake as one tap, an exact alarm Skye rings (never set without his tap).
        if (state.body.coachAlarm.isNotBlank()) {
            Text(
                "ALARM ${state.body.coachAlarm}",
                style = Hud.mono(11.sp, Hud.Ground, 1.sp),
                modifier = Modifier.padding(start = 8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).background(Hud.Teal).clickable { onAlarm() }.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        } else if (tips.size + did.size > 1) {
            Text("  +${tips.size + did.size - 1} ›", style = Hud.mono(11.sp, Hud.Faint))
        }
    }
}

/** "Good morning, Brian" by the hour (2026-11-03): small, under the date, inside the header's own height. */
internal fun greeting(t: java.time.LocalTime): String =
    when (t.hour) {
        in 5..11 -> "Good morning, Brian"
        in 12..16 -> "Good afternoon, Brian"
        in 17..21 -> "Good evening, Brian"
        else -> "Still up, Brian"
    }

@Composable
private fun TodoLine(state: HomeUiState, onOpen: () -> Unit) {
    val todo = state.today.filter { it.at == null && !it.fixed && !(it.origin != null && (it.taskId ?: it.id) !in state.keptTasks) } + state.coursework
    if (todo.isEmpty()) return
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { onOpen() }, verticalAlignment = Alignment.CenterVertically) {
        Text("TASKS", style = Hud.label(10.sp, Hud.Orange), modifier = Modifier.width(52.dp))
        Text(todo.first().title, style = Hud.words(14.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("  ${todo.size} ›", style = Hud.mono(11.sp, Hud.Faint))
    }
}

/**
 * His topics with High / Low (2026-10-29, Brian: "a way to add the high interest and low interest"). High always leads
 * the brief; Low is kept and listed but never mentioned; tapping the lit one again hands it back to his reactions.
 */
@Composable
private fun InterestPicker(follows: List<com.jarvis.app.ai.Interests.Ranked>) {
    if (follows.isEmpty()) return
    val context = androidx.compose.ui.platform.LocalContext.current
    var levels by remember { mutableStateOf(com.jarvis.app.ai.Interests.read(context).mapValues { it.value.level }) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("YOUR TOPICS", style = Hud.label(11.sp, Hud.Muted))
        Text("High: always in your brief. Low: kept, never mentioned.", style = Hud.words(13.sp, Hud.Muted))
        follows.forEach { t ->
            val level = levels[t.name]
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.name + if (level == null && t.quiet) " · quiet" else "", style = Hud.words(15.sp, Hud.Text), modifier = Modifier.weight(1f))
                listOf(com.jarvis.app.ai.Interests.HIGH to "High", com.jarvis.app.ai.Interests.LOW to "Low").forEach { (lv, label) ->
                    HudPill(label, if (level == lv) Hud.Amber else Hud.Muted, filled = level == lv) {
                        val next = if (level == lv) null else lv
                        com.jarvis.app.ai.Interests.setLevel(context, t.name, next)
                        levels = levels + (t.name to next)
                    }
                }
            }
        }
    }
}
