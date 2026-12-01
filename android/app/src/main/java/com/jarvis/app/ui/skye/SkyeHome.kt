package com.jarvis.app.ui.skye

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.app.control.PhoneApps
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.NeedEntry
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The three readings around the ring and in its centre: worked out from the state, drawn by [SkyeHome]. */
data class HomeRing(
    val tasks: Float,
    val money: Float,
    val body: Float,
    val tasksLabel: String,
    val moneyLabel: String,
    val bodyLabel: String,
    val views: List<RingView>,
)

data class RingView(val kicker: String, val big: String, val sub: String, val which: Int)

fun homeRing(state: HomeUiState, money: MoneyView?): HomeRing {
    val p = state.progress
    val done = p?.done ?: 0
    val total = done + (p?.open ?: 0)
    val b = state.body
    // Last night matters in the morning; after noon it is the day's steps (2026-11-25, Brian: "wtf would I care about how
    // many hours I slept in the middle of the day, steps maybe").
    val morning = java.time.LocalTime.now().hour < 12
    val sleptNow = if (morning) b.slept else ""
    val sleepFrac = b.slept.takeIf { it.isNotBlank() }?.let { minutesOf(it) }?.let { it / 480f }
    val stepsFrac = b.steps?.let { it.toFloat() / b.stepsGoal.coerceAtLeast(1) }
    val body = listOfNotNull(sleepFrac, stepsFrac).takeIf { it.isNotEmpty() }?.let { it.sum() / it.size } ?: 0f
    val next = state.nextUp
    val day =
        when {
            state.leaveAt.isNotBlank() -> RingView("YOUR DAY", "Leave ${state.leaveAt}", listOfNotNull("for ${TasksBoard.shortName(state.leaveFor)}", state.leaveWalk?.let { "$it min walk" }, "rain".takeIf { (state.body.rainToday ?: 0) >= 50 || state.body.skyKind.contains("rain", ignoreCase = true) }).joinToString(" · "), 0)
            // Evening: wind down, then bed (his own routine's times), not "free".
            state.windDownAt.isNotBlank() && state.body.tonight.isNotBlank() && java.time.LocalTime.now().let { n -> n >= java.time.LocalTime.parse(state.windDownAt) || n.hour < 5 } ->
                state.body.tonight.substringBefore(" →").trim().let { bed ->
                    // Past bedtime and still up (2026-12-01: "Bed 01:50" at 01:56): say so, with when he wakes, not a time gone.
                    if (bedPassed(bed, java.time.LocalTime.now())) RingView("TONIGHT", "Bed now", listOfNotNull("it was $bed", state.body.tonight.substringAfter("→", "").trim().takeIf { it.isNotBlank() }?.let { "up $it" }).joinToString(" · "), 0)
                    else RingView("TONIGHT", "Bed $bed", "wind down from ${state.windDownAt}", 0)
                }
            state.freeLine.isNotBlank() -> RingView("YOUR DAY", state.freeLine.substringBefore(" — ").substringBefore(" · "), next?.let { "then ${it.title} ${it.whenText}" } ?: "nothing else booked", 0)
            next != null -> next.title.trim('“', '”', '"').let { title -> RingView(if (next.live) "NOW" else "YOUR DAY", title.substringBefore(" — "), listOf(title.substringAfter(" — ", ""), next.whenText).filter { it.isNotBlank() }.joinToString(" · "), 0) }
            else -> RingView("YOUR DAY", "All clear", "nothing booked", 0)
        }
    val moneyView =
        money?.safeToday?.let { RingView("YOUR MONEY", MoneyView.todayLine(money), "left today", 1) }
            ?: RingView("YOUR MONEY", "—", "no M-Pesa alerts yet", 1)
    val bodyView =
        RingView(
            "YOUR BODY",
            sleptSaid(sleptNow).ifBlank { b.steps?.let { MoneyView.fmt(it) } ?: "—" },
            (if (sleptNow.isNotBlank()) listOfNotNull("slept", b.steps?.let { "${MoneyView.fmt(it)} steps" }) else listOfNotNull(b.steps?.let { "steps today" })).joinToString(" · ").ifBlank { "nothing read yet" },
            2,
        )
    return HomeRing(
        tasks = if (total == 0) 0f else done.toFloat() / total,
        money = money?.monthFraction ?: 0f,
        body = body.coerceIn(0f, 1f),
        // The same count as the Tasks page's header (2026-11-25: Home said "0 of 6", Tasks "0 LEFT").
        tasksLabel = "${TasksBoard.left(state, java.time.ZonedDateTime.now())} left",
        // What is left of the week, with what that is a day (2026-11-25: "KSh 840" alone read as a day's allowance).
        // Home is today (2026-11-25, Brian: "it should show what to use today, not the whole week"): today's even share of
        // what the period had this morning, less what today already took. The week's sums are on Money.
        // Today's number only; the callout already says MONEY (2026-11-25: "I obviously know 67 is left today").
        moneyLabel = money?.let { MoneyView.todayLine(it) } ?: "—",
        bodyLabel = sleptSaid(sleptNow).ifBlank { b.steps?.let { MoneyView.fmt(it) } ?: "—" },
        views = listOf(day, moneyView, bodyView),
    )
}

