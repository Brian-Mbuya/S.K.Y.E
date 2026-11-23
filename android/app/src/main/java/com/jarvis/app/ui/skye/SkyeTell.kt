package com.jarvis.app.ui.skye

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxWidth as fill
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.launcher.TellLine
import com.jarvis.app.ui.HomeUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * TELL SKYE (canvas "Tell Skye"): one line for a change in his plans, read on the phone as he types. Before anything is
 * saved, "SKYE WILL" says what it understood; CONFIRM does it. Alarms go into his Clock app, events into his calendar,
 * questions get an answer here. Nothing is uploaded to read the line.
 */
@Composable
fun SkyeTell(state: HomeUiState, capture: CaptureViewModel, onClose: () -> Unit, insets: PageInsets) {
    val t = T
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val told by capture.state.collectAsState()
    val focus = remember { FocusRequester() }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        capture.warm()
        runCatching { focus.requestFocus() }
    }
    val preview by produceState<TellLine?>(null, told.text, told.parse) {
        value = withContext(Dispatchers.Default) { runCatching { TellLine.of(told.text, told.parse, false) }.getOrNull() }
    }
    fun send() {
        if (told.text.isBlank()) return
        said = told.text.trim()
        keyboard?.hide()
        capture.commit(context)
    }
    PageColumn(insets, gap = 14.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("TELL SKYE", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)))
                Text("A change in plans? Say it once. Skye shows you what it will do first.", style = words(14f, t.sub, lineHeight = 1.35f))
            }
            IconBox(SkyeIcons.Close, "Close and go home", onClose, iconSize = 18.dp)
        }
        Panel(edge = t.tipEdge) {
            Row(Modifier.fill().height(52.dp).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    if (told.text.isEmpty()) Text("e.g. class moved to 2pm", style = words(16f, t.sub))
                    BasicTextField(
                        value = told.text,
                        onValueChange = { capture.onTextChange(it); said = null },
                        textStyle = words(16f, t.text),
                        cursorBrush = SolidColor(t.skye),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        modifier = Modifier.fill().focusRequester(focus).semantics { contentDescription = "Tell Skye about a change" },
                    )
                }
                Box(Modifier.size(44.dp).clip(cut(8.dp)).background(t.skye).clickable(role = Role.Button) { send() }.semantics { contentDescription = "Send" }, contentAlignment = Alignment.Center) {
                    Image(SkyeIcons.Arrow, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(t.onSkye))
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val p = preview
            when {
                told.text.isNotBlank() && p != null -> {
                    TipPanel(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Kicker("SKYE WILL", t.skyeText)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.padding(top = 7.dp).size(6.dp).background(t.skye))
                                Text(willSay(p), style = words(15f, t.text, lineHeight = 1.4f))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SkyeButton("Confirm", { send() }, height = 46.dp)
                                QuietButton("Not now", { capture.onTextChange("") })
                            }
                        }
                    }
                }
                told.asked != null -> {
                    You(told.asked!!)
                    Panel {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Kicker(if (told.thinking) "SKYE · WORKING IT OUT" else "SKYE", t.skyeText)
                            Text(told.answer ?: "…", style = words(15f, t.text, lineHeight = 1.45f))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (told.confirmToken != null) SkyeButton("Yes, do it", { capture.confirm() })
                                if (told.undo != null) SkyeButton("Undo", { capture.confirm() })
                                QuietButton("Close", { capture.dismissAnswer(); said = null })
                            }
                        }
                    }
                }
                told.saved != null -> {
                    said?.let { You(it) }
                    Panel {
                        Row(Modifier.fill().heightIn(min = 54.dp).padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Image(SkyeIcons.Check, null, Modifier.size(20.dp), colorFilter = ColorFilter.tint(t.accentText))
                            Text(told.saved!!, style = words(15f, t.text, FontWeight.SemiBold, 1.35f), modifier = Modifier.weight(1f))
                        }
                    }
                    LinkText("Tell Skye something else", { capture.savedShown(); said = null; runCatching { focus.requestFocus() } }, size = 15f)
                }
                else -> {
                    Kicker("TRY ONE")
                    tries(state).forEach { line ->
                        Panel(onClick = { capture.onTextChange(line); said = null }) {
                            Row(Modifier.fill().heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(Modifier.size(7.dp).background(t.c1))
                                Text("“$line”", style = words(15f, t.text), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("›", style = words(15f, t.sub))
                            }
                        }
                    }
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(SkyeIcons.Camera, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(t.sub))
                        Text("You can also share a screenshot or a message to Skye from any app — a timetable, a poster, a class announcement. Skye reads it on this phone and asks before saving anything.", style = words(13f, t.sub, lineHeight = 1.45f))
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(SkyeIcons.Lock, null, Modifier.size(14.dp), colorFilter = ColorFilter.tint(t.sub))
            Text("Understood on this phone. Alarms go to your Clock app, events to your calendar.", style = words(13f, t.sub))
        }
    }
}

@Composable
private fun You(line: String) {
    val t = T
    Row(Modifier.fill()) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.widthIn(max = 300.dp).clip(cut(8.dp)).background(if (t.dark) t.c1 else t.accent).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(line, style = words(15f, if (t.dark) t.onAccent else t.onAccent))
        }
    }
}

/** What Enter will do, as Skye says it. */
private fun willSay(p: TellLine): String {
    val d = p.detail
    return when (p.kind) {
        "ALARM" -> "Set an alarm in your Clock app · $d"
        "ALARMS" -> "Open your Clock app's alarms"
        "REMINDER" -> if (d.contains("“Wake up”")) "Set an alarm in your Clock app · " + d.substringBefore(" · “Wake up”") else "Remind you · $d"
        "TASK" -> "Add a task · $d"
        "DEADLINE" -> "Add a deadline · $d"
        "EVENT" -> "Add to your calendar · $d"
        "MOVE" -> "Move $d"
        "DELETE", "DELETE REMINDER", "REMOVE" -> "Delete $d"
        "SKIP CLASS", "SKIP CLASSES" -> "Mark ${p.kind.lowercase().removePrefix("skip ")} as skipped · $d"
        "TIMER" -> "Start a timer in your Clock app · $d"
        "ASK" -> "Answer: $d"
        "LOOK UP" -> d
        "I'M HERE", "ON MY WAY" -> "Note you're ${if (p.kind == "ON MY WAY") "on your way to" else "at"} $d"
        else -> p.kind.lowercase().replaceFirstChar { it.uppercase() } + " · " + d
    }
}

/** Three lines to try, from his own day where it gives one. */
private fun tries(state: HomeUiState): List<String> {
    val cls = state.today.firstOrNull { it.classUnit != null && it.at != null }
    return listOfNotNull(
        cls?.at?.plusHours(1)?.let { at -> "${cls.classUnit} moved to " + at.format(java.time.format.DateTimeFormatter.ofPattern("h:mma", java.util.Locale.ENGLISH)).lowercase() },
        "Wake me at 6:30 tomorrow",
        "Remind me to buy airtime at 5pm",
        if (cls == null) "Not going to class tomorrow" else null,
    ).take(3)
}
