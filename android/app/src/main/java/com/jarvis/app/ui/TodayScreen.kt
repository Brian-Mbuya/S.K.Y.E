package com.jarvis.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.TaskDto
import com.jarvis.app.data.sync.ConnectionStatus
import com.jarvis.app.data.sync.Reachability
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.notifications.ReminderPermissions
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisSpacing
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/**
 * Today.
 *
 * One question, answered at a glance: what am I meant to be doing right now.
 * The core is the day — wake to sleep — with the current block in the middle,
 * and every block below carries the planner's own reason for being there.
 *
 * Nothing on this screen is written by a model. The reasons are arithmetic the
 * server already did, passed through untouched: the app must not reorder the
 * plan or supply a more persuasive rationale than the one the planner had.
 */
/**
 * @param onOpenSetup opens Setup at a step ("units", "timetable", "signals").
 */
@Composable
fun TodayScreen(
    onOpenVerify: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSetup: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val vm: TodayViewModel =
        viewModel(factory = viewModelFactory { initializer { TodayViewModel(app.container) } })
    val state by vm.state.collectAsState()

    var now by remember { mutableStateOf(ZonedDateTime.now()) }
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            vm.setNotificationsBlocked(!granted)
        }

    LaunchedEffect(Unit) {
        vm.load()
        while (true) {
            // Ten seconds, not thirty: the core shows a live countdown, and a
            // timer that jumps in half-minute steps looks broken.
            delay(10_000)
            now = ZonedDateTime.now()
            vm.reread(now)
        }
    }

    val live = state.blocks.firstOrNull { it.isLive(now) && it.isPlanned() }
    val next = state.blocks.firstOrNull { it.isPlanned() && it.start.isAfter(now) }

    // Today's own context. A block's Ask button narrows it to that block, so
    // "why this now?" needs no explanation of which "this".

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding =
                androidx.compose.foundation.layout.PaddingValues(
                    start = JarvisSpacing.Screen,
                    end = JarvisSpacing.Screen,
                    bottom = 28.dp,
                ),
        ) {
            item { StatusStrip(state.status) }

            // The wake meter: five things that make Jarvis useful, hidden once
            // they are all done. Tapping a step goes where it is done.
            if (state.wake.any { !it.done }) {
                item {
                    Spacer(Modifier.height(JarvisSpacing.Gap))
                    WakeMeter(state.wake) { step ->
                        when (step.key) {
                            "verify" -> onOpenVerify()
                            else -> onOpenSetup(step.key)
                        }
                    }
                }
            }
            state.brief?.let { brief -> item { BriefLine(brief) } }
            // Device-care alerts, dismissible; the dismissal is logged as a signal.
            val alerts = alertsFrom(state.log, state.dismissedAlerts)
            if (alerts.isNotEmpty()) {
                item { Spacer(Modifier.height(JarvisSpacing.Gap)) }
                items(alerts, key = { "alert-" + it.id }) { row ->
                    AlertCard(row) { vm.dismissAlert(row.id) }
                    Spacer(Modifier.height(JarvisSpacing.Gap))
                }
            }

            // A server older than the app is its own failure, not a network blip.
            if (state.serverMissing.isNotEmpty()) {
                item {
                    Notice(
                        text = ServerFeatures.describe(state.serverMissing),
                        action = null,
                        onAction = {},
                    )
                }
            }

            item { Core(live = live, next = next, now = now, reviewsDue = state.reviewsDue) }
            // The block on now (or next), its why, and the two buttons that
            // teach the planner. The ring above shows the same block.
            (live ?: next)?.let { block ->
                item {
                    NowActions(
                        title = block.title,
                        reasons = block.reasons,
                        live = live != null,
                        onDone = { vm.recordBlock(block.id, "completed", block.minutes) },
                        onNotNow = { vm.recordBlock(block.id, "skipped") },
                    )
                }
            }

            item {
                PrimaryAction(
                    building = state.building,
                    planLoaded = state.planLoaded,
                    hasPlan = state.blocks.isNotEmpty(),
                    onBuild = { vm.buildPlan() },
                )
            }

            state.semester?.let { semester -> item { SemesterBar(semester) } }

            // Reminders are asked for here, not at launch: there is now something
            // to be notified about, which is the only moment the request makes sense.
            if (
                state.nextClass != null &&
                    ReminderPermissions.needsRuntimeRequest() &&
                    !ReminderPermissions.canNotify(context)
            ) {
                item {
                    Notice(
                        text =
                            if (state.notificationsBlocked)
                                "Reminders are off. Jarvis still works — turn notifications on in " +
                                    "system settings whenever you want them."
                            else "Let Jarvis remind you ten minutes before each class?",
                        action = if (state.notificationsBlocked) null else "Turn on reminders",
                        onAction = {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                    )
                }
            }

            if (state.blocks.isNotEmpty()) {
                item { SectionLabel("Rest of today") }
                items(state.blocks, key = { it.id }) { block ->
                    BlockCard(
                        block = block,
                        now = now,
                        onDone = { vm.recordBlock(block.id, "completed", block.minutes) },
                        onSkip = { vm.recordBlock(block.id, "skipped") },
                    )
                    Spacer(Modifier.height(JarvisSpacing.Gap))
                }
            }

            if (state.todayClasses.isNotEmpty()) {
                item { SectionLabel("Classes") }
                items(state.todayClasses, key = { it.id }) { slot ->
                    ClassCard(
                        code = slot.courseCode,
                        title = slot.courseTitle,
                        start = slot.startTime,
                        end = slot.endTime,
                        venue = slot.venue,
                    )
                    Spacer(Modifier.height(JarvisSpacing.Gap))
                }
            }

            if (state.upcoming.isNotEmpty()) {
                item { SectionLabel("Due soon") }
                // Named `assessment`, not `item`: inside a LazyListScope a parameter
                // called `item` shadows the `item { }` builder, and the next person
                // to add a row here would get a baffling error.
                items(state.upcoming.take(4), key = { it.id }) { assessment ->
                    val days = daysUntil(assessment.assessmentDate, LocalDate.now(now.zone))
                    CompactRow(
                        label =
                            "${assessment.courseCode} · ${assessment.kind}" +
                                (assessment.title?.let { " · $it" } ?: ""),
                        meta =
                            when (days) {
                                0L -> "today"
                                1L -> "tomorrow"
                                else -> "in $days days"
                            },
                        trailing = if (days <= 7) "${days}d" else null,
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }

            if (state.remindersToday.isNotEmpty()) {
                val today = now.toLocalDate()
                item {
                    SectionLabel(
                        if (state.remindersToday.all {
                                java.time.Instant.ofEpochMilli(it.fireAt).atZone(now.zone).toLocalDate() == today
                            }
                        ) "Reminders today"
                        else "Reminders this week"
                    )
                }
                items(state.remindersToday, key = { "rem-" + it.id }) { reminder ->
                    val at = java.time.Instant.ofEpochMilli(reminder.fireAt).atZone(now.zone)
                    CompactRow(
                        label = reminder.title,
                        meta = reminder.body,
                        trailing =
                            at.format(
                                java.time.format.DateTimeFormatter.ofPattern(
                                    if (at.toLocalDate() == today) "HH:mm" else "EEE HH:mm"
                                )
                            ),
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
            if (state.tasks.isNotEmpty()) {
                item { SectionLabel("Tasks") }
                items(state.tasks, key = { it.id }) { task ->
                    TaskRow(task = task, onComplete = { vm.completeTask(task.id) })
                    Spacer(Modifier.height(6.dp))
                }
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        buildString {
                            append("${state.courses.size} units · ${state.armedReminders} reminders")
                            if (state.freeMinutes > 0) append(" · ${state.freeMinutes} min free")
                        },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisColors.TextFaint,
                    )
                    // `load` already runs the whole sequence — cache, then every
                    // sync, then the outbox drain. The second call this used to make
                    // was a leftover from when the plan fetched itself separately.
                    TextButton(onClick = { vm.load(now) }) {
                        Text("Sync", color = JarvisColors.TextMuted)
                    }
                }
            }

            // What Jarvis did, silences included. A quiet day is a decision.
            item { SectionLabel("What Jarvis did") }
            if (state.log.isEmpty()) {
                item {
                    Text(
                        "Nothing decided yet today — or the Dell has not been reached.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisColors.TextFaint,
                    )
                }
            } else {
                // Runs of silence fold into one line: "checked 14 times, nothing
                // worth saying" is a decision; fourteen identical rows is noise.
                items(digestLog(state.log).take(12), key = { it.key }) { entry ->
                    when (entry) {
                        is LogEntry.One -> LogRow(entry.row)
                        is LogEntry.Quiet -> QuietRow(entry)
                    }
                }
                item {
                    Text(
                        "Silence is logged too. A quiet day is a decision, not a crash.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisColors.TextFaint,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            state.error?.let { message ->
                item { Notice(text = message, action = "Dismiss", onAction = { vm.dismissError() }) }
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(JarvisSpacing.Gap),
                ) {
                    OutlinedButton(onClick = onOpenVerify, modifier = Modifier.weight(1f)) {
                        Text("Verify questions")
                    }
                    OutlinedButton(onClick = onOpenSettings, modifier = Modifier.weight(1f)) {
                        Text("Settings")
                    }
                }
            }
        }

        // Anchored bottom-start so it never lands under the orb, which owns the
        // bottom-end corner on every screen.
        state.undo?.let { undone ->
            LaunchedEffect(undone.task.id) {
                delay(6_000)
                vm.clearUndo()
            }
            UndoBar(
                text = "Completed \u201c${undone.task.title}\u201d",
                onUndo = { vm.undoComplete() },
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
    }
}

/**
 * The way back from a tap.
 *
 * Six seconds, then the completion stands. Undo reaches the server rather than
 * only the screen — see `TodayViewModel.undoComplete`.
 */
@Composable
private fun UndoBar(text: String, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(start = JarvisSpacing.Screen, end = 78.dp, bottom = 18.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(JarvisColors.Surface2)
            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = JarvisColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        TextButton(onClick = onUndo) { Text("Undo", color = JarvisColors.Accent) }
    }
}

/**
 * What Jarvis can currently do, in one line.
 *
 * Deliberately not a spinner. A spinner promises "wait and this resolves",
 * which is a lie when the Dell is switched off — and the honest thing to tell
 * someone reading a stale plan is how stale it is, so they can decide whether
 * to trust it. Nothing is hidden behind an indeterminate animation.
 *
 * ONLINE draws nothing at all. A status bar that is always present becomes
 * furniture, and the state worth a pixel is the one where something is wrong.
 */
@Composable
private fun StatusStrip(status: ConnectionStatus) {
    if (status.reachability == Reachability.ONLINE && status.pendingWrites == 0) return

    val (label, tint) =
        when (status.reachability) {
            Reachability.ONLINE -> "Online" to JarvisColors.Ok
            Reachability.DEGRADED -> "Phone only" to JarvisColors.Warn
            Reachability.OFFLINE -> "No data yet" to JarvisColors.Danger
        }
    val detail =
        buildString {
            when (status.reachability) {
                Reachability.DEGRADED ->
                    append(status.staleLabel()?.let { "last sync $it" } ?: "never synced")
                Reachability.OFFLINE ->
                    append("nothing cached — connect once to fill this in")
                Reachability.ONLINE -> Unit
            }
            if (status.pendingWrites > 0) {
                if (isNotEmpty()) append(" · ")
                append(
                    if (status.pendingWrites == 1) "1 change queued"
                    else "${status.pendingWrites} changes queued"
                )
            }
        }

    Row(
        Modifier.fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = 0.09f))
            .border(1.dp, tint.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(tint))
        Spacer(Modifier.width(9.dp))
        Text(
            label.uppercase(),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 9.5.sp,
            letterSpacing = 1.6.sp,
            color = tint,
        )
        if (detail.isNotEmpty()) {
            Spacer(Modifier.width(9.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextMuted,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The core: the day as an arc, with what is happening now inside it.
 *
 * The arc runs from wake (07:00) to sleep (23:30) — the same shape the planner
 * uses — so its fill is how much of the usable day is gone rather than a
 * decorative ring. It is the one element allowed to glow.
 */
@Composable
private fun Core(live: Block?, next: Block?, now: ZonedDateTime, reviewsDue: Int) {
    val progress = dayProgress(now)
    Box(Modifier.fillMaxWidth().height(248.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(232.dp)) {
            val centre = Offset(size.width / 2f, size.height / 2f)
            val track = size.minDimension / 2f - 15.dp.toPx()

            // Hour ticks. Cosmetic, but they make the arc read as a clock.
            repeat(24) { index ->
                rotate(degrees = index * 15f, pivot = centre) {
                    drawLine(
                        color = JarvisColors.Hairline,
                        start = Offset(centre.x, centre.y - track - 13.dp.toPx()),
                        end =
                            Offset(
                                centre.x,
                                centre.y - track - 13.dp.toPx() +
                                    (if (index % 6 == 0) 10.dp.toPx() else 6.dp.toPx()),
                            ),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }

            drawCircle(
                color = JarvisColors.HairlineSoft,
                radius = track + 9.dp.toPx(),
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = JarvisColors.Hairline,
                radius = track - 8.dp.toPx(),
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = JarvisColors.HairlineSoft,
                radius = track - 35.dp.toPx(),
                style = Stroke(width = 1.dp.toPx()),
            )

            val arcSize = Size(track * 2, track * 2)
            val arcTopLeft = Offset(centre.x - track, centre.y - track)
            drawArc(
                color = JarvisColors.Accent.copy(alpha = 0.11f),
                startAngle = 130f,
                sweepAngle = 280f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
            drawArc(
                color = JarvisColors.Accent,
                startAngle = 130f,
                sweepAngle = 280f * progress,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val kicker =
                when {
                    live != null -> "Now · study block"
                    next != null -> "Next up"
                    else -> "Nothing scheduled"
                }
            Text(
                kicker.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 2.2.sp,
                fontSize = 9.sp,
                color = JarvisColors.Accent,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                live?.title ?: next?.title ?: "Your day is open",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = JarvisColors.Text,
                modifier = Modifier.width(168.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    live != null -> countdown(Duration.between(now, live.end))
                    next != null -> countdown(Duration.between(now, next.start))
                    else -> "—"
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 32.sp,
                fontWeight = FontWeight.Medium,
                color = JarvisColors.Text,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    live != null -> "until ${live.end.format(HHMM)}"
                    next != null -> "starts ${next.start.format(HHMM)}"
                    reviewsDue > 0 -> "$reviewsDue reviews due"
                    else -> "no plan built yet"
                },
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
        }
    }
}

/**
 * The one button — and it never says "start".
 *
 * A block does not need starting. The planner already decided it runs from
 * 09:30 to 10:30, and [Block.isLive] reads that off the clock; a button that
 * claimed to begin it would be asking the user to confirm something the system
 * already knows, which is precisely the "declare what you are doing" pattern an
 * ambient assistant exists to remove.
 *
 * So the primary action only ever appears for something the deterministic layer
 * genuinely cannot settle on its own: there is no plan, so build one. While a
 * block is running there is nothing here at all — deviating from it is a
 * secondary action on the block itself, because deviation is the rare case and
 * should cost more than compliance, not less.
 */
@Composable
private fun PrimaryAction(
    building: Boolean,
    planLoaded: Boolean,
    hasPlan: Boolean,
    onBuild: () -> Unit,
) {
    val label: String
    val action: () -> Unit
    val loud: Boolean
    when {
        building -> {
            label = "Building your plan…"
            action = {}
            loud = true
        }
        planLoaded && !hasPlan -> {
            // The server builds today's plan on first view now, so reaching
            // here means it built one and there was genuinely nothing to
            // schedule — no open tasks, or too little of the day left. Asking
            // the user to press "Build today's plan" at that point offers them
            // a button whose only outcome is the same empty day.
            label = "Rebuild today's plan"
            action = onBuild
            loud = false
        }
        else -> {
            // There is a plan and it is running itself. Nothing to press:
            // the block cards below carry Did it / Not now, which is the
            // conversation now.
            return
        }
    }

    if (loud) {
        Button(
            onClick = action,
            enabled = !building,
            modifier = Modifier.padding(top = 4.dp).fillMaxWidth().height(56.dp),
            shape = CircleShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = JarvisColors.Accent,
                    contentColor = JarvisColors.OnAccent,
                ),
        ) {
            Text(label, fontWeight = FontWeight.SemiBold)
        }
    } else {
        OutlinedButton(
            onClick = action,
            modifier = Modifier.padding(top = 4.dp).fillMaxWidth().height(52.dp),
            shape = CircleShape,
        ) {
            Text(label, color = JarvisColors.Text, fontWeight = FontWeight.Medium)
        }
    }
}

/**
 * The semester, as a bar.
 *
 * A semester is the one deadline nothing notifies you about: it does not
 * arrive, it runs out. Weeks elapsed over weeks total, from the two dates
 * already on the record — absent entirely rather than estimated when those
 * dates were never entered.
 */
@Composable
private fun SemesterBar(semester: SemesterProgress) {
    val (week, weeks) = semester.weekOfTotal
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${semester.label.uppercase()} · WEEK $week OF $weeks",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 10.sp,
                letterSpacing = 1.6.sp,
                color = JarvisColors.TextFaint,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${semester.daysLeft} days left",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = JarvisColors.TextFaint,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(JarvisColors.Accent.copy(alpha = 0.13f))
        ) {
            Box(
                Modifier.fillMaxWidth(semester.fraction)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(JarvisColors.Accent)
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = JarvisSpacing.SectionTop, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text.uppercase(),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            letterSpacing = 2.sp,
            color = JarvisColors.TextFaint,
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
    }
}

@Composable
private fun BlockCard(
    block: Block,
    now: ZonedDateTime,
    onDone: () -> Unit,
    onSkip: () -> Unit,
) {
    val running = block.isLive(now) && block.isPlanned()
    val elapsed = block.isElapsedUnreported(now)
    val settled = !block.isPlanned()
    var expanded by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (running) JarvisColors.Accent.copy(alpha = 0.10f) else JarvisColors.Surface)
            .border(
                width = 1.dp,
                color = if (running) JarvisColors.Accent.copy(alpha = 0.4f) else JarvisColors.HairlineSoft,
                shape = RoundedCornerShape(16.dp),
            )
            .clickable { expanded = !expanded }
            .padding(horizontal = 14.dp, vertical = 13.dp)
    ) {
        Row {
            Column(Modifier.width(52.dp)) {
                Text(
                    block.start.format(HHMM),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = if (running) JarvisColors.AccentHot else JarvisColors.TextMuted,
                )
                Text(
                    "${block.minutes} min",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = JarvisColors.TextFaint,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    block.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (settled) JarvisColors.TextFaint else JarvisColors.Text,
                )
                if (block.reasons.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        // The planner's own words. Joined, never rewritten.
                        block.reasons.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisColors.TextFaint,
                    )
                }
                if (running) {
                    Spacer(Modifier.height(8.dp))
                    Tag("Running", JarvisColors.AccentHot)
                } else if (elapsed) {
                    Spacer(Modifier.height(8.dp))
                    Tag("Elapsed", JarvisColors.TextFaint)
                } else if (settled) {
                    Spacer(Modifier.height(8.dp))
                    Tag(
                        if (block.status == "skipped") "Skipped" else "Done",
                        JarvisColors.TextFaint,
                    )
                }
            }
        }

        // An elapsed block asks once, quietly, and only where it already is.
        // It is never a notification: the hour is gone either way, and chasing
        // the user for a status update is the assistant serving its own data
        // collection rather than the person.
        if (elapsed) {
            Spacer(Modifier.height(12.dp))
            Text(
                "How did that go?",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(JarvisSpacing.Gap)) {
                OutlinedButton(onClick = onDone, modifier = Modifier.weight(1f)) { Text("Did it") }
                OutlinedButton(onClick = onSkip, modifier = Modifier.weight(1f)) {
                    Text("Didn't", color = JarvisColors.TextMuted)
                }
            }
        } else if (expanded && running) {
            // Deviating from a running block costs a tap more than complying
            // with it, which is the right way round: the plan is the default
            // and the user is not asked to confirm it.
            //
            // A skip is recorded and nothing else happens. No lecture, no "you
            // really should" — the planner raises that topic's priority
            // tomorrow, which is the entire response it gets.
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(JarvisSpacing.Gap)) {
                OutlinedButton(onClick = onDone, modifier = Modifier.weight(1f)) {
                    Text("Done early")
                }
                OutlinedButton(onClick = onSkip, modifier = Modifier.weight(1f)) {
                    Text("Not doing this", color = JarvisColors.TextMuted)
                }
            }
        }
    }
}

@Composable
private fun ClassCard(code: String, title: String, start: String, end: String, venue: String?) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp)
    ) {
        Box(Modifier.width(3.dp).height(34.dp).background(JarvisColors.AccentDeep))
        Spacer(Modifier.width(11.dp))
        Column(Modifier.width(52.dp)) {
            Text(
                shortTime(start),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = JarvisColors.TextMuted,
            )
            Text(
                shortTime(end),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = JarvisColors.TextFaint,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "$code — $title",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = JarvisColors.Text,
            )
            Text(
                venue?.takeIf { it.isNotBlank() }?.let { "Lecture · $it" } ?: "Lecture",
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
            )
        }
    }
}

@Composable
private fun CompactRow(label: String, meta: String, trailing: String?) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = JarvisColors.Text)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = JarvisColors.TextFaint)
        }
        trailing?.let {
            Text(
                it,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = JarvisColors.Accent,
            )
        }
    }
}