/** "7h11", "7h 11m", "45 min" → minutes. */
internal fun minutesOf(s: String): Int? {
    Regex("""(\d+)h\s*(\d+)?""").find(s)?.let { m -> return m.groupValues[1].toInt() * 60 + (m.groupValues[2].toIntOrNull() ?: 0) }
    Regex("""(\d+)\s*min""").find(s)?.let { return it.groupValues[1].toInt() }
    return null
}

/**
 * HOME (canvas "Home"): the time, the ring of his day (tasks, money, body), one thing that needs him, the Tell Skye bar
 * and the five apps he uses most often. Never scrolls.
 */
@Composable
fun SkyeHome(
    state: HomeUiState,
    money: MoneyView?,
    entries: List<NeedEntry>,
    learningDay: Int?,
    now: ZonedDateTime,
    onSettings: () -> Unit,
    onTell: () -> Unit,
    onBody: () -> Unit,
    onTasks: () -> Unit,
    onMoney: () -> Unit,
    onHide: (NeedEntry) -> Unit,
    insets: PageInsets,
    dock: DockActions,
) {
    val t = T
    val ring = remember(state, money) { homeRing(state, money) }
    var view by remember { mutableIntStateOf(0) }
    PageColumn(insets, gap = 14.dp) {
        // the time, the date and the sky
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), style = words(46f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.02f, androidx.compose.ui.unit.TextUnitType.Em)), maxLines = 1)
                Text(dateLine(state, now), style = mono(12f, t.sub, 0.08f), maxLines = 1)
                StatusChips(state, onSettings)
            }
            IconBox(SkyeIcons.Sliders, "Settings", onSettings)
        }
        // the ring
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            val w = maxWidth
            val k = (w.value / 310f)
            val h = (252f * k).dp
            Box(Modifier.fillMaxWidth().height(h)) {
                Ring(ring, learningDay, Modifier.fillMaxSize())
                if (learningDay == null) {
                    Callout("BODY", ring.bodyLabel, t.k3, Alignment.Start, onBody, "Body: ${ring.bodyLabel}. Open Body", Modifier.offset(0.dp, (6 * k).dp).width((84 * k).dp))
                    Callout("TASKS", ring.tasksLabel, t.k1, Alignment.End, onTasks, "Tasks: ${ring.tasksLabel} done. Open Tasks", Modifier.align(Alignment.TopEnd).offset(0.dp, (6 * k).dp).width((84 * k).dp))
                    Row(
                        Modifier.align(Alignment.BottomCenter).heightIn(min = 30.dp).clip(cut(4.dp)).clickable(role = Role.Button, onClick = onMoney).semantics { contentDescription = "Money: ${ring.moneyLabel} safe today. Open Money" }.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("MONEY", style = mono(10f, t.k2, 0.12f))
                        Text(ring.moneyLabel, style = words(16f, t.text, FontWeight.SemiBold))
                    }
                }
                // the centre: tap for the next reading
                val v = if (learningDay != null) RingView("SKYE IS LEARNING", "Day $learningDay", "of your first week", 3) else ring.views[view % ring.views.size]
                Column(
                    Modifier.align(Alignment.TopCenter).offset(0.dp, (48 * k).dp).size((140 * k).dp).clip(androidx.compose.foundation.shape.CircleShape)
                        .clickable(role = Role.Button) { view = (view + 1) % ring.views.size }
                        .semantics { contentDescription = "${v.kicker.lowercase()}: ${v.big}, ${v.sub}. Tap for the next one." },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val kick = when (v.which) { 0 -> t.k1; 1 -> t.k2; 2 -> t.k3; else -> t.skyeText }
                    Text(v.kicker, style = mono(10f, kick, 0.16f), maxLines = 1)
                    Text(v.big, style = words(if (v.big.length <= 11) 22f else if (v.big.length <= 15) 18f else 15f, t.text, FontWeight.SemiBold, 1.1f), textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(horizontal = 6.dp))
                    Text(v.sub, style = words(12f, t.sub, lineHeight = 1.3f), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = (118 * k).dp))
                    if (learningDay == null) {
                        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ring.views.indices.forEach { i ->
                                val c = when (i) { 0 -> t.c1; 1 -> t.c2; else -> t.c3 }
                                Box(Modifier.width(if (i == view % ring.views.size) 14.dp else 5.dp).height(3.dp).background(if (i == view % ring.views.size) c else t.dotOff))
                            }
                        }
                    }
                }
            }
        }
        if (learningDay != null) LearningCard(learningDay)
        // one thing that needs him
        var at by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        val top = entries.getOrNull(at % entries.size.coerceAtLeast(1))
        if (top != null) NeedsCard(top, index = at % entries.size + 1, of = entries.size, onHide = { onHide(top) }, onNext = { at = (at + 1) % entries.size })
        else if (learningDay == null) UpNext(state, money, now, onTasks, onBody, onMoney)
        Spacer(Modifier.weight(1f))
        TellBar(onTell)
        Dock(dock)
    }
}

