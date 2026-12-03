package com.jarvis.app.ui.skye

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The first open (canvas "1 · Welcome"): who Skye is, what she should help with, what she will ask Android for, and how
 * she shows up (the home screen or one widget) in which look. Skip goes straight home; nothing here is required.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkyeWelcome(insets: PageInsets, onGrant: (Set<String>) -> Unit, onHomeApp: () -> Unit, onWidget: () -> Unit, onDone: () -> Unit) {
    val t = T
    val context = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    var helps by rememberSaveable { mutableStateOf(setOf("tasks", "money", "body")) }
    var place by rememberSaveable { mutableStateOf("home") }
    PageColumn(insets, gap = 18.dp) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            if (step > 0) IconBox(SkyeIcons.Back, "Back", { step-- }, iconSize = 18.dp) else Box(Modifier.size(44.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..3).forEach { i -> Box(Modifier.width(if (i == step) 18.dp else 6.dp).height(4.dp).background(if (i <= step) t.accent else t.dotOff)) }
                }
                Kicker("STEP ${step + 1} OF 4")
            }
            QuietButton("Skip", onDone, color = t.accentText)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when (step) {
                0 -> {
                    Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Mark()
                        Text("Hi, I'm Skye.", style = words(30f, t.text, FontWeight.SemiBold, 1.15f))
                        Text("I learn your day, your money and your body from this phone — then tell you only what matters.", style = words(16f, t.sub, lineHeight = 1.5f), textAlign = TextAlign.Center)
                        Panel(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                                listOf(t.c1 to "Warns you before plans clash", t.c2 to "Shows what is safe to spend", t.c3 to "Tracks sleep and steps").forEach { (c, s) ->
                                    Row(Modifier.heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Box(Modifier.size(8.dp).background(c))
                                        Text(s, style = words(15f, t.text))
                                    }
                                }
                            }
                        }
                        Text("The first week I mostly watch and learn.", style = words(13f, t.sub))
                    }
                }
                1 -> {
                    Text("What should Skye help with?", style = words(26f, t.text, FontWeight.SemiBold, 1.2f))
                    Text("Start small. Turn the rest on any time in Settings.", style = words(15f, t.sub, lineHeight = 1.45f))
                    listOf(
                        Triple("tasks", "Tasks & classes", "Reads your calendar and class groups. Warns about clashes and deadlines."),
                        Triple("money", "Money", "Reads M-Pesa notifications on this phone. Shows what is safe to spend."),
                        Triple("body", "Body", "Steps and sleep from your phone or any watch."),
                    ).forEachIndexed { i, (k, title, desc) ->
                        val on = k in helps
                        val c = when (i) { 0 -> t.c1; 1 -> t.c2; else -> t.c3 }
                        Panel(edge = if (on) t.accent else t.edge, fill = if (on) t.sel else t.panel, onClick = { helps = if (on) helps - k else helps + k }) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(Modifier.size(10.dp).background(c))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(title, style = words(16f, t.text, FontWeight.SemiBold))
                                    Text(desc, style = words(13f, t.sub, lineHeight = 1.4f))
                                }
                                Box(Modifier.size(22.dp).clip(cut(5.dp)).background(if (on) t.accent else t.off), contentAlignment = Alignment.Center) {
                                    if (on) Text("✓", style = words(14f, t.onAccent, FontWeight.Bold))
                                }
                            }
                        }
                    }
                    if (helps.isEmpty()) Text("Pick at least one to continue.", style = words(13f, t.skyeText))
                }
                2 -> {
                    Text("Your data stays on this phone", style = words(26f, t.text, FontWeight.SemiBold, 1.2f))
                    Panel {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                            listOf("Messages are read here and never uploaded.", "No ads. Your data is never sold.", "Turn anything off in Settings.").forEach { s ->
                                Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("✓", style = words(15f, t.accentText, FontWeight.Bold))
                                    Text(s, style = words(15f, t.text, lineHeight = 1.4f))
                                }
                            }
                        }
                    }
                    Kicker("SKYE WILL ASK FOR")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        buildList {
                            if ("tasks" in helps) { add("Calendar"); add("Notifications") }
                            if ("money" in helps) add("Money notifications")
                            if ("body" in helps) { add("Physical activity"); add("Health Connect") }
                            add("Location")
                        }.distinct().forEach { p ->
                            Panel(corner = 6.dp) { Text(p, style = words(13f, t.text), modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) }
                        }
                    }
                }
                else -> {
                    Text("How should Skye show up?", style = words(26f, t.text, FontWeight.SemiBold, 1.2f))
                    listOf("home" to ("Skye home screen (recommended)" to "Replaces your home screen. Everything Skye knows meets on Home."), "widget" to ("Just a widget" to "Keep your home screen. Add Skye as one widget.")).forEach { (k, v) ->
                        val on = place == k
                        Panel(edge = if (on) t.accent else t.edge, fill = if (on) t.sel else t.panel, onClick = { place = k }) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(v.first, style = words(16f, t.text, FontWeight.SemiBold))
                                Text(v.second, style = words(13f, t.sub, lineHeight = 1.4f))
                            }
                        }
                    }
                    Kicker("LOOK", modifier = Modifier.padding(top = 4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(Look.LIGHT to "Light", Look.DARK to "Dark", Look.AUTO to "Match phone").forEach { (l, name) ->
                            val on = SkyePrefs.look == l
                            Panel(Modifier.weight(1f), edge = if (on) t.accent else t.edge, fill = if (on) t.sel else t.panel, onClick = { SkyePrefs.setLook(context, l) }) {
                                Column(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                                    val sw = when (l) {
                                        Look.LIGHT -> Brush.linearGradient(listOf(Color(0xFFF4F7FC), Color(0xFFF4F7FC)))
                                        Look.DARK -> Brush.linearGradient(listOf(Color(0xFF050608), Color(0xFF050608)))
                                        Look.AUTO -> Brush.horizontalGradient(0f to Color(0xFFF4F7FC), 0.5f to Color(0xFFF4F7FC), 0.5f to Color(0xFF050608), 1f to Color(0xFF050608))
                                    }
                                    Box(Modifier.size(30.dp).background(when (l) { Look.LIGHT -> Color(0xFF1F5EFF); Look.DARK -> Color(0xFFFF6A13); else -> t.sub }).padding(2.dp).background(sw))
                                    Text(name, style = words(13f, t.text, FontWeight.SemiBold))
                                }
                            }
                        }
                    }
                }
            }
        }
        when (step) {
            3 -> PrimaryButton("Start using Skye", {
                if (place == "home") onHomeApp() else onWidget()
                onDone()
            }, Modifier.fillMaxWidth(), height = 56.dp)
            2 -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryButton("Allow", { onGrant(helps); step = 3 }, Modifier.fillMaxWidth(), height = 56.dp)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton("Not now", { step = 3 }, color = t.sub) }
            }
            else -> PrimaryButton("Next", { step++ }, Modifier.fillMaxWidth(), height = 56.dp, enabled = step != 1 || helps.isNotEmpty())
        }
    }
}

/** Skye's mark: the three arcs of her ring and the orange diamond. */
@Composable
private fun Mark() {
    val t = T
    Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(150.dp)) {
            val k = size.width / 150f
            val c = Offset(75f * k, 75f * k)
            drawCircle(t.line.copy(alpha = 0.4f), 72f * k, c, style = Stroke(1f * k))
            drawCircle(t.tick, 66f * k, c, style = Stroke(5f * k, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f * k, 7.6f * k))))
            val r = 56f * k
            listOf(-90f to t.c1, 30f to t.c2, 150f to t.c3).forEach { (s, col) -> drawArc(col, s, 107f, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(4f * k)) }
            rotate(45f, Offset(75f * k, 68f * k)) { drawRect(t.skye, Offset(69f * k, 62f * k), Size(12f * k, 12f * k)) }
        }
        Text("SKYE", style = words(15f, t.text, FontWeight.Bold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.2f, androidx.compose.ui.unit.TextUnitType.Em)), modifier = Modifier.padding(top = 46.dp))
    }
}
