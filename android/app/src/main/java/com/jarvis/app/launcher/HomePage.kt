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
) {
    val context = LocalContext.current
    val waiting = needs(state, systems)
    Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Header(state, onOpenSettings, onClock = { HomeSystem.openClock(context) }, onDate = { HomeSystem.openCalendar(context) })
        // HOME never scrolls (redesign v2): NEEDS YOU is a stack, one card at a time, so the swipe up is always the drawer.
        Column(Modifier.weight(1f)) {
            val nextRow = state.nextUp?.let { n -> (state.today + state.tomorrow).firstOrNull { it.title == n.title && it.editKind() != null } }
            Box(
                Modifier.fillMaxWidth().padding(top = 4.dp)
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = onSpeak,
                        onClick = { nextRow?.let(onEditRow) ?: onJarvis(false) },
                    ),
                contentAlignment = Alignment.Center,
            ) { NowRing(state) }
            Answers(state, onAnswer)
            if (state.thenAt.isNotBlank()) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Text("then ", style = Hud.words(14.sp, Hud.Muted))
                    Text(state.thenAt, style = Hud.words(14.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (state.thenLeave.isNotBlank()) {
                        Text(" · ", style = Hud.words(14.sp, Hud.Muted))
                        Text("LEAVE ${state.thenLeave}", style = Hud.mono(14.sp, Hud.Orange, 1.sp))
                    }
                }
            }
            NeedsYou(state, waiting, onAlert, onDismissAlert, onTake, onSkip, onAnswerQuestion, onLaterQuestion, onOpenSettings, onJarvis, onOpenPerson, onPersonDone)
            Spacer(Modifier.weight(1f))
        }
        ForNow(suggestions, actions)
    }
}