private fun dateLine(state: HomeUiState, now: ZonedDateTime): String {
    val d = now.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)).uppercase()
    val kind = state.body.skyKind.ifBlank { state.body.sky.substringBefore(" · ") }.uppercase().take(10)
    // A clear sky after dark is "CLEAR", not "SUN".
    val night = now.hour >= 19 || now.hour < 6
    val sky = listOf(state.body.temp, if (night && kind.startsWith("SUN")) "CLEAR" else kind).filter { it.isNotBlank() }.joinToString(" ")
    return listOf(d, sky).filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
private fun Callout(kicker: String, value: String, color: androidx.compose.ui.graphics.Color, align: Alignment.Horizontal, onClick: () -> Unit, label: String, modifier: Modifier) {
    Column(
        modifier.heightIn(min = 46.dp).clip(cut(4.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        horizontalAlignment = align,
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(kicker, style = mono(10f, color, 0.12f), maxLines = 1)
        Text(value, style = words(16f, T.text, FontWeight.SemiBold, 1.2f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The canvas's ring on its 310 × 252 grid: ticks, the dashed inner circle, three arcs and their leader lines. */
@Composable
private fun Ring(r: HomeRing, learningDay: Int?, modifier: Modifier) {
    val t = T
    Canvas(modifier) {
        val k = size.width / 310f
        val c = Offset(155f * k, 118f * k)
        drawCircle(t.tick, 96f * k, c, style = Stroke(4f * k, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f * k, 9.05f * k))))
        drawCircle(t.tick, 66f * k, c, style = Stroke(1f * k, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * k, 5f * k))))
        val rr = 82f * k
        val tl = Offset(c.x - rr, c.y - rr)
        val sz = Size(rr * 2, rr * 2)
        val seg = 112f // each arc: 160.3 / (2π·82) of the circle
        val starts = listOf(-86f, 34f, 154f)
        starts.forEach { s -> drawArc(t.track, s, seg, false, tl, sz, style = Stroke(4f * k)) }
        if (learningDay == null) {
            val fr = listOf(r.tasks, r.money, r.body)
            val cs = listOf(t.c1, t.c2, t.c3)
            starts.forEachIndexed { i, s -> if (fr[i] > 0.005f) drawArc(cs[i], s, seg * fr[i].coerceIn(0.03f, 1f), false, tl, sz, style = Stroke(4f * k)) }
            // leader lines to the callouts
            fun line(a: Offset, b: Offset, col: androidx.compose.ui.graphics.Color) = drawLine(col.copy(alpha = 0.7f), a, b, 1f * k)
            line(Offset(226f * k, 77f * k), Offset(248f * k, 55f * k), t.c1); line(Offset(248f * k, 55f * k), Offset(306f * k, 55f * k), t.c1)
            line(Offset(84f * k, 77f * k), Offset(62f * k, 55f * k), t.c3); line(Offset(62f * k, 55f * k), Offset(4f * k, 55f * k), t.c3)
            line(Offset(155f * k, 200f * k), Offset(155f * k, 222f * k), t.c2)
            drawRect(t.c1, Offset(223f * k, 74f * k), Size(6f * k, 6f * k))
            drawRect(t.c3, Offset(81f * k, 74f * k), Size(6f * k, 6f * k))
            drawRect(t.c2, Offset(152f * k, 197f * k), Size(6f * k, 6f * k))
        } else {
            val ro = 89f * k
            rotate(0f, c) { drawArc(t.skye, -90f, 360f * (learningDay / 7f), false, Offset(c.x - ro, c.y - ro), Size(ro * 2, ro * 2), style = Stroke(2f * k)) }
        }
    }
}

@Composable
private fun LearningCard(day: Int) {
    Panel {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Diamond()
                Kicker("SKYE · LEARNING", T.skyeText)
            }
            Text("Learning your week", style = words(16f, T.text, FontWeight.SemiBold))
            Text("Clashes, deadlines and money already work. Tips in ${7 - day} day${if (7 - day == 1) "" else "s"}.", style = words(14f, T.sub, lineHeight = 1.45f))
        }
    }
}

