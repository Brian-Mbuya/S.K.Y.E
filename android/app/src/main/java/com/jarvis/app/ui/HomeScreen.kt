package com.jarvis.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.jarvis.app.JarvisApp
import com.jarvis.app.data.sync.ServerFeatures
import com.jarvis.app.ui.theme.JarvisColors
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * The one screen (v5 phase 4), top to bottom: the headline, the alerts, the
 * day's one list, and one line about what Jarvis did. The capture bar sits
 * under it, fixed, owned by the activity.
 *
 * Everything here is read from the phone; nothing waits on the Dell. Serif is
 * the only display type and appears once. Coral is reserved for live state —
 * a class happening right now — and the save button on the bar.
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
    // Coming back from the settings sheet or the launcher: the timetable may
    // have been imported or a place named, so read the phone again.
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
            if (state.rows.isEmpty()) {
                Text(
                    "Nothing on the list.",
                    fontSize = 13.sp,
                    color = JarvisColors.TextFaint,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }
            state.rows.forEachIndexed { index, row ->
                ListRow(row, last = index == state.rows.lastIndex) { vm.completeTask(row.id) }
            }

            state.money?.let { money -> MoneyBlock(money) }

            if (state.messages.isNotEmpty()) {
                SectionHeader("MESSAGES")
                state.messages.forEachIndexed { index, message ->
                    MessageRow(message, last = index == state.messages.lastIndex) {
                        message.suggestedCapture?.let(onCapture)
                    }
                }
            }

            SectionHeader("JARVIS")
            Text(
                state.jarvisLine,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = JarvisColors.TextFaint,
                modifier = Modifier.padding(top = 10.dp),
            )
            when {
                state.needsToken ->
                    Text(
                        "Not connected to the Dell yet — set its address and token behind the gear.",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = JarvisColors.Warn,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                state.serverMissing.isNotEmpty() ->
                    Text(
                        ServerFeatures.describe(state.serverMissing),
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = JarvisColors.Warn,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                state.status.pendingWrites > 0 ->
                    Text(
                        "${state.status.pendingWrites} thing(s) typed here still to reach the Dell.",
                        fontSize = 12.5.sp,
                        color = JarvisColors.TextFaint,
                        modifier = Modifier.padding(top = 6.dp),
                    )
            }
            Spacer(Modifier.height(24.dp))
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

@Composable
private fun TopMark(onOpenSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(JarvisColors.Accent))
        Spacer(Modifier.width(9.dp))
        Text(
            "JARVIS",
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            letterSpacing = 3.sp,
            color = JarvisColors.TextMuted,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.size(32.dp).clip(CircleShape).clickable { onOpenSettings() }, contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(
                JarvisIcons.Settings,
                contentDescription = "Settings",
                tint = JarvisColors.TextFaint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun HeadlineBlock(state: HomeUiState) {
    val headline = state.headline
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp)) {
        Text(state.kicker, fontSize = 12.sp, letterSpacing = 0.7.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.height(7.dp))
        if (headline != null) {
            Text(
                buildAnnotatedString {
                    append(headline.lead)
                    withStyle(SpanStyle(color = if (headline.live) JarvisColors.Accent else JarvisColors.Text)) {
                        append(headline.highlight)
                    }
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
        Text(
            "✕",
            fontSize = 15.sp,
            color = JarvisColors.TextFaint,
            modifier = Modifier.clickable { onDismiss() }.padding(start = 10.dp, end = 2.dp),
        )
    }
}

/**
 * The position, said plainly: what he has after Fuliza, what went out this
 * week against his usual. Facts from the ledger, not advice.
 */
@Composable
private fun MoneyBlock(money: com.jarvis.app.data.remote.FinanceSummaryDto) {
    SectionHeader("MONEY")
    val have = money.effectiveKes
    val line1 =
        when {
            have == null -> "No M-Pesa message read yet."
            money.fulizaOutstandingKes > 0 ->
                "KSh ${"%,.0f".format(money.balanceKes ?: 0.0)} · Fuliza KSh ${"%,.0f".format(money.fulizaOutstandingKes)} owed" +
                    (money.fulizaDue?.let { " by $it" } ?: "")
            else -> "KSh ${"%,.0f".format(have)} on M-Pesa"
        }
    val usual = money.usualWeekOutKes
    val line2 =
        buildString {
            append("KSh ${"%,.0f".format(money.week.outKes)} out this week")
            if (usual != null) append(" · usual KSh ${"%,.0f".format(usual)}")
            else if (money.weeksKnown > 0) append(" · ${money.weeksKnown} week(s) known, no usual yet")
        }
    val low = have != null && have < 200
    Text(line1, fontSize = 14.5.sp, color = if (low) JarvisColors.Warn else JarvisColors.Text, modifier = Modifier.padding(top = 10.dp))
    Text(line2, fontSize = 12.5.sp, color = JarvisColors.TextFaint, modifier = Modifier.padding(top = 2.dp))
    val top = money.week.byKind.entries.take(3)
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

/** A message worth a line; a tap types its deadline into the capture bar. */
@Composable
private fun MessageRow(message: com.jarvis.app.data.remote.ImportantMessageDto, last: Boolean, onTap: () -> Unit) {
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
                message.suggestedCapture?.let {
                    Text("＋ $it", fontSize = 12.5.sp, color = JarvisColors.Accent, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(JarvisColors.HairlineSoft))
    }
}

@Composable
private fun SectionHeader(title: String) {
    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 11.5.sp, letterSpacing = 0.7.sp, color = JarvisColors.TextFaint)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(JarvisColors.HairlineSoft))
    }
}

@Composable
private fun ListRow(row: Row, last: Boolean, onTick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth()
                .then(if (row.fixed) Modifier else Modifier.clickable { onTick() })
                .padding(vertical = 11.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                row.time,
                fontSize = 13.sp,
                color = JarvisColors.TextFaint,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.width(44.dp).padding(top = 1.dp),
            )
            if (row.fixed) {
                // A commitment is a fact, not a chore: a diamond, not a box.
                Text("◆", fontSize = 12.sp, color = JarvisColors.TextFaint, modifier = Modifier.width(19.dp).padding(top = 2.dp))
            } else {
                Box(
                    Modifier.size(19.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .border(1.5.dp, JarvisColors.Hairline, RoundedCornerShape(6.dp))
                )
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(row.title, fontSize = 14.5.sp, color = JarvisColors.Text, textDecoration = TextDecoration.None)
                if (row.meta.isNotBlank() || row.pill.isNotBlank()) {
                    Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (row.meta.isNotBlank()) Text(row.meta, fontSize = 12.5.sp, color = JarvisColors.TextFaint)
                        if (row.pill.isNotBlank()) Pill(row.pill, if (row.pill == "due") JarvisColors.Danger else JarvisColors.Warn)
                    }
                }
            }
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(JarvisColors.HairlineSoft))
    }
}

@Composable
private fun Pill(text: String, tint: Color) {
    Text(
        text,
        fontSize = 11.sp,
        color = tint,
        modifier =
            Modifier.border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                .padding(horizontal = 7.dp, vertical = 1.dp),
    )
}