/**
 * One task.
 *
 * The checkbox is the only thing that completes it. The row used to complete on
 * a tap anywhere, which meant reading a task and finishing it were the same
 * gesture — every scroll-and-poke destroyed a row, and there was no way back.
 * Tapping the body now shows the task's own detail if it has one, and nothing
 * at all if it does not.
 */
@Composable
private fun TaskRow(task: TaskDto, onComplete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val detail = task.detail?.takeIf { it.isNotBlank() }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.HairlineSoft, RoundedCornerShape(10.dp))
            .then(
                if (detail == null) Modifier
                else Modifier.clickable { expanded = !expanded }
            )
            .padding(start = 6.dp, end = 14.dp, top = 4.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // A 44dp target around a 21dp box: the square is the affordance,
            // the padding is what a thumb actually hits.
            Box(
                Modifier.size(44.dp)
                    .clip(CircleShape)
                    .clickable(
                        onClickLabel = "Mark \"${task.title}\" complete",
                        onClick = onComplete,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(21.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .border(1.5.dp, JarvisColors.Hairline, RoundedCornerShape(7.dp))
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                task.title,
                style = MaterialTheme.typography.bodyMedium,
                color = JarvisColors.Text,
                modifier = Modifier.weight(1f),
            )
        }
        if (detail != null && expanded) {
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = JarvisColors.TextFaint,
                modifier = Modifier.padding(start = 50.dp, bottom = 10.dp),
            )
        }
    }
}