@Composable
private fun CalmLine(state: HomeUiState) {
    val next = state.nextUp
    val words =
        buildString {
            append("Nothing needs you.")
            if (state.freeLine.isNotBlank()) append(" ").append(state.freeLine.trimEnd('.')).append(".")
            if (next != null) append(" Next: ").append(next.title.trim('“', '”', '"').take(40)).append(" · ").append(next.whenText).append(".")
        }
    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Diamond(T.skye, 7.dp, Modifier.padding(top = 7.dp))
        Text(words, style = words(15f, T.text, lineHeight = 1.45f), maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** The bar that opens Tell Skye. */
@Composable
fun TellBar(onTell: () -> Unit) {
    Panel(Modifier.fillMaxWidth(), onClick = onTell) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 14.dp, end = 4.dp).semantics { contentDescription = "Tell Skye about a change in your plans" }, verticalAlignment = Alignment.CenterVertically) {
            Text("Tell Skye about a change…", style = words(15f, T.sub), modifier = Modifier.weight(1f), maxLines = 1)
            Box(Modifier.size(40.dp).clip(cut(8.dp)).background(T.skye), contentAlignment = Alignment.Center) {
                Image(SkyeIcons.Arrow, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(T.onSkye))
            }
        }
    }
}

/**
 * The dock: his real apps with their own icons (2026-11-23, Brian: "make the bottom drawer of the home screen have real
 * apps not just images"). The five he pinned, else the five he uses most; a hold takes one off or shows its info. Until
 * the phone's apps are read, the phone's own Phone, Messages, Camera, Browser and Files stand in.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Dock(dock: DockActions) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (dock.apps.isEmpty()) {
            listOf(
                Triple("Phone", SkyeIcons.Phone, PhoneApps.Role.PHONE),
                Triple("Messages", SkyeIcons.Messages, PhoneApps.Role.MESSAGES),
                Triple("Camera", SkyeIcons.Camera, PhoneApps.Role.CAMERA),
                Triple("Browser", SkyeIcons.Browser, PhoneApps.Role.BROWSER),
                Triple("Files", SkyeIcons.Files, PhoneApps.Role.FILES),
            ).forEach { (name, icon, role) ->
                DockCell(name, { PhoneApps.open(context, role) }, null, tile = true) { Image(icon, null, Modifier.size(22.dp), colorFilter = ColorFilter.tint(T.iconFg)) }
            }
        } else {
            dock.apps.take(5).forEach { a ->
                var menu by remember(a.key) { mutableStateOf(false) }
                Box {
                    DockCell(a.label, { dock.open(a) }, { menu = true }) {
                        if (a.icon != null) Image(a.icon, null, Modifier.size(48.dp)) else Text(a.label.take(1), style = words(18f, T.iconFg, FontWeight.SemiBold))
                    }
                    androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                        androidx.compose.material3.DropdownMenuItem({ Text("Remove from Home") }, { menu = false; dock.unpin(a) })
                        androidx.compose.material3.DropdownMenuItem({ Text("App info") }, { menu = false; dock.info(a) })
                    }
                }
            }
            repeat(5 - dock.apps.take(5).size) { Box(Modifier.width(56.dp)) }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DockCell(name: String, onClick: () -> Unit, onLong: (() -> Unit)?, tile: Boolean = false, icon: @Composable () -> Unit) {
    Column(
        Modifier.width(60.dp).clip(cut(6.dp)).combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLong).semantics { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // A real app icon stands on its own (G5): the tile is only for Skye's own glyphs.
        Box(Modifier.size(52.dp).then(if (tile) Modifier.clip(cut(9.dp)).background(T.iconBg) else Modifier), contentAlignment = Alignment.Center) { icon() }
        Text(name, style = words(11f, T.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The dock's apps and what a tap or hold on one does. */
