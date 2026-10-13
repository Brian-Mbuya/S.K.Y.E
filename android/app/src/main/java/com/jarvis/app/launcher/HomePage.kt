package com.jarvis.app.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.ui.Alert
import com.jarvis.app.ui.AlertRow
import com.jarvis.app.ui.Core
import com.jarvis.app.ui.HomeUiState
import com.jarvis.app.ui.HunchLine
import com.jarvis.app.ui.JarvisIcons
import com.jarvis.app.ui.NeedsYouLine
import com.jarvis.app.ui.SystemItem
import com.jarvis.app.ui.linkState
import com.jarvis.app.ui.needs
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.editKind
import com.jarvis.app.ui.theme.JarvisType

/**
 * HOME, where the Home button lands (v8, 2026-09-25): his wallpaper, and on it
 * only what a glance needs —
 *  - the time and the day, large (the time opens his alarms, the day his calendar);
 *  - the ring around the one thing, its answers when it speaks — a tap on it is
 *    the whole day, on the JARVIS page;
 *  - one line: what waits on him if anything does, else what Jarvis noticed;
 *  - FOR NOW: the apps he opens at this hour, on this kind of day, here.
 * The dock and the search sit under it, owned by the launcher, on both pages.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomePage(
    state: HomeUiState,
    systems: List<SystemItem>,
    suggestions: List<AppEntry>,
    actions: AppActions,
    onAnswer: (InterventionAction) -> Unit,
    /** To the JARVIS page — with NEEDS YOU open when that is what he tapped. */
    onJarvis: (needs: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    /** A hold on the ring: where things stand, said out loud. */
    onSpeak: () -> Unit = {},
    /** An answer to a pressing change shown open under the ring (Accept / Ignore), or its ✕. */
    onAlert: (Alert, InterventionAction) -> Unit = { _, _ -> },
    onDismissAlert: (Alert) -> Unit = {},
    /** The first suggested use of his free time: take it, or not today. */
    onTake: (com.jarvis.app.ui.Row) -> Unit = {},
    onSkip: (com.jarvis.app.ui.Row) -> Unit = {},
    /** What Skye asks (Questions): his answer, or "later". */
    onAnswerQuestion: (String, List<String>) -> Unit = { _, _ -> },
    onLaterQuestion: (String) -> Unit = {},
    /** The next thing, opened to edit with a tap (2026-10-13: "why can't i just tap on the task and modify"). */
    onEditRow: (com.jarvis.app.ui.Row) -> Unit = {},
) {
    val context = LocalContext.current
    val waiting = needs(state, systems)
    BoxWithConstraints(modifier.fillMaxSize()) {
        // The ring takes the room there is: a third of the page, never more than on the JARVIS page.
        val ring = (maxHeight * 0.36f).coerceIn(156.dp, 236.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            Glance(state, onOpenSettings, onClock = { HomeSystem.openClock(context) }, onDate = { HomeSystem.openCalendar(context) })
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.fillMaxWidth()
                    // A soft dark behind the ring, so it reads on any wallpaper: a disc that fades to
                    // nothing at its own edge, centred on the ring — never a box with corners.
                    .drawBehind {
                        val middle = Offset(size.width / 2f, 16.dp.toPx() + ring.toPx() / 2f)
                        val radius = size.width * 0.62f
                        drawCircle(
                            Brush.radialGradient(
                                0f to JarvisColors.Background.copy(alpha = 0.68f),
                                0.55f to JarvisColors.Background.copy(alpha = 0.4f),
                                1f to Color.Transparent,
                                center = middle,
                                radius = radius,
                            ),
                            radius = radius,
                            center = middle,
                        )
                    }
                    .combinedClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onLongClick = onSpeak, onClick = { onJarvis(false) }),
            ) {
                Core(state.nextUp, state.ring, state.readLine, onAnswer, ringSize = ring)
            }
            // What is next, when it is his to change (a task, a reminder, a movable block): EDIT opens it, no typing.
            val nextRow = state.nextUp?.let { n -> (state.today + state.tomorrow).firstOrNull { it.title == n.title && it.editKind() != null } }
            nextRow?.let { row ->
                Text(
                    "EDIT ›",
                    fontSize = 11.sp,
                    fontFamily = JarvisType.Data,
                    letterSpacing = 2.sp,
                    color = JarvisColors.Accent,
                    modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onEditRow(row) }.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            // A change he must act on soon is not a count behind NEEDS YOU: it is here, open, with
            // its answers (2026-09-25: an urgent change surfaced only inside HEARD and the fold).
            waiting.pressing.firstOrNull()?.let { alert -> AlertRow(alert, onAnswer = { onAlert(alert, it) }) { onDismissAlert(alert) } }
            // One line under it: what waits on him first — it needs him — else what Jarvis noticed.
            when {
                waiting.count > 0 -> NeedsYouLine(waiting.count, open = false, what = waiting.summary, onWallpaper = true) { onJarvis(true) }
                waiting.hunches.isNotEmpty() -> {
                    Spacer(Modifier.height(12.dp))
                    HunchLine(waiting.hunches.first(), open = false, more = waiting.hunches.size - 1, onWallpaper = true) { onJarvis(false) }
                }
            }
            // What Skye needs to know, one question, answered with a tap (2026-10-13).
            state.question?.let { q -> key(q.id) { QuestionCard(q, onAnswer = { onAnswerQuestion(q.id, it) }, onLater = { onLaterQuestion(q.id) }) } }
            // What his free time could be (2026-10-08): the first suggestion, a tap to take it.
            state.suggestions.firstOrNull()?.let { s -> SuggestionCard(state.freeLine, s, onTake = { onTake(s) }, onSkip = { onSkip(s) }) }
            // The coursework he is carrying, one line, until it is handed in (2026-09-29).
            if (state.courseworkLine.isNotBlank()) CourseworkLine(state.courseworkLine) { onJarvis(false) }
            Spacer(Modifier.weight(1f))
            ForNow(suggestions, actions)
        }
    }
}

