package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * INBOX, as the canvas draws it (2026-10-14): only the people waiting on him. Each card says who, how many messages
 * and when, Skye's reading of what they want (≈, when a model made one) and their own words, with Reply and Done.
 * Everything else read today needs nothing from him, and says so. Decisions about classes stay on HOME's NEEDS YOU.
 */
@Composable
internal fun HudInbox(state: HomeUiState, actions: HomeActions) {
    val people = state.waiting
    HudTitle("INBOX", Hud.Blue, Hud.BlueLine, right = "${state.heard.size} READ TODAY")
    Text(
        when (people.size) {
            0 -> "Nobody is waiting on you"
            1 -> "1 person is waiting on you"
            else -> "${people.size} people are waiting on you"
        },
        style = Hud.words(24.sp, Hud.Text, FontWeight.SemiBold),
        modifier = Modifier.padding(top = 18.dp),
    )
    people.lastOrNull()?.let { oldest ->
        Row(Modifier.padding(top = 6.dp)) {
            Text("Oldest since ${if (oldest.yesterday) "yesterday" else "today"} ${people.minByOrNull { it.lastAt }?.last?.lowercase()?.takeIf { it != "yesterday" }.orEmpty()}", style = Hud.words(13.sp, Hud.Muted))
            if (people.any { it.reading.isNotBlank() }) {
                Text(" · ", style = Hud.words(13.sp, Hud.Muted))
                Text("≈", style = Hud.words(13.sp, Hud.Blue))
                Text(" is Skye's reading", style = Hud.words(13.sp, Hud.Muted))
            }
        }
    }
    Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        people.forEach { p -> PersonCard(p, onDone = { actions.inboxDone(p) }, onReply = { text -> actions.reply(p, text) }) }
    }
    Text(
        if (people.isEmpty()) "Everything read today needs nothing from you." else "Everything else read today needs nothing from you.",
        style = Hud.words(13.sp, Hud.Faint),
        modifier = Modifier.padding(top = 14.dp, start = 4.dp),
    )
}

@Composable
private fun PersonCard(p: Person, onDone: () -> Unit, onReply: (String) -> Unit) {
    var replying by remember(p.key) { mutableStateOf(false) }
    var text by remember(p.key) { mutableStateOf("") }
    HudCard(Hud.BlueLine, Hud.BlueCard) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HudAvatar(p.name, Hud.Blue, Hud.BlueAvatar)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = Hud.words(15.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${p.count} MESSAGE${if (p.count == 1) "" else "S"} · ${p.last}", style = Hud.mono(11.sp, if (p.yesterday) Hud.Amber else Hud.Faint))
                }
                Box(
                    Modifier.size(40.dp).clip(CircleShape).border(1.dp, Hud.BlueLine, CircleShape).clickable { onDone() },
                    contentAlignment = Alignment.Center,
                ) { Text("✓", style = Hud.words(16.sp, Hud.Muted)) }
                Spacer(Modifier.width(8.dp))
                HudPill("Reply", Hud.Blue, filled = true) { replying = !replying }
            }
            if (p.reading.isNotBlank()) {
                Row {
                    Text("≈ ", style = Hud.words(15.sp, Hud.Blue))
                    Text(p.reading, style = Hud.words(15.sp, Hud.Text))
                }
            }
            if (p.quotes.isNotEmpty()) {
                Text(
                    p.quotes.joinToString(" · ") { "“$it”" },
                    style = Hud.words(if (p.reading.isBlank()) 15.sp else 13.sp, if (p.reading.isBlank()) Hud.Text else Hud.Faint).copy(fontStyle = if (p.reading.isBlank()) FontStyle.Normal else FontStyle.Italic),
                )
            }
            if (replying) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = Hud.words(15.sp, Hud.Text),
                        cursorBrush = SolidColor(Hud.Blue),
                        decorationBox = { inner -> if (text.isEmpty()) Text("Reply to ${p.name}", style = Hud.words(15.sp, Hud.Faint)); inner() },
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).border(1.dp, Hud.BlueLine, RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    HudPill("Send", Hud.Blue) {
                        if (text.isNotBlank()) {
                            onReply(text)
                            replying = false
                            text = ""
                        }
                    }
                }
            }
        }
    }
}

