package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.data.remote.BriefDto
import com.jarvis.app.data.remote.LearningLogDto
import com.jarvis.app.ui.theme.JarvisColors
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * The parts of Today the ambient pivot adds (phase 4), in the prototype's
 * order: the wake meter, the morning brief, the alerts, what to do about the
 * block that is on now, and what Jarvis did — including the silences, so a
 * quiet day reads as a decision rather than a crash. Everything here renders
 * from rows the server or the phone already wrote; nothing waits on a model.
 */

/** One setup step on the wake meter. [done] is computed from local data. */
data class WakeStep(val key: String, val label: String, val done: Boolean)

/** The rows on the day's log that are worth a card: spoken, device care, unanswered. */
private val DEVICE_CARE = setOf("CHARGE_NOW", "UNUSUAL_DRAIN", "UNPLUG")

fun alertsFrom(log: List<LearningLogDto>, dismissed: Set<String>): List<LearningLogDto> =
    log.filter { it.spoke && it.action in DEVICE_CARE && it.response == null && it.id !in dismissed }

/** Fixed lines per action and per gate. No model writes copy for this list. */
private val HEADLINES =
    mapOf(
        "START_PLANNED_BLOCK" to "Nudged a study block",
        "REVIEW_BEFORE_CLASS" to "Suggested reviews before class",
        "LEAVE_FOR_CLASS" to "Said it was time to leave",
        "TAKE_A_BREAK" to "Suggested a break",
        "RESCHEDULE_TASK" to "Flagged something to move",
        "SURFACE_COMMITMENT" to "Reminded you of something you said",
        "FINANCIAL_WARNING" to "Flagged spending",
        "CHARGE_NOW" to "Flagged low battery",
        "UNUSUAL_DRAIN" to "Flagged unusual battery drain",
        "UNPLUG" to "Said to unplug",
    )
private val SILENCES =
    mapOf(
        "no_candidates" to "Nothing worth saying.",
        "low_confidence" to "Had a thought, not sure enough to say it.",
        "quiet_hours" to "Stayed quiet — night.",
        "cooldown" to "Stayed quiet — spoke recently.",
        "repeat_cooldown" to "Stayed quiet — said that already today.",
        "daily_cap" to "Stayed quiet — enough for one day.",
        "holdout" to "Held back on purpose, to learn whether you'd do it anyway.",
        "dismissed_repeatedly" to "Not repeating something you dismissed.",
        "user_said_stop" to "You said stop. Still stopped.",
        "driving" to "You were moving.",
        "do_not_disturb" to "Do not disturb was on.",
    )

fun logLine(row: LearningLogDto): String =
    if (row.spoke) {
        val head = HEADLINES[row.action] ?: row.action.lowercase().replace('_', ' ')
        val why = row.reasons.firstOrNull()
        if (why != null) "$head — $why." else "$head."
    } else {
        val gate = row.suppressedBy ?: "quiet"
        SILENCES[gate] ?: "Stayed quiet (${gate.replace('_', ' ')})."
    }

fun logTime(iso: String): String =
    runCatching { OffsetDateTime.parse(iso).format(DateTimeFormatter.ofPattern("HH:mm")) }
        .getOrDefault("")

@Composable
fun WakeMeter(steps: List<WakeStep>, onStep: (WakeStep) -> Unit) {
    val done = steps.count { it.done }
    if (steps.isEmpty() || done == steps.size) return
    val pct = done * 100 / steps.size
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Jarvis is waking up", Modifier.weight(1f), fontSize = 13.sp, color = JarvisColors.TextMuted)
            Text(
                "$pct%",
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = JarvisColors.Accent,
            )
        }
        Spacer(Modifier.height(9.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Surface3)) {
            Box(Modifier.fillMaxWidth(pct / 100f).height(3.dp).background(JarvisColors.Accent))
        }
        Spacer(Modifier.height(11.dp))
        steps.forEach { step ->
            Row(
                Modifier.fillMaxWidth()
                    .then(if (step.done) Modifier else Modifier.clickable { onStep(step) })
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(16.dp)
                        .clip(CircleShape)
                        .background(if (step.done) JarvisColors.Ok else JarvisColors.Surface3)
                        .border(1.5.dp, if (step.done) JarvisColors.Ok else JarvisColors.Hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (step.done) Text("✓", fontSize = 10.sp, color = JarvisColors.OnAccent)
                }
                Spacer(Modifier.width(9.dp))
                Text(
                    step.label,
                    Modifier.weight(1f),
                    fontSize = 13.5.sp,
                    color = if (step.done) JarvisColors.TextFaint else JarvisColors.TextMuted,
                )
                if (!step.done) Text("Do it", fontSize = 12.sp, color = JarvisColors.Accent)
            }
        }
    }
}

