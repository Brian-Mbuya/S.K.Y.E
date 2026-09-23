package com.jarvis.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.capture.CaptureBar
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.sensors.SensorWorker
import com.jarvis.app.ui.HomeScreen
import com.jarvis.app.ui.SettingsSheet
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme

/**
 * One screen plus a settings sheet (v5).
 *
 * No tabs: the headline, the alerts, the day's list and one line about
 * Jarvis are the whole product, and the capture bar under them is the only
 * way data gets in. Settings sit behind the gear as a sheet, because nobody
 * visits settings daily. Nothing here waits on a network or a model.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { JarvisTheme { JarvisRoot() } }
    }

    override fun onResume() {
        super.onResume()
        // In the foreground Android always lets us take the watch link (and keep
        // the process); from then on it stays until he turns it off.
        runCatching { com.jarvis.app.watch.WatchLinkService.ensure(this) }
    }
}

/**
 * The app's one screen, as an app ([launcher] false) or as the phone's home screen
 * ([launcher] true, 2026-09-23): then the wallpaper shows through, the dock sits
 * above the capture bar, and the drawer holds every app.
 */
@Composable
fun JarvisRoot(launcher: Boolean = false, drawerOpen: Boolean = false, onDrawer: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val updateState by app.container.updates.state.collectAsState()
    var settingsOpen by remember { mutableStateOf(false) }
    var dismissedVersion by remember { mutableStateOf<Int?>(null) }
    var askWhitelist by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        // A debug build is never updated over the air (own package, own key):
        // the simulator must not be covered by a dialog about the release.
        if (!BuildConfig.DEBUG) app.container.updates.check()
        com.jarvis.app.brain.EventLog.record(app.container.database, com.jarvis.app.brain.EventType.APP_OPENED)
        // One round of readings on open; each signal checks its own toggle.
        SensorWorker.enqueue(app)
        // Tecno kills background work and receivers die silently without the
        // whitelist, so it is asked for once, on the first open.
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val whitelisted = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        if (!whitelisted && !app.container.sensors.whitelistAsked()) askWhitelist = true
    }
    val capture: CaptureViewModel =
        viewModel(factory = viewModelFactory { initializer { CaptureViewModel(app.container) } })

    if (askWhitelist) {
        AlertDialog(
            onDismissRequest = { askWhitelist = false },
            containerColor = JarvisColors.Surface2,
            title = { Text("Let Jarvis run in the background") },
            text = {
                Text(
                    "This phone stops background work to save battery, which is how a reminder " +
                        "or a battery reading quietly never happens. Allow Jarvis unrestricted battery use once."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        askWhitelist = false
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))
                            )
                        }
                    }
                ) {
                    Text("Allow")
                }
            },
            dismissButton = { TextButton(onClick = { askWhitelist = false }) { Text("Not now") } },
        )
        LaunchedEffect(Unit) { app.container.sensors.markWhitelistAsked() }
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
                Button(
                    onClick = {
                        dismissedVersion = available.versionCode
                        settingsOpen = true
                    }
                ) {
                    Text("View update")
                }
            },
            dismissButton = {
                TextButton(onClick = { dismissedVersion = available.versionCode }) { Text("Later") }
            },
        )
    }

    // The launcher's apps: read once, refreshed when the drawer opens (an install, an uninstall).
    var apps by remember { mutableStateOf<List<com.jarvis.app.launcher.AppEntry>>(emptyList()) }
    var dock by remember { mutableStateOf(com.jarvis.app.launcher.AppCatalog.dock(context)) }
    var hidden by remember { mutableStateOf(com.jarvis.app.launcher.AppCatalog.hidden(context)) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    if (launcher) {
        LaunchedEffect(drawerOpen) {
            apps = com.jarvis.app.launcher.AppCatalog.load(context, with(density) { 48.dp.roundToPx() })
        }
    }

    Scaffold(
        // As the home screen, his wallpaper shows through, dimmed so the HUD stays legible.
        containerColor = if (launcher) JarvisColors.Background.copy(alpha = 0.80f) else JarvisColors.Background,
        // One field, fixed. Parsed on the phone as you type. The dock above it, as a launcher.
        bottomBar = {
            Column {
                if (launcher) {
                    com.jarvis.app.launcher.Dock(
                        com.jarvis.app.launcher.AppCatalog.dockApps(apps, dock, hidden),
                        onOpen = { com.jarvis.app.launcher.AppCatalog.launch(context, it) },
                        onDrawer = { onDrawer(true) },
                    )
                }
                CaptureBar(capture)
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            HomeScreen(
                onOpenSettings = { settingsOpen = true },
                // A message worth a deadline: one tap types it into the bar,
                // the parser shows what it made of it, Enter saves.
                onCapture = { text -> capture.onTextChange(text) },
                translucent = launcher,
            )
        }
    }

    if (launcher && drawerOpen) {
        com.jarvis.app.launcher.AppDrawer(
            apps = apps,
            dock = dock,
            hidden = hidden,
            onOpen = { app ->
                com.jarvis.app.launcher.AppCatalog.launch(context, app)
                onDrawer(false)
            },
            onClose = { onDrawer(false) },
            onPin = { app, pin ->
                val current = com.jarvis.app.launcher.AppCatalog.dockApps(apps, dock, hidden).map { it.key }
                dock = if (pin) (current + app.key).distinct().takeLast(com.jarvis.app.launcher.AppCatalog.DOCK_SIZE) else current - app.key
                com.jarvis.app.launcher.AppCatalog.setDock(context, dock)
            },
            onHide = { app, hide ->
                hidden = if (hide) hidden + app.key else hidden - app.key
                com.jarvis.app.launcher.AppCatalog.setHidden(context, hidden)
            },
            onTellJarvis = { text ->
                capture.onTextChange(text)
                onDrawer(false)
            },
        )
    }

    if (settingsOpen) SettingsSheet(onDismiss = { settingsOpen = false })
}