class DockActions(
    val apps: List<com.jarvis.app.launcher.AppEntry>,
    val open: (com.jarvis.app.launcher.AppEntry) -> Unit,
    val unpin: (com.jarvis.app.launcher.AppEntry) -> Unit,
    val info: (com.jarvis.app.launcher.AppEntry) -> Unit,
)

/** Where a page's content may sit: clear of the frame, the status bar and the gesture bar. */
data class PageInsets(val top: Dp, val bottom: Dp, val side: Dp)

@Composable
fun PageColumn(insets: PageInsets, gap: Dp, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(start = insets.side, end = insets.side, top = insets.top, bottom = insets.bottom),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

/**
 * Where he is and whether the P4 is running (v3 H1): status only. The P4 is switched on by hand on the Dell, so there is
 * no button to wake it here; a tap opens Settings, where both are explained.
 */
@Composable
private fun StatusChips(state: HomeUiState, onSettings: () -> Unit) {
    val t = T
    val context = LocalContext.current
    val place = state.body.place.uppercase().ifBlank { "PLACE UNKNOWN" }
    val p4 = remember(state.clock) { com.jarvis.app.ai.P4State.read(context) }
    val p4On = p4 != null && p4.verdict in setOf("idle", "work-waiting") && System.currentTimeMillis() - p4.at < 6 * 3_600_000L
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // The P4 chip only on a phone linked to a home server (2026-12-01): a phone on its own has no P4 to show.
        val linked = com.jarvis.app.settings.ServerLink.linked(context)
        listOfNotNull(Triple(place, state.body.place.isNotBlank(), "Location: ${state.body.place.ifBlank { "not known yet" }}"), Triple(if (p4On) "P4 · ON" else "P4 · OFF", p4On, p4?.let { com.jarvis.app.ai.P4State.line(it) } ?: "P4 deep brain has not reported. Skye still works on the phone.").takeIf { linked }).forEach { (label, on, aria) ->
            Row(
                Modifier.clip(cut(6.dp)).background(t.panel).clickable(role = Role.Button, onClick = onSettings).semantics { contentDescription = aria }.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(6.dp).background(if (on) t.c3 else t.dotOff))
                Text(label, style = mono(11f, if (on) t.text else t.sub, 0.08f), maxLines = 1)
            }
        }
    }
}

