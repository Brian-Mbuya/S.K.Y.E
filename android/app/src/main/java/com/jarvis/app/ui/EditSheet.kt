package com.jarvis.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisType
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle as DayStyle
import java.util.Locale

/** What a row on his day is, for the edit sheet (2026-10-09). */
enum class EditKind { REMINDER, BLOCK, TASK }

/** The blocks of the plan that can be moved by hand: the flexible ones. Sleep, wake and classes are not. */
private val MOVABLE = listOf("revision", "gym", "chore:", "habit:", "pick:")

private val SKIP_REASONS = listOf("forgot", "busy", "too tired", "already done", "couldn't", "didn't want to")

/** The plan block's key, from a row's id ("ROUTINE:<key>:<epoch>"). */
fun Row.blockKey(): String? = id.takeIf { it.startsWith("ROUTINE:") }?.removePrefix("ROUTINE:")?.substringBeforeLast(':')

/** Whether this row can be edited, and how — null for a class, a suggestion, a maybe, coursework. */
fun Row.editKind(): EditKind? =
    when {
        id.startsWith("suggest:") || tentative || coursework || classId != null -> null
        reminderId != null -> EditKind.REMINDER
        taskId != null || (!fixed && !routine) -> EditKind.TASK
        routine && blockKey()?.let { k -> MOVABLE.any { k == it || k.startsWith(it) } } == true -> EditKind.BLOCK
        else -> null
    }

/** What the sheet can do; the launcher wires each to the view model. */
class EditActions(
    val saveReminder: (Row, String, LocalDate, LocalTime) -> Unit = { _, _, _, _ -> },
    val deleteReminder: (Row) -> Unit = {},
    val moveBlock: (Row, LocalTime) -> Unit = { _, _ -> },
    val notToday: (Row) -> Unit = {},
    val done: (Row) -> Unit = {},
    val notDoing: (Row, String) -> Unit = { _, _ -> },
    val remindAt: (Row, LocalTime) -> Unit = { _, _ -> },
    val deleteTask: (Row) -> Unit = {},
    /** "Not a task" (roadmap M1): deleted, and the reading of the message that made it kept as wrong. */
    val notATask: (Row) -> Unit = {},
    /** Whether a message made this task (only then is "Not a task" offered). */
    val fromMessage: (Row) -> Boolean = { false },
    /** A task's checklist ([com.jarvis.app.capture.Checklists]): its items, a tick, a new item. */
    val checklist: (Row) -> List<com.jarvis.app.capture.Checklists.Item> = { emptyList() },
    val tickItem: (Row, Int) -> Unit = { _, _ -> },
    val addItem: (Row, String) -> Unit = { _, _ -> },
    /** A task saved as he edited it: name, day (null: no date), time (null: any time that day), notes. */
    val saveTask: (Row, String, LocalDate?, LocalTime?, String) -> Unit = { _, _, _, _, _ -> },
    /** When the task is due, epoch ms, if it has a date; and its notes. */
    val taskDue: (Row) -> Long? = { null },
    val taskNotes: (Row) -> String = { "" },
    /** Where a task happens ([com.jarvis.app.brain.TaskWhere]): read, and set from its sheet. */
    val taskWhere: (Row) -> com.jarvis.app.brain.TaskWhere.Where = { com.jarvis.app.brain.TaskWhere.Where.ANYWHERE },
    val setTaskWhere: (Row, com.jarvis.app.brain.TaskWhere.Where) -> Unit = { _, _ -> },
)

/**
 * One thing on his day, opened (2026-10-09, Brian: "it's set in stone, can't be changed, can't be edited
 * … click them and set the time you want"): a reminder renamed and moved to another day and time in one
 * go; a plan block moved by hand or taken off today; a task renamed, dated, noted, ticked, done, dropped,
 * timed or deleted — all with a tap, no typing in the bar (2026-10-13).
 */
