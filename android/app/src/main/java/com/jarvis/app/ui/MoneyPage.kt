package com.jarvis.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneyLabels
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/*
 * MONEY (redesign 2026-11-19, the canvas's "Money · v2" page): OVERVIEW, TRANSACTIONS, HABITS. Every number is his M-Pesa
 * ledger's (ACTUAL) or worked out from it (PREDICTED, said so); categories are his own labels, and a payment he has not
 * labelled is counted as Unlabelled, never guessed. Only spending (Money.isSpend) counts toward a budget.
 */

private val Violet = Color(0xFFB49CFF)
private val VioletSoft = Color(0xFFCDBEFF)
private val Peach = Color(0xFFFFB27A)
private val Track = Color(0xFF1E1813)

private fun kes(x: Double) = com.jarvis.app.sensors.MoneyInsights.kes(x)

private fun catTint(c: String): Color =
    when (c) {
        "Food" -> Hud.Orange
        "Transport" -> Hud.Teal
        "Airtime" -> Violet
        "Shopping" -> Peach
        "Bills" -> Hud.RedText
        "People" -> VioletSoft
        "Cash out" -> Hud.Muted
        "Unlabelled" -> Hud.Amber
        else -> Hud.Faint
    }

@Composable
internal fun MoneyTabs(state: HomeUiState, actions: HomeActions, onLabel: (LedgerRow) -> Unit) {
    val m = state.money
    if (m == null && state.ledgerMonth.isEmpty()) {
        HudTitle("MONEY", Violet, Hud.VioletLine)
        Text("No M-Pesa messages read yet. Skye reads them as they arrive.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(top = 16.dp))
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Segmented(listOf("OVERVIEW", "TRANSACTIONS", "HABITS"), tab, Violet, Modifier.padding(top = 4.dp)) { tab = it }
    when (tab) {
        1 -> MoneyTransactions(state, onLabel)
        2 -> MoneyHabits(state)
        else -> MoneyOverview(state, onLabel)
    }
}

/** Spending payments of this month (the 10-29 rule for sends), each with its category. */
private fun spends(rows: List<LedgerRow>): List<LedgerRow> = rows.filter { Money.isSpend(it, rows) }

@Composable
private fun MoneyOverview(state: HomeUiState, onLabel: (LedgerRow) -> Unit) {
    val m = state.money
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val rows = state.ledgerMonth
    val spent = spends(rows)
    // Today's budget left: what Skye's daily budget leaves after today's spending (a forecast from his own pace).
    m?.let { s ->
        val left = (s.today.budgetKes - s.today.spentKes)
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text("SAFE TO SPEND TODAY", style = Hud.mono(9.sp, Hud.Faint, 1.sp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (s.today.budgetKes > 0) "~${kes(left.coerceAtLeast(0.0))}" else "—", style = Hud.display(26.sp, if (left < 0) Hud.RedText else Hud.Text))
                    Text("  PREDICTED", style = Hud.mono(8.sp, Violet, 1.sp), modifier = Modifier.padding(bottom = 4.dp))
                }
                if (s.today.budgetKes > 0) Text(if (left < 0) "KSh ${kes(-left)} over today's ${kes(s.today.budgetKes)}" else "of today's KSh ${kes(s.today.budgetKes)} · spent ${kes(s.today.spentKes)}", style = Hud.words(12.sp, Hud.Muted))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("M-PESA", style = Hud.mono(9.sp, Hud.Faint, 1.sp))
                Text(s.position.balanceKes?.let { kes(it) } ?: "—", style = Hud.display(18.sp, Hud.Text))
                s.position.balanceAt?.let { at ->
                    val t = Instant.ofEpochMilli(at).atZone(zone)
                    Text("ACTUAL · " + (if (t.toLocalDate() == today) "" else t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase() + " ") + "%02d:%02d".format(t.hour, t.minute), style = Hud.mono(8.sp, Hud.Faint))
                }
                if (s.position.fulizaOutstandingKes > 0) Text("FULIZA −${kes(s.position.fulizaOutstandingKes)}", style = Hud.mono(10.sp, Hud.RedText), modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
    // The month in three numbers.
    val inKes = rows.filter { it.direction == "in" && it.kind in setOf("receive", "deposit") }.sumOf { it.amountKes }
    val outKes = spent.sumOf { it.amountKes }
    val fees = rows.sumOf { it.feeKes ?: 0.0 }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).border(1.dp, Hud.VioletLine).padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(today.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase() + " 1–${today.dayOfMonth}", style = Hud.mono(9.sp, Hud.Faint, 1.sp), modifier = Modifier.weight(1f))
        Text("IN +${kes(inKes)}", style = Hud.mono(10.sp, Hud.Teal))
        Text("  SPENT −${kes(outKes)}", style = Hud.mono(10.sp, Hud.Text))
        if (fees > 0) Text("  FEES ${kes(fees)}", style = Hud.mono(10.sp, Hud.RedText))
    }
    // Daily spending this month: a bar a day so far, the daily budget dashed, the days to come at his usual (dotted).
    val byDay = spent.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate().dayOfMonth }.mapValues { (_, v) -> v.sumOf { it.amountKes } }
    val days = today.lengthOfMonth()
    val usual = state.moneyInsight?.median ?: 0.0
    val budget = m?.today?.budgetKes ?: 0.0
    val most = maxOf(byDay.values.maxOrNull() ?: 0.0, budget, usual).coerceAtLeast(1.0)
    var sel by remember { mutableIntStateOf(today.dayOfMonth) }
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text("DAILY SPEND · TAP A DAY", style = Hud.mono(9.sp, Violet, 1.sp), modifier = Modifier.weight(1f))
            if (usual > 0) Text("MONTH-END ~${kes(outKes + usual * (days - today.dayOfMonth))}", style = Hud.mono(9.sp, Hud.Muted))
        }
        Row(Modifier.fillMaxWidth().height(78.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            (1..days).forEach { d ->
                val past = d <= today.dayOfMonth
                val v = if (past) byDay[d] ?: 0.0 else usual
                val on = d == sel
                Canvas(Modifier.weight(1f).fillMaxHeight().clickable(enabled = past) { sel = d }) {
                    val h = (size.height * (v / most)).toFloat().coerceAtLeast(if (v > 0) 2f else 0f)
                    if (past) {
                        drawRect(if (budget > 0 && v > budget) Hud.Red else if (on) Violet else Violet.copy(alpha = 0.45f), Offset(0f, size.height - h), Size(size.width, h))
                    } else if (v > 0) {
                        drawRect(Violet.copy(alpha = 0.5f), Offset(0f, size.height - h), Size(size.width, h), style = androidx.compose.ui.graphics.drawscope.Stroke(1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 2f))))
                    }
                    if (budget > 0) {
                        val y = size.height - (size.height * (budget / most)).toFloat()
                        drawLine(Hud.Muted, Offset(0f, y), Offset(size.width, y), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f)))
                    }
                }
            }
        }
        val dayRows = spent.filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate().dayOfMonth == sel }
        val unl = dayRows.count { MoneyLabels.categoryOf(it, state.moneyBook) == "Unlabelled" }
        Text(
            "${today.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} $sel · KSh ${kes(byDay[sel] ?: 0.0)} · ${dayRows.size} payment${if (dayRows.size == 1) "" else "s"}" + if (unl > 0) " · $unl to label" else "",
            style = Hud.words(13.sp, Hud.Text),
        )
        Text("SOLID = ACTUAL · DOTTED = YOUR USUAL DAY (PREDICTED)" + if (budget > 0) " · DASHED = DAILY BUDGET" else "", style = Hud.mono(8.sp, Hud.Faint))
    }
    // Where it went this month, by his labels.
    val byCat = spent.groupBy { MoneyLabels.categoryOf(it, state.moneyBook) }.mapValues { (_, v) -> v.sumOf { it.amountKes } }.toList().sortedByDescending { it.second }
    if (byCat.isNotEmpty() && outKes > 0) {
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("WHERE IT WENT · % OF THIS MONTH", style = Hud.mono(9.sp, Violet, 1.sp))
            byCat.take(5).forEach { (c, v) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(c, style = Hud.words(13.sp, Hud.Text), modifier = Modifier.width(88.dp), maxLines = 1)
                    Box(Modifier.weight(1f).height(6.dp).background(Track)) { Box(Modifier.fillMaxWidth((v / outKes).toFloat().coerceIn(0.02f, 1f)).fillMaxHeight().background(catTint(c))) }
                    Text(kes(v), style = Hud.mono(11.sp, Hud.Muted), modifier = Modifier.width(56.dp).padding(start = 6.dp))
                    Text("${(v * 100 / outKes).toInt()}%", style = Hud.mono(10.sp, Hud.Faint), modifier = Modifier.width(32.dp))
                }
            }
            val top = spent.mapNotNull { MoneyLabels.key(it.counterparty)?.let { k -> k to it } }.groupBy({ it.first }, { it.second }).maxByOrNull { it.value.size }
            top?.takeIf { it.value.size >= 3 }?.let { (_, list) -> Text("TOP SPOT: ${list.first().counterparty?.trim()?.uppercase()} · ${list.size}×", style = Hud.mono(9.sp, Hud.Faint, 1.sp)) }
        }
    }
    // Help Skye learn: one unlabelled payment at a time.
    val next = spent.lastOrNull { MoneyLabels.categoryOf(it, state.moneyBook) == "Unlabelled" }
    next?.let { r ->
        val left = spent.count { MoneyLabels.categoryOf(it, state.moneyBook) == "Unlabelled" }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp).heightIn(min = 44.dp).border(1.dp, Hud.Amber.copy(alpha = 0.5f)).clickable { onLabel(r) }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("HELP SKYE LEARN · $left LEFT", style = Hud.mono(9.sp, Hud.Amber, 1.sp))
                Text("What was ${r.counterparty?.trim() ?: r.kind} (${kes(r.amountKes)})?", style = Hud.words(13.sp, Hud.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("LABEL ›", style = Hud.mono(10.sp, Hud.Amber, 1.sp))
        }
    }
}

