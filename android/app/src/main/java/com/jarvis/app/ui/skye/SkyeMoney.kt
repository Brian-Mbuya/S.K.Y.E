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
                Panel {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Today's money, from what he should save and his usual day (2026-12-01, Brian: "rebuild it with the
                        // amount i should save based on my finances"). No budget to type.
                        val c = money.coach
                        val day = DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)
                        if (c?.usualDaily == null) {
                            Kicker("TODAY")
                            Text("Learning your usual day", style = words(22f, t.text, FontWeight.SemiBold))
                            Text("A week of M-Pesa alerts and Skye knows what a normal day costs you.", style = words(13f, t.sub))
                        } else {
                            val next = c.nextMoney?.format(day)
                            val left = money.balance ?: c.balance ?: 0
                            // Over today's money (a big day): the hero is what is feasible from tomorrow, not a red minus
                            // (2026-12-01, Brian: "if there's a big spend adjust accordingly that day to something feasible").
                            if (c.todayLeft < 0 && c.daysLeft > 1) {
                                Kicker("FROM TOMORROW" + (next?.let { " · TO ${it.uppercase()}" } ?: ""))
                                Text("KSh ${MoneyView.fmt(c.perDayAfter)} a day", style = words(38f, if (c.perDayAfter < c.usualDaily) t.warn else t.text, FontWeight.SemiBold, 1.05f), maxLines = 1)
                                Text("TODAY ${MoneyView.fmt(c.spentToday)} · USUAL DAY ${MoneyView.fmt(c.usualDaily)}", style = mono(11f, t.sub, 0.06f))
                            } else {
                                Kicker("LEFT TODAY")
                                Text("KSh " + MoneyView.fmt(c.todayLeft.coerceAtLeast(0)), style = words(38f, t.text, FontWeight.SemiBold, 1.05f), maxLines = 1)
                                Text("OF ${MoneyView.fmt(c.todayAllowance)} · USUAL DAY ${MoneyView.fmt(c.usualDaily)}", style = mono(11f, t.sub, 0.06f))
                            }
                            when (c.status) {
                                com.jarvis.app.sensors.MoneyCoach.Status.BROKE ->
                                    Text(
                                        "Prepare to be broke" + (c.runsOut?.let { " by ${it.format(day)}" } ?: "") + ". KSh ${MoneyView.fmt(left)} left" + (next?.let { ", next money about $it." } ?: "."),
                                        style = words(14f, t.warn, FontWeight.SemiBold, 1.35f),
                                    )
                                com.jarvis.app.sensors.MoneyCoach.Status.TIGHT ->
                                    Text("Tight: KSh ${MoneyView.fmt(c.perDayAfter)} a day" + (next?.let { " until $it" } ?: "") + ".", style = words(14f, t.warn, FontWeight.SemiBold))
                                else -> Text("Lasts" + (next?.let { " to the next money, about $it" } ?: " the period") + ".", style = words(14f, t.good, FontWeight.SemiBold))
                            }
                        }
                        // A silent source is said, with the fix one tap away (v3 T2): no alert read for over a day.
                        if (money.balanceAsOf.isNotBlank()) {
                            val ctx = androidx.compose.ui.platform.LocalContext.current
                            Text("No M-Pesa alerts since ${money.balanceAsOf.removePrefix("as of ")} — check notification access.", style = words(13f, t.warn, lineHeight = 1.35f))
                            LinkText("Open notification access", { runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } })
                        }
                        LinkText(if (how) "Hide how" else "How does Skye know?", { how = !how }, color = t.skyeText)
                        if (how) Text(money.explain, style = words(13f, t.sub, lineHeight = 1.45f))
                        Hairline(Modifier.padding(top = 6.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("M-Pesa" + money.balanceAsOf.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(), style = words(12f, if (money.balanceAsOf.isNotBlank()) t.warn else t.sub))
                                Text(money.balance?.let { MoneyView.fmt(it) } ?: "—", style = mono(16f, t.text))
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Loan", style = words(12f, t.sub))
                                Text(MoneyView.fmt(money.fuliza), style = mono(16f, t.text))
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Saved", style = words(12f, t.sub))
                                Text((if (money.saved > 0) "+" else "") + MoneyView.fmt(money.saved), style = mono(16f, t.good))
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // What to save this period: Skye's figure from what came in and his usual days, or his own; a tap changes it.
                    money.coach?.let { c ->
                        Row(
                            Modifier.fillMaxWidth().clip(cut(4.dp)).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                money.periodStart?.let { start -> com.jarvis.app.sensors.MoneySavings.answer(ctx, start, null) }
                                onMoneyChanged()
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("SAVE THIS PERIOD", style = mono(11f, t.sub, 0.1f), modifier = Modifier.weight(1f))
                            Text(if (c.saveTarget <= 0 && c.savedSoFar <= 0) "— ✎" else "${MoneyView.fmt(c.savedSoFar)} / ${MoneyView.fmt(c.saveTarget)} ✎", style = mono(14f, t.text))
                        }
                        if (c.saveTarget <= 0 && c.savedSoFar <= 0) {
                            // Nothing to save is said with why, not drawn as an empty "0 / 0" bar (2026-12-01).
                            Text(
                                if (c.cameIn > 0) "Nothing spare: KSh ${MoneyView.fmt(c.cameIn)} came in, about what your usual days to the next money cost." else "Skye sets one when money comes in.",
                                style = words(12f, t.sub, lineHeight = 1.35f),
                            )
                        } else {
                            Box(Modifier.fillMaxWidth().height(10.dp)) {
                                Canvas(Modifier.fillMaxSize()) {
                                    drawRect(t.off, Offset(0f, 1.dp.toPx()), Size(size.width, 8.dp.toPx()))
                                    val f = if (c.saveTarget <= 0) 1f else (c.savedSoFar.toFloat() / c.saveTarget).coerceIn(0f, 1f)
                                    drawRect(t.good, Offset(0f, 1.dp.toPx()), Size(size.width * f, 8.dp.toPx()))
                                }
                            }
                            if (c.saveTarget > c.savedSoFar && c.canSave < c.saveTarget - c.savedSoFar) Text(if (c.canSave <= 0) "Nothing to spare this time." else "KSh ${MoneyView.fmt(c.canSave)} can still go aside.", style = words(12f, t.sub))
                        }
                        // The days until the next money: lit while his balance covers a usual day, red where it does not.
                        if (c.usualDaily != null && c.daysLeft in 2..31) {
                            val covered = ((c.balance ?: 0) / c.usualDaily).coerceAtLeast(0)
                            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                (0 until c.daysLeft).forEach { d -> Box(Modifier.weight(1f).height(10.dp).background(if (d < covered) t.c1 else t.warn.copy(alpha = 0.7f))) }
                            }
                            Text("${c.daysLeft} days to the next money · ${minOf(covered, c.daysLeft)} covered", style = mono(10f, t.sub, 0.06f))
                        }
                    }
                    // The last seven days with the daily-target line (M4).
                    val line = money.coach?.usualDaily ?: money.target
                    val max = maxOf(money.daily.maxOrNull() ?: 0, line, 1)
                    Box(Modifier.fillMaxWidth().height(52.dp).padding(top = 4.dp)) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                            money.daily.forEachIndexed { i, v ->
                                Box(Modifier.weight(1f).height((v.toFloat() / max * 46f).coerceAtLeast(if (v > 0) 2f else 1f).dp).background(if (i == money.daily.lastIndex) t.skye else t.bar))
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
                            Text(d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH).uppercase(), style = mono(10f, if (back == 0) t.skyeText else t.sub), modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1)
                        }
                    }
                }
                if (money.comingUp.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
                        Kicker("COMING UP")
                        money.comingUp.forEachIndexed { i, c ->
                            // His saving can be changed here: a tap clears it and HOME asks again (2026-12-01).
                            val saving = c.what == "Saving" && money.periodStart != null
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = saving, role = Role.Button) {
                                    money.periodStart?.let { start -> com.jarvis.app.sensors.MoneySavings.answer(ctx, start, null) }
                                    onMoneyChanged()
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(c.what + if (saving) " ✎" else "", style = words(15f, t.text))
                                Text(" " + c.note, style = words(13f, t.sub), modifier = Modifier.weight(1f))
                                Text(c.amount, style = mono(14f, t.text))
                            }
                            if (i < money.comingUp.lastIndex) Hairline()
                        }
                    }
                }
                // Every money habit Skye found, not only the first (2026-12-01: five of six tips were worked out and never
                // shown), with the bills it learned to pay on a rhythm.
                // The bills Skye learned, as rows: who, how often, when next, how much (2026-12-01).
                if (money.bills.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Kicker("BILLS SKYE LEARNED", t.sub)
                        money.bills.take(5).forEach { b ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(b.payee, style = words(14f, t.text), modifier = Modifier.weight(1f))
                                Text("every ${b.everyDays} d · " + b.nextDue.format(DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)), style = mono(11f, t.sub))
                                Text(MoneyView.fmt(b.usualKes), style = mono(13f, t.text))
                            }
                        }
                    }
                }
                val shownRec = state.recs?.tabs?.get(RecScope.MONEY)?.firstOrNull()?.title
                val moneyTips = state.moneyInsight?.tips.orEmpty().filterNot { tip -> shownRec != null && tip.startsWith(shownRec.removeSuffix(".").take(30)) }
                    // The coach already says a big day at the top.
                    .filterNot { tip -> money.coach?.usualDaily != null && tip.startsWith("Today's KSh") }.take(3)
                moneyTips.forEach { tip ->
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
