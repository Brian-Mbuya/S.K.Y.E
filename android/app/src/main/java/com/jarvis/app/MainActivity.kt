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
import com.jarvis.app.ui.ChatScreen
import com.jarvis.app.ui.SettingsScreen
import com.jarvis.app.ui.StudyScreen
import com.jarvis.app.ui.theme.JarvisTheme

private enum class Tab {
    Chat,
    Study,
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
    var tab by remember { mutableStateOf(Tab.Chat) }
    var dismissedVersion by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) { app.container.updates.check() }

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
                            Tab.Chat -> "Jarvis"
                            Tab.Study -> "Study"
                            Tab.Settings -> "Settings"
                        }
                    )
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == Tab.Chat,
                    onClick = { tab = Tab.Chat },
                    icon = { Text("💬") },
                    label = { Text("Chat") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Study,
                    onClick = { tab = Tab.Study },
                    icon = { Text("🎓") },
                    label = { Text("Study") },
                )
                NavigationBarItem(
                    selected = tab == Tab.Settings,
                    onClick = { tab = Tab.Settings },
                    icon = { Text("⚙️") },
                    label = { Text("Settings") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                Tab.Chat -> ChatScreen()
                Tab.Study -> StudyScreen()
                Tab.Settings -> SettingsScreen()
            }
        }
    }
}
