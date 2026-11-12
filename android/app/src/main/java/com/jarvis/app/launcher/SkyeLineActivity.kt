package com.jarvis.app.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.capture.CaptureBar
import com.jarvis.app.capture.CaptureViewModel
import com.jarvis.app.ui.theme.JarvisTheme
import kotlinx.coroutines.delay

/**
 * Skye's line, over whatever he is in (2026-11-12, Brian: "so seamlessly compatible with its OS that it seems like its
 * extension"). Two ways in, both the phone's own:
 *
 * - words selected in any app: Android's text menu shows "Skye" ([Intent.ACTION_PROCESS_TEXT]) and the words arrive
 *   in the bar, read as he would have typed them ("Cosc 434 CAT Friday 2pm" shows Deadline · COSC 434 · Fri · 14:00);
 * - the assistant gesture ([Intent.ACTION_ASSIST]), once he picks Skye as the phone's assistant app: an empty bar.
 *
 * It is the launcher's own [CaptureBar] and [CaptureViewModel], so a line means here exactly what it means on HOME.
 * Nothing is saved until he presses Enter; a tap outside closes it and keeps nothing. Selected text is somebody
 * else's words: it is only ever put in the field, never run.
 */
class SkyeLineActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val picked = picked(intent)
        setContent {
            JarvisTheme {
                val app = applicationContext as JarvisApp
                val vm: CaptureViewModel = viewModel(factory = viewModelFactory { initializer { CaptureViewModel(app.container) } })
                val state by vm.state.collectAsState()
                LaunchedEffect(Unit) { if (picked.isNotEmpty() && state.text.isEmpty()) vm.onTextChange(picked) }
                // Saved, and nothing waiting on him: it gets out of his way.
                LaunchedEffect(state.saved, state.asked) {
                    if (state.saved != null && state.asked == null) {
                        delay(CLOSE_AFTER_MS)
                        finish()
                    }
                }
                Box(
                    Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { finish() },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    // The bar swallows its own taps, so only the dimmed part closes.
                    Box(Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}) { CaptureBar(vm, focus = true) }
                }
            }
        }
    }

    companion object {
        const val MAX_CHARS = 300
        const val CLOSE_AFTER_MS = 1_400L

        /** The words handed over, as one line: selected text, or nothing for the assistant gesture. */
        fun picked(intent: Intent?): String =
            if (intent?.action == Intent.ACTION_PROCESS_TEXT) oneLine(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()) else ""

        /** Line breaks and runs of spaces become one space; cut at [MAX_CHARS]. */
        fun oneLine(text: String?): String = text.orEmpty().replace(Regex("""\s+"""), " ").trim().take(MAX_CHARS)
    }
}
