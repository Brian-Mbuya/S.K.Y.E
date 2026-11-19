package com.jarvis.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * BODY, one screen (redesign 2026-11-19, the canvas's "Body · one screen"): three rings (sleep, training, steps), last
 * night and the heart side by side, today's gym session as a card that opens into its exercises, and the last seven days
 * (when he slept, how far he walked, whether he trained) with one day picked. Every number is read; a missing one says so.
 * It never scrolls (2026-11-05): with the gym card open, the week folds away, as the canvas draws it.
 */

private val Sleep = Color(0xFFB49CFF)
private val SleepDim = Color(0xFF3E3566)
private val SleepTrack = Color(0xFF2A2440)
private val TrainTrack = Color(0xFF3A2414)
private val MoveTrack = Color(0xFF163330)
private val StepDim = Color(0xFF1F4A45)
private val TileGround = Color(0xEB0F1312)
private val TileEdge = Color(0xFF1E2A28)

@Composable
internal fun BodyToday(state: HomeUiState, actions: HomeActions, modifier: Modifier = Modifier) {
    val b = state.body
    var open by remember { mutableStateOf(false) }
    var picked by remember { mutableIntStateOf(-1) }
    val gymRow = state.today.firstOrNull { it.id.startsWith("routine:gym:") }
    Column(modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        BodyHead(b)
        Rings(b)
        Row(Modifier.fillMaxWidth().height(84.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NightTile(b, Modifier.weight(1f))
            HeartTile(b, Modifier.weight(1f).clickable { actions.pulse() })
        }
        b.gym?.let { g -> GymCard(g, open, onToggle = { open = !open }, actions = actions, row = gymRow) }
        if (!open || b.gym == null) {
            if (b.week.any { it.sleptMin != null || it.steps != null }) WeekStrip(b.week, picked, onPick = { picked = it }, stepsGoal = b.stepsGoal, modifier = Modifier.weight(1f))
            else Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text("No nights or steps kept yet this week", style = Hud.words(13.sp, Hud.Faint)) }
        } else {
            Spacer(Modifier.weight(1f))
        }
        Foot(b, actions)
    }
}

/** "THU 19 NOV" and the watch: battery and when it last sent anything, or that it is not linked. */
@Composable
private fun BodyHead(b: Body) {
    val day = java.time.ZonedDateTime.now().let { "${it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)} ${it.dayOfMonth} ${it.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)}".uppercase() }
    val synced = b.watchSyncedMinutes?.let { m -> if (m < 60) "${m}M" else "${m / 60}H" }
    Row(Modifier.fillMaxWidth().height(18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(day, style = Hud.mono(10.sp, Hud.Text, 1.sp), modifier = Modifier.weight(1f))
        Box(Modifier.size(6.dp).clip(CircleShape).background(if (b.watchLinked) Hud.Teal else Hud.Faint))
        Text(
            "  " + if (b.watchLinked) listOfNotNull("WATCH", b.watchBattery?.let { "$it%" }, synced?.let { "· SYNCED $it" }).joinToString(" ") else "WATCH NOT LINKED" + b.watchSeen.takeIf { it.isNotBlank() }?.let { " · ${it.uppercase()}" }.orEmpty(),
            style = Hud.mono(10.sp, if (b.watchLinked) Color(0xFF7FE6DB) else Hud.Faint, 1.sp),
            maxLines = 1,
        )
    }
}

/** Sleep against a healthy night, today's session ticked, steps against the aim: one ring each, a line each beside. */
@Composable
private fun Rings(b: Body) {
    val slept = b.week.lastOrNull()?.sleptMin
    val target = com.jarvis.app.brain.SleepCard.TARGET_MINUTES
    val g = b.gym
    val steps = b.steps
    Row(Modifier.fillMaxWidth().height(88.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(88.dp)) {
            val w = 8.dp.toPx()
            fun ring(r: Float, track: Color, tint: Color, f: Float) {
                val tl = Offset(center.x - r, center.y - r)
                val sz = Size(r * 2, r * 2)
                drawArc(track, 0f, 360f, false, tl, sz, style = Stroke(w))
                if (f > 0f) drawArc(tint, -90f, 360f * f.coerceIn(0f, 1f), false, tl, sz, style = Stroke(w, cap = StrokeCap.Butt))
            }
            ring(size.minDimension / 2 - w / 2, SleepTrack, Sleep, (slept ?: 0) / target.toFloat())
            ring(size.minDimension / 2 - w * 1.75f, TrainTrack, Hud.Orange, g?.let { it.done / it.moves.size.toFloat() } ?: 0f)
            ring(size.minDimension / 2 - w * 3f, MoveTrack, Hud.Teal, (steps ?: 0) / b.stepsGoal.toFloat())
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            RingLine("SLEEP", Sleep, slept?.let { hm(it) } ?: "—", "/ ${target / 60}h")
            RingLine("TRAIN", Hud.Orange, g?.let { "${it.done}/${it.moves.size}" } ?: "—", g?.name ?: "Rest day")
            RingLine("MOVE", Hud.Teal, steps?.let { "%,d".format(it) } ?: "—", "/ %,d steps".format(b.stepsGoal))
        }
    }
}

@Composable
private fun RingLine(label: String, tint: Color, value: String, rest: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(label, style = Hud.mono(9.sp, tint, 1.sp), modifier = Modifier.width(46.dp).padding(bottom = 2.dp))
        Text(value, style = Hud.words(15.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1)
        Text("  $rest", style = Hud.words(11.sp, Hud.Faint), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 1.dp))
    }
}

/** Last night: when, how it sits against 23:00, from what sensor, and the bar against the 23:00–06:00 night. */
@Composable
private fun NightTile(b: Body, modifier: Modifier) {
    Column(modifier.fillMaxHeight().background(TileGround, Hud.chamfer(8.dp)).border(1.dp, TileEdge, Hud.chamfer(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(b.sleepTitle, style = Hud.mono(9.sp, Sleep, 1.sp), modifier = Modifier.weight(1f), maxLines = 1)
            when {
                b.sleepFrom == null -> SmallTag("NONE", solid = false, dashed = false)
                b.sleepSource == "phone" -> SmallTag("EST", solid = false, dashed = true)
                else -> SmallTag("WATCH", solid = true, dashed = false)
            }
        }
        if (b.sleepFrom != null && b.sleepTo != null) {
            Text("${b.sleepBed} – ${b.sleepWake}", style = Hud.words(13.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1)
            // Past 23:00 by how much, or the card's own verdict when he was on time.
            val late = b.sleepFrom - 180
            Text(if (late > 30) "+${hm(late)} past 23:00" else b.sleepVerdict.ifBlank { "On time" }, style = Hud.words(11.sp, if (late > 30) Color(0xFFFFB27A) else Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Canvas(Modifier.fillMaxWidth().height(7.dp)) {
                val span = 16 * 60f
                drawRect(Color(0xFF161311))
                // The healthy night, 23:00 → 06:00, dashed.
                drawRect(Sleep.copy(alpha = 0.6f), Offset(size.width * 180 / span, 0f), Size(size.width * 420 / span, size.height), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f))))
                val from = b.sleepFrom.coerceIn(0, 960)
                val to = b.sleepTo.coerceIn(from, 960)
                drawRect(Sleep, Offset(size.width * from / span, 2.dp.toPx()), Size(size.width * (to - from) / span, size.height - 4.dp.toPx()))
            }
        } else {
            Text(b.sleepVerdict.ifBlank { "No night read yet" }, style = Hud.words(13.sp, Hud.Text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The pulse: LIVE only under 10 minutes old, else how old; today's range and his sitting pulse; today's line. */
@Composable
private fun HeartTile(b: Body, modifier: Modifier) {
    Column(modifier.fillMaxHeight().background(TileGround, Hud.chamfer(8.dp)).border(1.dp, TileEdge, Hud.chamfer(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        val m = b.heartMinutes
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("HEART", style = Hud.mono(9.sp, Hud.Teal, 1.sp), modifier = Modifier.weight(1f))
            when {
                b.heartRate == null -> SmallTag("NONE", solid = false, dashed = false)
                m != null && m < 10 -> SmallTag("LIVE", solid = true, dashed = false)
                else -> SmallTag(m?.let { if (it < 60) "${it}M AGO" else "${it / 60}H AGO" } ?: "OLD", solid = false, dashed = false)
            }
        }
        if (b.heartRate != null) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${b.heartRate}", style = Hud.display(15.sp, Hud.Text))
                Text(" bpm", style = Hud.words(13.sp, Hud.Text, FontWeight.SemiBold))
            }
        } else {
            Text("No reading today", style = Hud.words(13.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1)
        }
        val range = listOfNotNull(if (b.pulseMin != null && b.pulseMax != null) "Range ${b.pulseMin}–${b.pulseMax}" else null, b.sitting?.let { "sit ~$it" }).joinToString(" · ")
        Text(range.ifBlank { b.lastPulse }, style = Hud.words(11.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        val line = b.pulseLine
        if (line.size >= 2) {
            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                val lo = line.min().toFloat()
                val hi = maxOf(line.max().toFloat(), lo + 1f)
                val pts = line.mapIndexed { i, v -> Offset(size.width * i / (line.size - 1), size.height - size.height * (v - lo) / (hi - lo)) }
                pts.zipWithNext().forEach { (a, c) -> drawLine(Hud.Teal, a, c, 1.5.dp.toPx()) }
            }
        }
    }
}

/** Today's session: name, when, ticked of all; open, each exercise with its target to tick, then Move and Skip today. */
@Composable
private fun GymCard(g: GymToday, open: Boolean, onToggle: () -> Unit, actions: HomeActions, row: com.jarvis.app.ui.Row?) {
    Column(Modifier.fillMaxWidth().background(Color(0xEB140E09), Hud.chamfer(10.dp)).border(1.dp, Hud.Orange.copy(alpha = if (open) 0.7f else 0.4f), Hud.chamfer(10.dp))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onToggle).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("GYM", style = Hud.mono(9.sp, Hud.Orange, 1.sp))
            Text("  ${g.name}", style = Hud.words(14.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (g.at.isNotBlank()) Text("  ${g.at}", style = Hud.mono(10.sp, Color(0xFFFFB27A)))
            Spacer(Modifier.weight(1f))
            Text("${g.done}/${g.moves.size}", style = Hud.mono(11.sp, Hud.Orange))
            Text("  ▾", style = Hud.mono(12.sp, Hud.Orange), modifier = Modifier.rotate(if (open) 180f else 0f))
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            g.moves.forEach { m -> Box(Modifier.weight(1f).height(3.dp).background(if (m.done) Hud.Orange else TrainTrack)) }
        }
        if (open) {
            Column(Modifier.padding(horizontal = 12.dp)) {
                g.moves.forEachIndexed { i, m ->
                    Row(
                        Modifier.fillMaxWidth().height(36.dp).clickable { if (m.done) actions.gym.onUndo(i) else actions.gym.onDone(i) }.drawLineBelow(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(18.dp).border(1.dp, Hud.Orange).background(if (m.done) Hud.Orange else Color.Transparent), contentAlignment = Alignment.Center) {
                            if (m.done) Text("✓", style = Hud.mono(12.sp, Color(0xFF0B0907)))
                        }
                        Text(
                            "  ${m.name}",
                            style = Hud.words(14.sp, if (m.done || m.skipped) Hud.Disabled else Hud.Text, FontWeight.SemiBold).copy(textDecoration = if (m.done || m.skipped) androidx.compose.ui.text.style.TextDecoration.LineThrough else null),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(if (m.skipped) "skipped" else m.target, style = Hud.mono(12.sp, if (m.done) Color(0xFF5E4A3A) else Color(0xFFFFB27A)))
                    }
                }
            }
            if (row != null) {
                Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GymButton("Move") { actions.hold(row) }
                    GymButton("Skip today") { actions.notToday(row) }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun GymButton(label: String, onClick: () -> Unit) {
    Box(Modifier.height(36.dp).border(1.dp, TrainTrack).clickable(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, style = Hud.words(13.sp, Color(0xFFD9D1C7)))
    }
}

private fun Modifier.drawLineBelow(): Modifier =
    this.drawBehind { drawLine(Color(0xFF2A1F17), Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }

/**
 * The last seven days: each night as a bar placed where he slept on the 20:00–12:00 axis (the band is the healthy
 * 23:00–07:00 night), the day's steps under it against the aim, a mark for a session trained, and the picked day spelled out.
 */
@Composable
private fun WeekStrip(days: List<BodyDay>, picked: Int, onPick: (Int) -> Unit, stepsGoal: Int, modifier: Modifier) {
    val sel = (if (picked in days.indices) picked else days.lastIndex).coerceAtLeast(0)
    val maxSteps = maxOf(stepsGoal, days.maxOfOrNull { it.steps ?: 0 } ?: 0)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("LAST 7 DAYS · TAP A DAY", style = Hud.mono(9.sp, Color(0xFFD9D1C7), 1.sp))
        Row(Modifier.fillMaxWidth().height(66.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEachIndexed { i, d ->
                val on = i == sel
                Canvas(Modifier.weight(1f).fillMaxHeight().clickable { onPick(i) }) {
                    val span = 16 * 60f
                    // The healthy night's band, 23:00 → 07:00.
                    drawRect(Sleep.copy(alpha = 0.06f), Offset(0f, size.height * 180 / span), Size(size.width, size.height * 480 / span))
                    if (on) drawRect(Sleep.copy(alpha = 0.10f))
                    val from = d.bedMin
                    val to = d.wakeMin
                    if (from != null && to != null) {
                        val a = from.coerceIn(0, 960)
                        val c = to.coerceIn(a, 960)
                        drawRect(if (on) Sleep else SleepDim, Offset(3.dp.toPx(), size.height * a / span), Size(size.width - 6.dp.toPx(), maxOf(2f, size.height * (c - a) / span)))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(46.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEachIndexed { i, d ->
                val on = i == sel
                Canvas(Modifier.weight(1f).fillMaxHeight().clickable { onPick(i) }) {
                    // The aim, dashed, at its height.
                    val aimY = size.height - size.height * stepsGoal / maxSteps
                    drawLine(Hud.Teal.copy(alpha = 0.45f), Offset(0f, aimY), Offset(size.width, aimY), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f)))
                    d.steps?.let { s ->
                        val h = maxOf(2.dp.toPx(), size.height * s / maxSteps)
                        drawRect(if (on) Hud.Teal else StepDim, Offset(3.dp.toPx(), size.height - h), Size(size.width - 6.dp.toPx(), h))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEachIndexed { i, d ->
                Column(Modifier.weight(1f).clickable { onPick(i) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Box(
                        Modifier.width(10.dp).height(5.dp).then(
                            when (d.gym) {
                                "done" -> Modifier.background(Hud.Orange)
                                "planned" -> Modifier.border(1.dp, Hud.Orange)
                                else -> Modifier
                            },
                        ),
                    )
                    Text(d.letter, style = Hud.mono(9.sp, if (i == sel) Hud.Text else Hud.Faint))
                }
            }
        }
        days.getOrNull(sel)?.let { d ->
            Column(Modifier.fillMaxWidth().background(TileGround).border(1.dp, Color(0xFF2A4440)).padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(d.full, style = Hud.mono(9.sp, Hud.Teal, 1.sp))
                Row {
                    Text(d.sleptMin?.let { hm(it) } ?: "No night read", style = Hud.words(13.sp, Color(0xFFCDBEFF), FontWeight.SemiBold))
                    if (d.sleptMin != null) Text(" sleep · ${d.range}", style = Hud.words(13.sp, Hud.Text), maxLines = 1)
                }
                Row {
                    Text(d.steps?.let { "%,d".format(it) } ?: "No steps kept", style = Hud.words(13.sp, Color(0xFF7FE6DB), FontWeight.SemiBold))
                    if (d.steps != null) Text(" steps", style = Hud.words(13.sp, Hud.Text))
                    Text(" · ", style = Hud.words(13.sp, Hud.Text))
                    Text(
                        when (d.gym) {
                            "done" -> "Trained"
                            "planned" -> "Gym planned"
                            else -> "No session"
                        },
                        style = Hud.words(13.sp, Color(0xFFFFB27A)),
                    )
                }
            }
        }
    }
}

/** The phone and the watch at the foot: battery, screen time, and Find watch (a buzz on his wrist). */
@Composable
private fun Foot(b: Body, actions: HomeActions) {
    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            listOfNotNull(b.phoneBattery?.let { "PHONE $it%${if (b.charging) "+" else ""}" }, b.screen.takeIf { it.isNotBlank() }?.let { "SCREEN ${it.uppercase().replace("H", "H ")}M" }).joinToString(" · "),
            style = Hud.mono(9.sp, Hud.Faint, 1.sp),
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        if (b.watchLinked) {
            Box(Modifier.fillMaxHeight().clickable { actions.findWatch() }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text("FIND WATCH", style = Hud.mono(9.sp, Hud.Teal, 1.sp))
            }
        } else {
            Box(Modifier.fillMaxHeight().clickable { actions.linkWatch() }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text("LINK WATCH", style = Hud.mono(9.sp, Hud.Amber, 1.sp))
            }
        }
    }
}

/** A tag in the tile's corner: solid (measured, live), dashed (estimated) or an outline (none, old). */
@Composable
private fun SmallTag(text: String, solid: Boolean, dashed: Boolean) {
    val m =
        when {
            solid -> Modifier.background(Hud.Teal)
            dashed -> Modifier.drawBehind { drawRect(Hud.Teal, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 2f)))) }
            else -> Modifier.border(1.dp, Hud.Line2)
        }
    Box(m.padding(horizontal = 4.dp, vertical = 1.dp)) {
        Text(text, style = Hud.mono(7.sp, if (solid) Color(0xFF0B0907) else if (dashed) Color(0xFF7FE6DB) else Hud.Faint))
    }
}

private fun hm(m: Int) = "${m / 60}h ${"%02d".format(m % 60)}m"
