package com.jarvis.app.ui.skye

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jarvis.app.sensors.MoneyPlan

/**
 * YOUR MONEY, YOUR WAY (canvas "MoneySetup", v3 T3): how often money comes, how much to spend each period, and the daily
 * target worked out from it (or his own). Skye never changes these by itself. START TRACKING saves the plan.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkyeMoneySetup(insets: PageInsets, onClose: () -> Unit) {
    val t = T
    val context = LocalContext.current
    var plan by remember { mutableStateOf(MoneyPlan.load(context)) }
    PageColumn(insets, gap = 12.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("YOUR MONEY, YOUR WAY", style = words(26f, t.text, FontWeight.SemiBold, 1.2f))
                Text("You set it. Skye only suggests changes later.", style = words(14f, t.sub, lineHeight = 1.35f))
            }
            IconBox(SkyeIcons.Close, "Close", onClose, iconSize = 18.dp)
        }
        Kicker("1 · HOW OFTEN DO YOU GET MONEY?")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MoneyPlan.Period.entries.forEach { p ->
                Chip(p.label, plan.period == p) { plan = plan.copy(period = p, budget = MoneyPlan.defaultBudget(p), dailyOverride = null) }
            }
        }
        Kicker(if (plan.period == MoneyPlan.Period.VARIES) "2 · HOW MUCH PER WEEK, ROUGHLY?" else "2 · HOW MUCH TO SPEND EACH ${plan.period.unit.uppercase()}?")
        Panel {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Step("−", "Less") { plan = plan.copy(budget = (plan.budget - 100).coerceAtLeast(100), dailyOverride = null) }
                Text("KSh ${MoneyView.fmt(plan.budget)}", style = words(30f, t.text, FontWeight.SemiBold), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Step("+", "More") { plan = plan.copy(budget = plan.budget + 100, dailyOverride = null) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MoneyPlan.quickPicks(plan.period).forEach { q -> Chip(MoneyView.fmt(q), plan.budget == q, Modifier.weight(1f)) { plan = plan.copy(budget = q, dailyOverride = null) } }
        }
        if (plan.period == MoneyPlan.Period.WEEK || plan.period == MoneyPlan.Period.VARIES) {
            // The day this week's money lasts until (his "till Saturday"); none chosen is Monday to Sunday.
            Kicker("LASTS UNTIL")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                java.time.DayOfWeek.entries.forEach { d ->
                    Chip(d.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.ENGLISH), (plan.endsOn ?: java.time.DayOfWeek.SUNDAY) == d, Modifier.weight(1f).semantics { contentDescription = "Lasts until " + d.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) }) {
                        plan = plan.copy(endsOn = d.takeIf { it != java.time.DayOfWeek.SUNDAY })
                    }
                }
            }
        }
        Kicker("3 · DAILY TARGET")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    append("About ")
                    pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold))
                    append("KSh ${MoneyView.fmt(plan.dailyTarget)}")
                    pop()
                    append(" a day — " + if (plan.dailyOverride == null) "worked out from your budget" else "set by you")
                },
                style = words(15f, t.text, lineHeight = 1.35f),
                modifier = Modifier.weight(1f),
            )
            Step("−", "Lower daily target") { plan = plan.copy(dailyOverride = (plan.dailyTarget - 10).coerceAtLeast(10)) }
            Spacer(Modifier.size(6.dp))
            Step("+", "Raise daily target") { plan = plan.copy(dailyOverride = plan.dailyTarget + 10) }
        }
        Panel {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Kicker("SAVINGS · AUTOMATIC", t.skyeText)
                Text("Saving to M-Shwari, KCB M-Pesa, Lock Savings or your bank? Skye spots it from the confirmation message and keeps it out of spending.", style = words(14f, t.text, lineHeight = 1.45f))
                Text("Save through a person, chama or SACCO? Skye asks once the first time it sees it.", style = words(13f, t.sub, lineHeight = 1.4f))
            }
        }
        Spacer(Modifier.weight(1f))
        PrimaryButton("Start tracking", {
            MoneyPlan.save(context, plan.copy(chosen = true))
            onClose()
        }, Modifier.fillMaxWidth(), height = 52.dp)
    }
}

@Composable
private fun Chip(label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = T
    // Sized to its words (a Panel fills the row): the edge, then the fill, both cut.
    Box(
        modifier.heightIn(min = 44.dp).clip(cut(8.dp)).background(if (on) t.accent else t.edge).clickable(role = Role.Button, onClick = onClick).padding(1.dp).clip(cut(8.dp)).background(if (on) t.accent else t.panel),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = words(14f, if (on) t.onAccent else t.text, FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), maxLines = 1)
    }
}
@Composable
private fun Step(glyph: String, label: String, onClick: () -> Unit) {
    val t = T
    Box(Modifier.size(48.dp).clip(cut(8.dp)).background(t.iconBg).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(glyph, style = words(20f, t.iconFg))
    }
}