/**
 * BODY, as the canvas draws it (2026-10-14): last night as a bar on 20:00 → 12:00 with how it compares to his usual,
 * his pulse against his own sitting baseline on today's range, steps, the phone and the watch, and outside.
 */
@Composable
internal fun HudBody(state: HomeUiState, actions: HomeActions) {
    val b = state.body
    // The watch's real state (the canvas): linked and when it last sent anything, or not linked.
    val synced = b.watchSyncedMinutes?.let { m -> if (m < 60) "${m}M" else "${m / 60}H" }
    HudTitle("BODY", Hud.Teal, Hud.TealLine, right = if (b.watchLinked) listOfNotNull("WATCH LINKED", synced?.let { "SYNCED $it" }).joinToString(" · ") else "WATCH NOT LINKED")
    // Last night.
    Column(Modifier.padding(top = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel(b.sleepTitle, Hud.Teal, modifier = Modifier.weight(1f))
            when {
                b.sleepFrom == null -> DataTag(Known.MISSING)
                b.sleepSource == "phone" -> DataTag(Known.ESTIMATED, "PHONE")
                else -> DataTag(Known.MEASURED, "WATCH")
            }
        }
        if (b.sleepFrom != null && b.sleepTo != null) {
            Text(b.sleepVerdict.ifBlank { "Last night" }, style = Hud.words(24.sp, Hud.Text, FontWeight.SemiBold), modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 4.dp)) {
                Text("Asleep ${b.sleepBed} → up ${b.sleepWake} · ", style = Hud.words(14.sp, Hud.Muted))
                Text(b.slept.replace(Regex("""^(\d+)h(\d+)$"""), "$1h $2m"), style = Hud.words(14.sp, Hud.Text, FontWeight.SemiBold))
            }
            if (b.sleepNote.isNotBlank()) Text(b.sleepNote, style = Hud.words(14.sp, Hud.Amber), modifier = Modifier.padding(top = 2.dp))
            HudSpan(
                span = 16 * 60,
                from = b.sleepFrom,
                to = b.sleepTo,
                fill = Hud.TealFill,
                edge = Hud.Teal,
                ticks = listOf(0 to "20:00", 240 to "00:00", 480 to "04:00", 720 to "08:00", 960 to "12:00"),
                modifier = Modifier.padding(top = 10.dp),
            )
            if (b.sleepSource == "phone") Text("ESTIMATE · FROM WHEN YOU LAST USED THE PHONE", style = Hud.mono(10.sp, Hud.Amber, 1.sp), modifier = Modifier.padding(top = 6.dp))
        } else {
            // Still up, or no reading of last night: said so, never an older night in its place (2026-11-03).
            Text(b.sleepVerdict.ifBlank { "No night read yet" }, style = Hud.words(18.sp, Hud.Text, FontWeight.SemiBold), modifier = Modifier.padding(top = 6.dp))
            if (b.sleepNote.isNotBlank()) Text(b.sleepNote, style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(top = 2.dp))
        }
    }
    // What Skye recommends from all of it (2026-11-03): sleep, the gym, food, moving, the work carried over.
    if (b.coach.isNotEmpty()) {
        HudRule(modifier = Modifier.padding(top = 18.dp))
        Column(Modifier.padding(top = 16.dp)) {
            HudLabel("SKYE RECOMMENDS", Hud.Teal)
            b.coach.forEach { tip ->
                Row(Modifier.padding(top = 8.dp)) {
                    Text("›", style = Hud.mono(16.sp, Hud.Teal), modifier = Modifier.padding(end = 8.dp))
                    Text(tip, style = Hud.words(15.sp, Hud.Text))
                }
            }
        }
    }
    HudRule(modifier = Modifier.padding(top = 18.dp))
    // Pulse, against his own sitting baseline on today's range.
    Column(Modifier.padding(top = 16.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            HudLabel("PULSE", Hud.Teal, modifier = Modifier.weight(1f))
            if (b.heartRate == null) DataTag(Known.MISSING) else DataTag(Known.MEASURED, listOf("WATCH", b.heartAge.uppercase()).filter { it.isNotBlank() }.joinToString(" · "))
        }
        if (b.heartRate == null) {
            // No reading today: said so, with the last there was (the UI brief §4b), never an old number as "now".
            Row(Modifier.padding(top = 8.dp).clickable { actions.pulse() }, verticalAlignment = Alignment.CenterVertically) {
                Text("♥", style = Hud.mono(26.sp, Hud.Teal))
                Column(Modifier.padding(start = 12.dp)) {
                    Text("No reading today", style = Hud.words(18.sp, Hud.Text, FontWeight.SemiBold))
                    if (b.lastPulse.isNotBlank()) Text(b.lastPulse, style = Hud.words(14.sp, Hud.Muted))
                }
            }
        } else {
            Row(Modifier.padding(top = 6.dp).clickable { actions.pulse() }, verticalAlignment = Alignment.Bottom) {
                Text("♥", style = Hud.mono(32.sp, Hud.Teal))
                Text(" ${b.heartRate} ", style = Hud.display(28.sp, Hud.Text))
                Text(pulseWords(b.heartRate, b.sitting, b.heartMinutes), style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(bottom = 4.dp))
            }
        }
        val lo = b.pulseMin
        val hi = b.pulseMax
        if (lo != null && hi != null && hi > lo) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp).height(40.dp)) {
                val w = maxWidth
                fun at(v: Int) = w * ((v - lo).toFloat() / (hi - lo)).coerceIn(0f, 1f)
                Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(4.dp).background(Hud.Line))
                b.sitting?.let { s -> Box(Modifier.padding(start = at(s), top = 5.dp).width(2.dp).height(10.dp).background(Hud.Faint)) }
                b.heartRate?.let { n -> Box(Modifier.padding(start = at(n).coerceAtMost(w - 4.dp), top = 2.dp).width(4.dp).height(16.dp).background(Hud.Text)) }
                Text("$lo", style = Hud.mono(10.sp), modifier = Modifier.padding(top = 22.dp))
                b.sitting?.let { s -> Text("SITTING ~$s", style = Hud.mono(10.sp), modifier = Modifier.padding(start = (at(s) - 20.dp).coerceAtLeast(24.dp), top = 22.dp)) }
                Text("$hi TODAY'S RANGE", style = Hud.mono(10.sp), modifier = Modifier.align(Alignment.TopEnd).padding(top = 22.dp))
            }
        }
    }
    // Steps.
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp).border(1.dp, Hud.Line).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HudLabel("STEPS", modifier = Modifier.padding(end = 8.dp))
                if (b.steps != null && b.steps > 0) DataTag(Known.MEASURED, if ((b.watchSteps ?: 0) == 0) "PHONE" else "WATCH + PHONE") else DataTag(Known.MISSING)
            }
            if (b.steps != null && b.steps > 0) {
                Text("%,d".format(b.steps), style = Hud.display(22.sp, Hud.Text), modifier = Modifier.padding(top = 2.dp))
                // The watch counted nothing today: the number is the phone's alone, and says so (the canvas).
                val phoneOnly = (b.watchSteps ?: 0) == 0
                if (phoneOnly) Text("phone only", style = Hud.words(13.sp, Hud.Muted)) else if (b.stepsSplit.isNotBlank()) Text(b.stepsSplit, style = Hud.words(12.sp, Hud.Muted))
            } else {
                Text("The watch hasn't sent steps today", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (b.steps == null || b.steps == 0) HudPill("Sync", Hud.Teal) { actions.linkWatch() }
    }
    // The phone and the watch.
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val low = (b.phoneBattery ?: 100) <= 20 && !b.charging
        Column(Modifier.weight(1f).border(1.dp, if (low) Color5A2620 else Hud.Line).background(if (low) Hud.RedCard else Hud.Ground).padding(horizontal = 14.dp, vertical = 12.dp)) {
            HudLabel("PHONE")
            Text(b.phoneBattery?.let { "$it%${if (b.charging) "+" else ""}" } ?: "—", style = Hud.mono(28.sp, if (low) Hud.Red else Hud.Text), modifier = Modifier.padding(top = 4.dp))
            Meter((b.phoneBattery ?: 0) / 100f, if (low) Hud.Red else Hud.Orange)
            if (b.screen.isNotBlank()) Text("Screen ${b.screen.replace("h", "h ")}m today", style = Hud.words(12.sp, Hud.Muted), modifier = Modifier.padding(top = 8.dp))
        }
        Column(Modifier.weight(1f).border(1.dp, Hud.Line).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    HudLabel("WATCH")
                    Text(b.watchBattery?.let { "$it%" } ?: if (b.watchLinked) "ON" else "OFF", style = Hud.mono(28.sp, Hud.Text), modifier = Modifier.padding(top = 4.dp))
                }
                Box(Modifier.size(40.dp).clip(CircleShape).border(1.dp, Hud.Line, CircleShape).clickable { actions.findWatch() }, contentAlignment = Alignment.Center) {
                    Text("◉", style = Hud.words(15.sp, Hud.Teal))
                }
            }
            Meter((b.watchBattery ?: 0) / 100f, Hud.Teal)
            Text(if (b.watchLinked) "Linked" else listOf(b.watchSeen, "tap to relink").filter { it.isNotBlank() }.joinToString(" · "), style = Hud.words(12.sp, Hud.Muted), modifier = Modifier.padding(top = 8.dp))
        }
    }
    // Outside.
    if (b.temp.isNotBlank() || b.sky.isNotBlank()) {
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp).border(1.dp, Hud.Line).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeatherGlyph(b.skyKind, rain = b.rainToday != null)
            Text(" ", style = Hud.words(14.sp, Hud.Text))
            Text(listOf(b.temp, b.sky.substringBefore(" · rain"), b.place).filter { it.isNotBlank() }.joinToString(" · "), style = Hud.words(14.sp, Hud.Text), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            b.sky.substringAfter(" · rain", "").takeIf { it.isNotBlank() }?.let { Text("rain$it", style = Hud.words(13.sp, Hud.Blue)) }
        }
    }
}

