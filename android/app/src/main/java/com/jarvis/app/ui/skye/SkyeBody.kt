package com.jarvis.app.ui.skye

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.Row as DayRow
import java.time.format.TextStyle
import java.util.Locale

/**
 * BODY (canvas "Body"): how he is today in three gauges, last night, the last seven days, today's gym session with its
 * exercises, and one thing for tonight. From Health Connect, the watch and the phone's own counter. Never scrolls: the
 * gym card, opened, takes the place of last night and the week.
 */
@Composable
fun SkyeBody(
    state: HomeUiState,
    insets: PageInsets,
    onConnect: () -> Unit,
    onGymMark: (Int, Boolean) -> Unit,
    onCoachAlarm: () -> Unit,
) {
    val t = T
    val b = state.body
    val on = b.slept.isNotBlank() || b.steps != null || b.heartRate != null || b.watchLinked || b.week.any { it.steps != null || it.sleepMinutes != null }
    val gym: DayRow? = state.today.firstOrNull { it.exercises.isNotEmpty() }
    var gymOpen by rememberSaveable { mutableStateOf(false) }
    var tipShown by rememberSaveable { mutableStateOf(true) }
    PageColumn(insets, gap = 14.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("BODY", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)))
            Text(subhead(state, on), style = mono(12f, t.sub, 0.06f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!on) {
            Panel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Kicker("BODY IS OFF", t.skyeText)
                    Text("Let Skye see your steps and sleep", style = words(20f, t.text, FontWeight.SemiBold, 1.25f))
                    Text("Skye uses Health Connect, so it works with your phone alone or any watch you already have. Skye then plans your day around how you slept.", style = words(14f, t.sub, lineHeight = 1.5f))
                    PrimaryButton("Connect Health Connect", onConnect, Modifier.fillMaxWidth())
                    Text("No watch? Your phone counts steps and Skye guesses sleep from when you stop using it.", style = words(13f, t.sub, lineHeight = 1.4f))
                }
            }
            return@PageColumn
        }
        // today, in three gauges
        Panel {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Kicker("SKYE · BODY TODAY", t.skyeText)
                    Text(verdict(state), style = words(19f, t.text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    heartLine(state)?.let { Text(it, style = words(13f, t.sub), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                Row(Modifier.fillMaxWidth()) {
                    val sleepMin = minutesOf(b.slept)
                    Gauge("SLEEP", b.slept.ifBlank { "—" }.replace("h", "h "), "goal 8h", sleepMin?.let { it / 480f } ?: 0f, t.sleep, Modifier.weight(1f))
                    Gauge("MOVE", b.steps?.let { MoneyView.fmt(it) } ?: "—", "goal ${MoneyView.fmt(b.stepsGoal)}", (b.steps ?: 0).toFloat() / b.stepsGoal.coerceAtLeast(1), t.steps, Modifier.weight(1f))
                    // TRAIN is always the third ring (v3 B2); heart rate is said as text above, not a gauge.
                    val done = gym?.exercises?.count { it.done } ?: 0
                    val total = gym?.exercises?.size ?: 0
                    Gauge("TRAIN", if (total > 0) "$done / $total" else "—", if (total > 0) "today" else "rest day", if (total > 0) done.toFloat() / total else 0f, t.skye, Modifier.weight(1f))
                }
            }
        }
        if (!gymOpen) {
            LastNight(state)
            Week(state)
        }
        // The gym card is always there (v3 B5): a day with no session says when the next one is (U1).
        if (gym == null && !gymOpen) {
            val next = (state.tomorrow + state.ahead).firstOrNull { it.title.contains("gym", ignoreCase = true) && it.at != null }
            Panel {
                Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(8.dp).background(t.off))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("No gym today", style = words(16f, t.text, FontWeight.SemiBold))
                        Text(next?.at?.let { "Next · " + it.format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)) + " · " + next.title } ?: state.nextGym.takeIf { it.isNotBlank() }?.let { "Next · $it" } ?: "No gym days set. Tell Skye your gym days.", style = words(13f, t.sub), maxLines = 2)
                    }
                }
            }
        }
        if (gym != null) {
            Panel {
                Column {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable(role = Role.Button) { gymOpen = !gymOpen }.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.size(8.dp).background(t.skye))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(listOf(gym.title, gym.time).filter { it.isNotBlank() }.joinToString(" · "), style = words(16f, t.text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${gym.exercises.count { it.done }} of ${gym.exercises.size} exercises done · tap to tick", style = words(13f, t.sub))
                        }
                        Text(if (gymOpen) "HIDE ▲" else "SHOW ▼", style = mono(12f, t.sub))
                    }
                    if (gymOpen) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp)) {
                            gym.exercises.forEach { e ->
                                Hairline()
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Checkbox) { onGymMark(e.index, !e.done) },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(Modifier.size(22.dp).clip(cut(5.dp)).background(if (e.done) t.accent else t.off), contentAlignment = Alignment.Center) {
                                        if (e.done) Text("✓", style = words(14f, t.onAccent, FontWeight.Bold))
                                    }
                                    Text(e.name, style = words(15f, if (e.skipped) t.sub else t.text), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(e.target, style = mono(13f, t.sub))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        val tip = tonight(state)
        if (tipShown && tip != null && !gymOpen) {
            TipPanel(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 14.dp, top = 12.dp, end = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Kicker("SKYE · TONIGHT", t.skyeText)
                        Text(tip, style = words(15f, t.text, FontWeight.SemiBold, 1.3f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    if (b.coachAlarm.isNotBlank()) SkyeButton("Alarm ${b.coachAlarm}", onCoachAlarm)
                    Box(Modifier.size(40.dp).clickable(role = Role.Button) { tipShown = false }.semantics { contentDescription = "Dismiss" }, contentAlignment = Alignment.Center) {
                        Text("×", style = words(20f, t.skyeText))
                    }
                }
            }
        }
    }
}

private fun subhead(state: HomeUiState, on: Boolean): String {
    if (!on) return "NOT CONNECTED"
    val b = state.body
    // v3 B1: "WATCH LINKED · SYNCED 3M AGO", or "NO WATCH · PHONE ONLY" (U2).
    if (!b.watchLinked) return "NO WATCH · PHONE ONLY"
    val synced = b.watchSyncedMinutes?.let { if (it < 1) " · SYNCED NOW" else if (it < 60) " · SYNCED ${it}M AGO" else " · SYNCED ${it / 60}H AGO" }.orEmpty()
    return "WATCH LINKED$synced"
}

private fun verdict(state: HomeUiState): String {
    val b = state.body
    b.sleepVerdict.takeIf { it.isNotBlank() }?.let { return it.substringBefore(". ").trimEnd('.') }
    val m = minutesOf(b.slept) ?: return if ((b.steps ?: 0) > b.stepsGoal / 2) "Moving well today" else "Today so far"
    return when {
        m >= 450 -> "Rested"
        m >= 360 -> "A little short on sleep"
        else -> "Short night — go easy"
    }
}

private fun heartLine(state: HomeUiState): String? {
    val b = state.body
    return when {
        b.heartRate != null -> "Heart ${b.heartRate} bpm ${b.heartAge}" + (b.sitting?.let { " · sitting ~$it" } ?: "")
        b.sitting != null -> "Resting heart ~${b.sitting} bpm, from the watch"
        b.lastPulse.isNotBlank() -> b.lastPulse
        else -> null
    }
}

private fun tonight(state: HomeUiState): String? {
    val b = state.body
    return b.coach.firstOrNull()?.takeIf { it.isNotBlank() }
        ?: b.tonight.takeIf { it.isNotBlank() }?.let { "Aim for bed by ${it.substringBefore(" → ")} tonight" }
}

@Composable
private fun Gauge(label: String, value: String, goal: String, fraction: Float, color: Color, modifier: Modifier) {
    val t = T
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(76.dp, 70.dp), contentAlignment = Alignment.TopCenter) {
            Canvas(Modifier.size(76.dp)) {
                val k = size.width / 76f
                val r = 30f * k
                val tl = Offset(38f * k - r, 38f * k - r)
                val sz = Size(r * 2, r * 2)
                drawArc(t.track, 135f, 270f, false, tl, sz, style = Stroke(5f * k))
                drawArc(color, 135f, 270f * fraction.coerceIn(0.02f, 1f), false, tl, sz, style = Stroke(5f * k))
                drawCircle(t.track, 22f * k, Offset(38f * k, 38f * k), style = Stroke(1f * k, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * k, 4f * k))))
            }
            Text(value, style = words(15f, t.text, FontWeight.SemiBold), modifier = Modifier.padding(top = 26.dp), maxLines = 1)
        }
        Text(label, style = mono(11f, t.sub, 0.1f))
        Text(goal, style = words(12f, t.sub), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Last night on a 22:00 → 10:00 strip, his usual bedtime marked. */
@Composable
private fun LastNight(state: HomeUiState) {
    val t = T
    val b = state.body
    if (b.sleepBed.isBlank() || b.sleepWake.isBlank()) return
    fun pos(hhmm: String): Float {
        val (h, m) = hhmm.split(":").map { it.toIntOrNull() ?: 0 }
        val mins = (h * 60 + m - 22 * 60).let { if (it < 0) it + 1440 else it }
        return (mins / 720f).coerceIn(0f, 1f)
    }
    val from = pos(b.sleepBed)
    val to = pos(b.sleepWake).coerceAtLeast(from)
    val usual = state.body.tonight.substringBefore(" → ").takeIf { Regex("""\d{2}:\d{2}""").matches(it) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(b.sleepTitle.lowercase().replaceFirstChar { it.uppercase() }, style = words(14f, t.text), modifier = Modifier.weight(1f))
            Text("${b.sleepBed} → ${b.sleepWake}", style = mono(13f, t.sub))
        }
        Box(Modifier.fillMaxWidth().height(18.dp).background(t.track)) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(t.sleep, Offset(size.width * from, 0f), Size(size.width * (to - from), size.height))
                usual?.let { u -> drawRect(t.skye, Offset(size.width * pos(u) - 1f, -4f), Size(2.dp.toPx(), size.height + 8f)) }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text("22:00", style = mono(11f, t.sub))
            Spacer(Modifier.weight(1f))
            if (usual != null) Text("▲ tonight $usual", style = mono(11f, t.skyeText))
            Spacer(Modifier.weight(1f))
            Text("10:00", style = mono(11f, t.sub))
        }
    }
}