@Composable
fun BriefLine(brief: BriefDto) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(
            (if (brief.stale) "YESTERDAY'S BRIEF" else "THIS MORNING") +
                (if (brief.model == "deterministic") " · FACTS" else ""),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 2.sp,
            color = JarvisColors.TextFaint,
        )
        Spacer(Modifier.height(4.dp))
        Text(brief.text, fontSize = 14.sp, color = JarvisColors.Text, lineHeight = 20.sp)
    }
}

@Composable
fun AlertCard(row: LearningLogDto, onDismiss: () -> Unit) {
    val warn = row.action == "UNUSUAL_DRAIN" || row.action == "UNPLUG"
    val tint = if (warn) JarvisColors.Warn else JarvisColors.Danger
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(tint.copy(alpha = 0.07f))
            .border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(13.dp))
            .padding(13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                HEADLINES[row.action] ?: row.action,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = JarvisColors.Text,
            )
            row.reasons.take(2).forEach {
                Text(it, fontSize = 12.5.sp, color = JarvisColors.TextMuted)
            }
        }
        Text(
            "✕",
            Modifier.clickable { onDismiss() }.padding(horizontal = 4.dp),
            fontSize = 16.sp,
            color = JarvisColors.TextFaint,
        )
    }
}

/** Under the ring: why this block, and the two buttons that teach the planner. */
@Composable
fun NowActions(title: String, reasons: List<String>, live: Boolean, onDone: () -> Unit, onNotNow: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        if (reasons.isNotEmpty()) {
            Text(
                reasons.take(2).joinToString(" · ") { it.replaceFirstChar { c -> c.uppercase() } },
                fontSize = 13.5.sp,
                color = JarvisColors.TextMuted,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onDone,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = JarvisColors.Accent,
                        contentColor = JarvisColors.OnAccent,
                    ),
            ) {
                Text(if (live) "Did it" else "Doing it now", fontWeight = FontWeight.Medium)
            }
            OutlinedButton(onClick = onNotNow, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                Text("Not now", color = JarvisColors.TextMuted)
            }
        }
        Text(
            "These two buttons are what he learns from.",
            fontSize = 11.sp,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** A folded run of silences: one line, the count and the span. */
@Composable
fun QuietRow(entry: LogEntry.Quiet) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Box(Modifier.width(2.dp).height(34.dp).background(JarvisColors.Hairline))
        Spacer(Modifier.width(13.dp))
        Column {
            Text(
                logTime(entry.lastAt),
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                color = JarvisColors.TextFaint,
            )
            Text(quietLine(entry), fontSize = 13.5.sp, color = JarvisColors.TextMuted)
        }
    }
}

@Composable
fun LogRow(row: LearningLogDto) {
    Column(
        Modifier.fillMaxWidth()
            .padding(vertical = 6.dp)
            .border(0.dp, JarvisColors.Background)
    ) {
        Row(Modifier.fillMaxWidth()) {
            Box(
                Modifier.width(2.dp)
                    .height(34.dp)
                    .background(if (row.spoke) JarvisColors.Accent else JarvisColors.Hairline)
            )
            Spacer(Modifier.width(13.dp))
            Column {
                Text(
                    logTime(row.at),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = JarvisColors.TextFaint,
                )
                Text(
                    logLine(row),
                    fontSize = 13.5.sp,
                    color = if (row.spoke) JarvisColors.Text else JarvisColors.TextMuted,
                )
            }
        }
    }
}