private val Color5A2620 = androidx.compose.ui.graphics.Color(0xFF5A2620)

@Composable
private fun Meter(f: Float, tint: androidx.compose.ui.graphics.Color) {
    Box(Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp).background(Hud.Line)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(f.coerceIn(0f, 1f)).background(tint))
    }
}

/**
 * "normal for sitting", "up — moving?", "low": the pulse against his own sitting baseline, never a fixed number. "now"
 * only when the reading is under 10 minutes old (the UI brief §4b); else how old it is.
 */
internal fun pulseWords(now: Int?, sitting: Int?, minutes: Long? = 0): String {
    if (now == null) return "no reading yet"
    // "now" only within 10 minutes (spec §7); an age it cannot tell is not "now".
    val whenSaid = when { minutes == null -> "last reading"; minutes < 10 -> "now"; minutes < 60 -> "${minutes}m ago"; else -> "${minutes / 60}h ago" }
    return when {
        sitting == null -> whenSaid
        now >= sitting + 30 -> "$whenSaid · well above sitting"
        now >= sitting + 12 -> "$whenSaid · above sitting"
        now <= sitting - 12 -> "$whenSaid · below sitting"
        else -> "$whenSaid · normal for sitting"
    }
}

/** How a BODY value is known (spec §7): measured by a sensor, estimated from something else, or missing. */
internal enum class Known { MEASURED, ESTIMATED, MISSING }

/**
 * The tag beside a BODY value: MEASURED solid, ESTIMATED dashed, MISSING an outline, with where it came from and how old
 * ([detail], "WATCH · 2 MIN AGO"). Small, in the tab's teal, so the screen keeps its look.
 */
@Composable
internal fun DataTag(known: Known, detail: String = "") {
    val tint = if (known == Known.MISSING) Hud.Faint else Hud.Teal
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.height(18.dp).then(
                when (known) {
                    Known.MEASURED -> Modifier.background(Hud.Teal.copy(alpha = 0.18f), RoundedCornerShape(3.dp)).border(1.dp, Hud.Teal, RoundedCornerShape(3.dp))
                    Known.ESTIMATED -> Modifier.drawBehind {
                        drawRoundRect(Hud.Teal, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5f, 4f))), cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
                    }
                    Known.MISSING -> Modifier.border(1.dp, Hud.Line, RoundedCornerShape(3.dp))
                },
            ).padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Text(known.name, style = Hud.mono(9.sp, tint, 1.sp)) }
        if (detail.isNotBlank()) Text("  $detail", style = Hud.mono(10.sp, Hud.Faint))
    }
}
