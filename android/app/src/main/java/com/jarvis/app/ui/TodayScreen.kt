package com.jarvis.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.NextClassDto
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

private val NAIROBI = ZoneId.of("Africa/Nairobi")

@Composable
fun TodayScreen(onOpenStudy: () -> Unit, onOpenJarvis: () -> Unit, onOpenTasks: () -> Unit) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: TodayViewModel =
        viewModel(factory = viewModelFactory { initializer { TodayViewModel(app.container) } })
    val state by vm.state.collectAsState()

    var now by remember { mutableStateOf(ZonedDateTime.now(NAIROBI)) }
    LaunchedEffect(Unit) {
        vm.load()
        while (true) {
            now = ZonedDateTime.now(NAIROBI)
            delay(30_000)
        }
    }

    val hour = now.hour
    val part = if (hour < 12) "morning" else if (hour < 17) "afternoon" else "evening"

    LazyColumn(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Good $part, Brian.", style = MaterialTheme.typography.headlineSmall)
            Text(
                now.format(DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm 'EAT'")),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            val nextClass = state.overview?.nextClass
            InfoCard("Next class") {
                if (nextClass == null) {
                    Text("No upcoming class in your timetable.")
                } else {
                    NextClassRow(nextClass)
                }
            }
        }

        item {
            val deadline = state.overview?.deadlines?.firstOrNull()
            InfoCard("Next deadline") {
                if (deadline == null) {
                    Text("No stored deadlines.")
                } else {
                    Text("${deadline.courseCode} · ${deadline.kind}")
                    Text(deadline.assessmentDate, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            // Orange accent for the proactive suggestion.
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("✦ Jarvis suggests", style = MaterialTheme.typography.titleMedium)
                    Text(vm.suggestion())
                    OutlinedButton(onClick = onOpenStudy) { Text("Open Study") }
                }
            }
        }

        item { Text("Quick actions", style = MaterialTheme.typography.titleMedium) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickAction("📄 Documents", Modifier.weight(1f), onOpenStudy)
                QuickAction("📅 Timetable", Modifier.weight(1f), onOpenStudy)
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickAction("✅ New task", Modifier.weight(1f), onOpenTasks)
                QuickAction("✦ Study plan", Modifier.weight(1f), onOpenJarvis)
            }
        }

        item { Text("Continue", style = MaterialTheme.typography.titleMedium) }
        val active = state.units.filter { it.questionsCount > 0 }
        if (active.isEmpty()) {
            item {
                Text(
                    "Nothing in progress yet. Upload a past paper and create practice questions to get going.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            items(active) { unit ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("${unit.code} · ${unit.title}", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${unit.questionsCount} questions ready",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        state.error?.let {
            item {
                Text(
                    "⚠️ $it",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth().clickable { onOpenJarvis() },
            ) {
                Text(
                    "Ask Jarvis anything…",
                    Modifier.fillMaxWidth().padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Start,
                )
            }
        }
    }
}

@Composable
private fun InfoCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun NextClassRow(nextClass: NextClassDto) {
    val time =
        runCatching {
            ZonedDateTime.parse(nextClass.startsAt)
                .withZoneSameInstant(NAIROBI)
                .format(DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm"))
        }.getOrDefault(nextClass.startTime)
    Text("${nextClass.courseCode} ${nextClass.courseTitle}".trim(), style = MaterialTheme.typography.bodyLarge)
    Text(
        time + if (nextClass.venue.isNotBlank()) " · ${nextClass.venue}" else "",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun QuickAction(label: String, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}