/**
 * The top of HOME: the time, large, in the data face; the day and where he is
 * under it; at the edge, heart, power, the Dell link and the gear — the same
 * readouts as the JARVIS page's rail.
 */
@Composable
private fun Glance(state: HomeUiState, onOpenSettings: () -> Unit, onClock: () -> Unit, onDate: () -> Unit) {
    val (link, linkTint) = linkState(state)
    val quiet = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.clock.ifBlank { "--:--" },
                style = TextStyle(fontSize = 60.sp, lineHeight = 64.sp, fontFamily = JarvisType.Data, color = JarvisColors.Text, shadow = LauncherText.shadow),
                maxLines = 1,
                modifier = Modifier.clickable(interactionSource = quiet, indication = null) { onClock() },
            )
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    state.watchHr?.let { Readout("♥$it", JarvisColors.TextMuted) }
                    state.battery?.let { b ->
                        Readout("${b.pct}%${if (b.charging) "+" else ""}", if (b.charging) JarvisColors.Ok else if (b.pct <= 20) JarvisColors.Danger else JarvisColors.TextMuted)
                    }
                    Box(Modifier.size(6.dp).clip(CircleShape).background(linkTint))
                    Spacer(Modifier.width(5.dp))
                    Text(link, style = TextStyle(fontSize = 10.sp, fontFamily = JarvisType.Data, letterSpacing = 1.sp, color = linkTint, shadow = LauncherText.shadow))
                }
                Box(Modifier.size(40.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
                    Icon(JarvisIcons.Settings, contentDescription = "Settings", tint = JarvisColors.Text.copy(alpha = 0.75f), modifier = Modifier.size(19.dp))
                }
            }
        }
        if (state.kicker.isNotBlank()) {
            Text(
                state.kicker.uppercase(),
                style = TextStyle(fontSize = 11.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Text.copy(alpha = 0.82f), shadow = LauncherText.shadow),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, start = 3.dp).clickable(interactionSource = quiet, indication = null) { onDate() },
            )
        }
        // The readings, one line at the edge (2026-10-08): weather, rain, steps, money, last night.
        if (state.telemetry.isNotBlank()) {
            Text(
                state.telemetry,
                style = TextStyle(fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.2.sp, color = JarvisColors.Accent.copy(alpha = 0.85f), shadow = LauncherText.shadow),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp, start = 3.dp),
            )
        }
    }
}