@Composable
private fun Tag(text: String, color: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier.clip(CircleShape)
            .border(1.dp, color.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text.uppercase(),
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.4.sp,
            color = color,
        )
    }
}

@Composable
private fun Notice(text: String, action: String?, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisColors.Accent.copy(alpha = 0.10f))
            .border(1.dp, JarvisColors.Accent.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = JarvisColors.Text)
        if (action != null) {
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onAction,
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = JarvisColors.Accent,
                        contentColor = JarvisColors.OnAccent,
                    ),
            ) {
                Text(action)
            }
        }
    }
}

private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** "07:00:00" or "07:00" from the cache, shown as "07:00". */
private fun shortTime(raw: String): String =
    runCatching { LocalTime.parse(raw).format(HHMM) }.getOrDefault(raw.take(5))

private fun countdown(remaining: Duration): String {
    if (remaining.isNegative || remaining.isZero) return "00:00"
    val total = remaining.seconds
    val hours = total / 3600
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, (total % 3600) / 60, total % 60)
    } else {
        String.format("%02d:%02d", total / 60, total % 60)
    }
}

/**
 * How much of the usable day is gone, 0..1.
 *
 * Wake and sleep match the planner's own DayShape, so the arc and the plan
 * describe the same day rather than two slightly different ones.
 */
private fun dayProgress(now: ZonedDateTime): Float {
    val wake = now.toLocalDate().atTime(7, 0).atZone(now.zone)
    val sleep = now.toLocalDate().atTime(23, 30).atZone(now.zone)
    val span = Duration.between(wake, sleep).seconds.toFloat()
    val elapsed = Duration.between(wake, now).seconds.toFloat()
    return (elapsed / span).coerceIn(0f, 1f)
}

private fun daysUntil(isoDate: String, today: LocalDate): Long =
    runCatching { java.time.temporal.ChronoUnit.DAYS.between(today, LocalDate.parse(isoDate)) }
        .getOrDefault(0L)