/** TRANSACTIONS: this month's ledger by day, newest first, filtered by kind; a tap labels a payment. */
@Composable
private fun MoneyTransactions(state: HomeUiState, onLabel: (LedgerRow) -> Unit) {
    val zone = ZoneId.systemDefault()
    val rows = state.ledgerMonth
    var filter by rememberSaveable { mutableStateOf("ALL") }
    val filters = listOf("ALL", "OUT", "IN", "FEES", "FULIZA")
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        filters.forEach { f ->
            val on = f == filter
            Box(Modifier.heightIn(min = 34.dp).border(1.dp, if (on) Violet else Hud.Line).background(if (on) Violet.copy(alpha = 0.16f) else Color.Transparent).clickable { filter = f }.padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
                Text(f, style = Hud.mono(9.sp, if (on) Hud.Text else Hud.Muted, 1.sp))
            }
        }
    }
    val shown =
        rows.filter { r ->
            when (filter) {
                "OUT" -> r.direction == "out" && r.kind !in setOf("fuliza_repay")
                "IN" -> r.direction == "in" && r.kind != "fuliza"
                "FEES" -> (r.feeKes ?: 0.0) > 0
                "FULIZA" -> r.kind == "fuliza" || r.kind == "fuliza_repay"
                else -> true
            }
        }.sortedByDescending { it.at }
    val unl = spends(rows).count { MoneyLabels.categoryOf(it, state.moneyBook) == "Unlabelled" }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text("${LocalDate.now(zone).month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase()} · ${rows.size} TXNS", style = Hud.mono(9.sp, Hud.Faint, 1.sp), modifier = Modifier.weight(1f))
        if (unl > 0) Text("$unl NEED A LABEL", style = Hud.mono(9.sp, Hud.Amber, 1.sp))
    }
    if (shown.isEmpty()) Text("Nothing here this month.", style = Hud.words(14.sp, Hud.Muted), modifier = Modifier.padding(top = 12.dp))
    val today = LocalDate.now(zone)
    shown.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.forEach { (d, list) ->
        val net = list.sumOf { if (it.direction == "in") it.amountKes else -it.amountKes }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp)) {
            Text(if (d == today) "TODAY · ${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase()} ${d.dayOfMonth}" else "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase()} ${d.dayOfMonth}", style = Hud.mono(9.sp, if (d == today) Violet else Hud.Faint, 1.sp), modifier = Modifier.weight(1f))
            Text((if (net >= 0) "+" else "−") + kes(kotlin.math.abs(net)), style = Hud.mono(9.sp, Hud.Faint))
        }
        list.forEach { r -> TxRow(r, state, onLabel) }
    }
}

