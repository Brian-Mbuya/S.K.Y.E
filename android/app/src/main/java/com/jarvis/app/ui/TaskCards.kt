package com.jarvis.app.ui

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One step of a structured task (2026-10-29, Brian: "simple tasks, interactive checklists, recurring routines and
 * structured activities such as workouts"). A checklist item and a workout exercise are both steps: words, an optional
 * target ("4 × 8"), done or skipped, and the one he is on. The card below draws any of them the same way.
 */
data class TaskStep(val index: Int, val text: String, val target: String = "", val done: Boolean = false, val skipped: Boolean = false, val current: Boolean = false)

/** What a card can do. Null leaves the button off: a workout has no "Tomorrow", coursework no new steps. */
class TaskCardActions(
    val onDone: () -> Unit,
    val onOpen: () -> Unit,
    val onStep: (TaskStep) -> Unit = {},
    val onSkipStep: ((TaskStep) -> Unit)? = null,
    val onAddStep: ((String) -> Unit)? = null,
    val onTomorrow: (() -> Unit)? = null,
    val onSkip: (() -> Unit)? = null,
)

/** A task's checklist as steps; the first not done is the one he is on. */
fun checklistSteps(items: List<com.jarvis.app.capture.Checklists.Item>): List<TaskStep> {
    val current = items.indexOfFirst { !it.done }
    return items.mapIndexed { i, it -> TaskStep(i, it.text, done = it.done, current = i == current) }
}

/** The day's workout as steps: the gym's checklist is the first structured task, not a gym-only one. */
fun workoutSteps(lines: List<com.jarvis.app.brain.ExerciseLine>): List<TaskStep> =
    lines.map { TaskStep(it.index, it.name, it.target, it.done, it.skipped, it.current) }

/**
 * A task as a compact card: a box to tick, the title, one muted line, and — when it has steps — a thin progress bar with
 * "2/5". A tap on the card opens it in place: the steps to tick, "Add a step", a timer for the step he is on when its
 * target is timed, and the quick answers (Done, Tomorrow, Skip, Edit). Angular corner, one orange edge; no glow.
 */
@Composable
fun TaskCard(
    title: String,
    meta: String,
    steps: List<TaskStep>,
    actions: TaskCardActions,
    modifier: Modifier = Modifier,
    tag: String = "",
    tagTint: Color = Hud.Violet,
    where: String = "",
    startOpen: Boolean = false,
) {
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    val handled = steps.count { it.done || it.skipped }
    val allDone = steps.isNotEmpty() && handled == steps.size
    val shape = CutCornerShape(topEnd = 10.dp)
    Column(
        modifier.fillMaxWidth().padding(vertical = 5.dp).clip(shape).background(Hud.Card)
            .border(1.dp, if (open) Hud.Orange.copy(alpha = 0.55f) else Hud.Line, shape)
            .animateContentSize(),
    ) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // 48 dp to tick, the box itself 20 dp.
            Box(Modifier.size(48.dp).clickable { actions.onDone() }.semantics { contentDescription = "Done: $title" }, contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(20.dp).clip(RoundedCornerShape(3.dp))
                        .then(if (allDone) Modifier.background(Hud.Orange) else Modifier.border(1.5.dp, Hud.Orange, RoundedCornerShape(3.dp))),
                    contentAlignment = Alignment.Center,
                ) { if (allDone) Text("✓", style = Hud.words(13.sp, Hud.Ground, FontWeight.Bold)) }
            }
            Column(Modifier.weight(1f).padding(vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tag.isNotBlank()) {
                        HudTag(tag, tagTint)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(title, style = Hud.words(16.sp, Hud.Text, FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val line = listOf(meta, where).filter { it.isNotBlank() }.joinToString(" · ")
                if (line.isNotBlank()) Text(line, style = Hud.words(13.sp, Hud.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (steps.isNotEmpty()) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Progress(handled.toFloat() / steps.size, Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        Text("$handled/${steps.size}", style = Hud.mono(11.sp, if (allDone) Hud.Orange else Hud.Muted, 1.sp))
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(if (open) "▴" else "▾", style = Hud.words(14.sp, Hud.Faint))
        }
        if (open) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                HudRule()
                steps.forEach { s -> StepRow(s, onTap = { actions.onStep(s) }) }
                val current = steps.firstOrNull { it.current && !it.done && !it.skipped }
                if (current != null) {
                    val seconds = timedSeconds(current.target)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CardButton("Done: ${current.text}", strong = true, modifier = Modifier.weight(1f, fill = false)) { actions.onStep(current) }
                        actions.onSkipStep?.let { skip -> CardButton("Skip step", strong = false) { skip(current) } }
                        if (seconds != null) StepTimer(seconds, key = current.index)
                    }
                }
                actions.onAddStep?.let { add -> AddStep(add) }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CardButton("Done", strong = true) { actions.onDone() }
                    actions.onTomorrow?.let { CardButton("Tomorrow", strong = false, onClick = it) }
                    actions.onSkip?.let { CardButton("Skip", strong = false, onClick = it) }
                    CardButton("Edit", strong = false) { actions.onOpen() }
                }
            }
        }
    }
}

/** A thin bar: orange for what is handled. */
@Composable
private fun Progress(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.height(3.dp).clip(RoundedCornerShape(2.dp)).background(Hud.Line)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(3.dp).background(Hud.Orange))
    }
}