@Composable
fun EditSheet(row: Row, kind: EditKind, actions: EditActions, onClose: () -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now()
    var title by remember(row.id) { mutableStateOf(row.title) }
    var day by remember(row.id) { mutableStateOf(row.at?.toLocalDate() ?: today) }
    var why by remember(row.id) { mutableStateOf(false) }
    var time by remember(row.id) { mutableStateOf(row.at?.toLocalTime()?.withSecond(0)?.withNano(0) ?: LocalTime.now().plusHours(1).withMinute(0)) }
    // A task's own day and time, from when it is due (none: no date), and its notes.
    val due = remember(row.id) { if (kind == EditKind.TASK) actions.taskDue(row)?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()) } else null }
    var taskDay by remember(row.id) { mutableStateOf(due?.toLocalDate()) }
    var taskTime by remember(row.id) { mutableStateOf(due?.toLocalTime()?.withSecond(0)?.withNano(0)?.takeIf { it != LocalTime.of(9, 0) }) }
    var notes by remember(row.id) { mutableStateOf(if (kind == EditKind.TASK) actions.taskNotes(row) else "") }
    fun pickTime(then: (LocalTime) -> Unit) {
        android.app.TimePickerDialog(context, { _, h, m -> then(LocalTime.of(h, m)) }, time.hour, time.minute, true).show()
    }
    fun dayLabel(d: LocalDate) =
        when (d) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> d.dayOfWeek.getDisplayName(DayStyle.SHORT, Locale.ENGLISH) + " ${d.dayOfMonth}"
        }
    val label = when (kind) { EditKind.REMINDER -> "REMINDER"; EditKind.BLOCK -> "IN YOUR PLAN"; EditKind.TASK -> "TASK" }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = JarvisColors.Surface2,
        titleContentColor = JarvisColors.Text,
        textContentColor = JarvisColors.TextMuted,
        shape = RoundedCornerShape(6.dp),
        title = {
            Column {
                Text(label, fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 2.sp, color = JarvisColors.Accent)
                Spacer(Modifier.height(4.dp))
                Text(row.title, fontSize = 18.sp, maxLines = 2)
            }
        },
        text = {
            Column {
                when (kind) {
                    EditKind.REMINDER -> {
                        BasicTextField(
                            value = title,
                            onValueChange = { title = it },
                            singleLine = true,
                            textStyle = TextStyle(color = JarvisColors.Text, fontSize = 15.sp, fontFamily = JarvisType.Words),
                            cursorBrush = SolidColor(JarvisColors.Accent),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetChip("Today", on = day == today) { day = today }
                            SheetChip("Tomorrow", on = day == today.plusDays(1)) { day = today.plusDays(1) }
                            SheetChip(if (day.isAfter(today.plusDays(1))) dayLabel(day) else "Date…", on = day.isAfter(today.plusDays(1))) {
                                android.app.DatePickerDialog(context, { _, y, m, d -> day = LocalDate.of(y, m + 1, d) }, day.year, day.monthValue - 1, day.dayOfMonth)
                                    .apply { datePicker.minDate = System.currentTimeMillis() - 86_400_000L }
                                    .show()
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetChip("⏱ %02d:%02d".format(time.hour, time.minute), on = true) { pickTime { time = it } }
                            listOf(15L, 60L).forEach { m -> SheetChip("+${if (m < 60) "$m min" else "1 h"}") { time = time.plusMinutes(m) } }
                        }
                    }
                    EditKind.BLOCK -> {
                        Text(listOfNotNull(row.time.takeIf { it.isNotBlank() }, row.meta.takeIf { it.isNotBlank() }).joinToString(" · "), fontSize = 13.sp)
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetChip("Move to…", on = true) { pickTime { t -> actions.moveBlock(row, t); onClose() } }
                            SheetChip("+30 min") { actions.moveBlock(row, time.plusMinutes(30)); onClose() }
                            SheetChip("+1 h") { actions.moveBlock(row, time.plusHours(1)); onClose() }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row { SheetChip("Not today") { actions.notToday(row); onClose() } }
                    }
                    EditKind.TASK -> {
                        // Where it came from, when Skye made it from a message (2026-10-27, Brian: "show me where it came
                        // from when I click the task"): the chat, who, when, and their words.
                        row.origin?.let { o ->
                            Text("FROM A MESSAGE", fontSize = 10.sp, letterSpacing = 1.5.sp, fontFamily = JarvisType.Data, color = JarvisColors.TextFaint)
                            Text(o, fontSize = 13.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                        }
                        // Edited however he wants (2026-10-13, Brian: "why can't i just tap on the task and modify or edit
                        // however i want"): its name, its day and time or none, its notes; Save keeps them.
                        BasicTextField(
                            value = title,
                            onValueChange = { title = it },
                            singleLine = true,
                            textStyle = TextStyle(color = JarvisColors.Text, fontSize = 15.sp, fontFamily = JarvisType.Words),
                            cursorBrush = SolidColor(JarvisColors.Accent),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetChip("No date", on = taskDay == null) { taskDay = null }
                            SheetChip("Today", on = taskDay == today) { taskDay = today }
                            SheetChip("Tomorrow", on = taskDay == today.plusDays(1)) { taskDay = today.plusDays(1) }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val later = taskDay?.isAfter(today.plusDays(1)) == true
                            SheetChip(if (later) dayLabel(taskDay!!) else "Date…", on = later) {
                                val d = taskDay ?: today
                                android.app.DatePickerDialog(context, { _, y, m, dd -> taskDay = LocalDate.of(y, m + 1, dd) }, d.year, d.monthValue - 1, d.dayOfMonth)
                                    .apply { datePicker.minDate = System.currentTimeMillis() - 86_400_000L }
                                    .show()
                            }
                            if (taskDay != null) {
                                SheetChip(taskTime?.let { "⏱ %02d:%02d".format(it.hour, it.minute) } ?: "⏱ Any time", on = taskTime != null) {
                                    android.app.TimePickerDialog(context, { _, h, m -> taskTime = LocalTime.of(h, m) }, (taskTime ?: time).hour, (taskTime ?: time).minute, true).show()
                                }
                                if (taskTime != null) SheetChip("✕") { taskTime = null }
                            }
                        }
                        // Where it happens (2026-10-14: "not every task happens at campus … context matters").
                        var where by remember(row.id) { mutableStateOf(actions.taskWhere(row)) }
                        Spacer(Modifier.height(6.dp))
                        com.jarvis.app.brain.TaskWhere.Where.entries.chunked(3).forEach { chunk ->
                            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                chunk.forEach { w ->
                                    SheetChip(w.label, on = where == w) {
                                        where = w
                                        actions.setTaskWhere(row, w)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        BasicTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            textStyle = TextStyle(color = JarvisColors.Text, fontSize = 14.sp, fontFamily = JarvisType.Words),
                            cursorBrush = SolidColor(JarvisColors.Accent),
                            decorationBox = { inner -> if (notes.isEmpty()) Text("Notes", fontSize = 14.sp, color = JarvisColors.TextFaint); inner() },
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        // Its checklist (2026-10-13, "add a checklist option"): tap an item to tick it; add one below.
                        var items by remember(row.id) { mutableStateOf(actions.checklist(row)) }
                        var newItem by remember(row.id) { mutableStateOf("") }
                        items.forEachIndexed { i, item ->
                            Text(
                                (if (item.done) "☑  " else "☐  ") + item.text,
                                fontSize = 14.sp,
                                color = if (item.done) JarvisColors.TextMuted else JarvisColors.Text,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    actions.tickItem(row, i)
                                    items = actions.checklist(row)
                                }.padding(vertical = 6.dp),
                            )
                        }
                        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            BasicTextField(
                                value = newItem,
                                onValueChange = { newItem = it },
                                singleLine = true,
                                textStyle = TextStyle(color = JarvisColors.Text, fontSize = 14.sp, fontFamily = JarvisType.Words),
                                cursorBrush = SolidColor(JarvisColors.Accent),
                                decorationBox = { inner -> if (newItem.isEmpty()) Text(if (items.isEmpty()) "Add a checklist item" else "Add an item", fontSize = 14.sp, color = JarvisColors.TextFaint); inner() },
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(4.dp)).border(1.dp, JarvisColors.Hairline, RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            SheetChip("Add") {
                                if (newItem.isNotBlank()) {
                                    actions.addItem(row, newItem)
                                    newItem = ""
                                    items = actions.checklist(row)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetChip("Done ✓", on = true) { actions.done(row); onClose() }
                            SheetChip("Remind me at…") { pickTime { t -> actions.remindAt(row, t); onClose() } }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SheetChip("Not doing it", on = why) { why = !why }
                            SheetChip("Delete", danger = true) { actions.deleteTask(row); onClose() }
                            if (actions.fromMessage(row)) SheetChip("Not a task", danger = true) { actions.notATask(row); onClose() }
                        }
                        // Why, kept and not judged: the reasons teach the plan.
                        if (why) {
                            Spacer(Modifier.height(8.dp))
                            SKIP_REASONS.chunked(3).forEach { three ->
                                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    three.forEach { reason -> SheetChip(reason) { actions.notDoing(row, reason); onClose() } }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (kind == EditKind.REMINDER) {
                TextButton(onClick = { actions.saveReminder(row, title, day, time); onClose() }) { Text("Save", color = JarvisColors.Accent) }
            }
            if (kind == EditKind.TASK) {
                TextButton(onClick = { actions.saveTask(row, title, taskDay, taskTime, notes); onClose() }) { Text("Save", color = JarvisColors.Accent) }
            }
        },
        dismissButton = {
            Row {
                if (kind == EditKind.REMINDER) TextButton(onClick = { actions.deleteReminder(row); onClose() }) { Text("Delete", color = JarvisColors.Danger) }
                TextButton(onClick = onClose) { Text("Close", color = JarvisColors.TextMuted) }
            }
        },
    )
}

@Composable
private fun SheetChip(text: String, on: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    val edge = when {
        danger -> JarvisColors.Danger
        on -> JarvisColors.Accent
        else -> JarvisColors.Hairline
    }
    Text(
        text,
        fontSize = 13.sp,
        color = if (danger) JarvisColors.Danger else JarvisColors.Text,
        modifier = Modifier.clip(RoundedCornerShape(3.dp)).border(1.dp, edge, RoundedCornerShape(3.dp)).clickable { onClick() }.padding(horizontal = 12.dp, vertical = 8.dp),
    )
}
