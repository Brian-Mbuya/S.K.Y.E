package com.jarvis.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.foundation.shape.CircleShape
import com.jarvis.app.ui.JarvisIcons
import com.jarvis.app.ui.LibraryScreen
import com.jarvis.app.ui.SettingsScreen
import com.jarvis.app.ui.SetupScreen
import com.jarvis.app.ui.StudyScreen
import com.jarvis.app.capture.CaptureBar
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.sensors.SensorWorker
import com.jarvis.app.ui.SignalsScreen
import com.jarvis.app.ui.TodayScreen
import com.jarvis.app.ui.jarvis.JarvisOverlayViewModel
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import kotlinx.coroutines.flow.first

/**
 * Today · Signals · Setup (ambient pivot, phase 1).
 *
 * The chat tab is gone: Jarvis stops being something you ask and becomes
 * something that runs. Every screen here reads local data, so it is instant
 * whatever the model is doing. The one text field — the capture bar — sits
 * above the tabs on every screen and is parsed on the phone; nothing typed
 * into it waits on a network. Study is reached from Setup, as the
 * verification work it now is, until the question backlog is cleared.
 * ChatScreen and the overlay stay in the tree, dormant, not deleted.
 */
private enum class Tab {
    Today,
    Signals,
    Setup,
}

/** Destinations reached from a tab rather than from the bar. */
private enum class Detail {
    Settings,
    Library,
    Study,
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
    // A stack rather than one slot: Setup is opened from Settings, and closing
    // it has to land back on Settings. A single `detail` variable could only
    // ever return to the tab, which is how the old build sent you to the
    // launcher from two screens deep.
    var detailStack by remember { mutableStateOf(emptyList<Detail>()) }
    val detail = detailStack.lastOrNull()
    val openDetail = { destination: Detail -> detailStack = detailStack + destination }
    val closeDetail = { detailStack = detailStack.dropLast(1) }
    var dismissedVersion by remember { mutableStateOf<Int?>(null) }
    var routed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { app.container.updates.check() }

    // A student whose semester is not set up yet lands on Setup, where the
    // units and the timetable are typed in by hand — no conversation needed.
    LaunchedEffect(Unit) {
        if (routed) return@LaunchedEffect
        routed = true
        runCatching {
            val token = app.container.settings.token.first()
            if (token.isNotBlank()) {
                val api = app.container.api(app.container.settings.baseUrl.first())
                if (!api.onboarding("Bearer $token").complete) tab = Tab.Setup
            }
        }
        // One round of readings on open; each sensor checks its own toggle.
        SensorWorker.enqueue(app)
    }
    val capture: CaptureViewModel =
        viewModel(factory = viewModelFactory { initializer { CaptureViewModel(app.container) } })

    val available = updateState.available
    if (available != null && dismissedVersion != available.versionCode) {
        AlertDialog(
            onDismissRequest = { dismissedVersion = available.versionCode },
            containerColor = JarvisColors.Surface2,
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
                Button(onClick = { openDetail(Detail.Settings) }) { Text("View update") }
            },
            dismissButton = {
                TextButton(onClick = { dismissedVersion = available.versionCode }) { Text("Later") }
            },
        )
    }

    // Study still publishes a screen context to the overlay view model it was
    // built around; the sheet itself is no longer shown anywhere.
    val overlay: JarvisOverlayViewModel =
        viewModel(
            factory = viewModelFactory { initializer { JarvisOverlayViewModel(app.container) } }
        )

    // Back walks up the app rather than out of it. Screens with a stack of
    // their own — Study, inside a unit — register their own handler further
    // down the tree, and the last one composed wins, so this only sees what
    // they did not handle.
    BackHandler(enabled = detail != null || tab != Tab.Today) {
        if (detail != null) closeDetail() else tab = Tab.Today
    }

    Scaffold(
        containerColor = JarvisColors.Background,
        topBar = {
            TopAppBar(
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = JarvisColors.Background,
                        titleContentColor = JarvisColors.Text,
                    ),
                title = {
                    if (detail == null) {
                        Wordmark(
                            when (tab) {
                                Tab.Today -> "Jarvis"
                                Tab.Signals -> "Signals"
                                Tab.Setup -> "Setup"
                            }
                        )
                    } else {
                        Text(
                            when (detail) {
                                Detail.Settings -> "Settings"
                                Detail.Library -> "Library"
                                Detail.Study -> "Study"
                                null -> ""
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
                actions = {
                    if (detail != null) {
                        TextButton(onClick = { closeDetail() }) {
                            Text("Done", color = JarvisColors.Accent)
                        }
                    } else {
                        // Library belongs to Study rather than to the tab bar:
                        // it is where you go having already decided what you
                        // want, which is not what a thumb rail is for. Setup is
                        // not here at all any more — a screen you touch once a
                        // semester does not deserve permanent chrome next to
                        // one you touch daily, and its home is Settings.
                        IconButton(onClick = { openDetail(Detail.Settings) }) {
                            Icon(
                                JarvisIcons.Settings,
                                contentDescription = "Settings",
                                tint = JarvisColors.TextMuted,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column {
                // One field, every screen. Parsed on the phone as you type.
                CaptureBar(capture)
                if (detail == null) {
                    NavigationBar(containerColor = JarvisColors.Background) {
                        NavItem(Tab.Today, tab, JarvisIcons.Home, "Today") { tab = it }
                        NavItem(Tab.Signals, tab, JarvisIcons.Signals, "Signals") { tab = it }
                        NavItem(Tab.Setup, tab, JarvisIcons.Settings, "Setup") { tab = it }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (detail) {
                Detail.Settings ->
                    SettingsScreen(
                        onOpenSetup = {
                            closeDetail()
                            tab = Tab.Setup
                        }
                    )
                Detail.Library -> LibraryScreen()
                Detail.Study -> StudyScreen(overlay = overlay)
                null ->
                    when (tab) {
                        Tab.Today ->
                            TodayScreen(
                                onOpenStudy = { openDetail(Detail.Study) },
                                onOpenSettings = { openDetail(Detail.Settings) },
                                onOpenSetup = { step ->
                                    tab = if (step == "signals") Tab.Signals else Tab.Setup
                                },
                            )
                        Tab.Signals -> SignalsScreen()
                        Tab.Setup ->
                            SetupScreen(
                                onOpenStudy = { openDetail(Detail.Study) },
                                onOpenLibrary = { openDetail(Detail.Library) },
                            )
                    }
            }
        }
    }
}

@Composable
private fun Wordmark(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(JarvisColors.Accent))
        Spacer(Modifier.width(9.dp))
        Text(
            text.uppercase(),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            letterSpacing = 4.sp,
            color = JarvisColors.Text,
        )
    }
}

@Composable
private fun RowScope.NavItem(
    target: Tab,
    current: Tab,
    icon: ImageVector,
    label: String,
    onSelect: (Tab) -> Unit,
) {
    NavigationBarItem(
        selected = current == target,
        onClick = { onSelect(target) },
        icon = { Icon(icon, contentDescription = label, Modifier.size(21.dp)) },
        label = { Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold) },
        colors =
            NavigationBarItemDefaults.colors(
                selectedIconColor = JarvisColors.Accent,
                selectedTextColor = JarvisColors.Accent,
                unselectedIconColor = JarvisColors.TextFaint,
                unselectedTextColor = JarvisColors.TextFaint,
                indicatorColor = JarvisColors.Accent.copy(alpha = 0.12f),
            ),
    )
}
