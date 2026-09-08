package com.jarvis.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.IconButton
import com.jarvis.app.ui.ChatScreen
import kotlinx.coroutines.flow.first
import com.jarvis.app.ui.SettingsScreen
import com.jarvis.app.ui.LibraryScreen
import com.jarvis.app.ui.SetupScreen
import com.jarvis.app.ui.StudyScreen
import com.jarvis.app.ui.TasksScreen
import com.jarvis.app.ui.TodayScreen
import com.jarvis.app.ui.theme.JarvisTheme

private enum class Tab {
    Today,
    Study,
    Jarvis,
    Library,
    Tasks,
    Setup,
    Settings,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { JarvisTheme { RootScaffold() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RootScaffold() {
    val app = LocalContext.current.applicationContext as JarvisApp
    val updateState by app.container.updates.state.collectAsState()
    var tab by remember { mutableStateOf(Tab.Today) }
    var dismissedVersion by remember { mutableStateOf<Int?>(null) }
    var routed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { app.container.updates.check() }

    // A student whose semester is not set up yet lands in the guided
    // conversation, not on an empty Today or a form. Once setup is complete,
    // Today is the home screen and Setup becomes the manual editor.
    LaunchedEffect(Unit) {
        if (routed) return@LaunchedEffect
        routed = true
        runCatching {
            val token = app.container.settings.token.first()
            if (token.isNotBlank()) {
                val api = app.container.api(app.container.settings.baseUrl.first())
                if (!api.onboarding("Bearer $token").complete) tab = Tab.Jarvis
            }
        }
    }

    val available = updateState.available
    if (available != null && dismissedVersion != available.versionCode) {
        AlertDialog(
            onDismissRequest = { dismissedVersion = available.versionCode },
            title = { Text("Jarvis update available") },
            text = {
                Text(
                    buildString {
                        append("Version ${available.versionName} is ready.")
                        if (available.notes.isNotBlank()) append("\n\n${available.notes}")
                    }
                )
            },
            confirmButton = {
                Button(onClick = { tab = Tab.Settings }) { Text("View update") }
            },
            dismissButton = {
                TextButton(onClick = { dismissedVersion = available.versionCode }) {
                    Text("Later")
                }
            },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (tab) {
                            Tab.Today -> "Jarvis"
                            Tab.Study -> "Study"
                            Tab.Jarvis -> "Jarvis"
                            Tab.Library -> "Library"
                            Tab.Tasks -> "Tasks"
                            Tab.Setup -> "Setup"
                            Tab.Settings -> "Settings"
                        }
                    )
                },
                actions = {
                    IconButton(onClick = { tab = Tab.Settings }) { Text("⚙️") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == Tab.Today,
                    onClick = { tab = Tab.Today },
                    icon = { Text("🏠") },
                    label = { Text("Today") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Study,
                    onClick = { tab = Tab.Study },
                    icon = { Text("🎓") },
                    label = { Text("Study") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Jarvis,
                    onClick = { tab = Tab.Jarvis },
                    icon = { Text("💬") },
                    label = { Text("Jarvis") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Library,
                    onClick = { tab = Tab.Library },
                    icon = { Text("📚") },
                    label = { Text("Library") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Tasks,
                    onClick = { tab = Tab.Tasks },
                    icon = { Text("✅") },
                    label = { Text("Tasks") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Setup,
                    onClick = { tab = Tab.Setup },
                    icon = { Text("🗓️") },
                    label = { Text("Setup") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                Tab.Today ->
                    TodayScreen(
                        onOpenStudy = { tab = Tab.Study },
                        onOpenJarvis = { tab = Tab.Jarvis },
                        onOpenTasks = { tab = Tab.Tasks },
                    )
                Tab.Study -> StudyScreen()
                Tab.Jarvis -> ChatScreen()
                Tab.Library -> LibraryScreen()
                Tab.Tasks -> TasksScreen()
                Tab.Setup -> SetupScreen()
                Tab.Settings -> SettingsScreen()
            }
        }
    }
}
