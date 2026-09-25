package com.jarvis.app.launcher

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jarvis.app.JarvisRoot
import com.jarvis.app.ui.theme.JarvisTheme

/**
 * Jarvis as the phone's home screen (2026-09-23: "let's just make Jarvis a
 * launcher at this point"; v8, 2026-09-25: One UI's and Apple's ways with it).
 *
 * The screen itself is [LauncherHome]: HOME and the JARVIS page over his
 * wallpaper, the dock, the paged drawer, the gestures. Home always comes back
 * here; Back never leaves it. The phone's own launcher stays installed:
 * Settings → Apps → Default apps → Home app (or hold the wallpaper → HOME APP)
 * switches back at any time.
 */
class LauncherActivity : ComponentActivity() {
    private var homePress by mutableStateOf(HomePress())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light icons in the bars whatever the phone's theme: the top of home is always dark enough.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        // A home has no "back": what the home screen does not use Back for (a drawer, a page), it swallows.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = Unit
            },
        )
        setContent { JarvisTheme { JarvisRoot(launcher = true, homePress = homePress) } }
    }

    /**
     * Home pressed: whatever is open closes; pressed while he was already home
     * (the window had focus), HOME comes back from the JARVIS page too.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        homePress = HomePress(homePress.count + 1, alreadyHome = hasWindowFocus())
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
