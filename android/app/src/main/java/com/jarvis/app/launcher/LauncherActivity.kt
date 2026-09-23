package com.jarvis.app.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jarvis.app.JarvisRoot
import com.jarvis.app.ui.theme.JarvisTheme

/**
 * Jarvis as the phone's home screen (2026-09-23: "let's just make Jarvis a
 * launcher at this point").
 *
 * The same one screen — NOW, the day, what was heard — over his wallpaper, with
 * a dock of the apps he actually uses and a drawer that ranks the rest by use,
 * folds away what he has not opened in three weeks and hides what he tells it
 * to. Home always comes back here; Back never leaves it. The phone's own
 * launcher stays installed: Settings → Apps → Default apps → Home app switches
 * back at any time.
 */
class LauncherActivity : ComponentActivity() {
    private var drawer by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Back closes the drawer; on the home screen itself it does nothing — a home has no "back".
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    drawer = false
                }
            },
        )
        setContent { JarvisTheme { JarvisRoot(launcher = true, drawerOpen = drawer, onDrawer = { drawer = it }) } }
    }

    /** Home pressed while already home: close the drawer, back to the top. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        drawer = false
    }

    override fun onResume() {
        super.onResume()
        runCatching { com.jarvis.app.watch.WatchLinkService.ensure(this) }
        // Home is shown often; think again only if the last thought is five minutes old.
        val app = applicationContext as com.jarvis.app.JarvisApp
        if (System.currentTimeMillis() - app.container.ticks.value > 5 * 60_000L) {
            runCatching { com.jarvis.app.sensors.SensorWorker.enqueue(applicationContext) }
        }
    }
}