/** When nothing needs him (v3 H5): the next class, the gym with its progress, and when money comes in next. */
@Composable
private fun UpNext(state: HomeUiState, money: MoneyView?, now: ZonedDateTime, onTasks: () -> Unit, onBody: () -> Unit, onMoney: () -> Unit) {
    val t = T
    val clock = DateTimeFormatter.ofPattern("HH:mm")
    val cls = state.today.firstOrNull { it.classId != null && it.at?.isAfter(now) == true }
    val gym = state.today.firstOrNull { it.exercises.isNotEmpty() }
    val rows =
        listOfNotNull(
            // Not the class the ring already says to leave for, and no money row: the ring shows both (one thing said once).
            cls?.takeIf { c -> state.leaveFor.isBlank() || !state.leaveFor.startsWith(c.title) }?.let { Triple(it.at!!.format(clock), listOf(it.title, it.where).filter { s -> s.isNotBlank() }.joinToString(" · "), t.c1 to onTasks) },
            gym?.let { Triple(it.time.ifBlank { "TODAY" }, "${it.title} · ${it.exercises.count { e -> e.done }} of ${it.exercises.size} done", t.c3 to onBody) },
            money?.takeIf { it.fuliza > 0 }?.let { Triple("MONEY", "Loan repays itself from your next money", t.c2 to onMoney) },
            state.nextUp?.takeIf { cls == null }?.let { n -> Triple(n.whenText.uppercase(), n.title.trim('“', '”', '"'), t.c1 to onTasks) },
        )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Kicker("UP NEXT")
        if (rows.isEmpty()) Text("Nothing ahead today.", style = words(15f, t.sub))
        rows.forEach { (time, what, go) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(cut(4.dp)).clickable(role = Role.Button, onClick = go.second), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // No cut words (G2): "UNTIL 20:00" wraps in its column.
                Text(time, style = mono(12f, t.sub), modifier = Modifier.width(64.dp), maxLines = 2)
                Box(Modifier.size(7.dp).background(go.first))
                Text(what, style = words(15f, t.text), maxLines = 2)
            }
        }
    }
}

/** "7h11" → "7h 11m", as the boards say a night. */
internal fun sleptSaid(s: String): String = minutesOf(s)?.let { "${it / 60}h ${it % 60}m" } ?: s


/** Whether bedtime [bed] ("01:50", "23:30") has passed at [now] tonight: an evening bed from it until 05:00, an after-midnight one until noon. */
internal fun bedPassed(bed: String, now: java.time.LocalTime): Boolean {
    val b = runCatching { java.time.LocalTime.parse(bed) }.getOrNull() ?: return false
    val five = java.time.LocalTime.of(5, 0)
    return if (b.hour >= 12) now >= b || now < five else now >= b && now < java.time.LocalTime.NOON
}