/** The time, the day and where he is; the battery, the weather and the gear. */
@Composable
private fun Header(state: HomeUiState, onOpenSettings: () -> Unit, onClock: () -> Unit, onDate: () -> Unit) {
    val quiet = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(state.clock.ifBlank { "--:--" }, style = Hud.mono(60.sp, Hud.Text, (-1).sp).copy(lineHeight = 60.sp), maxLines = 1, modifier = Modifier.clickable(quiet, null) { onClock() })
            val place = state.body.place.ifBlank { state.hereLabel }
            val day = state.kicker.substringBefore(" · ").uppercase()
            Text(
                listOf(day, place.uppercase()).filter { it.isNotBlank() }.joinToString(" · "),
                style = Hud.mono(13.sp, Hud.Muted, 2.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 10.dp).clickable(quiet, null) { onDate() },
            )
            // What the P4 is doing, and how old that reading is (2026-10-19, Brian's pack: "a compact state rail"): its own
            // line under the date, so it never squeezes the clock.
            val context = androidx.compose.ui.platform.LocalContext.current
            val p4 = remember(state.status) { com.jarvis.app.ai.P4State.read(context) }
            if (p4 != null) {
                Text(
                    "P4 ${com.jarvis.app.ai.P4State.word(p4)} · ${com.jarvis.app.ai.P4State.age(p4.at).uppercase()} AGO",
                    style = Hud.mono(11.sp, Hud.Faint, 2.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp).clickable(quiet, null) { onOpenSettings() },
                )
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            state.battery?.let { b ->
                val low = b.pct <= 20 && !b.charging
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BatteryGlyph(b.pct, if (low) Hud.Red else Hud.Muted)
                    Text(" ${b.pct}%${if (b.charging) "+" else ""}", style = Hud.mono(15.sp, if (low) Hud.Red else if (b.charging) Hud.Teal else Hud.Muted))
                }
            }
            if (state.body.temp.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WeatherGlyph(state.body.skyKind, rain = state.body.rainToday != null)
                    Text(" ${state.body.temp}", style = Hud.mono(15.sp, Hud.Muted))
                }
            }
            // Whether the Dell is up (redesign v2): read from sync results, never a ping (data/sync/Reachability).
            val (link, tint) = com.jarvis.app.ui.linkState(state)
            Row(Modifier.heightIn(min = 28.dp).clickable { onOpenSettings() }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(tint))
                Text(" $link", style = Hud.mono(12.sp, tint, 2.sp))
            }
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
                Icon(JarvisIcons.Settings, contentDescription = "Settings", tint = Hud.Faint, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * The sky as it is (2026-10-15, Brian: "make it actually show what's happening"): a sun, a sun behind a cloud, a cloud,
 * fog, rain falling, a storm; drops under a dry sky when rain is likely later today.
 */
@Composable
private fun WeatherGlyph(kind: String, rain: Boolean) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width
        val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
        val sun = Hud.Amber
        val cloud = Hud.Muted
        fun drawSun(c: Offset, r: Float) {
            drawCircle(sun, r, c, style = stroke)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                drawLine(sun, Offset(c.x + (r * 1.45f * cos(a)).toFloat(), c.y + (r * 1.45f * sin(a)).toFloat()), Offset(c.x + (r * 1.9f * cos(a)).toFloat(), c.y + (r * 1.9f * sin(a)).toFloat()), 1.4.dp.toPx(), StrokeCap.Round)
            }
        }
        fun drawCloud(top: Float) {
            drawCircle(cloud, w * 0.2f, Offset(w * 0.38f, top + w * 0.22f), style = stroke)
            drawCircle(cloud, w * 0.16f, Offset(w * 0.64f, top + w * 0.28f), style = stroke)
            drawLine(cloud, Offset(w * 0.18f, top + w * 0.44f), Offset(w * 0.82f, top + w * 0.44f), 1.5.dp.toPx(), StrokeCap.Round)
        }
        fun drawDrops(top: Float, tint: Color) {
            listOf(0.32f, 0.52f, 0.72f).forEach { x -> drawLine(tint, Offset(w * x, top), Offset(w * (x - 0.06f), top + w * 0.2f), 1.4.dp.toPx(), StrokeCap.Round) }
        }
        when (kind) {
            "sun", "" -> {
                drawSun(Offset(w / 2, if (rain) w * 0.36f else w / 2), w * 0.2f)
                if (rain) drawDrops(w * 0.76f, Hud.Blue)
            }
            "partly" -> {
                drawSun(Offset(w * 0.34f, w * 0.3f), w * 0.14f)
                drawCloud(w * 0.3f)
                if (rain) drawDrops(w * 0.82f, Hud.Blue)
            }
            "fog" -> listOf(0.35f, 0.55f, 0.75f).forEach { y -> drawLine(cloud, Offset(w * 0.15f, w * y), Offset(w * 0.85f, w * y), 1.5.dp.toPx(), StrokeCap.Round) }
            "rain" -> {
                drawCloud(0f)
                drawDrops(w * 0.62f, Hud.Blue)
            }
            "storm" -> {
                drawCloud(0f)
                drawLine(Hud.Amber, Offset(w * 0.55f, w * 0.55f), Offset(w * 0.42f, w * 0.75f), 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(Hud.Amber, Offset(w * 0.42f, w * 0.75f), Offset(w * 0.6f, w * 0.75f), 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(Hud.Amber, Offset(w * 0.6f, w * 0.75f), Offset(w * 0.48f, w * 0.97f), 1.6.dp.toPx(), StrokeCap.Round)
            }
            else -> {
                drawCloud(w * 0.12f)
                if (rain) drawDrops(w * 0.72f, Hud.Blue)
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

/** The ring around what is on: how much of it is gone, NOW or NEXT UP, the thing, its room and end, what is left. */
@Composable
private fun NowRing(state: HomeUiState) {
    val next = state.nextUp
    val ring = state.ring
    Box(Modifier.size(204.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(204.dp)) {
            val stroke = 2.dp.toPx()
            val r = size.minDimension / 2f - 8.dp.toPx()
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(Hud.Line, r, c, style = Stroke(stroke))
            // The four marks.
            val m = 6.dp.toPx()
            listOf(0f, 90f, 180f, 270f).forEach { a ->
                val rad = Math.toRadians(a.toDouble())
                val inner = r - 8.dp.toPx() - m
                drawLine(Hud.Line2, Offset(c.x + (inner * cos(rad)).toFloat(), c.y + (inner * sin(rad)).toFloat()), Offset(c.x + ((inner + m) * cos(rad)).toFloat(), c.y + ((inner + m) * sin(rad)).toFloat()), stroke)
            }
            val p = (ring?.progress ?: 0f).coerceIn(0f, 1f)
            if (p > 0f) {
                drawArc(Hud.Orange, -90f, 360f * p, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                val end = Math.toRadians((-90f + 360f * p).toDouble())
                drawCircle(Hud.Orange, 5.dp.toPx(), Offset(c.x + (r * cos(end)).toFloat(), c.y + (r * sin(end)).toFloat()))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(184.dp)) {
            if (next == null) {
                Text("NOTHING ON", style = Hud.mono(11.sp, Hud.Orange, 3.sp))
                Text("Your time", style = Hud.words(26.sp, Hud.Text, FontWeight.Bold), textAlign = TextAlign.Center)
            } else {
                Text(next.label.uppercase(), style = Hud.mono(11.sp, Hud.Orange, 3.sp))
                Text(
                    next.title,
                    style = Hud.words(if (next.title.length > 9) 24.sp else 32.sp, Hud.Text, FontWeight.Bold).copy(lineHeight = if (next.title.length > 9) 26.sp else 35.sp),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(next.meta, next.whenText).filter { it.isNotBlank() }.joinToString(" · ").uppercase()
                if (meta.isNotBlank()) Text(meta, style = Hud.mono(13.sp, Hud.Muted, 1.sp), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                ring?.let { Text("${it.value} ${it.unit.lowercase()}", style = Hud.words(17.sp, Hud.Orange, FontWeight.SemiBold), modifier = Modifier.padding(top = 6.dp)) }
            }
        }
    }
}

/** Under the ring: where he is when that matters, and the thing's answers (I'm going / Skip). */
@Composable
private fun Answers(state: HomeUiState, onAnswer: (InterventionAction) -> Unit) {
    val next = state.nextUp ?: return
    if (next.actions.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        if (state.body.place.isNotBlank()) Text("You're at ${state.body.place}", style = Hud.words(13.sp, Hud.Amber), maxLines = 1)
        next.actions.take(2).forEach { a -> HudPill(a.label, Hud.Text.copy(alpha = 0.9f)) { onAnswer(a) } }
    }
}

/**
 * NEEDS YOU as a stack (redesign v2): one card at a time in a pager, the next card's edge peeking, "1 / N", and one quiet
 * line naming what follows. In order: alerts (pressing first), Skye's question with the P4's guess, people waiting (a tap
 * opens their chat), settings that are off, a use for free time, coursework. A card's own action answers it in place.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NeedsYou(
    state: HomeUiState,
    waiting: com.jarvis.app.ui.Waiting,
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
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val cards = mutableListOf<Need>()
    (waiting.pressing + waiting.decisions).forEach { a -> cards += Need("alert:${a.id}", a.title) { AlertCard(a, onAnswer = { onAlert(a, it) }, onDismiss = { onDismissAlert(a) }) } }
    state.question?.let { q -> cards += Need("q:${q.id}", "Skye asks") { QuestionCard(q, onAnswer = { onAnswerQuestion(q.id, it) }, onLater = { onLaterQuestion(q.id) }) } }
    state.waiting.forEach { p -> cards += Need("person:${p.key}", "${p.name} waiting") { PersonCard(p, onOpen = { onOpenPerson(p) }, onDone = { onPersonDone(p) }) } }
    waiting.systems.forEach { item ->
        val open = item.opens?.let { pkg -> context.packageManager.getLaunchIntentForPackage(pkg) }
        cards += Need("sys:${item.key}", item.title) { Card(item.title, item.detail, Hud.Line2, Hud.Card, if (open != null) "Open" else "Fix", Hud.Orange, onAction = { if (open != null) runCatching { context.startActivity(open) } else onOpenSettings() }) }
    }
    state.suggestions.firstOrNull()?.let { s -> cards += Need("suggest:${s.id}", "Free time") { SuggestionCard(state.freeLine, s, onTake = { onTake(s) }, onSkip = { onSkip(s) }) } }
    if (state.courseworkLine.isNotBlank()) cards += Need("coursework", state.courseworkLine.lowercase()) { Card(state.courseworkLine.lowercase().replaceFirstChar { it.uppercase() }, "", Hud.Line2, Hud.Card, "Open", Hud.Orange, onAction = { onJarvis(false) }) }
    if (cards.isEmpty()) {
        // What Skye noticed but needs nothing for: one quiet line.
        waiting.hunches.firstOrNull()?.let { h -> Text("Noticed: ${h.title}", style = Hud.words(13.sp, Hud.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 18.dp, start = 4.dp).clickable { onJarvis(false) }) }
        return
    }
    val pager = androidx.compose.foundation.pager.rememberPagerState { cards.size }
    val at = pager.currentPage.coerceIn(0, cards.size - 1)
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("◇ NEEDS YOU", style = Hud.mono(11.sp, Hud.Orange, 3.sp), modifier = Modifier.weight(1f))
            Text("${at + 1} / ${cards.size}", style = Hud.mono(11.sp, Hud.Faint, 3.sp))
            Row(Modifier.padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                cards.indices.take(6).forEach { i -> Box(Modifier.width(if (i == at) 14.dp else 6.dp).height(3.dp).background(if (i == at) Hud.Orange else Hud.Line2)) }
            }
        }
        androidx.compose.foundation.pager.HorizontalPager(
            state = pager,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(end = 22.dp),
            pageSpacing = 8.dp,
            verticalAlignment = Alignment.Top,
            key = { cards[it].key },
        ) { i -> cards[i].content() }
        val after = cards.drop(at + 1)
        if (after.isNotEmpty()) {
            val line = "NEXT · " + after.take(2).joinToString(" · ") { it.label.uppercase() } + if (after.size > 2) " · +${after.size - 2}" else ""
            Text(line, style = Hud.mono(10.sp, Hud.Faint, 2.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        }
    }
}

/** One card in the NEEDS YOU stack: its key, a few words for the "NEXT" line, and the card. */
private class Need(val key: String, val label: String, val content: @Composable () -> Unit)

/** Someone waiting on him: who, how many, what they want; a tap (or Open) opens their chat, Done puts them away. */
@Composable
private fun PersonCard(p: com.jarvis.app.ui.Person, onOpen: () -> Unit, onDone: () -> Unit) {
    HudCard(Hud.Line2, Hud.Card, Modifier.clickable { onOpen() }, padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Text(
                    "${p.name}${if (p.count > 1) " · ${p.count}" else ""}",
                    style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val what = p.reading.ifBlank { p.quotes.lastOrNull().orEmpty() }
                if (what.isNotBlank()) Text(what, style = Hud.words(13.sp, Hud.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                Text(p.last, style = Hud.mono(10.sp, Hud.Faint, 1.sp), modifier = Modifier.padding(top = 3.dp))
            }
            Spacer(Modifier.width(8.dp))
            HudPill("Done", Hud.Muted) { onDone() }
            Spacer(Modifier.width(6.dp))
            HudPill("Open", Hud.Orange) { onOpen() }
        }
    }
}

/** A chamfered card: a title, a line under it, one action at the edge. */
@Composable
private fun Card(title: String, sub: String, edge: Color, fill: Color, action: String?, tint: Color, onAction: () -> Unit, onTap: (() -> Unit)? = null) {
    HudCard(edge, fill, Modifier.then(if (onTap != null) Modifier.clickable { onTap() } else Modifier), padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Text(title, style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (sub.isNotBlank()) Text(sub, style = Hud.words(13.sp, Hud.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            if (action != null) {
                Spacer(Modifier.width(10.dp))
                HudPill(action, tint) { onAction() }
            }
        }
    }
}

/** A decision or a pressing change: its main answer at the edge; the others, and ✕, under it when it has more. */
@Composable
private fun AlertCard(a: Alert, onAnswer: (InterventionAction) -> Unit, onDismiss: () -> Unit) {
    val warn = a.warn || a.pressing
    val edge = if (warn) Hud.RedLine else Hud.Line2
    val fill = if (warn) Hud.RedCard else Hud.Card
    val tint = if (warn) Hud.Red else Hud.Orange
    val main = a.actions.firstOrNull { it != InterventionAction.DISMISS }
    var open by remember(a.id) { mutableStateOf(false) }
    // A tap pops the whole card out over a blurred screen (2026-10-19, Brian: "you can only see the edge of buttons");
    // in the stack it stays two lines and its main answer.
    HudCard(edge, fill, Modifier.clickable { open = true }, padding = 12.dp) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(a.title, style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (a.detail.isNotBlank()) Text(a.detail, style = Hud.words(13.sp, Hud.Muted), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    if (a.actions.size > 1 || a.detail.length > 80) Text("TAP FOR ALL OF IT", style = Hud.mono(10.sp, Hud.Faint, 2.sp), modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.width(10.dp))
                if (main != null) HudPill(main.label, tint) { onAnswer(main) } else HudPill("OK", tint) { onDismiss() }
            }
        }
    }
    if (open) {
        com.jarvis.app.ui.PopOut(onDismiss = { open = false }) {
            com.jarvis.app.ui.PopTitle(a.title)
            if (a.detail.isNotBlank()) com.jarvis.app.ui.PopText(a.detail)
            a.why.takeIf { it.isNotEmpty() }?.let { com.jarvis.app.ui.PopText("Why: " + it.joinToString("; "), Hud.Faint) }
            if (main != null) com.jarvis.app.ui.PopButton(main.label, tint, filled = true) { open = false; onAnswer(main) }
            a.actions.filter { it != main }.forEach { r ->
                com.jarvis.app.ui.PopButton(r.label, Hud.Muted) { open = false; if (r == InterventionAction.DISMISS) onDismiss() else onAnswer(r) }
            }
            if (main == null) com.jarvis.app.ui.PopButton("OK", tint, filled = true) { open = false; onDismiss() }
            com.jarvis.app.ui.PopButton("Close", Hud.Faint) { open = false }
        }
    }
}

/** A use for his free time: take it, or not today. */
@Composable
private fun SuggestionCard(free: String, s: com.jarvis.app.ui.Row, onTake: () -> Unit, onSkip: () -> Unit) {
    HudCard(Hud.TealLine, Hud.Card, padding = 12.dp) {
        Column {
            Text(listOf(free.uppercase(), "SUGGESTED").filter { it.isNotBlank() }.joinToString(" · "), style = Hud.mono(11.sp, Hud.Teal, 2.sp))
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${s.time}  ${s.title}", style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (s.meta.isNotBlank()) Text(s.meta, style = Hud.words(13.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                HudPill("Not today", Hud.Muted) { onSkip() }
                Spacer(Modifier.width(6.dp))
                HudPill("Take", Hud.Teal) { onTake() }
            }
        }
    }
}

/**
 * Skye's question (Questions, Learner): the ask, why it asks, and the answers as chips — the P4's guess first when it
 * made one. One answer for a single choice; for several, pick and "Done". "Later" brings it back tomorrow.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun QuestionCard(q: com.jarvis.app.brain.Questions.Question, onAnswer: (List<String>) -> Unit, onLater: () -> Unit) {
    var picked by remember(q.id) { mutableStateOf(listOf<String>()) }
    // Never clipped (2026-10-19, Brian's pack, brief 03: the weekend-mornings question was cut off): the card grows
    // with its words and scrolls inside itself when HOME has no more room; the question and why are in a plain sans
    // face on the opaque card, the options wrap, and every target is at least 48 dp.
    val body = androidx.compose.ui.text.TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 22.sp, color = Hud.Text)
    HudCard(Hud.Line2, Hud.Card, padding = 12.dp) {
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
            Text("SKYE ASKS", style = Hud.mono(11.sp, Hud.Orange, 2.sp))
            Text(q.ask, style = body, modifier = Modifier.padding(top = 4.dp))
            Text(q.why, style = body.copy(fontSize = 13.sp, lineHeight = 18.sp, color = Hud.Muted), modifier = Modifier.padding(top = 4.dp))
            val many = q.kind == com.jarvis.app.brain.Questions.Kind.MANY
            val options = if (many) q.options + "Done" else q.options
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option ->
                    val on = option in picked
                    val done = many && option == "Done"
                    Box(
                        Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .then(if (on) Modifier.background(Hud.Orange) else if (done) Modifier.background(Hud.Text.copy(alpha = if (picked.isEmpty()) 0.35f else 0.9f)) else Modifier.border(1.dp, Hud.Line2, RoundedCornerShape(24.dp)))
                            .clickable {
                                when {
                                    !many -> onAnswer(listOf(option))
                                    done -> if (picked.isNotEmpty()) onAnswer(picked)
                                    option == com.jarvis.app.brain.Questions.NONE -> picked = listOf(option)
                                    on -> picked = picked - option
                                    else -> picked = (picked - com.jarvis.app.brain.Questions.NONE + option).takeLast(q.max)
                                }
                            }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(option, style = body.copy(fontSize = 14.sp, color = if (on || done) Hud.Ground else Hud.Text))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                Box(Modifier.heightIn(min = 48.dp).clickable { onLater() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text("LATER", style = Hud.mono(12.sp, Hud.Muted, 2.sp))
                }
                // "Doesn't apply": a durable answer, so it is not asked again.
                Box(Modifier.heightIn(min = 48.dp).clickable { onAnswer(listOf(com.jarvis.app.brain.Questions.NONE)) }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text("SKIP", style = Hud.mono(12.sp, Hud.Muted, 2.sp))
                }
            }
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
