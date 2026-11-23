package com.jarvis.app.ui.skye

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.app.brain.InterventionAction
import com.jarvis.app.brain.RecScope
import com.jarvis.app.brain.Recommendation
import com.jarvis.app.ui.HomeUiState
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * MONEY (canvas "Money"): OVERVIEW is what is safe to spend today, the balance and Fuliza, the month against its budget
 * with a bar a day, and what is coming; ACTIVITY is the last week of M-Pesa, by day, each line saying whether it counted
 * as spending. All from M-Pesa's own alerts on this phone.
 */
@Composable
fun SkyeMoney(
    state: HomeUiState,
    money: MoneyView?,
    access: Boolean,
    now: ZonedDateTime,
    insets: PageInsets,
    onTurnOn: () -> Unit,
    onTell: () -> Unit,
    onRecAct: (Recommendation, InterventionAction) -> Unit,
    onRecHide: (Recommendation, Boolean) -> Unit,
) {
    val t = T
    val on = access && money?.known == true
    var view by rememberSaveable { mutableIntStateOf(0) }
    var how by rememberSaveable { mutableStateOf(false) }
    PageColumn(insets, gap = 14.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("MONEY", style = words(28f, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)))
                Text(now.format(DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)).uppercase() + " · DAY ${now.dayOfMonth} OF ${now.toLocalDate().lengthOfMonth()}", style = mono(12f, t.sub, 0.06f), maxLines = 1)
            }
            if (on) Segmented(listOf("Overview", "Activity"), view, { view = it }, Modifier.width(168.dp))
        }
        if (!on) {
            Panel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Kicker("MONEY IS OFF", t.skyeText)
                    Text(if (access) "No M-Pesa alerts read yet" else "Skye can't see your money yet", style = words(20f, t.text, FontWeight.SemiBold, 1.25f))
                    Text(
                        if (access) "Skye reads each M-Pesa alert as it arrives. The first one sets your balance; safe-to-spend follows."
                        else "Turn on money notifications and Skye works out what is safe to spend each day — from M-Pesa and bank alerts, on this phone.",
                        style = words(14f, t.sub, lineHeight = 1.5f),
                    )
                    listOf("Reads only money alerts you allow", "Never your PIN, chats or SMS inbox", "Nothing leaves this phone").forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("✓", style = words(14f, t.accentText, FontWeight.Bold))
                            Text(line, style = words(14f, t.text))
                        }
                    }
                    if (!access) PrimaryButton("Turn on money", onTurnOn, Modifier.fillMaxWidth())
                }
            }
            return@PageColumn
        }
        money!!
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (view == 0) {
                Panel {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Kicker("SAFE TO SPEND TODAY")
                        Text("KSh " + (money.safeToday?.let { MoneyView.fmt(it) } ?: "—"), style = words(42f, t.text, FontWeight.SemiBold, 1.05f))
                        LinkText(if (how) "Hide how" else "How does Skye know?", { how = !how }, color = t.skyeText)
                        if (how) Text(money.explain, style = words(13f, t.sub, lineHeight = 1.45f))
                        Hairline(Modifier.padding(top = 6.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("M-Pesa balance" + money.balanceAsOf.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(), style = words(12f, if (money.balanceAsOf.isNotBlank()) t.warn else t.sub))
                                Text(money.balance?.let { MoneyView.fmt(it) } ?: "—", style = mono(16f, t.text))
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Fuliza owed", style = words(12f, t.sub))
                                Text(MoneyView.fmt(money.fuliza), style = mono(16f, if (money.fuliza > 0) t.warn else t.text))
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        Text("This month", style = words(14f, t.text), modifier = Modifier.weight(1f))
                        Text("${MoneyView.fmt(money.monthSpent)} of ${MoneyView.fmt(money.monthBudget)}", style = mono(14f, t.text))
                    }
                    Box(Modifier.fillMaxWidth().height(16.dp)) {
                        Canvas(Modifier.fillMaxSize()) {
                            val y = 4.dp.toPx()
                            drawRect(t.off, Offset(0f, y), Size(size.width, 8.dp.toPx()))
                            drawRect(if (money.monthSpent > money.monthBudget) t.warn else t.c1, Offset(0f, y), Size(size.width * money.monthFraction, 8.dp.toPx()))
                            drawRect(t.text, Offset(size.width * money.todayFraction - 1f, 0f), Size(2.dp.toPx(), size.height))
                        }
                    }
                    Text(pace(money), style = words(13f, t.sub))
                    val max = (money.daily.maxOrNull() ?: 0).coerceAtLeast(1)
                    Row(Modifier.fillMaxWidth().height(48.dp).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                        money.daily.forEachIndexed { i, v ->
                            Box(Modifier.weight(1f).height((v.toFloat() / max * 44f).coerceAtLeast(if (v > 0) 2f else 1f).dp).background(if (i == money.daily.lastIndex) t.skye else t.bar))
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Text("1 ${now.format(DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)).uppercase()}", style = mono(11f, t.sub))
                        Text("EACH DAY", style = mono(11f, t.sub), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Text("TODAY", style = mono(11f, t.sub))
                    }
                }
                if (money.comingUp.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
                        Kicker("COMING UP")
                        money.comingUp.forEachIndexed { i, c ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(c.what, style = words(15f, t.text))
                                Text(" " + c.note, style = words(13f, t.sub), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(c.amount, style = mono(14f, t.text))
                            }
                            if (i < money.comingUp.lastIndex) Hairline()
                        }
                    }
                }
                state.moneyInsight?.tips?.firstOrNull()?.takeIf { state.recs?.tabs?.get(RecScope.MONEY).isNullOrEmpty() }?.let { tip ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Diamond(t.skye, 7.dp, Modifier.padding(top = 7.dp))
                        Text(tip, style = words(14f, t.text, lineHeight = 1.45f))
                    }
                }
            } else {
                if (money.groups.isEmpty()) Text("Nothing in the last seven days.", style = words(15f, t.sub))
                money.groups.forEach { g ->
                    Column {
                        Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 4.dp)) {
                            Text(g.day, style = mono(11f, t.sub, 0.12f), modifier = Modifier.weight(1f))
                            Text(g.net, style = mono(11f, t.sub, 0.12f))
                        }
                        g.rows.forEach { r ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    Text(r.name, style = words(15f, t.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(r.meta, style = words(12f, t.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(r.amount, style = mono(14f, if (r.incoming) t.good else t.text))
                            }
                            Hairline()
                        }
                    }
                }
            }
        }
        val rec = state.recs?.tabs?.get(RecScope.MONEY)?.firstOrNull()
        if (rec != null && view == 0) {
            TipPanel(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 14.dp, top = 12.dp, end = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Kicker("SKYE · MONEY", t.skyeText)
                        Text(rec.title, style = words(15f, t.text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    rec.actions.lastOrNull()?.let { a -> SkyeButton(a.label, { onRecAct(rec, a) }) }
                    QuietButton("×", { onRecHide(rec, false) })
                }
            }
        }
    }
}

private fun pace(m: MoneyView): String {
    val f = m.monthFraction
    val d = m.todayFraction
    return when {
        m.monthSpent == 0 -> "Nothing counted as spending this month yet. The line marks today."
        f > d + 0.08f -> "Spending faster than the month. The line marks today."
        f < d - 0.08f -> "Spending slower than the month — good. The line marks today."
        else -> "Spending about with the month. The line marks today."
    }
}
