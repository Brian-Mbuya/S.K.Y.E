package com.jarvis.app.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.remote.ImportantMessageDto
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.MoneySummary
import com.jarvis.app.sensors.Pace
import com.jarvis.app.ui.theme.JarvisColors
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * The one screen (v5), top to bottom: the headline, the alerts, what is
 * coming, what is left of today, the money, the messages, and one line about
 * what Jarvis did. The capture bar sits under it, fixed, owned by the activity.
 *
 * One type system: serif once, for the headline; sans for everything else at
 * three sizes (14.5 body, 12.5 meta, 11.5 kickers); monospace only for
 * numbers that line up. One accent — coral — for the mark, a live class, and
 * the save button. Green, amber and red say only good, watch, over.
 */
@Composable
fun HomeScreen(onOpenSettings: () -> Unit, onCapture: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as JarvisApp
    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(app.container) } })
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) {
        vm.load()
        while (true) {
            delay(30_000)
            vm.tick(ZonedDateTime.now())
        }
    }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) vm.load() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            delay(2200)
            vm.clearToast()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            TopMark(onOpenSettings)
            HeadlineBlock(state)
            state.alerts.forEach { alert -> AlertCard(alert) { vm.dismiss(alert) } }

            SectionHeader("TODAY")
            if (state.today.isEmpty()) {
                Muted("Nothing more today.")
            }
            state.today.forEachIndexed { index, row -> ListRow(row, last = index == state.today.lastIndex) { vm.completeTask(row.id) } }

            if (state.upcoming.isNotEmpty()) {
                SectionHeader("UPCOMING")
                state.upcoming.forEachIndexed { index, row ->
                    if (row.dayHeader.isNotEmpty()) DayHeader(row.dayHeader, first = index == 0)
                    val lastOfDay = index == state.upcoming.lastIndex || state.upcoming[index + 1].dayHeader.isNotEmpty()
                    ListRow(row, last = lastOfDay) {}
                }
            }

            state.money?.let { MoneyBlock(it) }

            if (state.messages.isNotEmpty()) {
                SectionHeader("MESSAGES")
                state.messages.forEachIndexed { index, message ->
                    MessageRow(message, last = index == state.messages.lastIndex) { message.suggestedCapture?.let(onCapture) }
                }
            }

            SectionHeader("JARVIS")
            Text(state.jarvisLine, fontSize = 13.sp, lineHeight = 20.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 10.dp))
            when {
                state.needsToken -> Note("Not connected to the Dell yet — set its address and token behind the gear. Jarvis still runs here.", JarvisColors.Warn)
                state.serverMissing.isNotEmpty() -> Note(ServerFeatures.describe(state.serverMissing), JarvisColors.Warn)
                state.status.pendingWrites > 0 -> Note("${state.status.pendingWrites} thing(s) waiting to reach the Dell — they will, when it is back.", JarvisColors.TextFaint)
            }
            Spacer(Modifier.height(28.dp))
        }

        state.toast?.let { message ->
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) {
                Text(
                    message,
                    fontSize = 13.5.sp,
                    color = JarvisColors.Text,
                    modifier =
                        Modifier.clip(RoundedCornerShape(11.dp))
                            .background(JarvisColors.Surface3)
                            .border(1.dp, JarvisColors.Hairline, RoundedCornerShape(11.dp))
                            .padding(horizontal = 15.dp, vertical = 9.dp),
                )
            }
        }
    }
}

// --- pieces ---------------------------------------------------------------------------

