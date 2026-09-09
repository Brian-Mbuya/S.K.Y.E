package com.jarvis.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import com.jarvis.app.ui.ChatScreen
import com.jarvis.app.ui.JarvisIcons
import com.jarvis.app.ui.LibraryScreen
import com.jarvis.app.ui.SettingsScreen
import com.jarvis.app.ui.SetupScreen
import com.jarvis.app.ui.StudyScreen
import com.jarvis.app.ui.TodayScreen
import com.jarvis.app.ui.jarvis.JarvisOrb
import com.jarvis.app.ui.jarvis.JarvisOverlayViewModel
import com.jarvis.app.ui.jarvis.JarvisSheet
import com.jarvis.app.ui.jarvis.suggestionsFor
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import kotlinx.coroutines.flow.first

/**
 * Three tabs, not six.
 *
 * The previous bar carried Today, Study, Jarvis, Library, Tasks and Setup, each
 * labelled with an emoji — six destinations for an app one person uses, at a
 * width that left every label truncated. Tasks now live on Today, where they
 * are actually looked at; Library and Setup are reached from Study and
 * Settings, which is where you go when you already know what you want.
 *
 * What is left is the three things worth a thumb: what is happening now, asking
 * about it, and the material behind it.
 */
private enum class Tab {
    Today,
    Jarvis,
    Study,
}

/** Destinations reached from a tab rather than from the bar. */
private enum class Detail {
    Settings,
    Library,
    Setup,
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

    // A student whose semester is not set up yet lands in the guided
    // conversation, not on an empty Today or a form.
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

    // One overlay for the whole app. Chat is a place you go; this is Jarvis
    // being reachable from wherever you already are.
    val overlay: JarvisOverlayViewModel =
        viewModel(
            factory = viewModelFactory { initializer { JarvisOverlayViewModel(app.container) } }
        )
    val overlayState by overlay.state.collectAsState()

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
                                Tab.Jarvis -> "Jarvis"
                                Tab.Study -> "Study"
                            }
                        )
                    } else {
                        Text(
                            when (detail) {
                                Detail.Settings -> "Settings"
                                Detail.Library -> "Library"
                                Detail.Setup -> "Setup"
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
                        if (tab == Tab.Study) {
                            TextButton(onClick = { openDetail(Detail.Library) }) {
                                Text("Library", color = JarvisColors.TextMuted)
                            }
                        }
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
            if (detail == null) {
                NavigationBar(containerColor = JarvisColors.Background) {
                    NavItem(Tab.Today, tab, JarvisIcons.Home, "Today") { tab = it }
                    NavItem(Tab.Jarvis, tab, JarvisIcons.Chat, "Jarvis") { tab = it }
                    NavItem(Tab.Study, tab, JarvisIcons.Book, "Study") { tab = it }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (detail) {
                Detail.Settings -> SettingsScreen(onOpenSetup = { openDetail(Detail.Setup) })
                Detail.Library -> LibraryScreen()
                Detail.Setup -> SetupScreen()
                null ->
                    when (tab) {
                        Tab.Today ->
                            TodayScreen(
                                onOpenStudy = { tab = Tab.Study },
                                onOpenJarvis = { tab = Tab.Jarvis },
                                onOpenSettings = { openDetail(Detail.Settings) },
                                overlay = overlay,
                            )
                        Tab.Jarvis -> ChatScreen()
                        Tab.Study -> StudyScreen(overlay = overlay)
                    }
            }

            // Not on Chat: an orb that opens an assistant sheet on top of the
            // assistant is furniture. Screens deeper in publish their own
            // context with PublishJarvisContext and inherit this orb.
            JarvisOrb(
                visible = detail == null && tab != Tab.Jarvis,
                onClick = { overlay.open() },
            )
        }
    }

    val screenContext by overlay.context.collectAsState()
    JarvisSheet(
        context = screenContext,
        state = overlayState,
        suggestions = suggestionsFor(screenContext),
        onAsk = { overlay.ask(it, screenContext) },
        onDismiss = { overlay.close() },
    )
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