/** The last seven days: a sleep bar and a steps bar a day; a tap on a day says it. */
@Composable
private fun Week(state: HomeUiState) {
    val t = T
    val days = state.body.week
    if (days.size < 2) return
    var sel by remember(days.size) { mutableIntStateOf(days.lastIndex) }
    val maxSteps = (days.mapNotNull { it.steps }.maxOrNull() ?: 0).coerceAtLeast(state.body.stepsGoal)
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Last 7 days", style = words(14f, t.text), modifier = Modifier.weight(1f))
            Box(Modifier.size(8.dp).background(t.sleep)); Text(" Sleep  ", style = words(12f, t.sub))
            Box(Modifier.size(8.dp).background(t.steps)); Text(" Steps", style = words(12f, t.sub))
        }
        Row(Modifier.fillMaxWidth().height(84.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            days.forEachIndexed { i, d ->
                val on = i == sel
                Column(
                    Modifier.weight(1f).fillMaxHeight().background(if (on) t.sel else Color.Transparent).clickable(role = Role.Button) { sel = i }.semantics {
                        contentDescription = "${d.date.dayOfWeek}: " + (d.sleepMinutes?.let { "${it / 60} hours ${it % 60} minutes sleep" } ?: "no sleep read") + ", " + (d.steps?.let { "$it steps" } ?: "no steps read")
                    }.padding(bottom = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Box(Modifier.width(7.dp).height((((d.sleepMinutes ?: 0) / 540f).coerceIn(0f, 1f) * 58).dp.coerceAtLeast(if (d.sleepMinutes != null) 3.dp else 0.dp)).background(if (on) t.sleep else t.sleepOff))
                        Box(Modifier.width(7.dp).height((((d.steps ?: 0).toFloat() / maxSteps).coerceIn(0f, 1f) * 58).dp.coerceAtLeast(if (d.steps != null) 3.dp else 0.dp)).background(if (on) t.steps else t.stepsOff))
                    }
                    Text(d.date.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.ENGLISH), style = mono(11f, if (on) t.text else t.sub), textAlign = TextAlign.Center)
                }
            }
        }
        val d = days.getOrNull(sel)
        if (d != null) {
            val label = if (sel == days.lastIndex) "TODAY" else d.date.format(java.time.format.DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)).uppercase()
            Text(
                "$label  " + listOf(d.sleepMinutes?.let { "${it / 60}h %02dm sleep".format(it % 60) } ?: "no sleep read", d.steps?.let { "${MoneyView.fmt(it)} steps" } ?: "no steps read").joinToString(" · "),
                style = words(14f, t.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