@Composable
private fun TopMark(onOpenSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(JarvisColors.Accent))
        Spacer(Modifier.width(9.dp))
        Text("JARVIS", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 3.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
        Box(Modifier.size(32.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
            Icon(JarvisIcons.Settings, contentDescription = "Settings", tint = JarvisColors.TextFaint, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun HeadlineBlock(state: HomeUiState) {
    val headline = state.headline
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.kicker, fontSize = 12.sp, letterSpacing = 0.7.sp, color = JarvisColors.TextFaint, modifier = Modifier.weight(1f))
            state.battery?.let { b ->
                val tint = if (b.charging) JarvisColors.Ok else if (b.pct <= 20) JarvisColors.Danger else JarvisColors.TextFaint
                Text(
                    "${b.pct}%" + if (b.charging) " ⚡" else "",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tint,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        if (headline != null) {
            Text(
                buildAnnotatedString {
                    append(headline.lead)
                    withStyle(SpanStyle(color = if (headline.live) JarvisColors.Accent else JarvisColors.Text)) { append(headline.highlight) }
                    append(headline.tail)
                },
                fontFamily = FontFamily.Serif,
                fontSize = 30.sp,
                lineHeight = 35.sp,
                color = JarvisColors.Text,
            )
            headline.consequence?.let {
                Spacer(Modifier.height(7.dp))
                Text(it, fontSize = 13.5.sp, lineHeight = 19.sp, color = JarvisColors.TextMuted)
            }
        }
    }
}

@Composable
private fun AlertCard(alert: Alert, onDismiss: () -> Unit) {
    val tint = if (alert.warn) JarvisColors.Warn else JarvisColors.Danger
    Row(
        Modifier.fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(tint.copy(alpha = 0.07f))
            .border(1.dp, tint.copy(alpha = 0.38f), RoundedCornerShape(13.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(alert.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = JarvisColors.Text)
            if (alert.detail.isNotBlank()) {
                Text(alert.detail, fontSize = 12.5.sp, lineHeight = 17.sp, color = JarvisColors.TextMuted, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Text("✕", fontSize = 15.sp, color = JarvisColors.TextFaint, modifier = Modifier.clickable { onDismiss() }.padding(start = 10.dp, end = 2.dp))
    }
}

@Composable
private fun SectionHeader(title: String) {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 11.5.sp, letterSpacing = 0.7.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
    }
}

/** "TOMORROW", "WEDNESDAY": a quiet label above a day's rows in UPCOMING. */
@Composable
private fun DayHeader(text: String, first: Boolean) {
    Text(
        text,
        fontSize = 11.sp,
        letterSpacing = 1.2.sp,
        fontWeight = FontWeight.Medium,
        color = JarvisColors.TextMuted,
        modifier = Modifier.padding(top = if (first) 6.dp else 16.dp, bottom = 2.dp),
    )
}

@Composable
private fun Muted(text: String) {
    Text(text, fontSize = 13.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(vertical = 10.dp))
}

@Composable
private fun Note(text: String, tint: Color) {
    Text(text, fontSize = 12.5.sp, lineHeight = 18.sp, color = tint, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Hairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(JarvisColors.HairlineSoft))
}

@Composable
private fun ListRow(row: Row, last: Boolean, onTick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().then(if (row.fixed) Modifier else Modifier.clickable { onTick() }).padding(vertical = 11.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(row.time, fontSize = 13.sp, color = JarvisColors.TextFaint, fontFamily = FontFamily.Monospace, modifier = Modifier.width(44.dp).padding(top = 1.dp))
            if (row.fixed) {
                // A commitment is a fact, not a chore: a diamond, not a box.
                // The routine's items are softer — his habit, not a lecture.
                Text(if (row.routine) "◇" else "◆", fontSize = 12.sp, color = JarvisColors.TextFaint, modifier = Modifier.width(19.dp).padding(top = 2.dp))
            } else {
                Box(Modifier.size(19.dp).clip(RoundedCornerShape(6.dp)).border(1.5.dp, JarvisColors.Hairline, RoundedCornerShape(6.dp)))
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(row.title, fontSize = 14.5.sp, color = JarvisColors.Text)
                if (row.meta.isNotBlank() || row.pill.isNotBlank()) {
                    Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (row.meta.isNotBlank()) Text(row.meta, fontSize = 12.5.sp, color = JarvisColors.TextFaint)
                        if (row.pill.isNotBlank()) Pill(row.pill, if (row.pill == "due") JarvisColors.Danger else JarvisColors.Warn)
                    }
                }
            }
        }
        if (!last) Hairline()
    }
}

@Composable
private fun Pill(text: String, tint: Color) {
    Text(
        text,
        fontSize = 11.sp,
        color = tint,
        modifier = Modifier.border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(20.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

/**
 * Money, as two budget lines and the position. The bar is the pace: green
 * inside the budget, amber when on course to overstep it, red once over.
 * Large one-offs — fees, a Sacco withdrawal — are named and kept out of the
 * bars, because a KSh 19,000 paybill is not "today's spending".
 */
@Composable
private fun MoneyBlock(money: MoneySummary) {
    SectionHeader("MONEY")
    val have = money.position.effectiveKes
    val fuliza = money.position.fulizaOutstandingKes
    val positionLine =
        when {
            have == null -> "No M-Pesa message read yet."
            fuliza > 0 -> "${Money.format(maxOf(money.position.balanceKes ?: 0.0, 0.0))} · Fuliza ${Money.format(fuliza)} owed" + (money.position.fulizaDue?.let { " by $it" } ?: "")
            else -> "${Money.format(have)} on M-Pesa"
        }
    val low = have != null && have < 200
    Text(positionLine, fontSize = 14.5.sp, color = if (low) JarvisColors.Warn else JarvisColors.Text, modifier = Modifier.padding(top = 10.dp))
    BudgetLine("Today", money.today)
    BudgetLine("This week", money.week)
    if (money.oneOffs.isNotEmpty()) {
        Text(
            "One-offs, not counted: " + money.oneOffs.take(2).joinToString(" · ") { (kind, who, amount) -> "${Money.format(amount)} ${who ?: kind}" },
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    val top = money.byKindThisWeek.entries.take(3)
    if (top.isNotEmpty()) {
        Text(
            top.joinToString(" · ") { "${it.key} ${"%,.0f".format(it.value)}" },
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = JarvisColors.TextFaint,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun BudgetLine(label: String, pace: Pace) {
    val tint =
        when {
            pace.over -> JarvisColors.Danger
            pace.onCourseToOverstep -> JarvisColors.Warn
            else -> JarvisColors.Ok
        }
    val fill = pace.ratio.coerceIn(0.0, 1.0).toFloat()
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.5.sp, color = JarvisColors.TextMuted, modifier = Modifier.weight(1f))
            Text(
                "${Money.format(pace.spentKes)} of ${Money.format(pace.budgetKes)}",
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace,
                color = if (pace.over) JarvisColors.Danger else JarvisColors.TextMuted,
            )
        }
        Box(Modifier.fillMaxWidth().padding(top = 5.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(JarvisColors.Surface3)) {
            if (fill > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(tint))
        }
        if (pace.onCourseToOverstep && !pace.over) {
            Text("At this rate: ${Money.format(pace.projectedKes)}", fontSize = 11.5.sp, color = JarvisColors.Warn, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

/** A message worth a line; a tap types its deadline into the capture bar. */
@Composable
private fun MessageRow(message: ImportantMessageDto, last: Boolean, onTap: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = message.suggestedCapture != null) { onTap() }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    listOfNotNull(message.group, message.sender.takeIf { it.isNotBlank() && it != message.group }).joinToString(" · "),
                    fontSize = 12.5.sp,
                    color = JarvisColors.TextFaint,
                )
                Text(message.text.take(140), fontSize = 14.sp, lineHeight = 19.sp, color = JarvisColors.Text, modifier = Modifier.padding(top = 2.dp))
                message.suggestedCapture?.let { Text("＋ $it", fontSize = 12.5.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        if (!last) Hairline()
    }
}
