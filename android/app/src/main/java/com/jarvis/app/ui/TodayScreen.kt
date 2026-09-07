package com.jarvis.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.notifications.ReminderPermissions
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/**
 * Today — thin, and deliberately so.
 *
 * Greeting, next class, what is due, and whether reminders are actually armed.
 * Everything comes from Room, so it renders in airplane mode and never waits on
 * the network, let alone a model call.
 */
@Composable
fun TodayScreen(onOpenStudy: () -> Unit, onOpenJarvis: () -> Unit, onOpenTasks: () -> Unit) {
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
            delay(30_000)
            now = ZonedDateTime.now()
            // A background sync may have landed since the last tick.
            vm.reread(now)
        }
    }

    val part = when {
        now.hour < 12 -> "morning"
        now.hour < 17 -> "afternoon"
        else -> "evening"
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Good $part.", style = MaterialTheme.typography.headlineSmall)
            Text(
                now.format(DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm")),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Asked for here, not at launch: there is now something to be notified
        // about, which is the only moment the request makes sense.
        if (
            state.nextClass != null &&
                ReminderPermissions.needsRuntimeRequest() &&
                !ReminderPermissions.canNotify(context)
        ) {
            item {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (state.notificationsBlocked)
                                "Reminders are off. Jarvis still works — turn notifications on in " +
                                    "system settings whenever you want them."
                            else "Let Jarvis remind you ten minutes before each class?",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (!state.notificationsBlocked) {
                            Button(
                                onClick = {
                                    notificationPermission.launch(
                                        Manifest.permission.POST_NOTIFICATIONS
                                    )
                                }
                            ) {
                                Text("Turn on reminders")
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Next class", style = MaterialTheme.typography.labelMedium)
                    val next = state.nextClass
                    if (next == null) {
                        Text(
                            if (state.courses.isEmpty())
                                "No units yet — add your semester in Setup."
                            else "No timetable yet — add your classes in Setup.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            "${next.courseCode} · ${next.courseTitle}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            buildString {
                                append(
                                    next.startsAt.format(
                                        DateTimeFormatter.ofPattern("EEE HH:mm")
                                    )
                                )
                                append("–${next.endTime}")
                                next.venue?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            relativeTo(next.startsAt, now),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Due in 7 days", style = MaterialTheme.typography.labelMedium)
                    if (state.upcoming.isEmpty()) {
                        Text("Nothing due.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        state.upcoming.take(3).forEach { item ->
                            val days = daysUntil(item.assessmentDate, LocalDate.now(now.zone))
                            Text(
                                "${item.courseCode} · ${item.kind}" +
                                    (item.title?.let { " · $it" } ?: "") +
                                    " — " +
                                    when (days) {
                                        0L -> "today"
                                        1L -> "tomorrow"
                                        else -> "in $days days"
                                    },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (state.upcoming.size > 3) {
                            Text(
                                "+${state.upcoming.size - 3} more",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        item {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${state.courses.size} units · ${state.armedReminders} reminders armed" +
                        if (state.offline) " · offline" else "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { vm.load(now) }) { Text("Sync") }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenStudy) { Text("Study") }
                OutlinedButton(onClick = onOpenJarvis) { Text("Ask Jarvis") }
                OutlinedButton(onClick = onOpenTasks) { Text("Tasks") }
            }
        }
    }
}

private fun relativeTo(start: ZonedDateTime, now: ZonedDateTime): String {
    val minutes = Duration.between(now, start).toMinutes()
    return when {
        minutes < 0 -> "in progress"
        minutes < 60 -> "in $minutes min"
        minutes < 60 * 24 -> "in ${minutes / 60} h ${minutes % 60} min"
        else -> "in ${minutes / (60 * 24)} days"
    }
}

private fun daysUntil(isoDate: String, today: LocalDate): Long =
    runCatching { java.time.temporal.ChronoUnit.DAYS.between(today, LocalDate.parse(isoDate)) }
        .getOrDefault(0L)