/** "FREE TILL 17:40 → Revise COSC 464 · library 12:15": one use for the free time, in the body's teal; tap takes it, hold skips it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SuggestionCard(free: String, s: com.jarvis.app.ui.Row, onTake: () -> Unit, onSkip: () -> Unit) {
    val tint = com.jarvis.app.ui.PageTint.Body
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 10.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(JarvisColors.Background.copy(alpha = 0.62f))
            .combinedClickable(onClick = onTake, onLongClick = onSkip)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(8.dp))
            Text(listOf(free.uppercase(), "SUGGESTED").filter { it.isNotBlank() }.joinToString(" · "), style = TextStyle(fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = tint, shadow = LauncherText.shadow), modifier = Modifier.weight(1f))
            Text("TAKE ›", style = TextStyle(fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = tint))
        }
        Text("${s.time}  ${s.title}", style = TextStyle(fontSize = 17.sp, fontFamily = JarvisType.Words, color = JarvisColors.Text, shadow = LauncherText.shadow), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (s.meta.isNotBlank()) Text(s.meta, style = TextStyle(fontSize = 12.sp, fontFamily = JarvisType.Words, color = JarvisColors.TextMuted, shadow = LauncherText.shadow), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Skye's question (Questions): the ask, why it asks, and the answers as chips. One answer for a single choice; for
 * several, tap to pick and "Done". "Later" brings it back tomorrow.
 */
@Composable
private fun QuestionCard(q: com.jarvis.app.brain.Questions.Question, onAnswer: (List<String>) -> Unit, onLater: () -> Unit) {
    val tint = JarvisColors.Accent
    var picked by androidx.compose.runtime.remember(q.id) { androidx.compose.runtime.mutableStateOf(listOf<String>()) }
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 10.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(JarvisColors.Background.copy(alpha = 0.72f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(8.dp))
            Text("SKYE ASKS", style = TextStyle(fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = tint, shadow = LauncherText.shadow), modifier = Modifier.weight(1f))
            Text("LATER", style = TextStyle(fontSize = 10.5.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.TextMuted), modifier = Modifier.clickable { onLater() }.padding(4.dp))
        }
        Text(q.ask, style = TextStyle(fontSize = 16.sp, fontFamily = JarvisType.Words, color = JarvisColors.Text, shadow = LauncherText.shadow), modifier = Modifier.padding(top = 4.dp))
        Text(q.why, style = TextStyle(fontSize = 12.sp, fontFamily = JarvisType.Words, color = JarvisColors.TextMuted, shadow = LauncherText.shadow))
        val many = q.kind == com.jarvis.app.brain.Questions.Kind.MANY
        val options = if (many) q.options + "Done" else q.options
        options.chunked(3).forEach { row ->
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                row.forEach { option ->
                    val on = option in picked
                    val done = many && option == "Done"
                    Text(
                        option,
                        style = TextStyle(fontSize = 13.sp, fontFamily = JarvisType.Words, color = if (on || done) JarvisColors.Background else JarvisColors.Text),
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                            .background(if (on) tint else if (done) JarvisColors.Text.copy(alpha = if (picked.isEmpty()) 0.35f else 0.9f) else JarvisColors.Surface)
                            .clickable {
                                when {
                                    !many -> onAnswer(listOf(option))
                                    done -> if (picked.isNotEmpty()) onAnswer(picked)
                                    // "None" stands alone; otherwise up to the question's limit.
                                    option == com.jarvis.app.brain.Questions.NONE -> picked = listOf(option)
                                    on -> picked = picked - option
                                    else -> picked = (picked - com.jarvis.app.brain.Questions.NONE + option).takeLast(q.max)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

/** "2 CATS OPEN · COSC 435 · COSC 434": the work he is carrying, on his wallpaper; a tap opens it. */
@Composable
private fun CourseworkLine(line: String, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clickable { onOpen() }.padding(vertical = 8.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(JarvisColors.Accent))
        Spacer(Modifier.width(10.dp))
        Text(
            line,
            style = TextStyle(fontSize = 12.sp, fontFamily = JarvisType.Data, letterSpacing = 1.5.sp, color = JarvisColors.Text.copy(alpha = 0.9f), shadow = LauncherText.shadow),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Readout(text: String, tint: Color) {
    Text(text, style = TextStyle(fontSize = 11.sp, fontFamily = JarvisType.Data, color = tint, shadow = LauncherText.shadow), modifier = Modifier.padding(end = 9.dp))
}

/** FOR NOW: the row of apps for this moment ([Suggestions]); nothing to suggest, no row. */
@Composable
private fun ForNow(apps: List<AppEntry>, actions: AppActions) {
    if (apps.isEmpty()) return
    val shown = apps.take(Suggestions.SIZE)
    Column(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("FOR NOW", style = LauncherText.section)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.Text.copy(alpha = 0.16f)))
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            shown.forEach { app -> key(app.key) { AppCell(app, actions, Modifier.weight(1f), iconSize = 48.dp, onWallpaper = true) } }
            repeat(Suggestions.SIZE - shown.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
