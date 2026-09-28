package com.jarvis.app.places

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.MapLinks
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.SensorWorker
import com.jarvis.app.ui.theme.JarvisColors
import com.jarvis.app.ui.theme.JarvisTheme
import kotlinx.coroutines.launch

/**
 * "Share" a place from Google Maps to Jarvis (2026-09-28: "add new place from maps"). One
 * question: what he calls it. The place is read from the link, followed if it is a short
 * one, and kept as one of his spots, 150 m round, like one he named standing there.
 */
class SharePlaceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        setContent {
            JarvisTheme {
                var name by remember { mutableStateOf(MapLinks.name(shared).orEmpty()) }
                var busy by remember { mutableStateOf(false) }
                var problem by remember { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()
                AlertDialog(
                    onDismissRequest = { finish() },
                    containerColor = JarvisColors.Surface2,
                    titleContentColor = JarvisColors.Text,
                    textContentColor = JarvisColors.TextMuted,
                    shape = RoundedCornerShape(4.dp),
                    title = { Text("Save this place", fontSize = 18.sp) },
                    text = {
                        Column {
                            OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("What you call it") }, singleLine = true)
                            problem?.let { Text(it, fontSize = 12.5.sp, color = JarvisColors.Warn, modifier = Modifier.padding(top = 8.dp)) }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = !busy && name.isNotBlank(),
                            onClick = {
                                busy = true
                                scope.launch {
                                    val found = MapLinkResolver.resolve(shared)
                                    if (found == null) {
                                        problem = "No position in that link. Share the place itself from Maps, or open it once and share again."
                                        busy = false
                                        return@launch
                                    }
                                    val app = application as JarvisApp
                                    app.container.sensors.addSpot(NamedSpot(label = name.trim(), lat = found.lat, lon = found.lon, radiusM = 150, place = MapLinks.category(name)))
                                    SensorWorker.enqueue(app)
                                    Toast.makeText(app, "Saved ${name.trim()}.", Toast.LENGTH_SHORT).show()
                                    finish()
                                }
                            },
                        ) { Text(if (busy) "READING…" else "SAVE", color = JarvisColors.Accent) }
                    },
                    dismissButton = { TextButton(onClick = { finish() }) { Text("CANCEL", color = JarvisColors.TextMuted) } },
                )
            }
        }
    }
}