@Composable
private fun TxRow(r: LedgerRow, state: HomeUiState, onLabel: (LedgerRow) -> Unit) {
    val zone = ZoneId.systemDefault()
    val spend = Money.isSpend(r, state.ledgerMonth)
    val cat = if (spend) MoneyLabels.categoryOf(r, state.moneyBook) else when {
        r.kind == "fuliza" || r.kind == "fuliza_repay" -> "Fuliza"
        r.direction == "in" -> "In"
        else -> "Transfer"
    }
    val tint = if (spend) catTint(cat) else if (r.direction == "in") Hud.Teal else Hud.Faint
    val t = Instant.ofEpochMilli(r.at).atZone(zone)
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = spend) { onLabel(r) }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).border(1.dp, tint), contentAlignment = Alignment.Center) {
            Text(if (cat == "Unlabelled") "?" else cat.take(1), style = Hud.mono(11.sp, tint))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(r.counterparty?.trim()?.takeIf { it.isNotBlank() } ?: r.kind.replace('_', ' ').replaceFirstChar { it.uppercase() }, style = Hud.words(14.sp, Hud.Text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${if (cat == "Unlabelled") "Needs a label" else cat} · ${"%02d:%02d".format(t.hour, t.minute)}" + ((r.feeKes ?: 0.0).takeIf { it > 0 }?.let { " · fee ${kes(it)}" } ?: ""), style = Hud.words(11.sp, if (cat == "Unlabelled") Hud.Amber else Hud.Muted), maxLines = 1)
        }
        Text((if (r.direction == "in") "+" else "−") + kes(r.amountKes), style = Hud.mono(13.sp, if (r.direction == "in") Hud.Teal else Hud.Text), modifier = Modifier.padding(start = 10.dp), maxLines = 1, softWrap = false)
    }
}