/** One step: a small box (struck through when done, "skipped" when skipped), the words, its target on the right. */
@Composable
private fun StepRow(s: TaskStep, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { onTap() }, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(16.dp).clip(RoundedCornerShape(2.dp))
                .then(if (s.done) Modifier.background(Hud.Orange) else Modifier.border(1.dp, if (s.current) Hud.Orange else Hud.Line2, RoundedCornerShape(2.dp))),
        )
        Spacer(Modifier.width(12.dp))
        val tint = when {
            s.done || s.skipped -> Hud.Faint
            s.current -> Hud.Text
            else -> Hud.Muted
        }
        Text(
            s.text,
            style = Hud.words(15.sp, tint, if (s.current) FontWeight.Medium else FontWeight.Normal).copy(textDecoration = if (s.done) TextDecoration.LineThrough else null),
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val right = if (s.skipped) "skipped" else s.target
        if (right.isNotBlank()) Text(right, style = Hud.mono(11.sp, if (s.current) Hud.Violet else Hud.Faint, 1.sp))
    }
}

/** "Add a step": a line that keeps focus for the next one. */
@Composable
private fun AddStep(onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val send = { if (text.isNotBlank()) { onAdd(text.trim()); text = "" } }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("+", style = Hud.words(18.sp, Hud.Orange), modifier = Modifier.width(28.dp))
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Text("Add a step", style = Hud.words(15.sp, Hud.Faint))
            BasicTextField(
                value = text,
                onValueChange = { text = it.take(80) },
                singleLine = true,
                textStyle = Hud.words(15.sp, Hud.Text),
                cursorBrush = SolidColor(Hud.Orange),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { send() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (text.isNotBlank()) CardButton("Add", strong = true) { send() }
    }
}

/** "3 × 45 s", "60 s", "2 min": the seconds a timed step runs; null when it is counted in reps. */
fun timedSeconds(target: String): Int? {
    val m = Regex("""(\d+)\s*(s|sec|secs|min|mins)\b""", RegexOption.IGNORE_CASE).find(target) ?: return null
    val n = m.groupValues[1].toInt()
    return if (m.groupValues[2].lowercase().startsWith("m")) n * 60 else n
}

/** A countdown for the step he is on: tap to start, tap again to stop. Lives on the screen only. */
@Composable
private fun StepTimer(seconds: Int, key: Int) {
    var left by remember(key) { mutableIntStateOf(seconds) }
    var running by remember(key) { mutableStateOf(false) }
    LaunchedEffect(running, key) {
        while (running && left > 0) {
            kotlinx.coroutines.delay(1_000)
            left -= 1
        }
        if (left == 0) running = false
    }
    val label = if (left == 0) "Time" else "%d:%02d".format(left / 60, left % 60)
    CardButton(if (running) "■ $label" else "▶ $label", strong = running) {
        if (left == 0) left = seconds
        running = !running
    }
}

@Composable
private fun CardButton(text: String, strong: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(4.dp))
            .then(if (strong) Modifier.background(Hud.Orange.copy(alpha = 0.16f)).border(1.dp, Hud.Orange.copy(alpha = 0.6f), RoundedCornerShape(4.dp)) else Modifier.border(1.dp, Hud.Line2, RoundedCornerShape(4.dp)))
            .clickable { onClick() }.padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Hud.words(14.sp, if (strong) Hud.Text else Hud.Muted, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis) }
}
