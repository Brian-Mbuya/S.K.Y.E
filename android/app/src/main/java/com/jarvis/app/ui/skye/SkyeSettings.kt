package com.jarvis.app.ui.skye

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jarvis.app.JarvisApp
import com.jarvis.app.control.PhoneApps
import com.jarvis.app.sensors.Sensor
import kotlinx.coroutines.launch

/**
 * SETTINGS (canvas "Settings"): the look, the text size, what Skye reads, the watch, and the phone's own apps Skye hands
 * work to. Everything older and rarer (timetable import, budgets, places, quiet hours, the Dell, updates) is under
 * ALL SETTINGS, in the same colours.
 */
@Composable
fun SkyeSettings(insets: PageInsets, onClose: () -> Unit, onAll: () -> Unit, onHealth: () -> Unit, onHomeApp: () -> Unit, watchLine: String) {
    val t = T
    val context = LocalContext.current
    val app = context.applicationContext as JarvisApp
    val scope = rememberCoroutineScope()
    PageColumn(insets, gap = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("SETTINGS", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)), modifier = Modifier.weight(1f))
            IconBox(SkyeIcons.Close, "Close settings and go home", onClose, iconSize = 18.dp)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Section("LOOK") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LookOption("Light", SkyePrefs.look == Look.LIGHT, Brush.linearGradient(listOf(Color(0xFFF4F7FC), Color(0xFFF4F7FC))), Color(0xFF1F5EFF), Modifier.weight(1f)) { SkyePrefs.setLook(context, Look.LIGHT) }
                    LookOption("Dark", SkyePrefs.look == Look.DARK, Brush.linearGradient(listOf(Color(0xFF050608), Color(0xFF050608))), Color(0xFFFF6A13), Modifier.weight(1f)) { SkyePrefs.setLook(context, Look.DARK) }
                    LookOption("Match phone", SkyePrefs.look == Look.AUTO, Brush.horizontalGradient(0f to Color(0xFFF4F7FC), 0.5f to Color(0xFFF4F7FC), 0.5f to Color(0xFF050608), 1f to Color(0xFF050608)), t.sub, Modifier.weight(1f)) { SkyePrefs.setLook(context, Look.AUTO) }
                }
            }
            Section("TEXT SIZE", listOf("SMALL", "DEFAULT", "LARGE", "LARGEST")[SkyePrefs.textSize]) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(13f, 16f, 20f, 24f).forEachIndexed { i, s ->
                        val on = SkyePrefs.textSize == i
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp).clip(cut(8.dp)).background(if (on) t.accent else t.sel).clickableRole { SkyePrefs.setTextSize(context, i) },
                            contentAlignment = Alignment.Center,
                        ) { Text("A", style = androidx.compose.ui.text.TextStyle(fontFamily = SkyeType.Chakra, fontWeight = FontWeight.Bold, fontSize = androidx.compose.ui.unit.TextUnit(s, androidx.compose.ui.unit.TextUnitType.Sp), color = if (on) t.onAccent else t.sub)) }
                    }
                }
            }
            Section("SKYE READS · STAYS ON THIS PHONE") {
                Panel {
                    Column {
                        val shown = listOf(Sensor.MPESA, Sensor.MESSAGES, Sensor.LOCATION, Sensor.PLACE, Sensor.SCREEN, Sensor.BATTERY)
                        shown.forEachIndexed { i, s ->
                            val on by app.container.sensors.enabled(s).collectAsState(initial = false)
                            ToggleRow(s.title, s.detail, on, { scope.launch { app.container.sensors.setEnabled(s, !on) } }, last = i == shown.lastIndex)
                        }
                    }
                }
            }
            Section("WATCH & BODY") {
                Panel {
                    Column {
                        RowLink("Any watch, through Health Connect", watchLine, "CONNECT", onHealth)
                        Hairline()
                        RowLink("Oraimo watch link, face and buzz", "In all settings", "OPEN", onAll)
                    }
                }
            }
            Section("THE PHONE'S OWN APPS") {
                Panel {
                    Column {
                        RowLink("Alarms", "Skye sets them in your Clock app; it rings them", "CLOCK") { PhoneApps.open(context, PhoneApps.Role.CLOCK) }
                        Hairline()
                        RowLink("Events", "What you tell Skye goes into your calendar", "CALENDAR") { PhoneApps.open(context, PhoneApps.Role.CALENDAR) }
                        Hairline()
                        RowLink("Home screen", "Skye as the phone's home, or just a widget", "CHOOSE", onHomeApp)
                    }
                }
            }
            Section("MORE") {
                Panel(onClick = onAll) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("All settings", style = words(15f, t.text, FontWeight.SemiBold))
                            Text("Timetable, budgets, places, quiet hours, the Dell, updates", style = words(12f, t.sub))
                        }
                        Text("›", style = words(18f, t.sub))
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(label: String, right: String? = null, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Kicker(label, modifier = Modifier.weight(1f))
            if (right != null) Kicker(right, T.accentText)
        }
        content()
    }
}

@Composable
private fun LookOption(label: String, on: Boolean, swatch: Brush, ring: Color, modifier: Modifier, onClick: () -> Unit) {
    val t = T
    Panel(modifier, edge = if (on) t.accent else t.edge, fill = if (on) t.sel else t.panel, onClick = onClick) {
        Column(Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
            Box(Modifier.size(30.dp).background(ring).padding(2.dp).background(swatch))
            Text(label, style = words(13f, t.text, FontWeight.SemiBold))
        }
    }
}

@Composable
private fun RowLink(title: String, sub: String, action: String, onClick: () -> Unit) {
    val t = T
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickableRole(onClick).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = words(15f, t.text, FontWeight.SemiBold))
            if (sub.isNotBlank()) Text(sub, style = words(12f, t.sub))
        }
        Text(action, style = mono(12f, t.accentText, 0.08f))
    }
}

private fun Modifier.clickableRole(onClick: () -> Unit): Modifier = this.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
