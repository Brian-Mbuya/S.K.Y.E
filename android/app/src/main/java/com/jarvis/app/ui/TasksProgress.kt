package com.jarvis.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.brain.TaskProgress

/**
 * The progress strip on TASKS (2026-11-15, Brian: "just put something that shows progress … reward system"): one thin
 * card under the switch — a ring of today's day, the week as seven dots that only light up, and his rank. A tap opens
 * today's wins and the points to the next level. Wins only: a skipped task or a quiet day changes nothing here, and
 * nothing on this strip is ever red.
 */
@Composable
internal fun TasksProgress(p: TaskProgress.Ui?) {
    if (p == null) return
    var open by rememberSaveable { mutableStateOf(false) }
    val shape = CutCornerShape(topEnd = 10.dp)
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(shape).background(Hud.Card)
            .border(1.dp, if (p.cleared) Hud.Orange.copy(alpha = 0.55f) else Hud.Line, shape)
            .clickable { open = !open }.animateContentSize()
            .semantics { contentDescription = "Progress: ${p.done} of ${p.done + p.open} today, level ${p.level}" },
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DayRing(p.fraction, p.cleared)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("${p.done}/${p.done + p.open}", style = Hud.mono(13.sp, if (p.cleared) Hud.Orange else Hud.Text, 1.sp))
                Text("TODAY", style = Hud.label(9.sp, Hud.Faint))
            }
            Spacer(Modifier.weight(1f))
            WeekDots(p.week)
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("LV ${p.level} · ${p.rank}", style = Hud.mono(12.sp, Hud.Teal, 1.sp))
                Text(if (p.todayPoints > 0) "+${p.todayPoints} today" else "—", style = Hud.mono(11.sp, if (p.todayPoints > 0) Hud.Orange else Hud.Faint, 1.sp))
            }
        }
        if (open) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                HudRule()
                if (p.cleared) Text("DAY CLEARED ✦ +${TaskProgress.DAY_CLEARED} · tonight is yours, film or game", style = Hud.mono(12.sp, Hud.Orange, 1.sp), modifier = Modifier.padding(top = 8.dp))
                if (p.wins.isEmpty()) Text("Nothing ticked yet. The day is young.", style = Hud.words(13.sp, Hud.Muted), modifier = Modifier.padding(top = 8.dp))
                p.wins.forEach { w ->
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text("${w.label} × ${w.count}", style = Hud.words(13.sp, Hud.Muted), modifier = Modifier.weight(1f))
                        Text("+${w.points}", style = Hud.mono(12.sp, Hud.Text, 1.sp))
                    }
                }
                // The road to the next level: a thin bar, never a deadline.
                val need = p.toNext + levelEarned(p)
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Hud.Line)) {
                        Box(Modifier.fillMaxWidth((levelEarned(p).toFloat() / need).coerceIn(0f, 1f)).height(3.dp).background(Hud.Teal))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("${p.toNext} TO LV ${p.level + 1}", style = Hud.mono(10.sp, Hud.Faint, 1.sp))
                }
                Text("${p.total} pts all time", style = Hud.mono(10.sp, Hud.Faint, 1.sp), modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** Points already inside the current level. */
private fun levelEarned(p: TaskProgress.Ui): Int {
    var left = p.total
    var need = TaskProgress.STEP
    while (left >= need) {
        left -= need
        need += TaskProgress.STEP
    }
    return left
}

/** Today as a ring: the arc is what is handled; full and it is all orange. */
@Composable
private fun DayRing(fraction: Float, cleared: Boolean) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), animationSpec = tween(600), label = "day")
    Canvas(Modifier.size(26.dp)) {
        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        drawArc(Hud.Line, -90f, 360f, useCenter = false, style = stroke)
        if (f > 0f) drawArc(if (cleared) Hud.Orange else Hud.Orange.copy(alpha = 0.85f), -90f, 360f * f, useCenter = false, style = stroke)
    }
}

/** The week: one dot per day, today ringed. A dot only ever brightens — a quiet day is dim, never marked wrong. */
@Composable
private fun WeekDots(week: List<TaskProgress.Day>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        week.forEachIndexed { i, d ->
            val today = i == week.lastIndex
            val fill = when {
                d.wins >= 3 -> Hud.Orange
                d.wins > 0 -> Hud.Orange.copy(alpha = 0.45f)
                else -> Hud.Line2
            }
            Box(
                Modifier.size(if (today) 9.dp else 7.dp).clip(CircleShape).background(fill)
                    .then(if (today) Modifier.border(1.dp, Hud.Orange.copy(alpha = 0.7f), CircleShape) else Modifier),
            )
        }
    }
}
