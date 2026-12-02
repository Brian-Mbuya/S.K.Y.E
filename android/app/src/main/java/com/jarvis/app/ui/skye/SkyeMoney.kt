package com.jarvis.app.ui.skye

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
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
    onSetup: () -> Unit = {},
    onMoneyChanged: () -> Unit = {},
) {
    val t = T
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val on = access && money?.known == true
    var view by rememberSaveable { mutableIntStateOf(0) }
    var how by rememberSaveable { mutableStateOf(false) }
    PageColumn(insets, gap = 14.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // One line at any text size (2026-12-01: "MONE / Y" at the largest size): it shrinks to fit beside the tabs.
                var titleSize by remember { mutableStateOf(28f) }
                Text("MONEY", style = words(titleSize, t.text, FontWeight.SemiBold).copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.04f, androidx.compose.ui.unit.TextUnitType.Em)), maxLines = 1, softWrap = false, onTextLayout = { if (it.didOverflowWidth && titleSize > 18f) titleSize -= 2f })
                // The money period's day, which is what the page counts (2026-12-01), short enough not to be cut by the tabs.
                Text(money?.let { "DAY ${it.dayOfMonth} OF ${it.daysInMonth}" } ?: now.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)).uppercase(), style = mono(12f, t.sub, 0.06f), maxLines = 1)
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
                // Drawn, not told (2026-12-01, Brian: "that ui is terrible"): a ring of the days the money covers with the day's
                // figure in it, three numbers, the days to the next money as blocks, the week's bars. Words only where a
                // number cannot say it.
                val c = money.coach
                val dayFmt = DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)
                val usual = c?.usualDaily
                val tone =
                    when (c?.status) {
                        com.jarvis.app.sensors.MoneyCoach.Status.BROKE -> t.warn
                        com.jarvis.app.sensors.MoneyCoach.Status.TIGHT -> t.skye
                        else -> t.good
                    }
                Panel {
                    Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (c == null || usual == null) {
                            Kicker("LEARNING YOUR USUAL DAY")
                            Text(money.balance?.let { "KSh ${MoneyView.fmt(it)}" } ?: "—", style = words(40f, t.text, FontWeight.SemiBold))
                            Text("BALANCE", style = mono(11f, t.sub, 0.1f))
                        } else {
                            val over = c.todayLeft < 0 && c.daysLeft > 1
                            val figure = if (over) c.perDayAfter else c.todayLeft.coerceAtLeast(0)
                            val covered = ((c.balance ?: 0) / usual).coerceAtLeast(0)
                            val share = if (c.daysLeft <= 0) 1f else (covered.toFloat() / c.daysLeft).coerceIn(0f, 1f)
                            Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
                                Canvas(Modifier.fillMaxSize()) {
                                    val w = 12.dp.toPx()
                                    val inset = w / 2
                                    val arc = Size(size.width - w, size.height - w)
                                    drawArc(t.off, 135f, 270f, false, Offset(inset, inset), arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                                    drawArc(tone, 135f, 270f * share, false, Offset(inset, inset), arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(if (over) "FROM TOMORROW" else "LEFT TODAY", style = mono(10f, t.sub, 0.12f))
                                    Text(MoneyView.fmt(figure), style = words(46f, t.text, FontWeight.SemiBold, 1.0f), maxLines = 1)
                                    Text(if (over) "KSh A DAY" else "KSh", style = mono(11f, t.sub, 0.1f))
                                }
                                // The days the money lasts, under the figure, as the ring's own words.
                                Text(
                                    "${minOf(covered, c.daysLeft)} / ${c.daysLeft} DAYS",
                                    style = mono(11f, tone, 0.1f, FontWeight.Bold),
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
                                )
                            }
                            // One chip when something is wrong; nothing when all is well.
                            val chip =
                                when {
                                    c.status == com.jarvis.app.sensors.MoneyCoach.Status.BROKE -> c.runsOut?.takeIf { it.isAfter(now.toLocalDate()) }?.let { "BROKE BY " + it.format(dayFmt).uppercase() } ?: "LESS THAN A DAY LEFT"
                                    over -> "BIG DAY · ${MoneyView.fmt(c.spentToday)}"
                                    else -> null
                                }
                            chip?.let { Text(it, style = mono(12f, t.warn, 0.1f, FontWeight.Bold), modifier = Modifier.clip(cut(4.dp)).background(t.warn.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 5.dp)) }
                        }
                        // A silent source is said, with the fix one tap away (v3 T2).
                        if (money.balanceAsOf.isNotBlank()) {
                            LinkText("No M-Pesa alerts since ${money.balanceAsOf.removePrefix("as of ")} · fix", { runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }, color = t.warn)
                        }
                    }
                }
                // Three numbers, one row.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    @Composable
                    fun Tile(label: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier, bar: Float? = null, onClick: (() -> Unit)? = null) =
                        Panel(modifier, onClick = onClick) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(label, style = mono(10f, t.sub, 0.1f), maxLines = 1)
                                Text(value, style = mono(16f, color, weight = FontWeight.SemiBold), maxLines = 1)
                                bar?.let { f ->
                                    Box(Modifier.fillMaxWidth().height(4.dp).background(t.off)) { Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).height(4.dp).background(t.good)) }
                                }
                            }
                        }
                    Tile(if (money.fuliza > 0) "M-PESA · FULIZA ${MoneyView.fmt(money.fuliza)}" else "M-PESA", money.balance?.let { MoneyView.fmt(it) } ?: "—", if (money.fuliza > 0) t.warn else t.text, Modifier.weight(1f))
                    Tile("USUAL DAY", usual?.let { MoneyView.fmt(it) } ?: "…", t.text, Modifier.weight(1f))
                    Tile(
                        "SAVE ✎",
                        if (c == null || (c.saveTarget <= 0 && c.savedSoFar <= 0)) "—" else "${MoneyView.fmt(c.savedSoFar)}/${MoneyView.fmt(c.saveTarget)}",
                        t.good,
                        Modifier.weight(1f),
                        bar = c?.takeIf { it.saveTarget > 0 }?.let { it.savedSoFar.toFloat() / it.saveTarget },
                        onClick = { money.periodStart?.let { start -> com.jarvis.app.sensors.MoneySavings.answer(ctx, start, null) }; onMoneyChanged() },
                    )
                }
                // The days to the next money: a block a day, lit while the balance covers a usual day, red where it does not.
                if (c != null && usual != null && c.daysLeft in 2..31) {
                    val covered = ((c.balance ?: 0) / usual).coerceAtLeast(0)
                    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Its name above it, as the chart below has (2026-12-03: "NEXT MONEY" sat between the two strips and
                        // read as the chart's title).
                        c.nextMoney?.let { Text("UNTIL NEXT MONEY · ${it.format(dayFmt).uppercase()}", style = mono(10f, t.sub, 0.1f)) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            (0 until c.daysLeft).forEach { d ->
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Box(Modifier.fillMaxWidth().height(16.dp).background(if (d < covered) tone else t.warn.copy(alpha = 0.35f)))
                                    if (c.daysLeft <= 10) Text(now.toLocalDate().plusDays(d.toLong()).dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, Locale.ENGLISH), style = mono(10f, if (d == 0) t.skyeText else t.sub))
                                }
                            }
                        }
                    }
                }
                // The last seven days against his usual day.
                Column(Modifier.fillMaxWidth().padding(top = 6.dp, start = 2.dp, end = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("LAST 7 DAYS · LINE = USUAL DAY", style = mono(10f, t.sub, 0.1f))
                    val line = usual ?: money.target
                    val max = maxOf(money.daily.maxOrNull() ?: 0, line, 1)
                    Box(Modifier.fillMaxWidth().height(56.dp)) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                            money.daily.forEachIndexed { i, v ->
                                Box(Modifier.weight(1f).height((v.toFloat() / max * 52f).coerceAtLeast(if (v > 0) 2f else 1f).dp).background(if (i == money.daily.lastIndex) t.skye else if (v > line) t.warn.copy(alpha = 0.6f) else t.bar))
                            }
                        }
                        Canvas(Modifier.fillMaxSize()) {
                            val y = size.height * (1f - line.toFloat() / max)
                            drawLine(t.text.copy(alpha = 0.6f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (6 downTo 0).forEach { back ->
                            val d = now.toLocalDate().minusDays(back.toLong())
                            Text(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, Locale.ENGLISH), style = mono(10f, if (back == 0) t.skyeText else t.sub), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1)
                        }
                    }
                }
                // Bills on a rhythm, as chips: who, when, how much.
                if (money.bills.isNotEmpty()) {
                    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        money.bills.take(4).forEach { b ->
                            Text(
                                "${b.payee} · ${b.nextDue.format(dayFmt)} · ${MoneyView.fmt(b.usualKes)}",
                                style = mono(11f, t.text),
                                modifier = Modifier.clip(cut(4.dp)).background(t.panel).padding(horizontal = 8.dp, vertical = 5.dp),
                                maxLines = 1,
                            )
                        }
                    }
                }
                // One habit worth knowing, one line; the rest a tap away.
                val shownRec = state.recs?.tabs?.get(RecScope.MONEY)?.firstOrNull()?.title
                val moneyTips = state.moneyInsight?.tips.orEmpty().filterNot { tip -> shownRec != null && tip.startsWith(shownRec.removeSuffix(".").take(30)) }
                    .filterNot { tip -> usual != null && tip.startsWith("Today's KSh") }
                // One voice at a time: with Skye's card at the foot of the page, no second insight above it.
                if (moneyTips.isNotEmpty() && shownRec == null) {
                    var allTips by rememberSaveable { mutableStateOf(false) }
                    Column(Modifier.fillMaxWidth().clip(cut(4.dp)).clickable { allTips = !allTips }.padding(horizontal = 2.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        (if (allTips) moneyTips else moneyTips.take(1)).forEach { tip ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Diamond(t.skye, 7.dp, Modifier.padding(top = 6.dp))
                                Text(tip, style = words(13f, t.sub, lineHeight = 1.4f), maxLines = if (allTips) 6 else 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (moneyTips.size > 1 && !allTips) Text("+${moneyTips.size - 1}", style = mono(11f, t.skyeText))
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
                        Text(rec.title, style = words(15f, t.text, FontWeight.SemiBold))
                    }
                    rec.actions.lastOrNull()?.let { a -> SkyeButton(a.label, { onRecAct(rec, a) }) }
                    QuietButton("×", { onRecHide(rec, false) })
                }
            }
        }
    }
}

private fun pace(m: MoneyView): String {
    // Pace claims need three days of data (U3); the run-out day comes from MoneyView (T5).
    return when {
        m.learning -> "Skye is still learning your pace."
        m.over > 0 -> "Over budget. The line marks today."
        m.runsOut.isNotBlank() -> "Runs out ${m.runsOut} at this pace."
        m.monthSpent == 0 -> "Nothing counted as spending yet. The line marks today."
        else -> "On pace to last the ${m.periodNoun}. The line marks today."
    }
}