/**
 * Label a payment (the canvas's "Edit transaction"): what the SMS said, how much and when, then one tap of a category and
 * "Always label <payee> as this" (on by default), which also relabels his earlier payments to them.
 */
@Composable
internal fun LabelSheet(r: LedgerRow, state: HomeUiState, onSave: (String, String?, String, Boolean) -> Unit, onClose: () -> Unit) {
    val zone = ZoneId.systemDefault()
    var cat by remember(r.code) { mutableStateOf(state.moneyBook.once[r.code] ?: MoneyLabels.key(r.counterparty)?.let { state.moneyBook.rules[it] }) }
    var always by remember(r.code) { mutableStateOf(r.counterparty != null) }
    val t = Instant.ofEpochMilli(r.at).atZone(zone)
    val same = MoneyLabels.sameRule(state.ledgerMonth, r)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.74f)).clickable(onClick = onClose)) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xFF14100C)).border(1.dp, Hud.VioletLine).clickable(enabled = false) {}.padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("TRANSACTION · ACTUAL · M-PESA SMS", style = Hud.mono(9.sp, Violet, 1.sp))
            Text((if (r.direction == "in") "+" else "−") + kes(r.amountKes), style = Hud.display(28.sp, Hud.Text))
            Text("${t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase()} ${t.dayOfMonth} ${t.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).uppercase()} · %02d:%02d · ${r.kind.uppercase()} · ${r.code}".format(t.hour, t.minute), style = Hud.mono(10.sp, Hud.Faint))
            Text(r.counterparty?.trim() ?: "No name in the SMS", style = Hud.words(16.sp, Hud.Text, FontWeight.SemiBold))
            Text("CATEGORY", style = Hud.mono(9.sp, Hud.Faint, 1.sp))
            MoneyLabels.CATEGORIES.chunked(4).forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    line.forEach { c ->
                        val on = c == cat
                        Box(Modifier.weight(1f).height(40.dp).border(1.dp, if (on) catTint(c) else Hud.Line).background(if (on) catTint(c).copy(alpha = 0.16f) else Color.Transparent).clickable { cat = c }, contentAlignment = Alignment.Center) {
                            Text(c, style = Hud.words(13.sp, if (on) Hud.Text else Hud.Muted))
                        }
                    }
                    repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (r.counterparty != null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { always = !always }, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(18.dp).border(1.dp, Violet).background(if (always) Violet else Color.Transparent), contentAlignment = Alignment.Center) { if (always) Text("✓", style = Hud.mono(12.sp, Color(0xFF0B0907))) }
                    Column(Modifier.padding(start = 10.dp)) {
                        Text("Always label ${r.counterparty.trim()} as this", style = Hud.words(14.sp, Hud.Text))
                        if (same > 0) Text("Applies to $same other payment${if (same == 1) "" else "s"} this month too", style = Hud.words(11.sp, Hud.Muted))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).height(48.dp).border(1.dp, Hud.Line2).clickable(onClick = onClose), contentAlignment = Alignment.Center) { Text("Cancel", style = Hud.words(15.sp, Hud.Text)) }
                val ok = cat != null
                Box(Modifier.weight(1f).height(48.dp).background(if (ok) Violet else Hud.Line2).clickable(enabled = ok) { cat?.let { onSave(r.code, r.counterparty, it, always) }; onClose() }, contentAlignment = Alignment.Center) {
                    Text("Save", style = Hud.words(15.sp, Color(0xFF0B0907), FontWeight.SemiBold))
                }
            }
        }
    }
}
